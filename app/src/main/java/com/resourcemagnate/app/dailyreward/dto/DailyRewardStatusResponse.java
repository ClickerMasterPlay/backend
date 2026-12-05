package com.resourcemagnate.app.dailyreward.dto;

import java.time.Instant;
import java.time.LocalDate;
import com.resourcemagnate.app.economy.dto.BalanceResponse;

public record DailyRewardStatusResponse(
        boolean available,
        int cycleDay,
        BalanceResponse reward,
        LocalDate serverDate,
        Instant nextResetAt
) {
}
