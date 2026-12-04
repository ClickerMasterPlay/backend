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
                                    Map<String, Object> resources) {
        return PlayerProgress.builder()
                .userId(java.util.UUID.randomUUID())
                .credits(credits)
                .clickPower(clickPower)
                .resources(resources)
                .version(0L)
                .build();
    }

    @Test
    void scoreCombinesCreditsResourcesClickPowerAndTool() {
        // credits 1000 + resources (10 stone * 1 + 2 iron * 5 = 20)
        // + clickPower 2.0 * 10 = 20 + iron_pickaxe 1.8 * 5 = 9
        PlayerProgress p = progress(1000L, 2.0,
                new HashMap<>(Map.of("stone", 10, "iron", 2)));

        ScoreCalculator.ScoreBreakdown b = calculator.calculate(p, "iron_pickaxe");

        assertEquals(1000L, b.credits());
        assertEquals(20L, b.totalResourcesValue());
        assertEquals(2.0, b.clickPower());
        assertEquals(1.8, b.toolMultiplier());
        assertEquals(1049L, b.score());
    }

    @Test
    void scoreIsCreditsPlusFixedBonusesForFreshPlayer() {
        // No resources, default click power 1.0, no tool:
        // 0 + 0 + 10 + 5 = 15
        PlayerProgress p = progress(0L, 1.0, Map.of());

        ScoreCalculator.ScoreBreakdown b = calculator.calculate(p, null);

        assertEquals(15L, b.score());
        assertEquals(0L, b.totalResourcesValue());
        assertEquals(1.0, b.toolMultiplier());
    }

    @Test
    void resourceValueUsesTieredBasePrices() {
        Map<String, Object> resources = new HashMap<>(Map.of(
                "stone", 100, "iron", 10, "gold", 5,
                "diamond", 2, "netherite", 1, "unknown_ore", 3
        ));
        // 100*1 + 10*5 + 5*20 + 2*100 + 1*500 + 3*1 = 100+50+100+200+500+3 = 953
        PlayerProgress p = progress(0L, 1.0, resources);

        ScoreCalculator.ScoreBreakdown b = calculator.calculate(p, null);

        assertEquals(953L, b.totalResourcesValue());
    }

    @Test
    void nullProgressFieldsFallBackToSafeDefaults() {
        PlayerProgress p = PlayerProgress.builder()
                .userId(java.util.UUID.randomUUID())
                .credits(null)
                .clickPower(null)
                .resources(null)
                .version(0L)
                .build();

        ScoreCalculator.ScoreBreakdown b = calculator.calculate(p, null);

        assertEquals(0L, b.credits());
        assertEquals(1.0, b.clickPower());
        assertEquals(0L, b.totalResourcesValue());
        assertEquals(15L, b.score());
    }

    @Test
    void unknownEquippedToolFallsBackToOne() {
        PlayerProgress p = progress(100L, 1.0, Map.of());

        ScoreCalculator.ScoreBreakdown b =
                calculator.calculate(p, "no_such_tool");

        assertEquals(1.0, b.toolMultiplier());
        // 100 + 0 + 10 + 5
        assertEquals(115L, b.score());
    }
}
