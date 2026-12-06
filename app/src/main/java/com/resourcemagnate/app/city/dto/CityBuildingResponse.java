package com.resourcemagnate.app.city.dto;

import com.resourcemagnate.app.city.CityBuildingCode;
import com.resourcemagnate.app.city.CityBuildingEffect;
import com.resourcemagnate.app.economy.dto.BalanceResponse;
import com.resourcemagnate.app.economy.dto.WholeCurrencyAmounts;

import java.time.Instant;

public record CityBuildingResponse(
        CityBuildingCode code,
        int order,
        CityBuildingCode prerequisiteCode,
        CityBuildingStatus status,
        WholeCurrencyAmounts cost,
        CityBuildingEffect effect,
        Instant builtAt,
        Instant lastCollectedAt,
        boolean canBuild,
        BalanceResponse missing
) {}
