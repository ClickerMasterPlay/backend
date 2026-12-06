package com.resourcemagnate.app.city.dto;

import com.resourcemagnate.app.city.CityBuildingCode;
import com.resourcemagnate.app.economy.dto.BalanceResponse;
import com.resourcemagnate.app.economy.dto.WholeCurrencyAmounts;

import java.time.Instant;
import java.util.UUID;

public record CityBuildResponse(
        UUID operationId,
        CityBuildingCode buildingCode,
        Instant builtAt,
        WholeCurrencyAmounts spent,
        String grantedToolCode,
        BalanceResponse balance,
        CityResponse city
) {}
