package com.resourcemagnate.app;

import com.resourcemagnate.app.auth.AuthService;
import com.resourcemagnate.app.challenge.ChallengeService;
import com.resourcemagnate.app.challenge.model.ChallengeProgress;
import com.resourcemagnate.app.challenge.repository.ChallengeProgressRepository;
import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.game.GameService;
import com.resourcemagnate.app.game.dto.ClickBatchRequest;
import com.resourcemagnate.app.game.dto.ClickBatchResponse;
import com.resourcemagnate.app.game.repository.CurrentBlockRepository;
import com.resourcemagnate.app.game.repository.ProcessedClickBatchRepository;
import com.resourcemagnate.app.progress.PlayerProgressRepository;
import com.resourcemagnate.app.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/** Real PostgreSQL commits/rollbacks, ledger invariants, Redis limit and response replay. */
@SpringBootTest
class MultiBlockClickPersistenceIntegrationTest {
    @Autowired private AuthService auth;
    @Autowired private GameService game;
    @Autowired private ChallengeService challenges;
    @Autowired private PlayerProgressRepository progress;
    @Autowired private ChallengeProgressRepository challengeProgress;
    @Autowired private CurrentBlockRepository blocks;
    @Autowired private ProcessedClickBatchRepository batches;
    @Autowired private UserRepository users;
    @Autowired private StringRedisTemplate redis;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;
    private UUID userId;

    @BeforeEach
    void createPlayer() {
        userId = auth.createGuest().getUserId();
    }

    @AfterEach
    void cleanup() {
        redis.delete("click_rate:" + userId);
        redis.opsForZSet().remove("leaderboard:scores", userId.toString());
        users.deleteById(userId);
    }

