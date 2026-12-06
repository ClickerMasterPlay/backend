package com.resourcemagnate.app;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static com.resourcemagnate.app.DecimalAssertions.*;

@SpringBootTest
class FractionalCreditsMigrationIntegrationTest {
    @Autowired private DataSource dataSource;

    @Test
    void v20PreservesIntegerDataAndRepliesAndStoresAllFractionalDigits() throws Exception {
        String schema = "fractional_test_" + UUID.randomUUID().toString().replace("-", "");
        var root = new JdbcTemplate(dataSource);
        root.execute("CREATE SCHEMA " + schema);
        try {
            Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema)
                    .locations("classpath:db/migration").target("19").load().migrate();
            try (Connection connection = dataSource.getConnection()) {
                String previous = connection.getSchema();
                try {
                    connection.setSchema(schema);
                    var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
                    UUID user = UUID.randomUUID();
                    UUID maximum = UUID.randomUUID();
                    jdbc.update("INSERT INTO users (id) VALUES (?), (?)", user, maximum);
                    jdbc.update("INSERT INTO player_progress (user_id, credits, diamonds) VALUES (?, 1234, 7)", user);
                    jdbc.update("INSERT INTO player_progress (user_id, credits) VALUES (?, ?)", maximum, Long.MAX_VALUE);
                    jdbc.update("""
                            INSERT INTO challenge_progress (user_id, credits_earned, credits_spent)
                            VALUES (?, 9007199254740993, 100)
                            """, user);
                    jdbc.update("""
                            INSERT INTO ledger (id,user_id,operation_type,amount,balance_after,diamond_amount)
                            VALUES (?,?,'CLICK_REWARD',100,1234,3)
                            """, UUID.randomUUID(), user);
                    jdbc.update("""
                            INSERT INTO current_leaderboard (user_id,score,credits,diamonds,click_power)
                            VALUES (?,1949,1234,7,1.0)
                            """, user);
                    jdbc.update("""
                            INSERT INTO leaderboard_snapshots (id,user_id,score,rank,credits,diamonds,click_power)
                            VALUES (?,?,1949,1,1234,7,1.0)
                            """, UUID.randomUUID(), user);
                    UUID key = UUID.randomUUID();
                    jdbc.update("""
                            INSERT INTO processed_click_batches (user_id,client_batch_id,clicks,response_json)
                            VALUES (?,?,1,'{"rewards":{"credits":3,"diamonds":0},"balance":{"credits":1234,"diamonds":7}}')
                            """, user, key);
                    String saved = jdbc.queryForObject(
                            "SELECT response_json::text FROM processed_click_batches WHERE user_id = ?", String.class, user);
                    Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema)
                            .locations("classpath:db/migration").target("20").load().migrate();
                    assertEquals(1234, jdbc.queryForObject(
                            "SELECT credits FROM player_progress WHERE user_id = ?", BigDecimal.class, user));
                    assertEquals(Long.MAX_VALUE, jdbc.queryForObject(
                            "SELECT credits FROM player_progress WHERE user_id = ?", BigDecimal.class, maximum));
                    assertEquals("9007199254740993", jdbc.queryForObject(
                            "SELECT credits_earned FROM challenge_progress WHERE user_id = ?", BigDecimal.class, user));
                    assertEquals(100, jdbc.queryForObject("SELECT amount FROM ledger", BigDecimal.class));
                    assertEquals(1234, jdbc.queryForObject("SELECT balance_after FROM ledger", BigDecimal.class));
                    assertEquals(1234, jdbc.queryForObject("SELECT credits FROM current_leaderboard", BigDecimal.class));
                    assertEquals(1234, jdbc.queryForObject("SELECT credits FROM leaderboard_snapshots", BigDecimal.class));
                    assertEquals(7, jdbc.queryForObject(
                            "SELECT diamonds FROM player_progress WHERE user_id = ?", Integer.class, user));
                    assertEquals(saved, jdbc.queryForObject(
                            "SELECT response_json::text FROM processed_click_batches WHERE user_id = ?", String.class, user));
                    assertEquals(6, jdbc.queryForObject("""
                            SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = current_schema()
                            AND data_type = 'numeric' AND numeric_precision IS NULL AND numeric_scale IS NULL
                            AND (table_name, column_name) IN (
                                ('player_progress','credits'),('ledger','amount'),('ledger','balance_after'),
                                ('challenge_progress','credits_earned'),('current_leaderboard','credits'),
                                ('leaderboard_snapshots','credits'))
                            """, Integer.class));
                    BigDecimal precise = new BigDecimal("0.123456789012345678901234567890123456789");
                    jdbc.update("UPDATE player_progress SET credits = ? WHERE user_id = ?", precise, user);
                    jdbc.update("UPDATE ledger SET amount = -0.5, balance_after = ?", precise);
                    jdbc.update("UPDATE current_leaderboard SET credits = ?", precise);
                    jdbc.update("UPDATE leaderboard_snapshots SET credits = ?", precise);
                    assertEquals(precise, jdbc.queryForObject(
                            "SELECT credits FROM player_progress WHERE user_id = ?", BigDecimal.class, user));
                    assertEquals("-0.5", jdbc.queryForObject("SELECT amount FROM ledger", BigDecimal.class));
                    assertEquals(precise, jdbc.queryForObject("SELECT balance_after FROM ledger", BigDecimal.class));
                    assertEquals(precise, jdbc.queryForObject("SELECT credits FROM current_leaderboard", BigDecimal.class));
                    assertEquals(precise, jdbc.queryForObject("SELECT credits FROM leaderboard_snapshots", BigDecimal.class));
                    for (String invalid : new String[]{"-0.01", "'NaN'", "'Infinity'", "'-Infinity'", "9223372036854775808"}) {
                        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                                "UPDATE player_progress SET credits = " + invalid + "::numeric WHERE user_id = ?", user));
                    }
                    for (String[] column : new String[][]{
                            {"player_progress", "diamonds"}, {"purchases", "price"},
                            {"city_build_requests", "credits_cost"}, {"city_build_requests", "diamonds_cost"}}) {
                        assertEquals("bigint", jdbc.queryForObject("""
                                SELECT data_type FROM information_schema.columns
                                WHERE table_schema = current_schema() AND table_name = ? AND column_name = ?
                                """, String.class, column[0], column[1]));
                    }
                } finally {
                    connection.setSchema(previous);
                }
            }
        } finally {
            root.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }
}
