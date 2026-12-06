package com.resourcemagnate.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.resourcemagnate.app.auth.AuthService;
import com.resourcemagnate.app.challenge.ChallengeService;
import com.resourcemagnate.app.city.*;
import com.resourcemagnate.app.city.dto.CityBuildResponse;
import com.resourcemagnate.app.city.dto.CityCollectionResponse;
import com.resourcemagnate.app.city.repository.*;
import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.economy.*;
import com.resourcemagnate.app.economy.dto.BalanceResponse;
import com.resourcemagnate.app.economy.repository.*;
import com.resourcemagnate.app.game.GameService;
import com.resourcemagnate.app.game.dto.ClickBatchRequest;
import com.resourcemagnate.app.leaderboard.ScoreCalculator;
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

import java.time.*;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static com.resourcemagnate.app.DecimalAssertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Real commits, rollbacks and concurrent requests; no global test transaction. */
@SpringBootTest
class CityCommandsIntegrationTest {
    @Autowired private AuthService auth;
    @Autowired private CityCommandService commands;
    @Autowired private CityService city;
    @Autowired private CityCatalogService catalog;
    @Autowired private CityBuildingRepository buildings;
    @Autowired private CityBuildRequestRepository requests;
    @Autowired private UserRepository users;
    @Autowired private PlayerProgressRepository players;
    @Autowired private InventoryToolRepository tools;
    @Autowired private EconomyService economy;
    @Autowired private InventoryService inventory;
    @Autowired private ChallengeService challenges;
    @Autowired private GameService game;
    @Autowired private ScoreCalculator score;
    @Autowired private ObjectMapper mapper;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private StringRedisTemplate redis;
    private final List<UUID> createdUsers = new ArrayList<>();
    private UUID userId;
    private final Instant now = Instant.parse("2026-12-06T12:00:00Z");

    @BeforeEach
    void setUp() {
        userId = guest();
        balance(userId, 300_000_000, 100);
    }

    private UUID guest() {
        UUID id = auth.createGuest().getUserId();
        createdUsers.add(id);
        return id;
    }

    @AfterEach
    void cleanup() {
        for (UUID id : createdUsers) {
            redis.delete("click_rate:" + id);
            redis.opsForZSet().remove(com.resourcemagnate.app.leaderboard.LeaderboardService.REDIS_KEY, id.toString());
            users.deleteById(id);
        }
    }

    private void balance(UUID id, long credits, long diamonds) {
        jdbc.update("UPDATE player_progress SET credits = ?, diamonds = ? WHERE user_id = ?", credits, diamonds, id);
    }

    private <T> T transaction(Supplier<T> operation) {
        return new TransactionTemplate(transactions).execute(status -> operation.get());
    }

    private CityCommandService at(Instant instant, EconomyService economics, InventoryToolRepository inventoryTools) {
        return new CityCommandService(users, players, buildings, requests, inventoryTools, catalog, city,
                economics, mapper, Clock.fixed(instant, ZoneOffset.UTC));
    }

    private CityCollectionResponse collectAt(Instant instant) {
        return transaction(() -> at(instant, economy, tools).collect(userId));
    }

    private void buildThrough(String last) {
        for (var definition : catalog.getBuildings()) {
            commands.build(userId, definition.code().code(), UUID.randomUUID());
            if (definition.code().code().equals(last)) break;
        }
    }

    private void ageIncome(Instant start) {
        jdbc.update("""
                UPDATE city_buildings SET built_at = ?, last_collected_at = ?
                WHERE user_id = ? AND last_collected_at IS NOT NULL
                """, java.sql.Timestamp.from(start), java.sql.Timestamp.from(start), userId);
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE user_id = ?", Long.class, userId);
    }

    private void error(String expected, Runnable action) {
        assertEquals(expected, assertThrows(BusinessException.class, action::run).getErrorCode());
    }

    @Test
    void buildsInOrderDebitsExactPricesAndReplaysOriginalSnapshot() {
        error("CITY_BUILDING_LOCKED", () -> commands.build(userId, "tavern", UUID.randomUUID()));
        assertEquals(0, count("city_build_requests"));
        UUID key = UUID.randomUUID();
        var first = commands.build(userId, "gray_house", key);
        assertEquals(new com.resourcemagnate.app.economy.dto.WholeCurrencyAmounts(1_500_000, 0), first.spent());
        assertEquals(new BalanceResponse(298_500_000, 100), first.balance());
        assertNull(first.grantedToolCode());
        assertEquals(1, first.city().builtCount());
        assertEquals(CityBuildingCode.BLUE_HOUSE, first.city().nextBuildingCode());
        commands.build(userId, "blue_house", UUID.randomUUID());
        assertEquals(first, commands.build(userId, "gray_house", key), "replay remains historical");
        assertTrue(requests.findByIdempotencyKey(key).orElseThrow().getResponseJson().path("builtAt").isTextual());
        assertEquals(new BalanceResponse(295_500_000, 100), economy.getBalance(userId));
        error("CITY_BUILDING_ALREADY_BUILT", () -> commands.build(userId, "gray_house", UUID.randomUUID()));
        error("IDEMPOTENCY_KEY_REUSED", () -> commands.build(userId, "blue_house", key));
        error("CITY_BUILDING_NOT_FOUND", () -> commands.build(userId, "unknown", UUID.randomUUID()));
        error("VALIDATION_ERROR", () -> commands.build(userId, "tavern", null));
        assertEquals(2, count("city_build_requests"));
        assertEquals(2, count("city_buildings"));
        assertEquals(2, count("ledger"));
    }