    private void prepare(long broken, int hp, double power, String tool, long credits) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            var player = progress.findByUserId(userId).orElseThrow();
            player.setCredits(credits);
            player.setClickPower(power);
            player.setEquippedToolCode(tool);
            progress.saveAndFlush(player);
            ChallengeProgress counters = new ChallengeProgress();
            counters.setUserId(userId);
            counters.setBlocksBroken(broken);
            challengeProgress.saveAndFlush(counters);
            game.getCurrentBlock(userId);
            var block = blocks.findByUserId(userId).orElseThrow();
            block.setCurrentHp(hp);
            blocks.saveAndFlush(block);
        });
    }

    private ClickBatchRequest request(int clicks) {
        return new ClickBatchRequest(UUID.randomUUID(), clicks);
    }

    private void assertCounters(long clicks, long broken, long earned) {
        var counters = challengeProgress.findById(userId).orElseThrow();
        assertEquals(clicks, counters.getTotalClicks());
        assertEquals(broken, counters.getBlocksBroken());
        assertEquals(earned, counters.getCreditsEarned());
    }

    private void assertLedger(long credits, Map<String, Long> resources) {
        assertEquals(credits, jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount),0) FROM ledger WHERE user_id = ?", Long.class, userId));
        var rows = jdbc.queryForList("""
                SELECT resource_code, SUM(resource_amount) AS quantity, SUM(amount) AS credits
                  FROM ledger WHERE user_id = ? AND resource_code IS NOT NULL GROUP BY resource_code
                """, userId);
        Map<String, Long> recorded = new java.util.HashMap<>();
        rows.forEach(row -> {
            assertEquals(0L, ((Number) row.get("credits")).longValue());
            recorded.put((String) row.get("resource_code"), ((Number) row.get("quantity")).longValue());
        });
        assertEquals(resources, recorded);
    }

    private void assertState(ClickBatchResponse response, long credits) {
        assertEquals(response.block(), game.getCurrentBlock(userId));
        var player = progress.findByUserId(userId).orElseThrow();
        assertEquals(credits, player.getCredits());
        Map<String, Long> resources = new java.util.HashMap<>();
        player.getResources().forEach((code, amount) -> resources.put(code, ((Number) amount).longValue()));
        assertEquals(response.balance().resources(), resources);
    }

    @Test
    void oneRemainingHpTransfersFortyNineDamageAndPersistsAllRewards() {
        prepare(0, 1, 1, null, 100);
        var response = game.processClickBatch(userId, request(50));
        assertTrue(response.destroyed());
        assertEquals("iron", response.block().type());
        assertEquals(16, response.block().currentHp());
        assertEquals(50L, response.rewards().credits());
        assertEquals(Map.of("stone", 5L), response.rewards().resources());
        assertState(response, 150);
        assertCounters(50, 5, 50);
        assertEquals(3L, challenges.getChallenges(userId).stats().level());
        assertLedger(50, Map.of("stone", 5L));
    }

    @Test
    void oneBatchCrossesEveryTierAndSumsDifferentResources() {
        prepare(0, 10, 100, null, 100);
        var response = game.processClickBatch(userId, request(50)); // 5000 damage
        Map<String, Long> resources = Map.of("stone", 5L, "iron", 10L, "gold", 15L,
                "diamond", 20L, "netherite", 7L);
        assertEquals("netherite", response.block().type());
        assertEquals(50, response.block().currentHp());
        assertEquals(5000L, response.rewards().credits());
        assertEquals(resources, response.rewards().resources());
        assertState(response, 5100);
        assertCounters(50, 57, 5000);
        assertLedger(5000, resources);
    }

    @Test
    void toolAndPowerApplyOnceBeforeCrossingATypeBoundary() {
        prepare(4, 1, 2, "gold_pickaxe", 100);
        var response = game.processClickBatch(userId, request(10)); // 10*2*3 = 60
        assertEquals("iron", response.block().type());
        assertEquals(16, response.block().currentHp());
        assertEquals(60L, response.rewards().credits());
        assertCounters(10, 7, 60);
        assertState(response, 160);
        assertLedger(60, Map.of("stone", 1L, "iron", 2L));
    }

    @Test
    void exactKillIssuesNextFullBlockAndPartialDamageDoesNotGiveDrops() {
        prepare(4, 10, 1, null, 100);
        var response = game.processClickBatch(userId, request(10));
        assertEquals("iron", response.block().type());
        assertEquals(25, response.block().currentHp());
        assertCounters(10, 5, 10);
        assertLedger(10, Map.of("stone", 1L));
        redis.delete("click_rate:" + userId);
        var partial = game.processClickBatch(userId, request(5));
        assertFalse(partial.destroyed());
        assertEquals(20, partial.block().currentHp());
        assertEquals(Map.of(), partial.rewards().resources());
        assertCounters(15, 5, 15);
        assertState(partial, 115);
        assertLedger(15, Map.of("stone", 1L));
    }

    @Test
    void replayReturnsIdenticalAggregatedResponseWithoutAnyAdditionalWrites() {
        prepare(0, 1, 1, null, 100);
        var request = request(50);
        var first = game.processClickBatch(userId, request);
        var replay = game.processClickBatch(userId, request);
        assertEquals(first, replay);
        assertState(replay, 150);
        assertCounters(50, 5, 50);
        assertLedger(50, Map.of("stone", 5L));
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM processed_click_batches WHERE user_id = ?", Long.class, userId));
        var error = assertThrows(BusinessException.class, () -> game.processClickBatch(userId,
                new ClickBatchRequest(request.clientBatchId(), 49)));
        assertEquals("IDEMPOTENCY_KEY_REUSED", error.getErrorCode());
        assertCounters(50, 5, 50);
    }

    @Test
    void concurrentReplaySerializesAndPaysTheEntireBatchOnlyOnce() throws Exception {
        prepare(0, 1, 1, null, 100);
        var request = request(50);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<ClickBatchResponse> task = () -> {
                start.await();
                return game.processClickBatch(userId, request);
            };
            var a = executor.submit(task);
            var b = executor.submit(task);
            start.countDown();
            var first = a.get(15, TimeUnit.SECONDS);
            assertEquals(first, b.get(15, TimeUnit.SECONDS));
            assertState(first, 150);
            assertCounters(50, 5, 50);
            assertLedger(50, Map.of("stone", 5L));
        }
    }

    @Test
    void creditOverflowRollsBackEarlierRewardsAndLeavesBatchRetryable() {
        long balance = Long.MAX_VALUE - 15;
        prepare(0, 10, 1, null, balance);
        var request = request(50);
        assertThrows(IllegalStateException.class, () -> game.processClickBatch(userId, request));
        assertEquals(balance, progress.findByUserId(userId).orElseThrow().getCredits());
        assertEquals(10, game.getCurrentBlock(userId).currentHp());
        assertCounters(0, 0, 0);
        assertLedger(0, Map.of());
        assertTrue(batches.findByUserIdAndClientBatchId(userId, request.clientBatchId()).isEmpty());

        var player = progress.findByUserId(userId).orElseThrow();
        player.setCredits(100L);
        progress.saveAndFlush(player);
        redis.delete("click_rate:" + userId);
        var retried = game.processClickBatch(userId, request);
        assertState(retried, 150);
        assertCounters(50, 5, 50);
        assertLedger(50, Map.of("stone", 5L));
    }

    @Test
    void challengeFailureRollsBackBlockReplacementLedgerAndBalanceTogether() {
        prepare(0, 1, 1, null, 100);
        var counters = challengeProgress.findById(userId).orElseThrow();
        counters.setTotalClicks(Long.MAX_VALUE);
        challengeProgress.saveAndFlush(counters);
        var request = request(50);
        assertThrows(IllegalStateException.class, () -> game.processClickBatch(userId, request));
        assertEquals(100L, progress.findByUserId(userId).orElseThrow().getCredits());
        assertEquals("stone", game.getCurrentBlock(userId).type());
        assertEquals(1, game.getCurrentBlock(userId).currentHp());
        assertCounters(Long.MAX_VALUE, 0, 0);
        assertLedger(0, Map.of());
        assertTrue(batches.findByUserIdAndClientBatchId(userId, request.clientBatchId()).isEmpty());
    }

    @Test
    void firstBatchWorksWithoutAPreviouslyCreatedCurrentBlockOrChallengeRow() {
        var response = game.processClickBatch(userId, request(50));
        assertEquals("iron", response.block().type());
        assertEquals(25, response.block().currentHp());
        assertState(response, 50);
        assertCounters(50, 5, 50);
        assertLedger(50, Map.of("stone", 5L));
    }
}
