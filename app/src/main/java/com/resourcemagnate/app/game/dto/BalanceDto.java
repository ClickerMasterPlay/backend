package com.resourcemagnate.app.game.dto;

import java.math.BigDecimal;
import com.resourcemagnate.app.economy.Credits;

public record BalanceDto(
        BigDecimal credits,
        long diamonds
) {
    public BalanceDto { credits = Credits.normalize(credits); }
    public BalanceDto(long credits, long diamonds) { this(BigDecimal.valueOf(credits), diamonds); }
}
