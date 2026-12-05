package com.resourcemagnate.app;

import com.resourcemagnate.app.economy.catalog.ProductCatalogService;
import com.resourcemagnate.app.leaderboard.ScoreCalculator;
import com.resourcemagnate.app.progress.PlayerProgress;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ScoreCalculatorTest {

    private final ScoreCalculator calculator =
            new ScoreCalculator(new ProductCatalogService());

    private PlayerProgress progress(long credits, double clickPower,
                                     long diamonds) {
        return PlayerProgress.builder()
                .userId(java.util.UUID.randomUUID())
                .credits(credits)
                .clickPower(clickPower)
                .diamonds(diamonds)
                .version(0L)
                .build();
    }

    @Test
    void scoreCombinesCreditsDiamondsClickPowerAndTool() {
        // credits 1000 + 2 diamonds * 100
        // + clickPower 2.0 * 10 = 20 + iron_pickaxe 1.8 * 5 = 9
        PlayerProgress p = progress(1000L, 2.0,
                2);

        ScoreCalculator.ScoreBreakdown b = calculator.calculate(p, "iron_pickaxe");

        assertEquals(1000L, b.credits());
        assertEquals(2L, b.diamonds());
        assertEquals(2.0, b.clickPower());
        assertEquals(1.8, b.toolMultiplier());
        assertEquals(1229L, b.score());
    }

    @Test
    void scoreIsCreditsPlusFixedBonusesForFreshPlayer() {
        // No resources, default click power 1.0, no tool:
        // 0 + 0 + 10 + 5 = 15
        PlayerProgress p = progress(0L, 1.0, 0);

        ScoreCalculator.ScoreBreakdown b = calculator.calculate(p, null);

        assertEquals(15L, b.score());
        assertEquals(0L, b.diamonds());
        assertEquals(1.0, b.toolMultiplier());
    }

    @Test
    void diamondsHaveTheSameWeightAsBeforeTheCurrencyMigration() {
        PlayerProgress p = progress(0L, 1.0, 3);

        ScoreCalculator.ScoreBreakdown b = calculator.calculate(p, null);

        assertEquals(3L, b.diamonds());
        assertEquals(315L, b.score());
    }

    @Test
    void nullProgressFieldsFallBackToSafeDefaults() {
        PlayerProgress p = PlayerProgress.builder()
                .userId(java.util.UUID.randomUUID())
                .credits(null)
                .clickPower(null)
                .diamonds(null)
                .version(0L)
                .build();

        ScoreCalculator.ScoreBreakdown b = calculator.calculate(p, null);

        assertEquals(0L, b.credits());
        assertEquals(1.0, b.clickPower());
        assertEquals(0L, b.diamonds());
        assertEquals(15L, b.score());
    }

    @Test
    void unknownEquippedToolFallsBackToOne() {
        PlayerProgress p = progress(100L, 1.0, 0);

        ScoreCalculator.ScoreBreakdown b =
                calculator.calculate(p, "no_such_tool");

        assertEquals(1.0, b.toolMultiplier());
        // 100 + 0 + 10 + 5
        assertEquals(115L, b.score());
    }
}
