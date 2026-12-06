package com.resourcemagnate.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.resourcemagnate.app.auth.AuthService;
import com.resourcemagnate.app.auth.dto.AuthResponse;
import com.resourcemagnate.app.challenge.ChallengeCatalog;
import com.resourcemagnate.app.challenge.ChallengeKind;
import com.resourcemagnate.app.challenge.ChallengeService;
import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.city.CityCommandService;
import com.resourcemagnate.app.dailyreward.DailyRewardService;
import com.resourcemagnate.app.economy.*;
import com.resourcemagnate.app.economy.dto.PurchaseRequest;
import com.resourcemagnate.app.economy.model.ProductType;
import com.resourcemagnate.app.economy.repository.LedgerRepository;
import com.resourcemagnate.app.game.GameService;
import com.resourcemagnate.app.game.dto.ClickBatchRequest;
import com.resourcemagnate.app.game.dto.ClickBatchResponse;
import com.resourcemagnate.app.leaderboard.CurrentLeaderboardRepository;
import com.resourcemagnate.app.progress.PlayerProgressRepository;
import com.resourcemagnate.app.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static com.resourcemagnate.app.DecimalAssertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.auth.legacy-x-user-id=false")
class FractionalCreditsIntegrationTest {
    @Value("${local.server.port}") private int port;
    @Autowired private AuthService auth;
    @Autowired private GameService game;
    @Autowired private PlayerProgressRepository players;
    @Autowired private UserRepository users;
    @Autowired private LedgerRepository ledger;
    @Autowired private CurrentLeaderboardRepository ranking;
    @Autowired private EconomyService economy;
    @Autowired private PurchaseService shop;
    @Autowired private DailyRewardService daily;
    @Autowired private CityCommandService city;
    @Autowired private MachineCollectionService machines;
    @Autowired private ChallengeCatalog challengeCatalog;
    @Autowired private ChallengeService challenges;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper mapper;
    @Autowired private StringRedisTemplate redis;
    private final List<UUID> createdUsers = new ArrayList<>();
    private final HttpClient client = HttpClient.newHttpClient();

    private AuthResponse guest(double power) {
        var guest = auth.createGuest();
        createdUsers.add(guest.getUserId());
        jdbc.update("UPDATE player_progress SET click_power = ? WHERE user_id = ?", power, guest.getUserId());
        return guest;
    }

    @AfterEach
    void cleanup() {
        for (UUID id : createdUsers) {
            redis.delete("click_rate:" + id);
            redis.opsForZSet().remove(com.resourcemagnate.app.leaderboard.LeaderboardService.REDIS_KEY, id.toString());
            users.deleteById(id);
        }
    }

    private void resetRate(UUID id) { redis.delete("click_rate:" + id); }

    private ClickBatchResponse click(UUID id, int clicks) {
        resetRate(id);
        return game.processClickBatch(id, new ClickBatchRequest(UUID.randomUUID(), clicks));
    }

