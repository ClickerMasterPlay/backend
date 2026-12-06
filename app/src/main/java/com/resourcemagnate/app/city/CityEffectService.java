package com.resourcemagnate.app.city;

import com.resourcemagnate.app.city.dto.CityEffectsResponse;
import com.resourcemagnate.app.city.dto.CityProductionResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Set;

@Service
@RequiredArgsConstructor
public class CityEffectService {
    private final CityCatalogService catalog;

    /** Derive city effects from persisted buildings; never mutate base click power or inventory. */
    public Summary summarize(Set<CityBuildingCode> built) {
        long creditsPerHour = 0;
        int diamondsPerDay = 0;
        int clickBonus = 0;
        boolean completed = false;
        for (CityBuildingDefinition building : catalog.getBuildings()) {
            if (!built.contains(building.code())) continue;
            switch (building.effect()) {
                case CityBuildingEffect.CreditIncome effect ->
                        creditsPerHour = Math.addExact(creditsPerHour, effect.creditsPerHour());
                case CityBuildingEffect.DiamondIncome effect ->
                        diamondsPerDay = Math.addExact(diamondsPerDay, effect.diamondsPerDay());
                case CityBuildingEffect.ClickBonus effect ->
                        clickBonus = Math.addExact(clickBonus, effect.clickDamageBonusPercent());
                case CityBuildingEffect.Completion ignored -> completed = true;
                case CityBuildingEffect.ToolGrant ignored -> { /* Granted only by future build command. */ }
            }
        }
        return new Summary(new CityProductionResponse(creditsPerHour, diamondsPerDay),
                new CityEffectsResponse(clickBonus), completed);
    }

    public record Summary(CityProductionResponse production, CityEffectsResponse effects, boolean completed) {}
}
