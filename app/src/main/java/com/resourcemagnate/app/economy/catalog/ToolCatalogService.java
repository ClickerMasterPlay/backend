package com.resourcemagnate.app.economy.catalog;

import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.game.repository.ToolRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Optional;

/** The tools table defines both shop tools and earned tools such as city_pickaxe. */
@Service
@RequiredArgsConstructor
public class ToolCatalogService {
    private final ToolRepository tools;

    public Optional<Double> findMultiplier(String code) {
        return tools.findById(code).map(tool -> {
            Double multiplier = tool.getPowerMultiplier();
            if (multiplier == null || !Double.isFinite(multiplier) || multiplier <= 0) {
                throw new IllegalStateException("Invalid power multiplier for tool " + code);
            }
            return multiplier;
        });
    }

    public double getMultiplier(String code) {
        return findMultiplier(code).orElseThrow(() -> new BusinessException(
                "EQUIPPED_TOOL_NOT_FOUND", "Equipped tool does not exist: " + code));
    }
}
