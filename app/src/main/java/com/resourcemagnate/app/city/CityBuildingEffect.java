package com.resourcemagnate.app.city;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/** Catalog metadata, not an instruction to grant an effect while reading a city. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = CityBuildingEffect.CreditIncome.class, name = "CREDIT_INCOME"),
        @JsonSubTypes.Type(value = CityBuildingEffect.DiamondIncome.class, name = "DIAMOND_INCOME"),
        @JsonSubTypes.Type(value = CityBuildingEffect.ToolGrant.class, name = "TOOL_GRANT"),
        @JsonSubTypes.Type(value = CityBuildingEffect.ClickBonus.class, name = "CLICK_BONUS"),
        @JsonSubTypes.Type(value = CityBuildingEffect.Completion.class, name = "COMPLETION")
})
public sealed interface CityBuildingEffect {
    record CreditIncome(long creditsPerHour) implements CityBuildingEffect {
        public CreditIncome {
            if (creditsPerHour <= 0) throw new IllegalArgumentException("Income must be positive");
        }
    }

    record DiamondIncome(int diamondsPerDay) implements CityBuildingEffect {
        public DiamondIncome {
            if (diamondsPerDay <= 0) throw new IllegalArgumentException("Income must be positive");
        }
    }

    record ToolGrant(String toolCode, double toolMultiplier) implements CityBuildingEffect {
        public ToolGrant {
            if (toolCode == null || toolCode.isBlank()
                    || !Double.isFinite(toolMultiplier) || toolMultiplier <= 0) {
                throw new IllegalArgumentException("Invalid city tool definition");
            }
        }
    }

    record ClickBonus(int clickDamageBonusPercent) implements CityBuildingEffect {
        public ClickBonus {
            if (clickDamageBonusPercent <= 0) throw new IllegalArgumentException("Bonus must be positive");
        }
    }

    record Completion() implements CityBuildingEffect {}
}
