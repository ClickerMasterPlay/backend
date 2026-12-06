package com.resourcemagnate.app;

import com.resourcemagnate.app.economy.model.LedgerOperationType;
import com.resourcemagnate.app.economy.repository.LedgerRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Real PostgreSQL constraints and V18 -> V19 upgrade in disposable schemas. */
@SpringBootTest
class CityMigrationIntegrationTest {
    @Autowired private DataSource dataSource;
    @Autowired private LedgerRepository ledgerRepository;

    @FunctionalInterface
    private interface Scenario {
        void run(JdbcTemplate jdbc, UUID userId) throws Exception;
    }

    private void migratedDatabase(Scenario scenario) throws Exception {
        String schema = "city_test_" + UUID.randomUUID().toString().replace("-", "");
        var root = new JdbcTemplate(dataSource);
        root.execute("CREATE SCHEMA " + schema);
        try {
            Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema)
                    .locations("classpath:db/migration").target("18").load().migrate();
            try (Connection connection = dataSource.getConnection()) {
                String previousSchema = connection.getSchema();
                try {
                    connection.setSchema(schema);
                    var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
                    UUID userId = UUID.randomUUID();
                    jdbc.update("INSERT INTO users (id) VALUES (?)", userId);
                    jdbc.update("""
                            INSERT INTO player_progress (user_id, credits, diamonds)
                            VALUES (?, 229500000, 95)
                            """, userId);
                    jdbc.update("""
                            INSERT INTO ledger (id, user_id, operation_type, amount, balance_after)
                            VALUES (?, ?, 'DEPOSIT', 100, 100)
                            """, UUID.randomUUID(), userId);
                    var latest = Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema)
                            .locations("classpath:db/migration").load();
                    latest.migrate();
                    latest.validate();
                    scenario.run(jdbc, userId);
                } finally {
                    connection.setSchema(previousSchema);
                }
            }
        } finally {
            root.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }

    private void building(JdbcTemplate jdbc, UUID userId, String code, String cursor) {
        jdbc.update("""
                INSERT INTO city_buildings (user_id, building_code, built_at, last_collected_at)
                VALUES (?, ?, '2026-12-06T00:00:00Z', ?::timestamptz)
                """, userId, code, cursor);
    }

    private void request(JdbcTemplate jdbc, UUID id, UUID userId, UUID key, String code,
                         long credits, long diamonds, String status, String response) {
        jdbc.update("""
                INSERT INTO city_build_requests
                    (id, user_id, idempotency_key, building_code, credits_cost,
                     diamonds_cost, status, response_json)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                """, id, userId, key, code, credits, diamonds, status, response);
    }

    @Test
    void migrationPreservesBalancesAndAuditWithoutGrantingBuildingsOrTools() throws Exception {
        migratedDatabase((jdbc, userId) -> {
            assertEquals(229_500_000L, jdbc.queryForObject(
                    "SELECT credits FROM player_progress WHERE user_id = ?", Long.class, userId));
            assertEquals(95L, jdbc.queryForObject(
                    "SELECT diamonds FROM player_progress WHERE user_id = ?", Long.class, userId));
            assertEquals(100L, jdbc.queryForObject("SELECT SUM(amount) FROM ledger", Long.class));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM city_buildings", Integer.class));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM city_build_requests", Integer.class));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM inventory_tools", Integer.class));
            assertEquals(2.0, jdbc.queryForObject(
                    "SELECT power_multiplier FROM tools WHERE code = 'city_pickaxe'", Double.class));
        });
    }

    @Test
    void buildingsAcceptExactlySevenCodesAndEnforceUniqueOwnershipAndCursors() throws Exception {
        migratedDatabase((jdbc, userId) -> {
            for (String code : new String[]{"gray_house", "blue_house", "tavern", "mill"}) {
                building(jdbc, userId, code, "2026-12-06T00:00:00Z");
            }
            for (String code : new String[]{"forge", "chapel", "castle"}) {
                building(jdbc, userId, code, null);
            }
            assertEquals(7, jdbc.queryForObject("SELECT COUNT(*) FROM city_buildings", Integer.class));
            assertThrows(DataIntegrityViolationException.class,
                    () -> building(jdbc, userId, "castle", null));
            assertThrows(DataIntegrityViolationException.class,
                    () -> building(jdbc, userId, "unknown", null));
            assertThrows(DataIntegrityViolationException.class,
                    () -> building(jdbc, UUID.randomUUID(), "castle", null));
            assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("""
                    UPDATE city_buildings SET last_collected_at = NULL WHERE building_code = 'tavern'
                    """));
            assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("""
                    UPDATE city_buildings SET last_collected_at = built_at - INTERVAL '1 second'
                    WHERE building_code = 'gray_house'
                    """));
            assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("""
                    UPDATE city_buildings SET last_collected_at = built_at WHERE building_code = 'forge'
                    """));
        });
    }

    @Test
    void requestReservationIsUniqueAndCompletedRepliesMustBeJsonObjects() throws Exception {
        migratedDatabase((jdbc, userId) -> {
            UUID id = UUID.randomUUID();
            UUID key = UUID.randomUUID();
            request(jdbc, id, userId, key, "tavern", 10_000_000, 5, "PROCESSING", null);
            assertEquals(0, jdbc.update("""
                    INSERT INTO city_build_requests
                    (id, user_id, idempotency_key, building_code, credits_cost, diamonds_cost)
                    VALUES (?, ?, ?, 'tavern', 10000000, 5)
                    ON CONFLICT (idempotency_key) DO NOTHING
                    """, UUID.randomUUID(), userId, key));
            jdbc.update("""
                    UPDATE city_build_requests SET status = 'COMPLETED',
                    response_json = '{"balance":{"credits":100,"diamonds":2}}' WHERE id = ?
                    """, id);
            assertEquals(2L, jdbc.queryForObject("""
                    SELECT (response_json#>>'{balance,diamonds}')::bigint
                    FROM city_build_requests WHERE id = ?
                    """, Long.class, id));
            assertThrows(DataIntegrityViolationException.class, () -> request(jdbc, UUID.randomUUID(),
                    userId, key, "castle", 1, 1, "PROCESSING", null));
            // The unique key is global, including across different players.
            UUID other = UUID.randomUUID();
            jdbc.update("INSERT INTO users (id) VALUES (?)", other);
            assertThrows(DataIntegrityViolationException.class, () -> request(jdbc, UUID.randomUUID(),
                    other, key, "castle", 1, 1, "PROCESSING", null));
            for (String response : new String[]{null, "null", "[]", "1", "\"text\""}) {
                assertThrows(DataIntegrityViolationException.class, () -> request(jdbc, UUID.randomUUID(),
                        userId, UUID.randomUUID(), "forge", 20_000_000, 10, "COMPLETED", response));
            }
            assertThrows(DataIntegrityViolationException.class, () -> request(jdbc, UUID.randomUUID(),
                    userId, UUID.randomUUID(), "castle", 1, 1, "PROCESSING", "{}"));
            assertThrows(DataIntegrityViolationException.class, () -> request(jdbc, UUID.randomUUID(),
                    userId, UUID.randomUUID(), "castle", 1, 1, "INVALID", null));
        });
    }

    @Test
    void invalidPricesCodesAndMissingUsersCannotCreateBuildRequests() throws Exception {
        migratedDatabase((jdbc, userId) -> {
            assertThrows(DataIntegrityViolationException.class, () -> request(jdbc, UUID.randomUUID(),
                    userId, UUID.randomUUID(), "castle", -1, 1, "PROCESSING", null));
            assertThrows(DataIntegrityViolationException.class, () -> request(jdbc, UUID.randomUUID(),
                    userId, UUID.randomUUID(), "castle", 1, -1, "PROCESSING", null));
            assertThrows(DataIntegrityViolationException.class, () -> request(jdbc, UUID.randomUUID(),
                    userId, UUID.randomUUID(), "unknown", 1, 1, "PROCESSING", null));
            assertThrows(DataIntegrityViolationException.class, () -> request(jdbc, UUID.randomUUID(),
                    UUID.randomUUID(), UUID.randomUUID(), "castle", 1, 1, "PROCESSING", null));
        });
    }

    private void ledger(JdbcTemplate jdbc, UUID id, UUID userId, String type, UUID operation) {
        jdbc.update("""
                INSERT INTO ledger (id, user_id, operation_type, amount, diamond_amount,
                                    balance_after, diamonds_balance_after, city_operation_id)
                VALUES (?, ?, ?, -100, -5, 1000, 90, ?)
                """, id, userId, type, operation);
    }

    @Test
    void cityAuditUsesIndependentOperationIdsAndNeverReusesPurchaseForeignKeys() throws Exception {
        migratedDatabase((jdbc, userId) -> {
            UUID operation = UUID.randomUUID();
            ledger(jdbc, UUID.randomUUID(), userId, "CITY_BUILD", operation);
            ledger(jdbc, UUID.randomUUID(), userId, "CITY_INCOME", UUID.randomUUID());
            assertEquals(2, jdbc.queryForObject(
                    "SELECT COUNT(*) FROM ledger WHERE city_operation_id IS NOT NULL", Integer.class));
            assertThrows(DataIntegrityViolationException.class,
                    () -> ledger(jdbc, UUID.randomUUID(), userId, "CITY_BUILD", null));
            assertThrows(DataIntegrityViolationException.class,
                    () -> ledger(jdbc, UUID.randomUUID(), userId, "CITY_INCOME", null));
            assertThrows(DataIntegrityViolationException.class,
                    () -> ledger(jdbc, UUID.randomUUID(), userId, "DEPOSIT", operation));
            assertThrows(DataIntegrityViolationException.class,
                    () -> ledger(jdbc, UUID.randomUUID(), userId, "UNKNOWN", null));
            assertTrue(jdbc.queryForObject(
                    "SELECT bool_and(purchase_id IS NULL) FROM ledger", Boolean.class));
        });
    }

    @Test
    void userDeletionCascadesCityStateAndRequests() throws Exception {
        migratedDatabase((jdbc, userId) -> {
            building(jdbc, userId, "gray_house", "2026-12-06T00:00:00Z");
            request(jdbc, UUID.randomUUID(), userId, UUID.randomUUID(),
                    "gray_house", 1_500_000, 0, "COMPLETED", "{}");
            jdbc.update("DELETE FROM users WHERE id = ?", userId);
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM city_buildings", Integer.class));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM city_build_requests", Integer.class));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM ledger", Integer.class));
        });
    }

    @Test
    void jpaCanReadCityLedgerTypeAndCorrelationId() {
        var jdbc = new JdbcTemplate(dataSource);
        UUID userId = UUID.randomUUID();
        UUID entryId = UUID.randomUUID();
        UUID operation = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id) VALUES (?)", userId);
        try {
            ledger(jdbc, entryId, userId, "CITY_BUILD", operation);
            var entry = ledgerRepository.findById(entryId).orElseThrow();
            assertEquals(LedgerOperationType.CITY_BUILD, entry.getOperationType());
            assertEquals(operation, entry.getCityOperationId());
        } finally {
            jdbc.update("DELETE FROM users WHERE id = ?", userId);
        }
    }
}
