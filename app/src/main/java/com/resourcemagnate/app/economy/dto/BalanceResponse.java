package com.resourcemagnate.app.economy.dto;

import java.math.BigDecimal;
import com.resourcemagnate.app.economy.Credits;

public record BalanceResponse(
        BigDecimal credits,
        long diamonds
) {
    public BalanceResponse { credits = Credits.normalize(credits); }
    public BalanceResponse(long credits, long diamonds) { this(BigDecimal.valueOf(credits), diamonds); }
}