    @Test
    void insufficientDiamondsRollBackCreditsReservationAndAllOtherState() {
        buildThrough("blue_house");
        balance(userId, 20_000_000, 0);
        UUID key = UUID.randomUUID();
        error("INSUFFICIENT_FUNDS", () -> commands.build(userId, "tavern", key));
        assertEquals(new BalanceResponse(20_000_000, 0), economy.getBalance(userId));
        assertEquals(2, count("city_buildings"));
        assertEquals(2, count("ledger"));
        assertTrue(requests.findByIdempotencyKey(key).isEmpty());
        balance(userId, 20_000_000, 5);
        var built = commands.build(userId, "tavern", key);
        assertEquals(new BalanceResponse(10_000_000, 0), built.balance());
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM ledger WHERE city_operation_id = ?", Integer.class, built.operationId()));
        assertEquals(-10_000_000L, jdbc.queryForObject(
                "SELECT SUM(amount) FROM ledger WHERE city_operation_id = ?", Long.class, built.operationId()));
        assertEquals(-5L, jdbc.queryForObject(
                "SELECT SUM(diamond_amount) FROM ledger WHERE city_operation_id = ?", Long.class, built.operationId()));
    }

    @Test
    void completedCityHasExactTotalCostAndCityPickaxeWorksInAllGameplayPaths() {
        buildThrough("castle");
        assertTrue(city.getCity(userId).completed());
        assertEquals(new BalanceResponse(70_500_000, 5), economy.getBalance(userId));
        assertEquals(7, count("city_buildings"));
        assertEquals(7, count("city_build_requests"));
        assertEquals(1, count("inventory_tools"));
        assertNull(players.findByUserId(userId).orElseThrow().getEquippedToolCode());
        var tool = inventory.getInventory(userId).tools().getFirst();
        assertEquals("city_pickaxe", tool.toolCode());
        assertEquals(2.0, tool.powerMultiplier());
        jdbc.update("UPDATE player_progress SET click_power = 100 WHERE user_id = ?", userId);
        var equipped = inventory.equipTool(userId, "city_pickaxe");
        assertEquals(100.0, equipped.baseClickPower());
        assertEquals(2.0, equipped.toolMultiplier());
        assertEquals(220.0, equipped.effectiveClickPower());
        assertEquals(220.0, challenges.getChallenges(userId).stats().power());
        var request = new ClickBatchRequest(UUID.randomUUID(), 1);
        var result = game.processClickBatch(userId, request);
        assertEquals(220, result.rewards().credits(), "chapel must not multiply credit rewards twice");
        assertEquals(0, result.rewards().diamonds());
        assertEquals(result, game.processClickBatch(userId, request));
        var player = players.findByUserId(userId).orElseThrow();
        assertEquals(100.0, player.getClickPower(), "chapel must not modify base power");
        assertEquals(player.getCredits().longValueExact() + player.getDiamonds() * 100 + 1000 + 10,
                score.calculate(player, player.getEquippedToolCode()).score(), "no extra city score weight");
        assertEquals(0, challenges.getChallenges(userId).stats().buys());
        assertEquals(0, challenges.getChallenges(userId).stats().spent());
        assertEquals(220, challenges.getChallenges(userId).stats().earned());
        assertEquals(110.0, inventory.unequipTool(userId).effectiveClickPower());
    }

    @Test
    void collectionPaysOnly24HoursAndNeverPaysTwice() {
        buildThrough("castle");
        ageIncome(now.minus(Duration.ofHours(72)));
        var collected = collectAt(now);
        assertEquals(1_296_000, collected.collectedCredits());
        assertEquals(3, collected.collectedDiamonds());
        assertEquals(new BalanceResponse(71_796_000, 8), collected.balance());
        assertEquals(new BalanceResponse(0, 0), collected.city().collectable());
        assertEquals(0, collectAt(now).collectedCredits());
        assertEquals(0, collectAt(now).collectedDiamonds());
        assertEquals(4, jdbc.queryForObject(
                "SELECT COUNT(*) FROM ledger WHERE city_operation_id = ?", Integer.class, collected.operationId()));
        assertEquals(0, challenges.getChallenges(userId).stats().earned());
        for (var building : buildings.findAllByUserId(userId)) {
            if (catalog.get(building.getBuildingCode()).producesIncome()) {
                assertEquals(now, building.getLastCollectedAt());
            }
        }
    }

