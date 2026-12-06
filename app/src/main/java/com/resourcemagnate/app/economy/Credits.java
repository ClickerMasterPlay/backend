package com.resourcemagnate.app.economy;

import java.math.BigDecimal;

/** Decimal arithmetic for credits. No fixed scale or rounding of earned currency. */
public final class Credits {
    public static final BigDecimal MAX_BALANCE = BigDecimal.valueOf(Long.MAX_VALUE);

    private Credits() {}

    public static BigDecimal normalize(BigDecimal value) {
        if (value == null) throw new IllegalStateException("Credits must not be null");
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }

    public static BigDecimal balance(BigDecimal value) {
        value = normalize(value);
        if (value.signum() < 0 || value.compareTo(MAX_BALANCE) > 0) {
            throw new IllegalStateException("Invalid credits balance or credits balance overflow");
        }
        return value;
    }
}
