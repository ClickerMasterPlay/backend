package com.resourcemagnate.app;

import com.resourcemagnate.app.auth.AuthService;
import com.resourcemagnate.app.leaderboard.CurrentLeaderboard;
import com.resourcemagnate.app.leaderboard.CurrentLeaderboardRepository;
import com.resourcemagnate.app.leaderboard.LeaderboardService;
import com.resourcemagnate.app.progress.PlayerProgress;
import com.resourcemagnate.app.progress.PlayerProgressRepository;
import com.resourcemagnate.app.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;
import java.math.BigDecimal;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static com.resourcemagnate.app.DecimalAssertions.*;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that leaderboard score writes commit even when the read path is
 * invoked from inside a read-only transaction (the FriendService
 * getFriendLeaderboard path), and that the full refresh publishes the
 * ranking to Redis atomically.
 */
@SpringBootTest
class LeaderboardScorePersistenceIntegrationTest {

    @Autowired private AuthService authService;
    @Autowired private LeaderboardService leaderboardService;
    @Autowired private PlayerProgressRepository progressRepository;
    @Autowired private CurrentLeaderboardRepository currentLeaderboardRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private StringRedisTemplate redisTemplate;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private JdbcTemplate jdbc;

    private UUID userId;

    @AfterEach
    void cleanup() {
        if (userId != null) {
            redisTemplate.opsForZSet()
                    .remove(LeaderboardService.REDIS_KEY, userId.toString());
            userRepository.deleteById(userId);
            userId = null;
        }
    }

    @Test
    void scoreWriteCommitsInsideCallerReadOnlyTransaction() {
        userId = authService.createGuest().getUserId();
        PlayerProgress progress = progressRepository.findByUserId(userId).orElseThrow();
        progress.setCredits(1000L);
        progressRepository.saveAndFlush(progress);

        // Reproduce FriendService.getFriendLeaderboard: the leaderboard read
        // runs inside a read-only transaction owned by the caller.
        TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);
        var response = readOnly.execute(status ->
                leaderboardService.getLeaderboard(userId, 100)
        );

        assertNotNull(response);
        assertNotNull(response.getMe(), "requesting player must appear in ranking");
        // 1000 credits + 0 resources + 1.0*10 + 1.0*5
        assertEquals(1015L, response.getMe().getScore());

        // The write must have been committed by its own transaction, not
        // swallowed by the caller's read-only session.
        CurrentLeaderboard row = currentLeaderboardRepository.findByUserId(userId)
                .orElseThrow(() -> new AssertionError(
                        "current_leaderboard row was not written"));
        assertEquals(1015L, row.getScore());
        assertEquals(1000L, row.getCredits());
        assertEquals(1.0, row.getClickPower());

