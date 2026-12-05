package com.resourcemagnate.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.resourcemagnate.app.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;

import java.net.URI;
import java.net.http.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import com.resourcemagnate.app.auth.AuthRateLimiter;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.auth.legacy-x-user-id=false")
class AuthHttpIntegrationTest {
    @Value("${local.server.port}") private int port;
    @Autowired private ObjectMapper mapper;
    @Autowired private UserRepository users;
    @Autowired private JwtEncoder encoder;
    @Autowired private AuthRateLimiter limiter;
    @Autowired private org.springframework.data.redis.core.StringRedisTemplate redis;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final HttpClient client = HttpClient.newHttpClient();
    private final List<UUID> createdUsers = new ArrayList<>();

    @BeforeEach
    void resetIpWindows() {
        limiter.reset("login-ip:127.0.0.1");
        limiter.reset("refresh-ip:127.0.0.1");
    }

    @Test
    void loginAndRefreshReturn429WhenIpWindowIsExhausted() throws Exception {
        for (int i = 0; i < 10; i++) {
            limiter.check("login-ip:127.0.0.1");
            limiter.check("refresh-ip:127.0.0.1");
        }
        var login = call("POST", "/auth/login",
                Map.of("email", "none@example.com", "password", "password123"), null);
        assertEquals(429, login.statusCode(), login.body());
        var refresh = call("POST", "/auth/refresh",
                Map.of("refreshToken", "unknown"), null);
        assertEquals(429, refresh.statusCode(), refresh.body());
        assertEquals("RATE_LIMIT_EXCEEDED", mapper.readTree(refresh.body()).get("error_code").asText());
    }

    @AfterEach
    void cleanup() {
        createdUsers.forEach(id -> {
            redis.delete("click_rate:" + id);
            redis.opsForZSet().remove(
                    com.resourcemagnate.app.leaderboard.LeaderboardService.REDIS_KEY, id.toString());
            users.deleteById(id);
        });
    }

    @Test
    void clickBatchReturnsFinalBlockSummedRewardsAndIdenticalReplayOverHttp() throws Exception {
        JsonNode guest = guest();
        UUID userId = UUID.fromString(guest.get("userId").asText());
        assertEquals(200, call("GET", "/game/current-block", null, token(guest)).statusCode());
        jdbc.update("UPDATE current_blocks SET current_hp = 1 WHERE user_id = ?", userId);
        Map<String, Object> body = Map.of("clientBatchId", UUID.randomUUID().toString(), "clicks", 50);
        var first = call("POST", "/game/click-batch", body, token(guest));
        assertEquals(200, first.statusCode(), first.body());
        JsonNode result = mapper.readTree(first.body());
        assertTrue(result.get("destroyed").asBoolean());
        assertEquals("iron", result.get("block").get("type").asText());
        assertEquals(16, result.get("block").get("currentHp").asInt());
        assertEquals(50L, result.get("rewards").get("credits").asLong());
        assertEquals(0L, result.get("rewards").get("diamonds").asLong());
        assertFalse(result.get("rewards").has("resources"));
        assertFalse(result.get("balance").has("resources"));
        assertEquals(50L, result.get("balance").get("credits").asLong());
        var replay = call("POST", "/game/click-batch", body, token(guest));
        assertEquals(200, replay.statusCode(), replay.body());
        assertEquals(result, mapper.readTree(replay.body()));
        assertEquals(5L, jdbc.queryForObject(
                "SELECT blocks_broken FROM challenge_progress WHERE user_id = ?", Long.class, userId));
        assertFalse(result.has("blocksBroken"), "internal profile counter must stay private");
    }

