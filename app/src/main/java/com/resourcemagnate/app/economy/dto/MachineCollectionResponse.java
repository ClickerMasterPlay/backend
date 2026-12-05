package com.resourcemagnate.app.economy.dto;

import java.time.Instant;

public record MachineCollectionResponse(
        long collectedCredits,
        long collectedDiamonds,
        BalanceResponse balance,
        Instant collectedAt
) {
}
