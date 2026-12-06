package com.resourcemagnate.app.city;

import com.resourcemagnate.app.city.dto.*;
import com.resourcemagnate.app.city.model.CityBuilding;
import com.resourcemagnate.app.city.repository.CityBuildingRepository;
import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.economy.EconomyService;
import com.resourcemagnate.app.economy.dto.BalanceResponse;
import com.resourcemagnate.app.progress.PlayerProgressRepository;
import com.resourcemagnate.app.user.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.UUID;
import java.math.BigDecimal;

@Service
@RequiredArgsConstructor
public class CityService {
    private final UserRepository users;
    private final PlayerProgressRepository players;
    private final CityBuildingRepository buildings;
    private final CityCatalogService catalog;
    private final CityEffectService effects;
    private final EconomyService economy;
    private final Clock clock;

    /** One consistent read snapshot; viewing the map never collects or grants anything. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public CityResponse getCity(UUID userId) {
        if (userId == null) throw new BusinessException("UNAUTHORIZED", "Authentication is required");
        if (!users.existsById(userId)) throw new BusinessException("USER_NOT_FOUND", "User not found");
        var player = players.findByUserId(userId).orElseThrow(
                () -> new BusinessException("PROGRESS_NOT_FOUND", "Player progress not found"));
        return describe(economy.toBalance(player), buildings.findAllByUserId(userId), clock.instant());
    }

    /** Build a response from an already consistent snapshot, including after a command. */
    public CityResponse describe(BalanceResponse balance, List<CityBuilding> persisted, Instant now) {
        var built = new EnumMap<CityBuildingCode, CityBuilding>(CityBuildingCode.class);
        for (CityBuilding building : persisted) {
            built.put(catalog.get(building.getBuildingCode()).code(), building);
        }
        CityBuildingCode next = catalog.getBuildings().stream()
                .map(CityBuildingDefinition::code).filter(code -> !built.containsKey(code))
                .findFirst().orElse(null);
        var items = new ArrayList<CityBuildingResponse>();
        long credits = 0;
        long diamonds = 0;
        for (CityBuildingDefinition definition : catalog.getBuildings()) {
            CityBuilding building = built.get(definition.code());
            CityBuildingStatus status = building != null ? CityBuildingStatus.BUILT
                    : definition.code() == next ? CityBuildingStatus.AVAILABLE : CityBuildingStatus.LOCKED;
            BalanceResponse missing = building != null ? new BalanceResponse(0, 0)
                    : new BalanceResponse(BigDecimal.valueOf(definition.cost().credits()).subtract(balance.credits()).max(BigDecimal.ZERO),
                    Math.max(0, definition.cost().diamonds() - balance.diamonds()));
            boolean canBuild = status == CityBuildingStatus.AVAILABLE
                    && missing.credits().signum() == 0 && missing.diamonds() == 0;
            items.add(new CityBuildingResponse(definition.code(), definition.order(),
                    definition.prerequisiteCode(), status, definition.cost(), definition.effect(),
                    building == null ? null : building.getBuiltAt(),
                    building == null ? null : building.getLastCollectedAt(), canBuild, missing));
            if (building != null && definition.producesIncome()) {
                var accrual = CityProductionCalculator.calculate(
                        definition.effect(), building.getLastCollectedAt(), now);
                credits = Math.addExact(credits, accrual.amount().credits());
                diamonds = Math.addExact(diamonds, accrual.amount().diamonds());
            }
        }
        var summary = effects.summarize(built.keySet());
        return new CityResponse(now, summary.completed(), built.size(), next, balance,
                summary.production(), new BalanceResponse(credits, diamonds), summary.effects(), items);
    }
}
