package com.resourcemagnate.app.dailyreward.dto;

import com.resourcemagnate.app.economy.dto.BalanceResponse;
import java.time.Instant;

public record DailyRewardClaimResponse(
        int cycleDay,
        int nextCycleDay,
        Instant nextAvailableAt,
        long grantedCredits,
        long grantedDiamonds,
        BalanceResponse balance
) {
}
