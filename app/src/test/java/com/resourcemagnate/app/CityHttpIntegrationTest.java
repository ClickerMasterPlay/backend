package com.resourcemagnate.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.resourcemagnate.app.auth.AuthService;
import com.resourcemagnate.app.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.auth.legacy-x-user-id=false")
class CityHttpIntegrationTest {
    @Value("${local.server.port}") private int port;
    @Autowired private AuthService auth;
    @Autowired private UserRepository users;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper mapper;
    private final HttpClient client = HttpClient.newHttpClient();
    private final List<UUID> createdUsers = new ArrayList<>();

    @AfterEach
    void cleanup() {
        createdUsers.forEach(users::deleteById);
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + "/api/v1" + path);
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private com.resourcemagnate.app.auth.dto.AuthResponse guest() {
        var guest = auth.createGuest();
        createdUsers.add(guest.getUserId());
        return guest;
    }

    @Test
    void cityRequiresBearerAndDoesNotAcceptLegacyUserHeader() throws Exception {
        var guest = guest();
        assertEquals(401, send(HttpRequest.newBuilder(uri("/city")).GET().build()).statusCode());
        var legacy = send(HttpRequest.newBuilder(uri("/city"))
                .header("X-User-Id", guest.getUserId().toString()).GET().build());
        assertEquals(401, legacy.statusCode());
        assertEquals("UNAUTHORIZED", mapper.readTree(legacy.body()).path("error_code").asText());
    }

