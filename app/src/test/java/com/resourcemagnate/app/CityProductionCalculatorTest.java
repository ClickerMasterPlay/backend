package com.resourcemagnate.app;

import com.resourcemagnate.app.city.*;
import com.resourcemagnate.app.economy.dto.WholeCurrencyAmounts;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static com.resourcemagnate.app.city.CityBuildingCode.*;
import static org.junit.jupiter.api.Assertions.*;

class CityProductionCalculatorTest {
    private final CityCatalogService catalog = new CityCatalogService();
    private final Instant start = Instant.parse("2026-12-06T00:00:00Z");

    private CityProductionCalculator.Accrual at(CityBuildingCode code, Duration elapsed) {
        return CityProductionCalculator.calculate(catalog.get(code).effect(), start, start.plus(elapsed));
    }

    @Test
    void housesPayAtExactWholeCreditBoundaries() {
        assertEquals(new WholeCurrencyAmounts(5, 0), at(GRAY_HOUSE, Duration.ofSeconds(1)).amount());
        assertEquals(new WholeCurrencyAmounts(10, 0), at(BLUE_HOUSE, Duration.ofSeconds(1)).amount());
        assertEquals(0, at(GRAY_HOUSE, Duration.ofMillis(199)).amount().credits());
        assertEquals(1, at(GRAY_HOUSE, Duration.ofMillis(200)).amount().credits());
        assertEquals(0, at(BLUE_HOUSE, Duration.ofMillis(99)).amount().credits());
        assertEquals(1, at(BLUE_HOUSE, Duration.ofMillis(100)).amount().credits());
    }

    @Test
    void diamondBuildingsUseElapsedTimeNotCalendarDates() {
        assertEquals(new WholeCurrencyAmounts(0, 0), at(TAVERN, Duration.ofDays(1).minusSeconds(1)).amount());
        assertEquals(new WholeCurrencyAmounts(0, 1), at(TAVERN, Duration.ofDays(1)).amount());
        assertEquals(0, at(MILL, Duration.ofHours(12).minusNanos(1)).amount().diamonds());
        assertEquals(1, at(MILL, Duration.ofHours(12)).amount().diamonds());
        assertEquals(2, at(MILL, Duration.ofHours(24)).amount().diamonds());
        Instant late = start.plus(Duration.ofHours(23));
        assertEquals(0, CityProductionCalculator.calculate(catalog.get(TAVERN).effect(),
                late, late.plus(Duration.ofHours(2))).amount().diamonds());
    }

    @Test
    void frequentPreviewsAndCollectionsRetainSubUnitTime() {
        var partial = at(GRAY_HOUSE, Duration.ofMillis(550));
        assertEquals(2, partial.amount().credits());
        assertEquals(start.plusMillis(400), partial.collectedThrough());
        var next = CityProductionCalculator.calculate(catalog.get(GRAY_HOUSE).effect(),
                partial.collectedThrough(), start.plusMillis(600));
        assertEquals(1, next.amount().credits());
        assertEquals(start.plusMillis(600), next.collectedThrough());
        Instant cursor = start;
        long total = 0;
        for (int hour = 1; hour <= 24; hour++) {
            var accrual = CityProductionCalculator.calculate(catalog.get(TAVERN).effect(),
                    cursor, start.plus(Duration.ofHours(hour)));
            cursor = accrual.collectedThrough();
            total += accrual.amount().diamonds();
        }
        assertEquals(1, total);
        assertEquals(start.plus(Duration.ofDays(1)), cursor);
    }

    @Test
    void offlineIncomeIsCappedAndCursorCannotPayTheSameIntervalAgain() {
        long[] expected = {432_000, 864_000, 1, 2};
        var codes = new CityBuildingCode[]{GRAY_HOUSE, BLUE_HOUSE, TAVERN, MILL};
        for (int i = 0; i < codes.length; i++) {
            var accrual = at(codes[i], Duration.ofHours(72));
            assertEquals(expected[i], accrual.amount().credits() + accrual.amount().diamonds());
            assertEquals(start.plus(Duration.ofHours(72)), accrual.collectedThrough());
            assertEquals(new WholeCurrencyAmounts(0, 0), CityProductionCalculator.calculate(
                    catalog.get(codes[i]).effect(), accrual.collectedThrough(),
                    start.plus(Duration.ofHours(72))).amount());
        }
    }

    @Test
    void equalOrEarlierTimeDoesNotMoveCursorBackwards() {
        for (Instant now : new Instant[]{start, start.minusSeconds(1)}) {
            var result = CityProductionCalculator.calculate(catalog.get(TAVERN).effect(), start, now);
            assertEquals(new WholeCurrencyAmounts(0, 0), result.amount());
            assertEquals(start, result.collectedThrough());
        }
    }

    @Test
    void invalidInputsAndInexactRatesFailInsteadOfSilentlyTruncatingIntervals() {
        assertThrows(IllegalArgumentException.class, () -> CityProductionCalculator.calculate(
                catalog.get(GRAY_HOUSE).effect(), null, start));
        assertThrows(IllegalArgumentException.class, () -> CityProductionCalculator.calculate(
                catalog.get(GRAY_HOUSE).effect(), start, null));
        assertThrows(IllegalArgumentException.class, () -> CityProductionCalculator.calculate(null, start, start));
        for (var code : new CityBuildingCode[]{FORGE, CHAPEL, CASTLE}) {
            assertThrows(IllegalArgumentException.class,
                    () -> CityProductionCalculator.calculate(catalog.get(code).effect(), start, start));
        }
        assertThrows(IllegalArgumentException.class, () -> CityProductionCalculator.calculate(
                new CityBuildingEffect.CreditIncome(7), start, start.plusSeconds(1)));
        assertThrows(IllegalArgumentException.class, () -> CityProductionCalculator.calculate(
                new CityBuildingEffect.CreditIncome(Long.MAX_VALUE), start, start.plusSeconds(1)));
    }
}