    @Test
    void fractionalTimeAndDailyDiamondProgressSurviveFrequentCollection() {
        buildThrough("tavern");
        ageIncome(now);
        assertEquals(1, collectAt(now.plusMillis(150)).collectedCredits()); // blue house only
        assertEquals(2, collectAt(now.plusMillis(200)).collectedCredits());
        long diamonds = 0;
        for (int hour = 1; hour <= 24; hour++) {
            diamonds += collectAt(now.plus(Duration.ofHours(hour))).collectedDiamonds();
        }
        assertEquals(1, diamonds);
        assertEquals(0, collectAt(now.plus(Duration.ofHours(24))).collectedDiamonds());
    }

    @Test
    void diamondOverflowRollsBackCreditIncomeLedgerAndEveryCursor() {
        buildThrough("castle");
        Instant start = now.minus(Duration.ofDays(1));
        ageIncome(start);
        balance(userId, 100, Long.MAX_VALUE);
        long ledgerCount = count("ledger");
        assertThrows(IllegalStateException.class, () -> collectAt(now));
        assertEquals(new BalanceResponse(100, Long.MAX_VALUE), economy.getBalance(userId));
        assertEquals(ledgerCount, count("ledger"));
        buildings.findAllByUserId(userId).stream().filter(b -> b.getLastCollectedAt() != null)
                .forEach(b -> assertEquals(start, b.getLastCollectedAt()));
    }

    @Test
    void failedToolGrantRollsBackForgeAndItsCostsAndAllowsRetry() {
        buildThrough("tavern");
        var before = economy.getBalance(userId);
        long ledgerCount = count("ledger");
        UUID key = UUID.randomUUID();
        var failingTools = mock(InventoryToolRepository.class);
        when(failingTools.saveAndFlush(any())).thenThrow(new IllegalStateException("Tool grant failed"));
        assertThrows(IllegalStateException.class, () -> transaction(
                () -> at(now, economy, failingTools).build(userId, "forge", key)));
        assertEquals(before, economy.getBalance(userId));
        assertEquals(3, count("city_buildings"));
        assertEquals(ledgerCount, count("ledger"));
        assertEquals(0, count("inventory_tools"));
        assertTrue(requests.findByIdempotencyKey(key).isEmpty());
        assertEquals("city_pickaxe", commands.build(userId, "forge", key).grantedToolCode());
        assertEquals(1, count("inventory_tools"));
    }

    @Test
    void forgeReplayDoesNotGrantOrChargeTwiceAndNeverAutoEquips() {
        buildThrough("tavern");
        UUID key = UUID.randomUUID();
        var forge = commands.build(userId, "forge", key);
        assertEquals("city_pickaxe", forge.grantedToolCode());
        var before = economy.getBalance(userId);
        long ledgerCount = count("ledger");
        assertEquals(forge, commands.build(userId, "forge", key));
        assertEquals(1, count("inventory_tools"));
        assertEquals(before, economy.getBalance(userId));
        assertEquals(ledgerCount, count("ledger"));
        assertNull(players.findByUserId(userId).orElseThrow().getEquippedToolCode());
    }

    @Test
    void creditOverflowCannotMoveAnyCollectionCursor() {
        buildThrough("gray_house");
        Instant start = now.minusSeconds(1);
        ageIncome(start);
        balance(userId, Long.MAX_VALUE - 4, 100);
        long ledgerCount = count("ledger");
        assertThrows(IllegalStateException.class, () -> collectAt(now));
        assertEquals(new BalanceResponse(Long.MAX_VALUE - 4, 100), economy.getBalance(userId));
        assertEquals(start, buildings.findAllByUserId(userId).getFirst().getLastCollectedAt());
        assertEquals(ledgerCount, count("ledger"));
    }

    @Test
    void replayingPreChapelClicksCannotReapplyDamageWithTheNewBonus() {
        jdbc.update("UPDATE player_progress SET click_power = 100 WHERE user_id = ?", userId);
        var key = new ClickBatchRequest(UUID.randomUUID(), 1);
        var before = game.processClickBatch(userId, key);
        assertEquals(100L, before.rewards().credits());
        buildThrough("chapel");
        var balance = economy.getBalance(userId);
        assertEquals(before, game.processClickBatch(userId, key));
        assertEquals(balance, economy.getBalance(userId));
        redis.delete("click_rate:" + userId);
        assertEquals(110L, game.processClickBatch(userId,
                new ClickBatchRequest(UUID.randomUUID(), 1)).rewards().credits());
    }

