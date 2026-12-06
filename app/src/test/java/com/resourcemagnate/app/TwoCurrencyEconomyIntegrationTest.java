package com.resourcemagnate.app;

import com.resourcemagnate.app.auth.AuthService;
import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.economy.EconomyService;
import com.resourcemagnate.app.economy.MachineCollectionService;
import com.resourcemagnate.app.economy.catalog.ProductCatalogService;
import com.resourcemagnate.app.economy.dto.MachineCollectionResponse;
import com.resourcemagnate.app.economy.model.InventoryMachine;
import com.resourcemagnate.app.economy.model.LedgerOperationType;
import com.resourcemagnate.app.economy.repository.InventoryMachineRepository;
import com.resourcemagnate.app.progress.PlayerProgressRepository;
import com.resourcemagnate.app.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static com.resourcemagnate.app.DecimalAssertions.*;

@SpringBootTest
class TwoCurrencyEconomyIntegrationTest {
    @Autowired private AuthService auth;
    @Autowired private EconomyService economy;
    @Autowired private PlayerProgressRepository players;
    @Autowired private UserRepository users;
    @Autowired private InventoryMachineRepository machines;
    @Autowired private ProductCatalogService catalog;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private JdbcTemplate jdbc;
    private UUID userId;

    @BeforeEach
    void createPlayer() {
        userId = auth.createGuest().getUserId();
        balance(100, 9);
    }

    @AfterEach
    void cleanup() {
        users.deleteById(userId);
    }

    private void balance(long credits, long diamonds) {
        var player = players.findByUserId(userId).orElseThrow();
        player.setCredits(credits);
        player.setDiamonds(diamonds);
        players.saveAndFlush(player);
    }

    private <T> T transaction(Supplier<T> operation) {
        return new TransactionTemplate(transactions).execute(status -> operation.get());
    }

    private long diamondDelta() {
        return jdbc.queryForObject("SELECT COALESCE(SUM(diamond_amount),0) FROM ledger WHERE user_id = ?",
                Long.class, userId);
    }

