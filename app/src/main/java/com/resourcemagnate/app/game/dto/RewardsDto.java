package com.resourcemagnate.app.game.dto;

import java.math.BigDecimal;
import com.resourcemagnate.app.economy.Credits;

public record RewardsDto(
        BigDecimal credits,
        long diamonds
) {
    public RewardsDto { credits = Credits.normalize(credits); }
    public RewardsDto(long credits, long diamonds) { this(BigDecimal.valueOf(credits), diamonds); }
}
