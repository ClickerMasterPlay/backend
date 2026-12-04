package com.resourcemagnate.app.economy.dto;

import java.time.Instant;
import java.util.Map;

public record MachineCollectionResponse(
        Map<String, Long> collectedResources,
        Long collectedCredits,
        BalanceResponse balance,
        Instant collectedAt
) {
}