    @Test
    void dailyRewardHttpSeparatesCreditsFromDiamondsAndReplaysWithoutDoublePayment() throws Exception {
        int[] days = {1, 2, 3};
        long[] credits = {10, 0, 15};
        long[] diamonds = {0, 1, 1};
        for (int i = 0; i < days.length; i++) {
            JsonNode guest = guest();
            UUID userId = UUID.fromString(guest.get("userId").asText());
            jdbc.update("INSERT INTO daily_reward_progress (user_id, cycle_day) VALUES (?, ?)",
                    userId, days[i]);
            var status = call("GET", "/daily-rewards/status", null, token(guest));
            assertEquals(200, status.statusCode(), status.body());
            JsonNode reward = mapper.readTree(status.body()).get("reward");
            assertFalse(reward.has("stone"));
            assertEquals(credits[i], reward.path("credits").asLong());
            assertEquals(diamonds[i], reward.path("diamonds").asLong());
            var request = HttpRequest.newBuilder(uri("/daily-rewards/claim"))
                    .header("Authorization", "Bearer " + token(guest))
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            var first = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, first.statusCode(), first.body());
            JsonNode result = mapper.readTree(first.body());
            assertEquals(credits[i], result.get("grantedCredits").asLong());
            assertEquals(credits[i], result.get("balance").get("credits").asLong());
            assertEquals(diamonds[i], result.get("grantedDiamonds").asLong());
            assertFalse(result.has("grantedResources"));
            assertFalse(result.has("resources"));
            assertEquals(diamonds[i], result.get("balance").get("diamonds").asLong());
            var replay = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, replay.statusCode(), replay.body());
            assertEquals(result, mapper.readTree(replay.body()));
            var balance = call("GET", "/economy/balance", null, token(guest));
            assertEquals(credits[i], mapper.readTree(balance.body()).get("credits").asLong());
            assertEquals(diamonds[i],
                    mapper.readTree(balance.body()).get("diamonds").asLong());
        }
    }

    @Test
    void invitationsReachEmailLookupAndShowCorrectUsersInBothDirections() throws Exception {
        JsonNode inviter = registered("Inviter");
        JsonNode recipient = registered("Recipient");
        String inviterId = inviter.get("userId").asText();
        String recipientId = recipient.get("userId").asText();
        String email = users.findById(UUID.fromString(recipientId)).orElseThrow().getEmail();

        var unknown = call("POST", "/friends/invite?email=missing" + UUID.randomUUID()
                + "%40example.com", null, token(inviter));
        assertEquals(400, unknown.statusCode(), unknown.body());
        assertEquals("FRIEND_NOT_FOUND", mapper.readTree(unknown.body()).get("error_code").asText(),
                "authenticated request must reach email lookup, not be rejected by security");

        var invitation = call("POST", "/friends/invite?email="
                + java.net.URLEncoder.encode(email.toUpperCase(java.util.Locale.ROOT),
                        java.nio.charset.StandardCharsets.UTF_8), null, token(inviter));
        assertEquals(200, invitation.statusCode(), invitation.body());
        assertEquals(recipientId, mapper.readTree(invitation.body()).get("friendId").asText());

        var pendingResponse = call("GET", "/friends/pending", null, token(recipient));
        assertEquals(200, pendingResponse.statusCode(), pendingResponse.body());
        JsonNode pending = mapper.readTree(pendingResponse.body());
        assertEquals(1, pending.size());
        assertEquals(inviterId, pending.get(0).get("userId").asText());
        assertEquals(inviterId, pending.get(0).get("friendId").asText());
        assertEquals("Inviter", pending.get(0).get("displayName").asText());
        assertEquals(users.findById(UUID.fromString(inviterId)).orElseThrow().getEmail(),
                pending.get(0).get("email").asText());
        assertEquals(0, mapper.readTree(
                call("GET", "/friends/pending", null, token(inviter)).body()).size());

        var accepted = call("POST", "/friends/" + inviterId + "/accept", null, token(recipient));
        assertEquals(200, accepted.statusCode(), accepted.body());
        assertEquals(inviterId, mapper.readTree(accepted.body()).get("friendId").asText());
        assertEquals(recipientId, mapper.readTree(
                call("GET", "/friends", null, token(inviter)).body()).get(0).get("friendId").asText());
        assertEquals(inviterId, mapper.readTree(
                call("GET", "/friends", null, token(recipient)).body()).get(0).get("friendId").asText());

        // Existing implementation reads friends from the global score cache.
        // Populate both scores explicitly before checking identity mapping.
        assertEquals(200, call("POST", "/leaderboard/refresh", null, token(inviter)).statusCode());
        assertEquals(200, call("POST", "/leaderboard/refresh", null, token(recipient)).statusCode());
        for (JsonNode account : List.of(inviter, recipient)) {
            var rankingResponse = call("GET", "/friends/leaderboard", null, token(account));
            assertEquals(200, rankingResponse.statusCode(), rankingResponse.body());
            JsonNode ranking = mapper.readTree(rankingResponse.body());
            assertEquals(account.get("userId"), ranking.get("me").get("userId"));
            assertEquals(1, ranking.get("friendCount").asInt());
            java.util.Set<String> ids = new java.util.HashSet<>();
            ranking.get("top").forEach(entry -> ids.add(entry.get("userId").asText()));
            assertEquals(java.util.Set.of(inviterId, recipientId), ids);
        }
    }

    @Test
    void documentsUnindexedFriendMissingFromRankingUntilScoreIsRefreshed() throws Exception {
        JsonNode inviter = registered("UnindexedInviter");
        JsonNode recipient = registered("UnindexedRecipient");
        String email = users.findById(UUID.fromString(
                recipient.get("userId").asText())).orElseThrow().getEmail();
        assertEquals(200, call("POST", "/friends/invite?email=" + email,
                null, token(inviter)).statusCode());
        assertEquals(200, call("POST", "/friends/" + inviter.get("userId").asText() + "/accept",
                null, token(recipient)).statusCode());

        var response = call("GET", "/friends/leaderboard", null, token(inviter));
        assertEquals(200, response.statusCode(), response.body());
        JsonNode ranking = mapper.readTree(response.body());
        assertEquals(1, ranking.get("friendCount").asInt());
        assertEquals(inviter.get("userId"), ranking.get("me").get("userId"));
        // Characterization of an existing limitation, NOT the desired behavior:
        // registration/acceptance don't populate the friend's Redis score.
        assertEquals(1, ranking.get("top").size(), ranking.toString());
        assertEquals(inviter.get("userId"), ranking.get("top").get(0).get("userId"));
    }

    @Test
    void rejectRemovesIncomingInvitationAndAllowsInvitingAgain() throws Exception {
        JsonNode sender = registered("RejectSender");
        JsonNode recipient = registered("RejectRecipient");
        String senderId = sender.get("userId").asText();
        String recipientId = recipient.get("userId").asText();
        String email = users.findById(UUID.fromString(recipientId)).orElseThrow().getEmail();
        String invitePath = "/friends/invite?email=" + email;
        var first = call("POST", invitePath, null, token(sender));
        assertEquals(200, first.statusCode(), first.body());
        var duplicate = call("POST", invitePath, null, token(sender));
        assertEquals(409, duplicate.statusCode(), duplicate.body());
        assertEquals("INVITATION_ALREADY_SENT",
                mapper.readTree(duplicate.body()).get("error_code").asText());
        assertEquals("Приглашение уже отправлено",
                mapper.readTree(duplicate.body()).get("message").asText());
        assertEquals(1, mapper.readTree(
                call("GET", "/friends/pending", null, token(recipient)).body()).size());

        assertEquals(204, call("POST", "/friends/" + senderId + "/reject",
                null, token(recipient)).statusCode());
        assertEquals(0, mapper.readTree(
                call("GET", "/friends/pending", null, token(recipient)).body()).size());
        assertEquals(404, call("POST", "/friends/" + senderId + "/accept",
                null, token(recipient)).statusCode());
        var resent = call("POST", invitePath, null, token(sender));
        assertEquals(200, resent.statusCode(), resent.body());
        assertNotEquals(mapper.readTree(first.body()).get("id"), mapper.readTree(resent.body()).get("id"));
        assertEquals(1, mapper.readTree(
                call("GET", "/friends/pending", null, token(recipient)).body()).size());
        assertEquals(200, call("POST", "/friends/" + senderId + "/accept",
                null, token(recipient)).statusCode());
    }

    @Test
    void onlyRecipientCanRejectAndAcceptedOrBlockedRelationshipsCannotBeRejected() throws Exception {
        JsonNode sender = registered("ProtectedSender");
        JsonNode recipient = registered("ProtectedRecipient");
        JsonNode stranger = registered("Stranger");
        String senderId = sender.get("userId").asText();
        String recipientId = recipient.get("userId").asText();
        String email = users.findById(UUID.fromString(recipientId)).orElseThrow().getEmail();
        String invitePath = "/friends/invite?email=" + email;
        assertEquals(200, call("POST", invitePath, null, token(sender)).statusCode());
        String rejectPath = "/friends/" + senderId + "/reject";
        assertEquals(401, call("POST", rejectPath, null, null).statusCode());
        assertEquals(404, call("POST", "/friends/" + recipientId + "/reject",
                null, token(sender)).statusCode());
        assertEquals(404, call("POST", rejectPath, null, token(stranger)).statusCode());
        assertEquals(1, mapper.readTree(
                call("GET", "/friends/pending", null, token(recipient)).body()).size());

        // A reciprocal invitation is different from resending an outgoing one.
        String senderEmail = users.findById(UUID.fromString(senderId)).orElseThrow().getEmail();
        var reciprocal = call("POST", "/friends/invite?email=" + senderEmail, null, token(recipient));
        assertEquals(409, reciprocal.statusCode(), reciprocal.body());
        assertEquals("INVITATION_ALREADY_RECEIVED",
                mapper.readTree(reciprocal.body()).get("error_code").asText());

        assertEquals(200, call("POST", "/friends/" + senderId + "/accept",
                null, token(recipient)).statusCode());
        assertEquals(404, call("POST", rejectPath, null, token(recipient)).statusCode());
        var acceptedDuplicate = call("POST", invitePath, null, token(sender));
        assertEquals(409, acceptedDuplicate.statusCode(), acceptedDuplicate.body());
        assertEquals("ALREADY_FRIENDS", mapper.readTree(acceptedDuplicate.body()).get("error_code").asText());
        assertEquals(1, mapper.readTree(
                call("GET", "/friends", null, token(recipient)).body()).size());

        assertEquals(200, call("POST", "/friends/" + senderId + "/block",
                null, token(recipient)).statusCode());
        assertEquals(404, call("POST", rejectPath, null, token(recipient)).statusCode());
        var blockedDuplicate = call("POST", invitePath, null, token(sender));
        assertEquals(409, blockedDuplicate.statusCode(), blockedDuplicate.body());
        assertEquals("FRIEND_BLOCKED", mapper.readTree(blockedDuplicate.body()).get("error_code").asText());
    }

    @Test
    void concurrentDuplicateInvitationsReturnOneSuccessAndOneSpecificConflict() throws Exception {
        JsonNode sender = registered("ConcurrentSender");
        JsonNode recipient = registered("ConcurrentRecipient");
        String email = users.findById(UUID.fromString(
                recipient.get("userId").asText())).orElseThrow().getEmail();
        String path = "/friends/invite?email=" + email;
        var start = new java.util.concurrent.CountDownLatch(1);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<HttpResponse<String>> send = () -> {
                start.await();
                return call("POST", path, null, token(sender));
            };
            var one = executor.submit(send);
            var two = executor.submit(send);
            start.countDown();
            var a = one.get(15, java.util.concurrent.TimeUnit.SECONDS);
            var b = two.get(15, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(java.util.Set.of(200, 409), java.util.Set.of(a.statusCode(), b.statusCode()));
            var conflict = a.statusCode() == 409 ? a : b;
            assertEquals("INVITATION_ALREADY_SENT",
                    mapper.readTree(conflict.body()).get("error_code").asText());
            assertEquals(1, mapper.readTree(
                    call("GET", "/friends/pending", null, token(recipient)).body()).size());
        }
    }

    private JsonNode registered(String name) throws Exception {
        JsonNode guest = guest();
        var response = call("POST", "/auth/register", Map.of(
                "email", name + UUID.randomUUID() + "@Example.COM",
                "password", "password123", "displayName", name), token(guest));
        assertEquals(200, response.statusCode(), response.body());
        return mapper.readTree(response.body());
    }

    @Test
    void guestJwtAuthenticatesFriendsAndHeaderCannotImpersonateAnotherPlayer() throws Exception {
        JsonNode guest = guest();
        JsonNode other = guest();
        assertEquals(401, call("GET", "/friends", null, null).statusCode());
        var headerOnly = HttpRequest.newBuilder(uri("/friends"))
                .header("X-User-Id", guest.get("userId").asText()).GET().build();
        assertEquals(401, client.send(headerOnly, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(200, call("GET", "/friends", null, token(guest)).statusCode());
        var spoofed = HttpRequest.newBuilder(uri("/auth/register"))
                .header("Authorization", "Bearer " + token(guest))
                .header("X-User-Id", other.get("userId").asText())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(Map.of(
                        "email", UUID.randomUUID() + "@example.com", "password", "password123"))))
                .build();
        assertEquals(200, client.send(spoofed, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertFalse(users.findById(UUID.fromString(guest.get("userId").asText())).orElseThrow().isGuest());
        assertTrue(users.findById(UUID.fromString(other.get("userId").asText())).orElseThrow().isGuest());
    }

    @Test
    void registerNormalizesEmailAndLoginIgnoresCase() throws Exception {
        JsonNode guest = guest();
        String email = "Case" + UUID.randomUUID() + "@Example.COM";
        assertEquals(200, call("POST", "/auth/register",
                Map.of("email", email, "password", "password123"), token(guest)).statusCode());
        var login = call("POST", "/auth/login",
                Map.of("email", email.toUpperCase(java.util.Locale.ROOT), "password", "password123"), null);
        assertEquals(200, login.statusCode(), login.body());
        JsonNode response = mapper.readTree(login.body());
        assertEquals(guest.get("userId"), response.get("userId"));
        assertFalse(response.get("isGuest").asBoolean());
        assertEquals(email.toLowerCase(java.util.Locale.ROOT),
                users.findById(UUID.fromString(response.get("userId").asText())).orElseThrow().getEmail());
        assertEquals(401, call("POST", "/auth/login",
                Map.of("email", email, "password", "incorrect"), null).statusCode());
        // Guest refresh credentials are invalidated during account conversion.
        assertEquals(401, call("POST", "/auth/refresh",
                Map.of("refreshToken", guest.get("refreshToken").asText()), null).statusCode());
    }

    @Test
    void refreshRotatesAndReuseInvalidatesSuccessor() throws Exception {
        JsonNode guest = guest();
        var refresh = call("POST", "/auth/refresh",
                Map.of("refreshToken", guest.get("refreshToken").asText()), null);
        assertEquals(200, refresh.statusCode(), refresh.body());
        JsonNode next = mapper.readTree(refresh.body());
        assertNotEquals(guest.get("refreshToken"), next.get("refreshToken"));
        assertEquals(200, call("GET", "/friends", null, token(next)).statusCode());
        assertEquals(401, call("POST", "/auth/refresh",
                Map.of("refreshToken", guest.get("refreshToken").asText()), null).statusCode());
        assertEquals(401, call("POST", "/auth/refresh",
                Map.of("refreshToken", next.get("refreshToken").asText()), null).statusCode());
    }

    @Test
    void logoutRevokesRefreshButAccessRemainsValidUntilExpiry() throws Exception {
        JsonNode guest = guest();
        Map<String, String> body = Map.of("refreshToken", guest.get("refreshToken").asText());
        assertEquals(200, call("POST", "/auth/logout", body, null).statusCode());
        assertEquals(200, call("POST", "/auth/logout", body, null).statusCode());
        assertEquals(401, call("POST", "/auth/refresh", body, null).statusCode());
        assertEquals(200, call("GET", "/friends", null, token(guest)).statusCode());
    }

    @Test
    void invalidAndExpiredJwtAreRejectedEvenWithLegacyHeader() throws Exception {
        JsonNode guest = guest();
        assertEquals(401, call("GET", "/friends", null, "not-a-jwt").statusCode());
        String valid = token(guest);
        String[] parts = valid.split("\\.");
        parts[2] = (parts[2].startsWith("a") ? "b" : "a") + parts[2].substring(1);
        assertEquals(401, call("GET", "/friends", null, String.join(".", parts)).statusCode());
        Instant now = Instant.now();
        String expired = encoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(),
                JwtClaimsSet.builder().issuer("resource-magnate")
                        .subject(guest.get("userId").asText())
                        .issuedAt(now.minusSeconds(600)).expiresAt(now.minusSeconds(300))
                        .claim("guest", true).build())).getTokenValue();
        var request = HttpRequest.newBuilder(uri("/friends"))
                .header("Authorization", "Bearer " + expired)
                .header("X-User-Id", guest.get("userId").asText()).GET().build();
        var result = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(401, result.statusCode());
        assertEquals("UNAUTHORIZED", mapper.readTree(result.body()).get("error_code").asText());
        assertEquals("Bearer", result.headers().firstValue("WWW-Authenticate").orElseThrow());
    }

    private JsonNode guest() throws Exception {
        var response = call("POST", "/auth/guest", Map.of(), null);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode guest = mapper.readTree(response.body());
        createdUsers.add(UUID.fromString(guest.get("userId").asText()));
        assertEquals("Bearer", guest.get("tokenType").asText());
        assertEquals(900, guest.get("expiresIn").asInt());
        return guest;
    }

    private String token(JsonNode response) {
        return response.get("accessToken").asText();
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + "/api/v1" + path);
    }

    private HttpResponse<String> call(String method, String path, Object body, String token) throws Exception {
        var builder = HttpRequest.newBuilder(uri(path));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (body != null) builder.header("Content-Type", "application/json");
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
