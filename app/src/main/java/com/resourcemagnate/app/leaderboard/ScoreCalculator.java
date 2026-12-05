package com.resourcemagnate.app.leaderboard;

import com.resourcemagnate.app.economy.catalog.ProductCatalogService;
import com.resourcemagnate.app.economy.catalog.ProductDefinition;
import com.resourcemagnate.app.economy.model.ProductType;
import com.resourcemagnate.app.progress.PlayerProgress;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ScoreCalculator {

    private final ProductCatalogService catalogService;

    private static final double CLICK_POWER_WEIGHT = 10.0;
    private static final double TOOL_MULTIPLIER_WEIGHT = 5.0;
    private static final double MACHINE_PRODUCTION_WEIGHT = 1.0;

    public ScoreBreakdown calculate(PlayerProgress progress, String equippedToolCode) {
        long credits = progress.getCredits() != null ? progress.getCredits() : 0L;
        double clickPower = progress.getClickPower() != null
                ? progress.getClickPower() : 1.0;

        long diamonds = progress.getDiamonds() != null ? progress.getDiamonds() : 0L;
        if (credits < 0 || diamonds < 0) throw new IllegalStateException("Invalid currency balance");

        double toolMultiplier = 1.0;
        if (equippedToolCode != null && !equippedToolCode.isBlank()) {
            try {
                ProductDefinition tool = catalogService.get(
                        ProductType.TOOL, equippedToolCode
                );
                toolMultiplier = tool.toolMultiplier();
            } catch (Exception ignored) {
                toolMultiplier = 1.0;
            }
        }

        // Machine production is not valued in the score yet.
        double machineProductionValue = 0;

        long score = Math.addExact(credits, Math.multiplyExact(diamonds, 100L));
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
            long credits,
            long diamonds,
            double clickPower,
            double toolMultiplier,
            double machineProductionValue
    ) {}
}
