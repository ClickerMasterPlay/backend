package com.resourcemagnate.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.resourcemagnate.app.auth.AuthService;
import com.resourcemagnate.app.city.*;
import com.resourcemagnate.app.city.dto.CityBuildingStatus;
import com.resourcemagnate.app.city.model.*;
import com.resourcemagnate.app.city.repository.*;
import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.economy.EconomyService;
import com.resourcemagnate.app.economy.dto.BalanceResponse;
import com.resourcemagnate.app.progress.PlayerProgressRepository;
import com.resourcemagnate.app.user.UserRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static com.resourcemagnate.app.city.CityBuildingCode.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class CityModulePersistenceIntegrationTest {
    @Autowired private AuthService auth;
    @Autowired private UserRepository users;
    @Autowired private PlayerProgressRepository players;
    @Autowired private CityBuildingRepository buildings;
    @Autowired private CityBuildRequestRepository requests;
    @Autowired private CityCatalogService catalog;
    @Autowired private CityEffectService effects;
    @Autowired private EconomyService economy;
    @Autowired private EntityManager entityManager;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    private final Instant now = Instant.parse("2026-12-06T12:00:00Z");
    private UUID userId;
    private CityService service;

    @BeforeEach
    void setUp() {
        userId = auth.createGuest().getUserId();
        service = new CityService(users, players, buildings, catalog, effects, economy,
                Clock.fixed(now, ZoneOffset.UTC));
    }

    private void balance(long credits, long diamonds) {
        var player = players.findByUserId(userId).orElseThrow();
        player.setCredits(credits);
        player.setDiamonds(diamonds);
        players.saveAndFlush(player);
    }

    private void built(CityBuildingCode code, Instant start) {
        var building = new CityBuilding();
        building.setUserId(userId);
        building.setBuildingCode(code.code());
        building.setBuiltAt(start);
        building.setLastCollectedAt(catalog.get(code).producesIncome() ? start : null);
        buildings.saveAndFlush(building);
    }

    @Test
    void emptyCityHasOneAvailableBuildingAndReadDoesNotCreateRows() {
        var response = service.getCity(userId);
        assertEquals(7, response.buildings().size());
        assertEquals(0, response.builtCount());
        assertEquals(GRAY_HOUSE, response.nextBuildingCode());
        assertFalse(response.completed());
        assertEquals(new BalanceResponse(0, 0), response.balance());
        assertEquals(new BalanceResponse(0, 0), response.collectable());
        assertEquals(CityBuildingStatus.AVAILABLE, response.buildings().getFirst().status());
        assertFalse(response.buildings().getFirst().canBuild());
        assertEquals(new BalanceResponse(1_500_000, 0), response.buildings().getFirst().missing());
        response.buildings().subList(1, 7).forEach(item -> {
            assertEquals(CityBuildingStatus.LOCKED, item.status());
            assertFalse(item.canBuild());
            assertNull(item.builtAt());
            assertNull(item.lastCollectedAt());
        });
        assertEquals(response, service.getCity(userId));
        assertTrue(buildings.findAllByUserId(userId).isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> response.buildings().clear());
    }

    @Test
    void affordableNextBuildingDoesNotUnlockAllOtherBuildings() {
        balance(Long.MAX_VALUE, Long.MAX_VALUE);
        var response = service.getCity(userId);
        assertTrue(response.buildings().getFirst().canBuild());
        assertEquals(1, response.buildings().stream().filter(b -> b.canBuild()).count());
        assertTrue(response.buildings().stream().allMatch(b -> b.missing().equals(new BalanceResponse(0, 0))));
        assertEquals(new BalanceResponse(Long.MAX_VALUE, Long.MAX_VALUE), response.balance());
    }

    @Test
    void persistedBuildingsUnlockOnlyNextAndShowBothCurrencyShortages() {
        built(GRAY_HOUSE, now.minusSeconds(1));
        built(BLUE_HOUSE, now.minusSeconds(1));
        balance(9_000_000, 4);
        entityManager.clear();
        var response = service.getCity(userId);
        assertEquals(2, response.builtCount());
        assertEquals(TAVERN, response.nextBuildingCode());
        assertEquals(CityBuildingStatus.BUILT, response.buildings().getFirst().status());
        assertEquals(new BalanceResponse(0, 0), response.buildings().getFirst().missing());
        assertEquals(CityBuildingStatus.AVAILABLE, response.buildings().get(2).status());
        assertEquals(new BalanceResponse(1_000_000, 1), response.buildings().get(2).missing());
        assertFalse(response.buildings().get(2).canBuild());
        assertEquals(new BalanceResponse(15, 0), response.collectable());
        assertEquals(54_000, response.production().creditsPerHour());
        assertEquals(0, response.production().diamondsPerDay());
        assertEquals(2, buildings.findAllByUserIdForUpdate(userId).size());
    }

    @Test
    void fullCityPreviewIsCappedWithoutChangingWalletCursorsPowerInventoryOrAudit() {
        Instant start = now.minus(Duration.ofHours(72));
        for (var definition : catalog.getBuildings()) built(definition.code(), start);
        balance(229_500_000, 95);
        var player = players.findByUserId(userId).orElseThrow();
        player.setClickPower(7.5);
        players.saveAndFlush(player);
        entityManager.clear();
        var response = service.getCity(userId);
        assertTrue(response.completed());
        assertNull(response.nextBuildingCode());
        assertEquals(7, response.builtCount());
        assertEquals(new BalanceResponse(1_296_000, 3), response.collectable());
        assertEquals(54_000, response.production().creditsPerHour());
        assertEquals(3, response.production().diamondsPerDay());
        assertEquals(10, response.effects().clickDamageBonusPercent());
        assertTrue(response.buildings().stream().allMatch(b -> b.status() == CityBuildingStatus.BUILT));
        assertTrue(response.buildings().stream().noneMatch(b -> b.canBuild()));
        assertEquals(response, service.getCity(userId));
        entityManager.flush();
        entityManager.clear();
        assertEquals(new BalanceResponse(229_500_000, 95), economy.getBalance(userId));
        assertEquals(7.5, players.findByUserId(userId).orElseThrow().getClickPower());
        for (var building : buildings.findAllByUserId(userId)) {
            assertEquals(start, building.getBuiltAt());
            assertEquals(catalog.get(building.getBuildingCode()).producesIncome() ? start : null,
                    building.getLastCollectedAt());
        }
        for (String table : new String[]{"inventory_tools", "ledger", "city_build_requests"}) {
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE user_id = ?",
                    Integer.class, userId));
        }
    }

    @Test
    void repositoryReservesKeyAndRoundTripsCompletedJsonInSameTransaction() {
        UUID id = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        assertEquals(1, requests.reserve(id, userId, key, "tavern", 10_000_000, 5));
        UUID other = auth.createGuest().getUserId();
        assertEquals(0, requests.reserve(UUID.randomUUID(), other, key, "castle", 100_000_000, 40));
        entityManager.clear();
        var reserved = requests.findByIdempotencyKey(key).orElseThrow();
        assertEquals(id, reserved.getId());
        assertEquals(userId, reserved.getUserId());
        assertEquals(CityBuildRequestStatus.PROCESSING, reserved.getStatus());
        assertNull(reserved.getResponseJson());
        assertNotNull(reserved.getCreatedAt());
        assertEquals(10_000_000L, reserved.getCreditsCost());
        assertEquals(5L, reserved.getDiamondsCost());
        reserved.setStatus(CityBuildRequestStatus.COMPLETED);
        reserved.setResponseJson(mapper.createObjectNode().put("buildingCode", "tavern"));
        requests.saveAndFlush(reserved);
        entityManager.clear();
        var completed = requests.findById(id).orElseThrow();
        assertEquals(CityBuildRequestStatus.COMPLETED, completed.getStatus());
        assertEquals("tavern", completed.getResponseJson().path("buildingCode").asText());
    }

    @Test
    void persistedProducerCursorUsesCompositeIdentityAndIsIsolatedByUser() {
        built(GRAY_HOUSE, now.minusSeconds(1));
        UUID other = auth.createGuest().getUserId();
        var building = new CityBuilding();
        building.setUserId(other);
        building.setBuildingCode("gray_house");
        building.setBuiltAt(now);
        building.setLastCollectedAt(now);
        buildings.saveAndFlush(building);
        entityManager.clear();
        var ours = buildings.findById(new CityBuildingId(userId, "gray_house")).orElseThrow();
        assertEquals(now.minusSeconds(1), ours.getLastCollectedAt());
        assertEquals(1, buildings.findAllByUserId(userId).size());
        assertEquals(now, buildings.findById(new CityBuildingId(other, "gray_house"))
                .orElseThrow().getLastCollectedAt());
    }

    @Test
    void missingOrUnauthenticatedPlayerFailsExplicitly() {
        assertEquals("UNAUTHORIZED", assertThrows(BusinessException.class,
                () -> service.getCity(null)).getErrorCode());
        assertEquals("USER_NOT_FOUND", assertThrows(BusinessException.class,
                () -> service.getCity(UUID.randomUUID())).getErrorCode());
        players.deleteById(userId);
        players.flush();
        assertEquals("PROGRESS_NOT_FOUND", assertThrows(BusinessException.class,
                () -> service.getCity(userId)).getErrorCode());
    }
}
