package com.resourcemagnate.app;

import com.resourcemagnate.app.economy.catalog.ToolCatalogService;
import com.resourcemagnate.app.game.model.Tool;
import com.resourcemagnate.app.game.repository.ToolRepository;
import com.resourcemagnate.app.leaderboard.ScoreCalculator;
import com.resourcemagnate.app.progress.PlayerProgress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static com.resourcemagnate.app.DecimalAssertions.*;
import static org.mockito.Mockito.*;

class ScoreCalculatorTest {

    private final ToolRepository tools = mock(ToolRepository.class);
    private final ScoreCalculator calculator = new ScoreCalculator(new ToolCatalogService(tools));

    @BeforeEach
    void definitions() {
        var iron = new Tool();
        iron.setPowerMultiplier(1.8);
        when(tools.findById("iron_pickaxe")).thenReturn(Optional.of(iron));
        var city = new Tool();
        city.setPowerMultiplier(2.0);
        when(tools.findById("city_pickaxe")).thenReturn(Optional.of(city));
    }

    @Test
    void earnedCityToolContributesItsRealMultiplier() {
        var score = calculator.calculate(progress(100, 1, 0), "city_pickaxe");
        assertEquals(2.0, score.toolMultiplier());
        assertEquals(120L, score.score());
    }

    private PlayerProgress progress(long credits, double clickPower,
                                     long diamonds) {
        return PlayerProgress.builder()
                .userId(java.util.UUID.randomUUID())
                .credits(java.math.BigDecimal.valueOf(credits))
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
