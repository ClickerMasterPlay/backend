package com.resourcemagnate.app.city;

import com.resourcemagnate.app.economy.dto.WholeCurrencyAmounts;

import java.time.Duration;
import java.time.Instant;

/** Pure preview calculation. No balances or persisted cursors are changed. */
public final class CityProductionCalculator {
    public static final Duration MAX_OFFLINE_WINDOW = Duration.ofHours(24);
    private static final long NANOS_PER_HOUR = Duration.ofHours(1).toNanos();
    private static final long NANOS_PER_DAY = MAX_OFFLINE_WINDOW.toNanos();

    private CityProductionCalculator() {}

    public static Accrual calculate(CityBuildingEffect effect, Instant lastCollectedAt, Instant now) {
        if (lastCollectedAt == null || now == null) {
            throw new IllegalArgumentException("Collection timestamps are required");
        }
        boolean credits;
        long interval;
        if (effect instanceof CityBuildingEffect.CreditIncome income) {
            interval = exactInterval(NANOS_PER_HOUR, income.creditsPerHour());
            credits = true;
        } else if (effect instanceof CityBuildingEffect.DiamondIncome income) {
            interval = exactInterval(NANOS_PER_DAY, income.diamondsPerDay());
            credits = false;
        } else {
            throw new IllegalArgumentException("Building does not produce income");
        }
        if (!now.isAfter(lastCollectedAt)) {
            return new Accrual(new WholeCurrencyAmounts(0, 0), lastCollectedAt);
        }
        Instant windowStart = now.minus(MAX_OFFLINE_WINDOW);
        Instant start = lastCollectedAt.isBefore(windowStart) ? windowStart : lastCollectedAt;
        long amount = Duration.between(start, now).toNanos() / interval;
        Instant through = start.plusNanos(Math.multiplyExact(amount, interval));
        return new Accrual(new WholeCurrencyAmounts(credits ? amount : 0, credits ? 0 : amount), through);
    }

    private static long exactInterval(long windowNanos, long rate) {
        if (rate <= 0 || rate > windowNanos || windowNanos % rate != 0) {
            throw new IllegalArgumentException("Production rate must have an exact nanosecond interval");
        }
        return windowNanos / rate;
    }

    public record Accrual(WholeCurrencyAmounts amount, Instant collectedThrough) {}
}
