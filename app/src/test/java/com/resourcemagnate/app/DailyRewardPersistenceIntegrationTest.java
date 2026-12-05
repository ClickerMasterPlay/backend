package com.resourcemagnate.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.resourcemagnate.app.auth.AuthService;
import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.dailyreward.DailyRewardCatalog;
import com.resourcemagnate.app.dailyreward.DailyRewardService;
import com.resourcemagnate.app.dailyreward.dto.DailyRewardClaimResponse;
import com.resourcemagnate.app.dailyreward.model.DailyRewardProgress;
import com.resourcemagnate.app.dailyreward.repository.DailyRewardClaimRepository;
import com.resourcemagnate.app.dailyreward.repository.DailyRewardProgressRepository;
import com.resourcemagnate.app.economy.EconomyService;
import com.resourcemagnate.app.progress.PlayerProgressRepository;
import com.resourcemagnate.app.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class DailyRewardPersistenceIntegrationTest {
    @Autowired private AuthService authService;
    @Autowired private DailyRewardService dailyRewardService;
    @Autowired private DailyRewardCatalog catalog;
    @Autowired private DailyRewardProgressRepository dailyProgress;
    @Autowired private DailyRewardClaimRepository claims;
    @Autowired private PlayerProgressRepository players;
    @Autowired private UserRepository users;
    @Autowired private EconomyService economy;
    @Autowired private ObjectMapper mapper;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private JdbcTemplate jdbc;
    private UUID userId;

    @BeforeEach
    void createPlayer() {
        userId = authService.createGuest().getUserId();
    }

    @AfterEach
    void cleanup() {
        users.deleteById(userId);
    }

    @Test
    void firstClaimPersistsCreditsAndReplaysWithoutDoubleReward() {
        UUID key = UUID.randomUUID();
        var first = dailyRewardService.claim(userId, key);
        var replay = dailyRewardService.claim(userId, key);
        var status = dailyRewardService.status(userId);
        assertEquals(10L, first.grantedCredits());
        assertEquals(10L, first.balance().credits());
        assertEquals(Map.of(), first.grantedResources());
        assertEquals(Map.of(), first.resources());
        assertEquals(10L, players.findByUserId(userId).orElseThrow().getCredits());
        assertEquals(first, replay);
        assertEquals(2, first.nextCycleDay());
        assertFalse(status.available());
        assertEquals(Map.of("diamond", 1L), status.reward());
        var storedReward = claims.findByIdempotencyKey(key).orElseThrow().getRewardJson();
        assertEquals(10L, storedReward.get("credits").asLong());
        assertFalse(storedReward.has("stone"));
        assertLedger(10, 0);
    }

    private void prepare(int day, long credits, Map<String, Object> resources) {
        var player = players.findByUserId(userId).orElseThrow();
        player.setCredits(credits);
        player.setResources(resources);
        players.saveAndFlush(player);
        var progress = new DailyRewardProgress();
        progress.setUserId(userId);
        progress.setCycleDay(day);
        dailyProgress.saveAndFlush(progress);
    }

    private void assertLedger(long credits, long diamonds) {
        assertEquals(credits, jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount),0) FROM ledger WHERE user_id = ?", Long.class, userId));
        assertEquals(diamonds, jdbc.queryForObject("""
                SELECT COALESCE(SUM(resource_amount),0) FROM ledger
                 WHERE user_id = ? AND resource_code = 'diamond'
                """, Long.class, userId));
        assertEquals(0L, jdbc.queryForObject("""
                SELECT COUNT(*) FROM ledger WHERE user_id = ?
                 AND resource_code IS NOT NULL AND (resource_code <> 'diamond' OR amount <> 0)
                """, Long.class, userId));
    }

    @Test
    void mixedDayCreditsCurrencyAndOnlyAddsDiamondsToResources() {
        prepare(3, 100, Map.of("diamond", 2L));
        var response = dailyRewardService.claim(userId, UUID.randomUUID());
        assertEquals(15L, response.grantedCredits());
        assertEquals(115L, response.balance().credits());
        assertEquals(Map.of("diamond", 1L), response.grantedResources());
        assertEquals(Map.of("diamond", 3L), response.resources());
        var saved = players.findByUserId(userId).orElseThrow();
        assertEquals(115L, saved.getCredits());
        assertEquals(3L, ((Number) saved.getResources().get("diamond")).longValue());
        assertFalse(saved.getResources().containsKey("stone"));
        assertLedger(15, 1);
        assertEquals(0L, jdbc.queryForObject("""
                SELECT COALESCE((SELECT credits_earned FROM challenge_progress WHERE user_id = ?),0)
                """, Long.class, userId), "daily rewards must not advance click-earn challenges");
    }

    @Test
    void diamondOnlyDayPreservesCurrencyBalance() {
        prepare(2, 100, Map.of());
        var response = dailyRewardService.claim(userId, UUID.randomUUID());
        assertEquals(0L, response.grantedCredits());
        assertEquals(100L, response.balance().credits());
        assertEquals(Map.of("diamond", 1L), response.resources());
        assertEquals(100L, players.findByUserId(userId).orElseThrow().getCredits());
        assertLedger(0, 1);
    }

    @Test
    void wholeWeekPersists120Credits11DiamondsAndWrapsCycle() {
        Instant start = Instant.parse("2026-12-01T10:00:00Z");
        long earnedCredits = 0, earnedDiamonds = 0;
        for (int day = 0; day < 7; day++) {
            var service = new DailyRewardService(catalog, dailyProgress, claims, players, users,
                    economy, mapper, Clock.fixed(start.plusSeconds(day * 86400L), ZoneOffset.UTC));
            UUID key = UUID.randomUUID();
            var response = new TransactionTemplate(transactions).execute(
                    status -> service.claim(userId, key));
            earnedCredits += response.grantedCredits();
            earnedDiamonds += response.grantedResources().getOrDefault("diamond", 0L);
            assertEquals(earnedCredits, response.balance().credits());
            assertFalse(response.resources().containsKey("stone"));
            var replay = new TransactionTemplate(transactions).execute(
                    status -> service.claim(userId, key));
            assertEquals(response, replay);
            BusinessException duplicate = assertThrows(BusinessException.class,
                    () -> new TransactionTemplate(transactions).execute(
                            status -> service.claim(userId, UUID.randomUUID())));
            assertEquals("DAILY_REWARD_ALREADY_CLAIMED", duplicate.getErrorCode());
        }
        assertEquals(120L, earnedCredits);
        assertEquals(11L, earnedDiamonds);
        assertEquals(120L, players.findByUserId(userId).orElseThrow().getCredits());
        assertEquals(1, dailyProgress.findById(userId).orElseThrow().getCycleDay());
        assertEquals(7, dailyProgress.findById(userId).orElseThrow().getTotalClaims());
        assertLedger(120, 11);
    }

    @Test
    void concurrentSameKeyPaysCreditsOnlyOnce() throws Exception {
        UUID key = UUID.randomUUID();
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<DailyRewardClaimResponse> task = () -> {
                start.await();
                return dailyRewardService.claim(userId, key);
            };
            var a = executor.submit(task);
            var b = executor.submit(task);
            start.countDown();
            assertEquals(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS));
        }
        assertEquals(10L, players.findByUserId(userId).orElseThrow().getCredits());
        assertEquals(1L, dailyProgress.findById(userId).orElseThrow().getTotalClaims());
        assertLedger(10, 0);
    }

    @Test
    void diamondOverflowRollsBackCreditGrantAndCalendarAdvance() {
        prepare(3, 100, Map.of("diamond", Long.MAX_VALUE));
        UUID key = UUID.randomUUID();
        assertThrows(IllegalStateException.class, () -> dailyRewardService.claim(userId, key));
        var player = players.findByUserId(userId).orElseThrow();
        assertEquals(100L, player.getCredits());
        assertEquals(Long.MAX_VALUE, ((Number) player.getResources().get("diamond")).longValue());
        assertEquals(3, dailyProgress.findById(userId).orElseThrow().getCycleDay());
        assertEquals(0L, dailyProgress.findById(userId).orElseThrow().getTotalClaims());
        assertTrue(claims.findByIdempotencyKey(key).isEmpty());
        assertLedger(0, 0);
    }

    @Test
    void creditOverflowRollsBackAndAllowsRetryWithTheSameKey() {
        prepare(1, Long.MAX_VALUE - 5, Map.of());
        UUID key = UUID.randomUUID();
        assertThrows(IllegalStateException.class, () -> dailyRewardService.claim(userId, key));
        assertEquals(Long.MAX_VALUE - 5, players.findByUserId(userId).orElseThrow().getCredits());
        assertTrue(claims.findByIdempotencyKey(key).isEmpty());
        assertEquals(1, dailyProgress.findById(userId).orElseThrow().getCycleDay());
        assertLedger(0, 0);
        var player = players.findByUserId(userId).orElseThrow();
        player.setCredits(0L);
        players.saveAndFlush(player);
        assertEquals(10L, dailyRewardService.claim(userId, key).balance().credits());
        assertLedger(10, 0);
    }
}
