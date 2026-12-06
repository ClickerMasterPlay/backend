package com.resourcemagnate.app.city;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.resourcemagnate.app.city.dto.CityBuildResponse;
import com.resourcemagnate.app.city.dto.CityCollectionResponse;
import com.resourcemagnate.app.city.model.CityBuildRequest;
import com.resourcemagnate.app.city.model.CityBuildRequestStatus;
import com.resourcemagnate.app.city.model.CityBuilding;
import com.resourcemagnate.app.city.repository.CityBuildRequestRepository;
import com.resourcemagnate.app.city.repository.CityBuildingRepository;
import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.economy.EconomyService;
import com.resourcemagnate.app.economy.dto.BalanceResponse;
import com.resourcemagnate.app.economy.model.InventoryTool;
import com.resourcemagnate.app.economy.model.LedgerOperationType;
import com.resourcemagnate.app.economy.repository.InventoryToolRepository;
import com.resourcemagnate.app.progress.PlayerProgress;
import com.resourcemagnate.app.progress.PlayerProgressRepository;
import com.resourcemagnate.app.user.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class CityCommandService {
    private final UserRepository users;
    private final PlayerProgressRepository players;
    private final CityBuildingRepository buildings;
    private final CityBuildRequestRepository requests;
    private final InventoryToolRepository tools;
    private final CityCatalogService catalog;
    private final CityService city;
    private final EconomyService economy;
    private final ObjectMapper mapper;
    private final Clock clock;

    @Transactional
    public CityBuildResponse build(UUID userId, String code, UUID key) {
        requireUser(userId);
        if (key == null) throw new BusinessException("VALIDATION_ERROR", "Idempotency-Key is required");
        var existing = requests.findByIdempotencyKey(key);
        if (existing.isPresent()) return replay(existing.get(), userId, code);
        CityBuildingDefinition definition = catalog.get(code);
        // All city mutations, clicks and machine collection lock the player first.
        PlayerProgress player = lockedPlayer(userId);
        existing = requests.findByIdempotencyKey(key);
        if (existing.isPresent()) return replay(existing.get(), userId, code);
        UUID operationId = UUID.randomUUID();
        if (requests.reserve(operationId, userId, key, code,
                definition.cost().credits(), definition.cost().diamonds()) == 0) {
            // A different player may have reserved this globally unique key.
            return replay(requests.findByIdempotencyKey(key).orElseThrow(
                    () -> new BusinessException("CITY_BUILD_IN_PROGRESS", "City build is in progress")),
                    userId, code);
        }
        var persisted = new ArrayList<>(buildings.findAllByUserIdForUpdate(userId));
        if (persisted.stream().anyMatch(b -> b.getBuildingCode().equals(code))) {
            throw new BusinessException("CITY_BUILDING_ALREADY_BUILT", "City building is already built");
        }
        CityBuildingDefinition next = catalog.getBuildings().stream().filter(d ->
                persisted.stream().noneMatch(b -> b.getBuildingCode().equals(d.code().code())))
                .findFirst().orElseThrow(() -> new IllegalStateException("City is already complete"));
        if (next.code() != definition.code()) {
            throw new BusinessException("CITY_BUILDING_LOCKED", "Build the previous city buildings first");
        }
        economy.debitCredits(player, definition.cost().credits());
        economy.debitDiamonds(player, definition.cost().diamonds());
        players.saveAndFlush(player);
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var building = new CityBuilding();
        building.setUserId(userId);
        building.setBuildingCode(code);
        building.setBuiltAt(now);
        building.setLastCollectedAt(definition.producesIncome() ? now : null);
        buildings.saveAndFlush(building);
        persisted.add(building);
        String grantedTool = null;
        if (definition.effect() instanceof CityBuildingEffect.ToolGrant grant) {
            grantedTool = grant.toolCode();
            if (!tools.existsByUserIdAndToolCode(userId, grantedTool)) {
                var tool = new InventoryTool();
                tool.setUserId(userId);
                tool.setToolCode(grantedTool);
                tools.saveAndFlush(tool);
            }
        }
        BalanceResponse balance = economy.toBalance(player);
        audit(userId, LedgerOperationType.CITY_BUILD, -definition.cost().credits(),
                -definition.cost().diamonds(), code, operationId, balance);
        var response = new CityBuildResponse(operationId, definition.code(), now, definition.cost(),
                grantedTool, balance, city.describe(balance, persisted, now));
        CityBuildRequest saved = requests.findById(operationId).orElseThrow();
        saved.setStatus(CityBuildRequestStatus.COMPLETED);
        try {
            // JSON numbers read as doubles can lose Instant nanoseconds at epoch scale.
            // Keep timestamps as ISO strings so replay preserves the original response.
            saved.setResponseJson(mapper.readTree(mapper.writer()
                    .without(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).writeValueAsString(response)));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot save city build response", ex);
        }
        requests.saveAndFlush(saved);
        return response;
    }

    @Transactional
    public CityCollectionResponse collect(UUID userId) {
        requireUser(userId);
        PlayerProgress player = lockedPlayer(userId);
        List<CityBuilding> persisted = buildings.findAllByUserIdForUpdate(userId);
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var accruals = new ArrayList<Production>();
        long credits = 0;
        long diamonds = 0;
        for (CityBuilding building : persisted) {
            var definition = catalog.get(building.getBuildingCode());
            if (!definition.producesIncome()) continue;
            var accrual = CityProductionCalculator.calculate(
                    definition.effect(), building.getLastCollectedAt(), now);
            credits = Math.addExact(credits, accrual.amount().credits());
            diamonds = Math.addExact(diamonds, accrual.amount().diamonds());
            accruals.add(new Production(building, accrual));
        }
        economy.creditCredits(player, credits);
        economy.creditDiamonds(player, diamonds);
        if (credits != 0 || diamonds != 0) players.saveAndFlush(player);
        UUID operationId = UUID.randomUUID();
        BalanceResponse balance = economy.toBalance(player);
        for (Production production : accruals) {
            production.building().setLastCollectedAt(production.accrual().collectedThrough());
            var amount = production.accrual().amount();
            audit(userId, LedgerOperationType.CITY_INCOME, amount.credits(), amount.diamonds(),
                    production.building().getBuildingCode(), operationId, balance);
        }
        // Also persist a clipped cursor with zero payout, without discarding fractional time.
        buildings.saveAllAndFlush(persisted);
        return new CityCollectionResponse(operationId, credits, diamonds, balance, now,
                city.describe(balance, persisted, now));
    }

    private void audit(UUID userId, LedgerOperationType type, long credits, long diamonds,
                       String code, UUID operationId, BalanceResponse balance) {
        if (credits != 0) economy.recordCityOperation(userId, type, credits, 0, code, operationId, balance);
        if (diamonds != 0) economy.recordCityOperation(userId, type, 0, diamonds, code, operationId, balance);
    }

    private CityBuildResponse replay(CityBuildRequest saved, UUID userId, String code) {
        if (!saved.getUserId().equals(userId) || !saved.getBuildingCode().equals(code)) {
            throw new BusinessException("IDEMPOTENCY_KEY_REUSED", "Idempotency-Key belongs to another city build");
        }
        if (saved.getStatus() != CityBuildRequestStatus.COMPLETED) {
            throw new BusinessException("CITY_BUILD_IN_PROGRESS", "City build is in progress");
        }
        try {
            return mapper.treeToValue(saved.getResponseJson(), CityBuildResponse.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot read saved city build response", ex);
        }
    }

    private PlayerProgress lockedPlayer(UUID userId) {
        return players.findByUserIdForUpdate(userId).orElseThrow(
                () -> new BusinessException("PROGRESS_NOT_FOUND", "Player progress not found"));
    }

    private void requireUser(UUID userId) {
        if (userId == null) throw new BusinessException("UNAUTHORIZED", "Authentication is required");
        if (!users.existsById(userId)) throw new BusinessException("USER_NOT_FOUND", "User not found");
    }

    private record Production(CityBuilding building, CityProductionCalculator.Accrual accrual) {}
}