    @Test
    void authenticatedCityReturnsOrderedTypedCatalogAndOwnWalletOnly() throws Exception {
        var guest = guest();
        var other = guest();
        jdbc.update("UPDATE player_progress SET credits = 1500000, diamonds = 7 WHERE user_id = ?",
                guest.getUserId());
        jdbc.update("UPDATE player_progress SET credits = 9000000, diamonds = 99 WHERE user_id = ?",
                other.getUserId());
        var response = send(HttpRequest.newBuilder(uri("/city"))
                .header("Authorization", "Bearer " + guest.getAccessToken())
                .header("X-User-Id", other.getUserId().toString()).GET().build());
        assertEquals(200, response.statusCode(), response.body());
        JsonNode json = mapper.readTree(response.body());
        assertEquals(1_500_000, json.path("balance").path("credits").asLong());
        assertEquals(7, json.path("balance").path("diamonds").asLong());
        assertFalse(json.path("balance").has("resources"));
        assertEquals("gray_house", json.path("nextBuildingCode").asText());
        assertFalse(json.path("completed").asBoolean());
        assertEquals(0, json.path("builtCount").asInt());
        assertTrue(json.has("serverTime"));
        var items = json.path("buildings");
        assertEquals(7, items.size());
        String[] codes = {"gray_house", "blue_house", "tavern", "forge", "chapel", "mill", "castle"};
        for (int i = 0; i < codes.length; i++) {
            assertEquals(codes[i], items.get(i).path("code").asText());
            assertEquals(i + 1, items.get(i).path("order").asInt());
            assertEquals(i == 0 ? "AVAILABLE" : "LOCKED", items.get(i).path("status").asText());
            assertTrue(items.get(i).path("builtAt").isNull());
            assertTrue(items.get(i).path("lastCollectedAt").isNull());
        }
        assertTrue(items.get(0).path("canBuild").asBoolean());
        assertEquals("CREDIT_INCOME", items.get(0).path("effect").path("type").asText());
        assertEquals(18_000, items.get(0).path("effect").path("creditsPerHour").asLong());
        assertEquals("TOOL_GRANT", items.get(3).path("effect").path("type").asText());
        assertEquals("city_pickaxe", items.get(3).path("effect").path("toolCode").asText());
        assertEquals(2.0, items.get(3).path("effect").path("toolMultiplier").asDouble());
        assertEquals("COMPLETION", items.get(6).path("effect").path("type").asText());
        assertEquals(1, items.get(6).path("effect").size(), "castle has no extra rewards");
        for (String table : new String[]{"city_buildings", "city_build_requests", "ledger", "inventory_tools"}) {
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE user_id = ?",
                    Integer.class, guest.getUserId()));
        }
    }

    @Test
    void deletedUsersTokenCannotReadCity() throws Exception {
        var guest = guest();
        users.deleteById(guest.getUserId());
        createdUsers.remove(guest.getUserId());
        var response = send(HttpRequest.newBuilder(uri("/city"))
                .header("Authorization", "Bearer " + guest.getAccessToken()).GET().build());
        assertEquals(404, response.statusCode(), response.body());
        assertEquals("USER_NOT_FOUND", mapper.readTree(response.body()).path("error_code").asText());
    }

    private HttpResponse<String> post(String path, String token, String key) throws Exception {
        var request = HttpRequest.newBuilder(uri(path)).POST(HttpRequest.BodyPublishers.noBody());
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (key != null) request.header("Idempotency-Key", key);
        return send(request.build());
    }

    @Test
    void buildRequiresBearerAndValidKeyAndReturnsSpecificErrors() throws Exception {
        var guest = guest();
        String path = "/city/buildings/gray_house/build";
        assertEquals(401, post(path, null, UUID.randomUUID().toString()).statusCode());
        assertEquals(401, post("/city/collect", null, null).statusCode());
        var missing = post(path, guest.getAccessToken(), null);
        assertEquals(400, missing.statusCode(), missing.body());
        assertEquals("VALIDATION_ERROR", mapper.readTree(missing.body()).path("error_code").asText());
        var malformed = post(path, guest.getAccessToken(), "not-a-uuid");
        assertEquals(400, malformed.statusCode(), malformed.body());
        assertEquals("VALIDATION_ERROR", mapper.readTree(malformed.body()).path("error_code").asText());
        var unknown = post("/city/buildings/unknown/build", guest.getAccessToken(), UUID.randomUUID().toString());
        assertEquals(404, unknown.statusCode(), unknown.body());
        assertEquals("CITY_BUILDING_NOT_FOUND", mapper.readTree(unknown.body()).path("error_code").asText());
        var locked = post("/city/buildings/castle/build", guest.getAccessToken(), UUID.randomUUID().toString());
        assertEquals(409, locked.statusCode(), locked.body());
        assertEquals("CITY_BUILDING_LOCKED", mapper.readTree(locked.body()).path("error_code").asText());
        var poor = post(path, guest.getAccessToken(), UUID.randomUUID().toString());
        assertEquals(409, poor.statusCode(), poor.body());
        assertEquals("INSUFFICIENT_FUNDS", mapper.readTree(poor.body()).path("error_code").asText());
    }

    @Test
    void buildAndReplayUseServerCostsAndCollectReturnsFinalBalance() throws Exception {
        var guest = guest();
        jdbc.update("UPDATE player_progress SET credits = 2000000, diamonds = 7 WHERE user_id = ?",
                guest.getUserId());
        String key = UUID.randomUUID().toString();
        var built = post("/city/buildings/gray_house/build", guest.getAccessToken(), key);
        assertEquals(200, built.statusCode(), built.body());
        var result = mapper.readTree(built.body());
        assertEquals("gray_house", result.path("buildingCode").asText());
        assertEquals(1_500_000, result.path("spent").path("credits").asLong());
        assertEquals(0, result.path("spent").path("diamonds").asLong());
        assertEquals(500_000, result.path("balance").path("credits").asLong());
        assertEquals(7, result.path("balance").path("diamonds").asLong());
        assertTrue(result.path("grantedToolCode").isNull());
        assertEquals("blue_house", result.path("city").path("nextBuildingCode").asText());
        assertEquals("BUILT", result.path("city").path("buildings").get(0).path("status").asText());
        var replay = post("/city/buildings/gray_house/build", guest.getAccessToken(), key);
        assertEquals(200, replay.statusCode(), replay.body());
        assertEquals(result, mapper.readTree(replay.body()));
        var already = post("/city/buildings/gray_house/build", guest.getAccessToken(), UUID.randomUUID().toString());
        assertEquals(409, already.statusCode());
        assertEquals("CITY_BUILDING_ALREADY_BUILT", mapper.readTree(already.body()).path("error_code").asText());
        var reused = post("/city/buildings/blue_house/build", guest.getAccessToken(), key);
        assertEquals(409, reused.statusCode());
        assertEquals("IDEMPOTENCY_KEY_REUSED", mapper.readTree(reused.body()).path("error_code").asText());
        jdbc.update("""
                UPDATE city_buildings SET built_at = CURRENT_TIMESTAMP - INTERVAL '72 hours',
                last_collected_at = CURRENT_TIMESTAMP - INTERVAL '72 hours' WHERE user_id = ?
                """, guest.getUserId());
        var collected = post("/city/collect", guest.getAccessToken(), null);
        assertEquals(200, collected.statusCode(), collected.body());
        var income = mapper.readTree(collected.body());
        assertEquals(432_000, income.path("collectedCredits").asLong());
        assertEquals(0, income.path("collectedDiamonds").asLong());
        assertEquals(932_000, income.path("balance").path("credits").asLong());
        assertEquals(7, income.path("balance").path("diamonds").asLong());
        assertEquals(income.path("balance"), income.path("city").path("balance"));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM ledger WHERE user_id = ?",
                Integer.class, guest.getUserId()));
    }

    @Test
    void anotherPlayersKeyCannotReplayOrSpendAndEmptyCollectionIsSafe() throws Exception {
        var guest = guest();
        var other = guest();
        jdbc.update("UPDATE player_progress SET credits = 2000000 WHERE user_id = ?", guest.getUserId());
        String key = UUID.randomUUID().toString();
        assertEquals(200, post("/city/buildings/gray_house/build", guest.getAccessToken(), key).statusCode());
        var foreign = post("/city/buildings/gray_house/build", other.getAccessToken(), key);
        assertEquals(409, foreign.statusCode());
        assertEquals("IDEMPOTENCY_KEY_REUSED", mapper.readTree(foreign.body()).path("error_code").asText());
        var empty = post("/city/collect", other.getAccessToken(), null);
        assertEquals(200, empty.statusCode(), empty.body());
        var json = mapper.readTree(empty.body());
        assertEquals(0, json.path("collectedCredits").asLong());
        assertEquals(0, json.path("collectedDiamonds").asLong());
        assertEquals(0, json.path("city").path("builtCount").asInt());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM ledger WHERE user_id = ?",
                Integer.class, other.getUserId()));
    }
}
