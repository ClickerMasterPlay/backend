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
}