    @Test
    void failedAuditRollsBackCollectionAndBuilding() {
        var ledger = mock(LedgerRepository.class);
        when(ledger.save(any())).thenThrow(new IllegalStateException("Audit unavailable"));
        var failingEconomy = new EconomyService(users, players, ledger);
        UUID key = UUID.randomUUID();
        assertThrows(IllegalStateException.class, () -> transaction(
                () -> at(now, failingEconomy, tools).build(userId, "gray_house", key)));
        assertEquals(0, count("city_buildings"));
        assertEquals(new BalanceResponse(300_000_000, 100), economy.getBalance(userId));
        assertTrue(requests.findByIdempotencyKey(key).isEmpty());
        buildThrough("gray_house");
        Instant start = now.minusSeconds(1);
        ageIncome(start);
        var before = economy.getBalance(userId);
        assertThrows(IllegalStateException.class, () -> transaction(
                () -> at(now, failingEconomy, tools).collect(userId)));
        assertEquals(before, economy.getBalance(userId));
        assertEquals(start, buildings.findAllByUserId(userId).getFirst().getLastCollectedAt());
    }

    private <T> List<T> parallel(Callable<T> a, Callable<T> b) throws Exception {
        var ready = new CountDownLatch(2);
        var go = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<T> first = () -> { ready.countDown(); assertTrue(go.await(15, TimeUnit.SECONDS)); return a.call(); };
            Callable<T> second = () -> { ready.countDown(); assertTrue(go.await(15, TimeUnit.SECONDS)); return b.call(); };
            var x = executor.submit(first);
            var y = executor.submit(second);
            assertTrue(ready.await(15, TimeUnit.SECONDS));
            go.countDown();
            return List.of(x.get(20, TimeUnit.SECONDS), y.get(20, TimeUnit.SECONDS));
        }
    }

    @Test
    void parallelSameKeyBuildReturnsIdenticalResponseAndPaysOnce() throws Exception {
        UUID key = UUID.randomUUID();
        Callable<CityBuildResponse> operation = () -> commands.build(userId, "gray_house", key);
        var responses = parallel(operation, operation);
        assertEquals(responses.getFirst(), responses.getLast());
        assertEquals(1, count("city_buildings"));
        assertEquals(1, count("city_build_requests"));
        assertEquals(1, count("ledger"));
        assertEquals(new BalanceResponse(298_500_000, 100), economy.getBalance(userId));
    }

    @Test
    void competingKeysCannotBuildOneBuildingTwice() throws Exception {
        Callable<String> operation = () -> {
            try { commands.build(userId, "gray_house", UUID.randomUUID()); return "ok"; }
            catch (BusinessException ex) { return ex.getErrorCode(); }
        };
        assertEquals(java.util.Set.of("ok", "CITY_BUILDING_ALREADY_BUILT"),
                new java.util.HashSet<>(parallel(operation, operation)));
        assertEquals(1, count("city_build_requests"));
        assertEquals(1, count("city_buildings"));
        assertEquals(new BalanceResponse(298_500_000, 100), economy.getBalance(userId));
    }

    @Test
    void globalKeyCollisionCannotSpendForOrExposeAnotherPlayer() throws Exception {
        UUID other = guest();
        balance(other, 300_000_000, 100);
        UUID key = UUID.randomUUID();
        Callable<String> ours = () -> buildResult(userId, key);
        Callable<String> theirs = () -> buildResult(other, key);
        assertEquals(java.util.Set.of("ok", "IDEMPOTENCY_KEY_REUSED"),
                new java.util.HashSet<>(parallel(ours, theirs)));
        assertEquals(1, buildings.findAllByUserId(userId).size() + buildings.findAllByUserId(other).size());
        assertEquals(598_500_000L, economy.getBalance(userId).credits().add(economy.getBalance(other).credits()));
    }

    private String buildResult(UUID id, UUID key) {
        try { commands.build(id, "gray_house", key); return "ok"; }
        catch (BusinessException ex) { return ex.getErrorCode(); }
    }

    @Test
    void parallelCollectionsPayEachBuildingIntervalOnlyOnce() throws Exception {
        buildThrough("castle");
        ageIncome(now.minus(Duration.ofDays(1)));
        Callable<CityCollectionResponse> operation = () -> collectAt(now);
        var responses = parallel(operation, operation);
        assertEquals(1_296_000L, responses.stream().mapToLong(CityCollectionResponse::collectedCredits).sum());
        assertEquals(3L, responses.stream().mapToLong(CityCollectionResponse::collectedDiamonds).sum());
        assertEquals(new BalanceResponse(71_796_000, 8), economy.getBalance(userId));
    }
}
