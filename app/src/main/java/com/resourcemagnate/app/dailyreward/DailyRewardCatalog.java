package com.resourcemagnate.app.dailyreward;

import org.springframework.stereotype.Component;

import java.util.Map;
import com.resourcemagnate.app.economy.dto.WholeCurrencyAmounts;

@Component
public class DailyRewardCatalog {

    private static final Map<Integer, WholeCurrencyAmounts> REWARDS = Map.of(
            1, new WholeCurrencyAmounts(10, 0),
            2, new WholeCurrencyAmounts(0, 1),
            3, new WholeCurrencyAmounts(15, 1),
            4, new WholeCurrencyAmounts(20, 0),
            5, new WholeCurrencyAmounts(0, 2),
            6, new WholeCurrencyAmounts(25, 2),
            7, new WholeCurrencyAmounts(50, 5)
    );

    public WholeCurrencyAmounts rewardFor(int cycleDay) {
        WholeCurrencyAmounts reward = REWARDS.get(cycleDay);
        if (reward == null) {
            throw new IllegalStateException("Invalid daily reward cycle day: " + cycleDay);
        }
        return reward;
    }

    public int nextDay(int cycleDay) {
        return cycleDay == 7 ? 1 : cycleDay + 1;
    }
}