    private JsonNode http(AuthResponse guest, String method, String path, Object body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path))
                .header("Authorization", "Bearer " + guest.getAccessToken());
        if (body == null) request.method(method, HttpRequest.BodyPublishers.noBody());
        else request.header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return mapper.readTree(response.body());
    }

    @Test
    void oneClickPaysTwoPointFiveWhileHpDamageStaysThreeAndEveryApiShowsSameWallet() throws Exception {
        var guest = guest(2.5);
        var key = Map.of("clientBatchId", UUID.randomUUID().toString(), "clicks", 1);
        JsonNode response = http(guest, "POST", "/game/click-batch", key);
        assertEquals("2.5", response.path("rewards").path("credits").decimalValue());
        assertEquals("2.5", response.path("balance").path("credits").decimalValue());
        assertTrue(response.path("rewards").path("credits").isNumber());
        assertFalse(response.path("rewards").path("credits").isTextual());
        assertEquals(7, response.path("block").path("currentHp").asInt());
        assertEquals(0, response.path("balance").path("diamonds").asLong());
        assertEquals(response, http(guest, "POST", "/game/click-batch", key));
        for (String endpoint : new String[]{"/economy/balance", "/progress/me"}) {
            assertEquals("2.5", http(guest, "GET", endpoint, null).path("credits").decimalValue());
        }
        var board = http(guest, "GET", "/leaderboard?limit=100", null);
        assertEquals("2.5", board.path("me").path("credits").decimalValue());
        boolean found = false;
        for (var entry : board.path("top")) {
            if (guest.getUserId().toString().equals(entry.path("userId").asText())) {
                assertEquals("2.5", entry.path("credits").decimalValue());
                found = true;
            }
        }
        assertTrue(found);
        assertEquals("2.5", ranking.findByUserId(guest.getUserId()).orElseThrow().getCredits());
        assertEquals("2.5", auth.refresh(guest.getRefreshToken()).getCredits());
        assertEquals("2.5", jdbc.queryForObject(
                "SELECT credits_earned FROM challenge_progress WHERE user_id = ?", BigDecimal.class, guest.getUserId()));
        var entries = ledger.findAll().stream().filter(e -> e.getUserId().equals(guest.getUserId())).toList();
        assertEquals(1, entries.size());
        assertEquals("2.5", entries.getFirst().getAmount());
        assertEquals("2.5", entries.getFirst().getBalanceAfter());
    }

    @Test
    void batchingDoesNotChangeCreditsButPreservesExistingHpRounding() {
        var one = guest(2.5).getUserId();
        var two = guest(2.5).getUserId();
        assertEquals("2.5", click(one, 1).rewards().credits());
        var second = click(one, 1);
        var batch = click(two, 2);
        assertEquals("5", second.balance().credits());
        assertEquals("5", batch.rewards().credits());
        assertEquals("5", batch.balance().credits());
        assertEquals(4, second.block().currentHp()); // ceil(2.5) twice
        assertEquals(5, batch.block().currentHp());  // ceil(2*2.5) once
    }

    @Test
    void tinyAndHighPrecisionRewardsAndLargeFractionalWalletSurviveStorageAndReplay() throws Exception {
        var account = guest(1.234567890123456);
        var id = account.getUserId();
        BigDecimal seed = new BigDecimal("9007199254740993.12345678901234567890123456789");
        jdbc.update("UPDATE player_progress SET credits = ?, equipped_tool_code = 'iron_pickaxe' WHERE user_id = ?", seed, id);
        BigDecimal reward = BigDecimal.valueOf(1.234567890123456).multiply(new BigDecimal("1.8"));
        var key = new ClickBatchRequest(UUID.randomUUID(), 1);
        var first = game.processClickBatch(id, key);
        assertEquals(reward, first.rewards().credits());
        assertEquals(seed.add(reward), first.balance().credits());
        assertEquals(seed.add(reward), players.findByUserId(id).orElseThrow().getCredits());
        var balanceJson = http(account, "GET", "/economy/balance", null).path("credits");
        assertTrue(balanceJson.isNumber());
        assertEquals(seed.add(reward), balanceJson.decimalValue());
        assertEquals(first, game.processClickBatch(id, key));
        assertEquals(reward, jdbc.queryForObject(
                "SELECT amount FROM ledger WHERE user_id = ?", BigDecimal.class, id));
        var tiny = guest(1e-21).getUserId();
        var small = click(tiny, 1);
        assertEquals("0.000000000000000000001", small.balance().credits());
        assertEquals(9, small.block().currentHp());
    }

    @Test
    void fractionalRewardsTransferAcrossBlockTiersAndRoundedKillStillGrantsDiamond() {
        var id = guest(2.5).getUserId();
        jdbc.update("INSERT INTO challenge_progress (user_id, blocks_broken) VALUES (?, 4)", id);
        game.getCurrentBlock(id);
        jdbc.update("UPDATE current_blocks SET current_hp = 1 WHERE user_id = ?", id);
        var result = click(id, 1);
        assertEquals("2.5", result.rewards().credits());
        assertTrue(result.destroyed());
        assertEquals("iron", result.block().type());
        assertEquals(23, result.block().currentHp());
        var diamond = guest(2.5).getUserId();
        jdbc.update("INSERT INTO challenge_progress (user_id, blocks_broken) VALUES (?, 30)", diamond);
        game.getCurrentBlock(diamond);
        jdbc.update("UPDATE current_blocks SET current_hp = 3 WHERE user_id = ?", diamond);
        var kill = click(diamond, 1);
        assertEquals("2.5", kill.rewards().credits());
        assertEquals(1, kill.rewards().diamonds());
        assertEquals("diamond", kill.block().type());
        assertEquals(100, kill.block().currentHp());
        assertEquals(31, jdbc.queryForObject(
                "SELECT blocks_broken FROM challenge_progress WHERE user_id = ?", Integer.class, diamond));
    }

    @Test
    void chapelAndToolBoostCreditsExactlyWhileDamageStillRoundsUp() {
        var id = guest(2.5).getUserId();
        jdbc.update("UPDATE player_progress SET equipped_tool_code = 'city_pickaxe' WHERE user_id = ?", id);
        jdbc.update("INSERT INTO city_buildings (user_id,building_code) VALUES (?,'chapel')", id);
        var result = click(id, 1);
        assertEquals("5.5", result.rewards().credits());
        assertEquals("5.5", result.balance().credits());
        assertEquals(4, result.block().currentHp());
        assertEquals(5.5, challenges.getChallenges(id).stats().power());
    }

    @Test
    void wholePricesDailyGrantsAndPassiveIncomePreserveExistingFraction() {
        var id = guest(1).getUserId();
        jdbc.update("UPDATE player_progress SET credits = 2000000.125 WHERE user_id = ?", id);
        var bought = shop.purchase(id, UUID.randomUUID(), new PurchaseRequest(ProductType.CLICK_UPGRADE, "click_power_1"));
        assertEquals(100, bought.price());
        assertEquals("1999900.125", bought.balance().credits());
        var claimed = daily.claim(id, UUID.randomUUID());
        assertEquals(10, claimed.grantedCredits());
        assertEquals("1999910.125", claimed.balance().credits());
        jdbc.update("""
                INSERT INTO inventory_machines (user_id,machine_code,is_installed,installed_at,last_collected_at)
                VALUES (?,'basic_miner',true,CURRENT_TIMESTAMP - INTERVAL '72 hours',
                        CURRENT_TIMESTAMP - INTERVAL '72 hours')
                """, id);
        var income = machines.collect(id);
        assertEquals(864_000, income.collectedCredits());
        assertEquals("2863910.125", income.balance().credits());
        assertEquals(0, income.collectedDiamonds());
    }

    @Test
    void fractionalOverflowRollsBackHpRewardsCountersAndIdempotency() {
        var id = guest(0.2).getUserId();
        BigDecimal seed = new BigDecimal("9223372036854775806.9");
        jdbc.update("UPDATE player_progress SET credits = ? WHERE user_id = ?", seed, id);
        game.getCurrentBlock(id);
        var key = new ClickBatchRequest(UUID.randomUUID(), 1);
        assertThrows(IllegalStateException.class, () -> game.processClickBatch(id, key));
        assertEquals(seed, players.findByUserId(id).orElseThrow().getCredits());
        assertEquals(10, game.getCurrentBlock(id).currentHp());
        for (String table : new String[]{"ledger", "processed_click_batches", "challenge_progress"}) {
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE user_id = ?", Integer.class, id));
        }
    }

    @Test
    void cityWholeConstructionCostsAndProductionAlsoPreserveFractionalWallet() {
        var id = guest(1).getUserId();
        jdbc.update("UPDATE player_progress SET credits = 2000000.125 WHERE user_id = ?", id);
        var built = city.build(id, "gray_house", UUID.randomUUID());
        assertEquals(1_500_000, built.spent().credits());
        assertEquals("500000.125", built.balance().credits());
        jdbc.update("""
                UPDATE city_buildings SET built_at = CURRENT_TIMESTAMP - INTERVAL '72 hours',
                last_collected_at = CURRENT_TIMESTAMP - INTERVAL '72 hours' WHERE user_id = ?
                """, id);
        var income = city.collect(id);
        assertEquals(432_000, income.collectedCredits());
        assertEquals("932000.125", income.balance().credits());
        assertEquals("2067999.875", income.city().buildings().get(1).missing().credits());
    }

    @Test
    void concurrentReplayCreditsFractionOnlyOnce() throws Exception {
        var id = guest(2.5).getUserId();
        var key = new ClickBatchRequest(UUID.randomUUID(), 1);
        var ready = new CountDownLatch(2);
        var go = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<ClickBatchResponse> operation = () -> {
                ready.countDown();
                assertTrue(go.await(15, TimeUnit.SECONDS));
                return game.processClickBatch(id, key);
            };
            var a = executor.submit(operation);
            var b = executor.submit(operation);
            assertTrue(ready.await(15, TimeUnit.SECONDS));
            go.countDown();
            assertEquals(a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS));
        }
        assertEquals("2.5", economy.getBalance(id).credits());
        assertEquals(7, game.getCurrentBlock(id).currentHp());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM ledger WHERE user_id = ?", Integer.class, id));
    }

    @Test
    void earnChallengeRequiresExactThresholdNotEpsilonRoundedCreditTotal() {
        var id = guest(1).getUserId();
        var earn = challengeCatalog.all().stream().filter(d -> d.kind() == ChallengeKind.EARN).findFirst().orElseThrow();
        BigDecimal goal = BigDecimal.valueOf(earn.goal());
        jdbc.update("INSERT INTO challenge_progress (user_id, credits_earned) VALUES (?,?)",
                id, goal.subtract(new BigDecimal("0.000000000001")));
        assertEquals("CHALLENGE_NOT_COMPLETED", assertThrows(BusinessException.class,
                () -> challenges.claim(id, earn.index())).getErrorCode());
        jdbc.update("UPDATE challenge_progress SET credits_earned = ? WHERE user_id = ?", goal, id);
        assertEquals(earn.reward(), challenges.claim(id, earn.index()).reward());
    }
}
