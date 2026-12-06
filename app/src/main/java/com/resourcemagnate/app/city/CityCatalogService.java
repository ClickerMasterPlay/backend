package com.resourcemagnate.app.city;

import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.economy.dto.WholeCurrencyAmounts;
import org.springframework.stereotype.Service;

import java.util.List;

import static com.resourcemagnate.app.city.CityBuildingCode.*;

@Service
public class CityCatalogService {
    private final List<CityBuildingDefinition> buildings = List.of(
            definition(GRAY_HOUSE, 1, null, 1_500_000, 0,
                    new CityBuildingEffect.CreditIncome(18_000)),
            definition(BLUE_HOUSE, 2, GRAY_HOUSE, 3_000_000, 0,
                    new CityBuildingEffect.CreditIncome(36_000)),
            definition(TAVERN, 3, BLUE_HOUSE, 10_000_000, 5,
                    new CityBuildingEffect.DiamondIncome(1)),
            definition(FORGE, 4, TAVERN, 20_000_000, 10,
                    new CityBuildingEffect.ToolGrant("city_pickaxe", 2.0)),
            definition(CHAPEL, 5, FORGE, 35_000_000, 15,
                    new CityBuildingEffect.ClickBonus(10)),
            definition(MILL, 6, CHAPEL, 60_000_000, 25,
                    new CityBuildingEffect.DiamondIncome(2)),
            definition(CASTLE, 7, MILL, 100_000_000, 40,
                    new CityBuildingEffect.Completion())
    );

    public List<CityBuildingDefinition> getBuildings() {
        return buildings;
    }

    public CityBuildingDefinition get(CityBuildingCode code) {
        return buildings.stream().filter(building -> building.code() == code).findFirst()
                .orElseThrow(() -> new BusinessException(
                        "CITY_BUILDING_NOT_FOUND", "City building not found: " + code));
    }

    public CityBuildingDefinition get(String code) {
        return buildings.stream().filter(building -> building.code().code().equals(code)).findFirst()
                .orElseThrow(() -> new BusinessException(
                        "CITY_BUILDING_NOT_FOUND", "City building not found: " + code));
    }

    private static CityBuildingDefinition definition(
            CityBuildingCode code, int order, CityBuildingCode prerequisite,
            long credits, long diamonds, CityBuildingEffect effect
    ) {
        return new CityBuildingDefinition(code, order, prerequisite, new WholeCurrencyAmounts(credits, diamonds), effect);
    }
}
