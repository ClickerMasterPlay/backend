package com.resourcemagnate.app.leaderboard;

import com.resourcemagnate.app.economy.catalog.ToolCatalogService;
import com.resourcemagnate.app.progress.PlayerProgress;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.math.BigDecimal;

@Component
@RequiredArgsConstructor
public class ScoreCalculator {

    private final ToolCatalogService toolCatalogService;

    private static final double CLICK_POWER_WEIGHT = 10.0;
    private static final double TOOL_MULTIPLIER_WEIGHT = 5.0;
    private static final double MACHINE_PRODUCTION_WEIGHT = 1.0;

    public ScoreBreakdown calculate(PlayerProgress progress, String equippedToolCode) {
        BigDecimal credits = progress.getCredits() != null ? progress.getCredits() : BigDecimal.ZERO;
        double clickPower = progress.getClickPower() != null
                ? progress.getClickPower() : 1.0;

        long diamonds = progress.getDiamonds() != null ? progress.getDiamonds() : 0L;
        if (credits.signum() < 0 || diamonds < 0) throw new IllegalStateException("Invalid currency balance");

        double toolMultiplier = 1.0;
        if (equippedToolCode != null && !equippedToolCode.isBlank()) {
            toolMultiplier = toolCatalogService.findMultiplier(equippedToolCode).orElse(1.0);
        }

        // Machine production is not valued in the score yet.
        double machineProductionValue = 0;

        // Keep the existing integer score; the credits field retains the full decimal balance.
        long score = Math.addExact(credits.toBigInteger().longValueExact(), Math.multiplyExact(diamonds, 100L));
        score = Math.addExact(score, (long) (clickPower * CLICK_POWER_WEIGHT));
        score = Math.addExact(score, (long) (toolMultiplier * TOOL_MULTIPLIER_WEIGHT));
        score = Math.addExact(score, (long) (machineProductionValue * MACHINE_PRODUCTION_WEIGHT));

        return new ScoreBreakdown(
                score,
                credits,
                diamonds,
                clickPower,
                toolMultiplier,
                machineProductionValue
        );
    }

    public record ScoreBreakdown(
            long score,
            BigDecimal credits,
            long diamonds,
            double clickPower,
            double toolMultiplier,
            double machineProductionValue
    ) {}
}
