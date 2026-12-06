package com.resourcemagnate.app.city;

import com.resourcemagnate.app.city.repository.CityBuildingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class CityClickBonusService {
    private final CityBuildingRepository buildings;
    private final CityCatalogService catalog;

    public int bonusPercent(UUID userId) {
        if (!buildings.existsByUserIdAndBuildingCode(userId, CityBuildingCode.CHAPEL.code())) return 0;
        var effect = (CityBuildingEffect.ClickBonus) catalog.get(CityBuildingCode.CHAPEL).effect();
        return effect.clickDamageBonusPercent();
    }

    public double effectivePower(UUID userId, double base, double tool) {
        validate(base, tool);
        int bonus = bonusPercent(userId);
        double result = bonus == 0 ? base * tool : boosted(base, tool, bonus).doubleValue();
        if (!Double.isFinite(result) || result <= 0) throw new IllegalStateException("Invalid effective power");
        return result;
    }

    public long damage(UUID userId, int clicks, double base, double tool) {
        return budget(userId, clicks, base, tool).damage();
    }

    public DamageBudget budget(UUID userId, int clicks, double base, double tool) {
        validate(base, tool);
        if (clicks <= 0) throw new IllegalArgumentException("Clicks must be positive");
        int bonus = bonusPercent(userId);
        if (bonus == 0) {
            // Preserve the existing non-city calculation and rounding.
            double raw = clicks * base * tool;
            if (!Double.isFinite(raw) || raw <= 0 || raw >= 0x1.0p63) {
                throw new IllegalStateException("Calculated damage is invalid");
            }
            BigDecimal creditDamage = BigDecimal.valueOf(clicks).multiply(BigDecimal.valueOf(base))
                    .multiply(BigDecimal.valueOf(tool));
            return new DamageBudget((long) Math.ceil(raw), creditDamage);
        }
        try {
            // Decimal 1.10 avoids e.g. 100 * 1.1 == 110.00000000000001 -> 111.
            BigDecimal creditDamage = boosted(base, tool, bonus).multiply(BigDecimal.valueOf(clicks));
            return new DamageBudget(creditDamage.setScale(0, RoundingMode.CEILING).longValueExact(), creditDamage);
        } catch (ArithmeticException ex) {
            throw new IllegalStateException("Calculated damage is invalid", ex);
        }
    }

    public record DamageBudget(long damage, BigDecimal creditDamage) {}

    private static BigDecimal boosted(double base, double tool, int bonus) {
        return BigDecimal.valueOf(base).multiply(BigDecimal.valueOf(tool))
                .multiply(BigDecimal.valueOf(100L + bonus)).movePointLeft(2);
    }

    private static void validate(double base, double tool) {
        if (!Double.isFinite(base) || base <= 0 || !Double.isFinite(tool) || tool <= 0) {
            throw new IllegalStateException("Invalid click power or tool multiplier");
        }
    }
}