    private long creditDelta() {
        return jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM ledger WHERE user_id = ?",
                Long.class, userId);
    }

    @Test
    void bothCurrenciesCanBeSpentAtomicallyAndAuditedIndependently() {
        transaction(() -> {
            var player = players.findByUserIdForUpdate(userId).orElseThrow();
            economy.debitCredits(player, 20);
            economy.debitDiamonds(player, 4);
            players.saveAndFlush(player);
            economy.recordCurrencyOperation(userId, LedgerOperationType.PURCHASE, -20,
                    null, null, null, player.getCredits(), player.getDiamonds());
            economy.recordDiamondOperation(userId, LedgerOperationType.PURCHASE, -4,
                    player.getCredits(), player.getDiamonds());
            return null;
        });
        assertEquals(80L, economy.getBalance(userId).credits());
        assertEquals(5L, economy.getBalance(userId).diamonds());
        assertEquals(-20L, creditDelta());
        assertEquals(-4L, diamondDelta());
    }

    @Test
    void insufficientDiamondsRollBackAnEarlierCreditDebit() {
        var failure = assertThrows(BusinessException.class, () -> transaction(() -> {
            var player = players.findByUserIdForUpdate(userId).orElseThrow();
            economy.debitCredits(player, 20);
            players.saveAndFlush(player);
            economy.debitDiamonds(player, 10);
            return null;
        }));
        assertEquals("INSUFFICIENT_FUNDS", failure.getErrorCode());
        assertEquals(100L, economy.getBalance(userId).credits());
        assertEquals(9L, economy.getBalance(userId).diamonds());
        assertEquals(0L, creditDelta());
        assertEquals(0L, diamondDelta());
    }

    @Test
    void parallelDiamondDebitsCannotOverspendTheBalance() throws Exception {
        balance(100, 2);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<String> spend = () -> {
                start.await();
                try {
                    return transaction(() -> {
                        var player = players.findByUserIdForUpdate(userId).orElseThrow();
                        economy.debitDiamonds(player, 2);
                        players.saveAndFlush(player);
                        economy.recordDiamondOperation(userId, LedgerOperationType.PURCHASE, -2,
                                player.getCredits(), player.getDiamonds());
                        return "ok";
                    });
                } catch (BusinessException ex) {
                    return ex.getErrorCode();
                }
            };
            var a = executor.submit(spend);
            var b = executor.submit(spend);
            start.countDown();
            assertEquals(java.util.Set.of("ok", "INSUFFICIENT_FUNDS"),
                    java.util.Set.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS)));
        }
        assertEquals(0L, economy.getBalance(userId).diamonds());
        assertEquals(100L, economy.getBalance(userId).credits());
        assertEquals(-2L, diamondDelta());
    }

    @Test
    void databaseRejectsNegativeBalancesForBothCurrencies() {
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("UPDATE player_progress SET diamonds = -1 WHERE user_id = ?", userId));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("UPDATE player_progress SET credits = -1 WHERE user_id = ?", userId));
        assertEquals(9L, economy.getBalance(userId).diamonds());
        assertEquals(100L, economy.getBalance(userId).credits());
    }

    @Test
    void invalidAndOverflowingDiamondOperationsCannotChangeTheBalance() {
        transaction(() -> {
            var player = players.findByUserIdForUpdate(userId).orElseThrow();
            assertThrows(IllegalArgumentException.class, () -> economy.creditDiamonds(player, -1));
            assertThrows(IllegalArgumentException.class, () -> economy.debitDiamonds(player, -1));
            assertThrows(IllegalStateException.class, () -> economy.creditDiamonds(player, Long.MAX_VALUE));
            assertEquals(9L, player.getDiamonds());
            assertEquals(100L, player.getCredits());
            return null;
        });
    }

    private void machine(String code, Instant start) {
        var machine = new InventoryMachine();
        machine.setUserId(userId);
        machine.setMachineCode(code);
        machine.setInstalled(true);
        machine.setInstalledAt(start);
        machine.setLastCollectedAt(start);
        machines.saveAndFlush(machine);
    }

    private MachineCollectionService at(Instant now) {
        return new MachineCollectionService(users, players, machines, catalog, economy,
                Clock.fixed(now, ZoneOffset.UTC));
    }

    private MachineCollectionResponse collect(Instant now) {
        return transaction(() -> at(now).collect(userId));
    }

    @Test
    void machinesPayAfterOneSecondPreserveFractionalTimeAndNeverProduceDiamonds() {
        Instant start = Instant.parse("2026-12-01T10:00:00Z");
        machine("basic_miner", start);
        assertEquals(10L, collect(start.plusSeconds(1)).collectedCredits());
        assertEquals(0L, collect(start.plusSeconds(1)).collectedCredits());
        assertEquals(0L, collect(start.plusMillis(1050)).collectedCredits());
        assertEquals(1L, collect(start.plusMillis(1100)).collectedCredits());
        assertEquals(0L, collect(start.plusMillis(1100)).collectedCredits());
        assertEquals(111L, economy.getBalance(userId).credits());
        assertEquals(9L, economy.getBalance(userId).diamonds());
        assertEquals(11L, creditDelta());
        assertEquals(0L, diamondDelta());
    }

    @Test
    void offlineCapStillPaysOnly24HoursAndRepeatedCollectionDoesNotPayAgain() {
        Instant now = Instant.parse("2026-12-01T10:00:00Z");
        machine("basic_miner", now.minusSeconds(72 * 3600));
        assertEquals(864_000L, collect(now).collectedCredits());
        assertEquals(0L, collect(now).collectedCredits());
        assertEquals(864_100L, economy.getBalance(userId).credits());
        assertEquals(9L, economy.getBalance(userId).diamonds());
    }

    @Test
    void parallelCollectionsPayEachMachineIntervalOnlyOnce() throws Exception {
        Instant start = Instant.parse("2026-12-01T10:00:00Z");
        machine("basic_miner", start);
        machine("advanced_miner", start);
        machine("elite_miner", start);
        var ready = new CountDownLatch(2);
        var go = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<MachineCollectionResponse> operation = () -> {
                ready.countDown();
                assertTrue(go.await(15, TimeUnit.SECONDS));
                return collect(start.plusSeconds(1));
            };
            var a = executor.submit(operation);
            var b = executor.submit(operation);
            assertTrue(ready.await(15, TimeUnit.SECONDS));
            go.countDown();
            assertEquals(java.util.Set.of(0L, 260L), java.util.Set.of(
                    a.get(15, TimeUnit.SECONDS).collectedCredits(),
                    b.get(15, TimeUnit.SECONDS).collectedCredits()));
        }
        assertEquals(360L, economy.getBalance(userId).credits());
        assertEquals(9L, economy.getBalance(userId).diamonds());
        assertEquals(260L, creditDelta());
        assertEquals(0L, diamondDelta());
        machines.findAllByUserIdOrderByAcquiredAtAsc(userId).forEach(
                machine -> assertEquals(start.plusSeconds(1), machine.getLastCollectedAt()));
    }

    @Test
    void overflowingMultiMachineCollectionRollsBackEveryCursorAndCreditEntry() {
        Instant start = Instant.parse("2026-12-01T10:00:00Z");
        machine("basic_miner", start);
        machine("advanced_miner", start);
        balance(Long.MAX_VALUE - 55, 9); // each miner fits individually; their sum (60) does not
        assertThrows(IllegalStateException.class, () -> collect(start.plusSeconds(1)));
        assertEquals(Long.MAX_VALUE - 55, economy.getBalance(userId).credits());
        assertEquals(0L, creditDelta());
        machines.findAllByUserIdOrderByAcquiredAtAsc(userId).forEach(
                machine -> assertEquals(start, machine.getLastCollectedAt()));
    }

    @Test
    void uninstallSettlesOnceAndReinstallDoesNotPayForStoppedTime() {
        Instant start = Instant.parse("2026-12-01T10:00:00Z");
        machine("basic_miner", start);
        var stopped = transaction(() -> at(start.plusSeconds(1)).uninstall(userId, "basic_miner"));
        assertEquals(10L, stopped.collectedCredits());
        assertEquals(0L, collect(start.plusSeconds(100)).collectedCredits());
        transaction(() -> at(start.plusSeconds(100)).install(userId, "basic_miner"));
        assertEquals(10L, collect(start.plusSeconds(101)).collectedCredits());
        assertEquals(120L, economy.getBalance(userId).credits());
        assertEquals(9L, economy.getBalance(userId).diamonds());
        assertEquals(20L, creditDelta());
    }
}
