package com.resourcemagnate.app.challenge.dto;

import java.math.BigDecimal;

public record ChallengeStatsResponse(
        long clicks,
        BigDecimal earned,
        long spent,
        long buys,
        long level,
        double power
) {
}
