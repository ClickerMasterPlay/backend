package com.resourcemagnate.app.city.dto;

import com.resourcemagnate.app.economy.dto.BalanceResponse;

import java.time.Instant;
import java.util.UUID;

public record CityCollectionResponse(
        UUID operationId,
        long collectedCredits,
        long collectedDiamonds,
        BalanceResponse balance,
        Instant collectedAt,
        CityResponse city
) {}
