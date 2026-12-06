package com.resourcemagnate.app.dailyreward.dto;

import java.time.Instant;
import java.time.LocalDate;
import com.resourcemagnate.app.economy.dto.WholeCurrencyAmounts;

public record DailyRewardStatusResponse(
        boolean available,
        int cycleDay,
        WholeCurrencyAmounts reward,
        LocalDate serverDate,
        Instant nextResetAt
) {
}
