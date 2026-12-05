package com.resourcemagnate.app.dailyreward;

import org.springframework.stereotype.Component;

import java.util.Map;
import com.resourcemagnate.app.economy.dto.BalanceResponse;

@Component
public class DailyRewardCatalog {

    private static final Map<Integer, BalanceResponse> REWARDS = Map.of(
            1, new BalanceResponse(10, 0),
            2, new BalanceResponse(0, 1),
            3, new BalanceResponse(15, 1),
            4, new BalanceResponse(20, 0),
            5, new BalanceResponse(0, 2),
            6, new BalanceResponse(25, 2),
            7, new BalanceResponse(50, 5)
    );

    public BalanceResponse rewardFor(int cycleDay) {
        BalanceResponse reward = REWARDS.get(cycleDay);
        if (reward == null) {
            throw new IllegalStateException("Invalid daily reward cycle day: " + cycleDay);
        }
        return reward;
    }

    public int nextDay(int cycleDay) {
        return cycleDay == 7 ? 1 : cycleDay + 1;
    }
}
