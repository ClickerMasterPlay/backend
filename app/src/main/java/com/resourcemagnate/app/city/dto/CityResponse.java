package com.resourcemagnate.app.city.dto;

import com.resourcemagnate.app.city.CityBuildingCode;
import com.resourcemagnate.app.economy.dto.BalanceResponse;

import java.time.Instant;
import java.util.List;

public record CityResponse(
        Instant serverTime,
        boolean completed,
        int builtCount,
        CityBuildingCode nextBuildingCode,
        BalanceResponse balance,
        CityProductionResponse production,
        BalanceResponse collectable,
        CityEffectsResponse effects,
        List<CityBuildingResponse> buildings
) {
    public CityResponse {
        buildings = List.copyOf(buildings);
    }
}
