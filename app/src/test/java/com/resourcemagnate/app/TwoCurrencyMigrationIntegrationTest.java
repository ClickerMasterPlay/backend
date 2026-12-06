package com.resourcemagnate.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.resourcemagnate.app.dailyreward.dto.DailyRewardClaimResponse;
import com.resourcemagnate.app.economy.dto.PurchaseResponse;
import com.resourcemagnate.app.game.dto.ClickBatchResponse;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static com.resourcemagnate.app.DecimalAssertions.*;

/** Migrates real V17 fixtures in isolated schemas; never resets the developer database. */
@SpringBootTest
class TwoCurrencyMigrationIntegrationTest {
    @Autowired private DataSource dataSource;
    @Autowired private ObjectMapper mapper;

    @FunctionalInterface
    private interface Scenario { void run(JdbcTemplate jdbc, Flyway latest) throws Exception; }

    private void oldDatabase(Scenario scenario) throws Exception {
        String schema = "currency_test_" + UUID.randomUUID().toString().replace("-", "");
        var root = new JdbcTemplate(dataSource);
        root.execute("CREATE SCHEMA " + schema);
        try {
            Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema)
                    .locations("classpath:db/migration").target("17").load().migrate();
            try (Connection connection = dataSource.getConnection()) {
                String previousSchema = connection.getSchema();
                try {
                    connection.setSchema(schema);
                    var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
                    var latest = Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema)
                            .locations("classpath:db/migration").load();
                    scenario.run(jdbc, latest);
                } finally {
                    connection.setSchema(previousSchema);
                }
            }
        } finally {
            root.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }

    private UUID player(JdbcTemplate jdbc, long credits, String resources) {
        UUID user = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id) VALUES (?)", user);
        jdbc.update("INSERT INTO player_progress (user_id, credits, resources) VALUES (?, ?, ?::jsonb)",
                user, credits, resources);
        return user;
    }

    private JsonNode json(JdbcTemplate jdbc, String table, UUID id) throws Exception {
        return mapper.readTree(jdbc.queryForObject(
                "SELECT response_json::text FROM " + table + " WHERE id = ?", String.class, id));
    }

    @Test
    void migrationPreservesCreditsAndDiamondsDropsMaterialsAndNormalizesStoredReplies() throws Exception {
        oldDatabase((jdbc, latest) -> {
            UUID user = player(jdbc, 1234,
                    "{\"stone\":99,\"iron\":8,\"gold\":7,\"diamond\":12,\"netherite\":5}");
            UUID absent = player(jdbc, 777, "{\"stone\":1000}");
            UUID empty = player(jdbc, 0, "{}");
            UUID nullable = player(jdbc, 42, "{\"diamond\":null}");
            UUID decimal = player(jdbc, 100, "{\"diamond\":7.0}");
            UUID maximum = player(jdbc, 11, "{\"diamond\":9223372036854775807}");
            UUID batchKey = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO processed_click_batches (user_id, client_batch_id, clicks, response_json)
                    VALUES (?, ?, 50, ?::jsonb)
                    """, user, batchKey, """
                    {"destroyed":true,"block":{"type":"diamond","rarity":"EPIC","currentHp":90,"maxHp":100},
                     "rewards":{"credits":50,"resources":{"stone":5,"diamond":2}},
                     "balance":{"credits":1234,"resources":{"stone":99,"diamond":12}}}
                    """);
            UUID purchase = UUID.randomUUID();
            String purchaseReply = """
                    {"purchaseId":"%s","productType":"CLICK_UPGRADE","productId":"click_power_1",
                     "price":100,"status":"COMPLETED","clickPower":1.5,
                     "balance":{"credits":1234,"resources":{"diamond":12,"iron":8}}}
                    """.formatted(purchase);
            jdbc.update("""
                    INSERT INTO purchases (id,user_id,product_type,product_id,price,status,idempotency_key,response_json)
                    VALUES (?,?,'CLICK_UPGRADE','click_power_1',100,'COMPLETED',?,?::jsonb)
                    """, purchase, user, UUID.randomUUID(), purchaseReply);
            UUID historicalDaily = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO daily_reward_claims
                    (id,user_id,reward_date,cycle_day,reward_json,response_json,idempotency_key,claimed_at)
                    VALUES (?,?,'2026-11-01',3,'{"stone":15,"diamond":1}',?::jsonb,?,CURRENT_TIMESTAMP)
                    """, historicalDaily, user, """
                    {"cycleDay":3,"grantedResources":{"stone":15,"diamond":1},
                     "resources":{"stone":99,"diamond":12},"nextCycleDay":4,
                     "nextAvailableAt":"2026-11-02T00:00:00Z"}
                    """, UUID.randomUUID());
            UUID recentDaily = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO daily_reward_claims
                    (id,user_id,reward_date,cycle_day,reward_json,response_json,idempotency_key,claimed_at)
                    VALUES (?,?,'2026-11-02',3,'{"credits":15,"diamond":1}',?::jsonb,?,CURRENT_TIMESTAMP)
                    """, recentDaily, user, """
                    {"cycleDay":3,"grantedCredits":15,"grantedResources":{"diamond":1},
                     "resources":{"diamond":13,"stone":9},"balance":{"credits":200,"resources":{"diamond":13,"stone":9}},
                     "nextCycleDay":4,"nextAvailableAt":"2026-11-03T00:00:00Z"}
                    """, UUID.randomUUID());
            jdbc.update("""
                    INSERT INTO ledger (id,user_id,operation_type,amount,balance_after)
                    VALUES (?,?,'CLICK_REWARD',50,1234)
                    """, UUID.randomUUID(), user);
            for (String code : new String[]{"diamond", "stone", "iron", "gold", "netherite"}) {
                jdbc.update("""
                        INSERT INTO ledger (id,user_id,operation_type,amount,balance_after,resource_code,resource_amount)
                        VALUES (?,?,'CLICK_REWARD',0,1234,?,3)
                        """, UUID.randomUUID(), user, code);
            }

            latest.migrate();

            for (UUID id : new UUID[]{user, absent, empty, nullable, decimal, maximum}) {
                long expected = id.equals(user) ? 12 : id.equals(decimal) ? 7 : id.equals(maximum) ? Long.MAX_VALUE : 0;
                assertEquals(expected, jdbc.queryForObject(
                        "SELECT diamonds FROM player_progress WHERE user_id = ?", Long.class, id));
            }
            assertEquals(1234L, jdbc.queryForObject(
                    "SELECT credits FROM player_progress WHERE user_id = ?", Long.class, user));
            assertEquals(777L, jdbc.queryForObject(
                    "SELECT credits FROM player_progress WHERE user_id = ?", Long.class, absent));
            assertEquals(50L, jdbc.queryForObject(
                    "SELECT SUM(amount) FROM ledger WHERE user_id = ?", Long.class, user));
            assertEquals(3L, jdbc.queryForObject(
                    "SELECT SUM(diamond_amount) FROM ledger WHERE user_id = ?", Long.class, user));
            assertEquals(0, jdbc.queryForObject("""
                    SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = current_schema()
                    AND column_name IN ('resources','resource_code','resource_amount','reward_resource',
                                        'reward_amount','total_resources_value')
                    """, Integer.class));
            assertEquals(1L, jdbc.queryForObject(
                    "SELECT reward_diamonds FROM block_types WHERE code = 'diamond'", Long.class));
            assertEquals(0L, jdbc.queryForObject(
                    "SELECT SUM(reward_diamonds) FROM block_types WHERE code <> 'diamond'", Long.class));

            String batchJson = jdbc.queryForObject("""
                    SELECT response_json::text FROM processed_click_batches WHERE user_id = ? AND client_batch_id = ?
                    """, String.class, user, batchKey);
            var replay = mapper.readValue(batchJson, ClickBatchResponse.class);
            assertEquals(1234L, replay.balance().credits());
            assertEquals(12L, replay.balance().diamonds());
            assertEquals(2L, replay.rewards().diamonds());
            assertEquals("diamond", replay.block().type());
            var purchaseResponse = mapper.treeToValue(json(jdbc, "purchases", purchase), PurchaseResponse.class);
            assertEquals(12L, purchaseResponse.balance().diamonds());
            var historical = mapper.treeToValue(json(jdbc, "daily_reward_claims", historicalDaily),
                    DailyRewardClaimResponse.class);
            assertEquals(0L, historical.grantedCredits(), "old material rewards must not mint credits");
            assertEquals(1L, historical.grantedDiamonds());
            assertNull(historical.balance(), "an unknown historic credit balance must not be invented");
            var recent = mapper.treeToValue(json(jdbc, "daily_reward_claims", recentDaily),
                    DailyRewardClaimResponse.class);
            assertEquals(15L, recent.grantedCredits());
            assertEquals(13L, recent.balance().diamonds());
            assertEquals(200L, recent.balance().credits());
            assertFalse(batchJson.contains("\"resources\""));
            assertFalse(json(jdbc, "daily_reward_claims", recentDaily).has("grantedResources"));
        });
    }

    @Test
    void invalidDiamondBalanceAbortsMigrationWithoutDestroyingOldData() throws Exception {
        oldDatabase((jdbc, latest) -> {
            UUID user = player(jdbc, 444, "{\"diamond\":1.5,\"stone\":17}");
            assertThrows(Exception.class, latest::migrate);
            assertEquals(444L, jdbc.queryForObject(
                    "SELECT credits FROM player_progress WHERE user_id = ?", Long.class, user));
            assertTrue(jdbc.queryForObject(
                    "SELECT resources::text FROM player_progress WHERE user_id = ?", String.class, user).contains("17"));
            assertEquals(0, jdbc.queryForObject("""
                    SELECT COUNT(*) FROM information_schema.columns
                    WHERE table_schema = current_schema() AND table_name = 'player_progress' AND column_name = 'diamonds'
                    """, Integer.class));
        });
    }
}
