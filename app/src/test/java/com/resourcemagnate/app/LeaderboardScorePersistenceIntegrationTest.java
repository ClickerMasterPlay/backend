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

import java.util.UUID;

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
}
