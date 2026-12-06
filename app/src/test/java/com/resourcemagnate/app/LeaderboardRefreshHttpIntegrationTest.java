package com.resourcemagnate.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.resourcemagnate.app.auth.AuthService;
import com.resourcemagnate.app.auth.dto.AuthResponse;
import com.resourcemagnate.app.leaderboard.CurrentLeaderboardRepository;
import com.resourcemagnate.app.leaderboard.LeaderboardService;
import com.resourcemagnate.app.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.net.http.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static com.resourcemagnate.app.DecimalAssertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.auth.legacy-x-user-id=false")
class LeaderboardRefreshHttpIntegrationTest {
    @Value("${local.server.port}") private int port;
    @Autowired private AuthService auth;
    @Autowired private UserRepository users;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper mapper;
    @Autowired private CurrentLeaderboardRepository ranking;
    @Autowired private StringRedisTemplate redis;
    private final HttpClient client = HttpClient.newHttpClient();
    private AuthResponse guest;

    @BeforeEach
    void setUp() {
        guest = auth.createGuest();
        jdbc.update("UPDATE player_progress SET credits = 123.75, diamonds = 4 WHERE user_id = ?", guest.getUserId());
    }

    @AfterEach
    void cleanup() {
        redis.opsForZSet().remove(LeaderboardService.REDIS_KEY, guest.getUserId().toString());
        users.deleteById(guest.getUserId());
    }

    private HttpRequest refresh() {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/leaderboard/refresh"))
                .header("Authorization", "Bearer " + guest.getAccessToken())
                .POST(HttpRequest.BodyPublishers.noBody()).build();
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private void assertSuccess(HttpResponse<String> response) {
        assertEquals(200, response.statusCode(), response.body());
        assertEquals("", response.body());
    }

    private void assertOneRowAndReadableList() throws Exception {
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM current_leaderboard WHERE user_id = ?", Integer.class, guest.getUserId()));
        assertEquals("123.75", ranking.findByUserId(guest.getUserId()).orElseThrow().getCredits());
        var list = send(HttpRequest.newBuilder(URI.create(
                "http://localhost:" + port + "/api/v1/leaderboard"))
                .header("Authorization", "Bearer " + guest.getAccessToken()).GET().build());
        assertEquals(200, list.statusCode(), list.body());
        assertEquals("123.75", mapper.readTree(list.body()).path("me").path("credits").decimalValue());
    }

    @Test
    void refreshUpdatesPreexistingRowOnEveryRequestAndGetStillWorks() throws Exception {
        jdbc.update("""
                INSERT INTO current_leaderboard (user_id,score,rank,credits,diamonds,click_power)
                VALUES (?,15,11,0,0,1.0)
                """, guest.getUserId());
        assertSuccess(send(refresh()));
        assertSuccess(send(refresh()));
        assertOneRowAndReadableList();
        assertEquals(11, ranking.findByUserId(guest.getUserId()).orElseThrow().getRank());
    }

    @Test
    void simultaneousRefreshRequestsSucceedBothBeforeAndAfterRowExists() throws Exception {
        jdbc.update("DELETE FROM current_leaderboard WHERE user_id = ?", guest.getUserId());
        for (int wave = 0; wave < 2; wave++) {
            var ready = new CountDownLatch(2);
            var start = new CountDownLatch(1);
            try (var executor = Executors.newFixedThreadPool(2)) {
                Callable<HttpResponse<String>> operation = () -> {
                    ready.countDown();
                    assertTrue(start.await(15, TimeUnit.SECONDS));
                    return send(refresh());
                };
                var a = executor.submit(operation);
                var b = executor.submit(operation);
                assertTrue(ready.await(15, TimeUnit.SECONDS));
                start.countDown();
                assertSuccess(a.get(20, TimeUnit.SECONDS));
                assertSuccess(b.get(20, TimeUnit.SECONDS));
            }
            assertOneRowAndReadableList();
        }
    }
}
