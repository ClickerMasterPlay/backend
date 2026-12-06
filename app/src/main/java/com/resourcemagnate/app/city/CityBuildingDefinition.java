package com.resourcemagnate.app.city;

import com.resourcemagnate.app.economy.dto.WholeCurrencyAmounts;

import java.util.Objects;

public record CityBuildingDefinition(
        CityBuildingCode code,
        int order,
        CityBuildingCode prerequisiteCode,
        WholeCurrencyAmounts cost,
        CityBuildingEffect effect
) {
    public CityBuildingDefinition {
        Objects.requireNonNull(code, "Building code is required");
        Objects.requireNonNull(cost, "Cost is required");
        Objects.requireNonNull(effect, "Effect is required");
        if (order < 1 || cost.credits() < 0 || cost.diamonds() < 0
                || code == prerequisiteCode) {
            throw new IllegalArgumentException("Invalid city building definition");
        }
    }

    public boolean producesIncome() {
        return effect instanceof CityBuildingEffect.CreditIncome
                || effect instanceof CityBuildingEffect.DiamondIncome;
    }
}