        Double redisScore = redisTemplate.opsForZSet()
                .score(LeaderboardService.REDIS_KEY, userId.toString());
        assertEquals(1015.0, redisScore);
    }

    @Test
    void fullRefreshPublishesCompleteRankingToRedis() {
        userId = authService.createGuest().getUserId();
        PlayerProgress progress = progressRepository.findByUserId(userId).orElseThrow();
        progress.setCredits(500L);
        progressRepository.saveAndFlush(progress);

        leaderboardService.refreshFullLeaderboard();

        // Staging key must be swapped away, not left behind.
        Boolean hasStaging = redisTemplate.hasKey(
                LeaderboardService.REDIS_KEY + ":staging");
        assertTrue(hasStaging == null || !hasStaging,
                "staging key must not remain after publish");

        Double redisScore = redisTemplate.opsForZSet()
                .score(LeaderboardService.REDIS_KEY, userId.toString());
        // 500 + 0 + 10 + 5
        assertEquals(515.0, redisScore);

        CurrentLeaderboard row = currentLeaderboardRepository.findByUserId(userId)
                .orElseThrow(() -> new AssertionError(
                        "current_leaderboard row was not written"));
        assertEquals(515L, row.getScore());
        assertNotNull(row.getRank());
    }

    @Test
    void diamondBalanceIsExposedAndValuedWithoutALegacyResourceAggregate() {
        userId = authService.createGuest().getUserId();
        var progress = progressRepository.findByUserId(userId).orElseThrow();
        progress.setCredits(500L);
        progress.setDiamonds(7L);
        progressRepository.saveAndFlush(progress);
        var board = leaderboardService.getLeaderboard(userId, 100);
        assertEquals(7L, board.getMe().getDiamonds());
        assertEquals(1215L, board.getMe().getScore()); // 500 + 7*100 + 10 + 5
        assertEquals(7L, currentLeaderboardRepository.findByUserId(userId).orElseThrow().getDiamonds());
        assertEquals(1215.0, redisTemplate.opsForZSet().score(
                LeaderboardService.REDIS_KEY, userId.toString()));
    }

    private void playerWithFractionalCredits() {
        userId = authService.createGuest().getUserId();
        var progress = progressRepository.findByUserId(userId).orElseThrow();
        progress.setCredits(new BigDecimal("12.75"));
        progress.setDiamonds(3L);
        progress.setClickPower(2.5);
        progressRepository.saveAndFlush(progress);
    }

    private void assertSingleUpdatedRow() {
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM current_leaderboard WHERE user_id = ?", Integer.class, userId));
        var row = currentLeaderboardRepository.findByUserId(userId).orElseThrow();
        assertEquals("12.75", row.getCredits());
        assertEquals(3L, row.getDiamonds());
        assertEquals(2.5, row.getClickPower());
        assertEquals(342L, row.getScore()); // 12 + 3*100 + 2.5*10 + 1*5
        assertNotNull(row.getUpdatedAt());
        assertEquals(342.0, redisTemplate.opsForZSet().score(LeaderboardService.REDIS_KEY, userId.toString()));
    }

    @Test
    void repeatedRefreshUpdatesExistingRowWithoutResettingItsRankOrFractionalCredits() {
        playerWithFractionalCredits();
        jdbc.update("""
                INSERT INTO current_leaderboard (user_id,score,rank,credits,diamonds,click_power)
                VALUES (?,15,7,0,0,1.0)
                """, userId);
        leaderboardService.updatePlayerScore(userId);
        leaderboardService.updatePlayerScore(userId);
        assertSingleUpdatedRow();
        assertEquals(7, currentLeaderboardRepository.findByUserId(userId).orElseThrow().getRank());
    }

    private void concurrently(Runnable first, Runnable second) throws Exception {
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<Void> a = () -> {
                ready.countDown();
                assertTrue(start.await(15, TimeUnit.SECONDS));
                first.run();
                return null;
            };
            Callable<Void> b = () -> {
                ready.countDown();
                assertTrue(start.await(15, TimeUnit.SECONDS));
                second.run();
                return null;
            };
            var x = executor.submit(a);
            var y = executor.submit(b);
            assertTrue(ready.await(15, TimeUnit.SECONDS));
            start.countDown();
            x.get(20, TimeUnit.SECONDS);
            y.get(20, TimeUnit.SECONDS);
        }
    }

    @Test
    void simultaneousFirstAndRepeatedRefreshesNeverInsertDuplicatePrimaryKeys() throws Exception {
        playerWithFractionalCredits();
        jdbc.update("DELETE FROM current_leaderboard WHERE user_id = ?", userId);
        Runnable refresh = () -> leaderboardService.updatePlayerScore(userId);
        concurrently(refresh, refresh); // both initially see no materialized row
        assertSingleUpdatedRow();
        concurrently(refresh, refresh); // now the row already exists
        assertSingleUpdatedRow();
    }

    @Test
    void singlePlayerRefreshCanRaceWithFullRefreshWithoutDuplicateRows() throws Exception {
        playerWithFractionalCredits();
        jdbc.update("DELETE FROM current_leaderboard WHERE user_id = ?", userId);
        concurrently(() -> leaderboardService.updatePlayerScore(userId),
                () -> leaderboardService.refreshFullLeaderboard());
        assertSingleUpdatedRow();
        assertNotNull(currentLeaderboardRepository.findByUserId(userId).orElseThrow().getRank());
        // The global refresh must use the same upsert path when rows already exist.
        leaderboardService.refreshFullLeaderboard();
        assertSingleUpdatedRow();
    }
}
