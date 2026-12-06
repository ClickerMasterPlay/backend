package com.resourcemagnate.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.resourcemagnate.app.city.*;
import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.economy.catalog.ProductCatalogService;
import com.resourcemagnate.app.economy.dto.WholeCurrencyAmounts;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;

import static com.resourcemagnate.app.city.CityBuildingCode.*;
import static org.junit.jupiter.api.Assertions.*;

class CityCatalogServiceTest {
    private final CityCatalogService catalog = new CityCatalogService();

    @Test
    void catalogHasExactlySevenBuildingsInApprovedOrderWithExactCosts() {
        var definitions = catalog.getBuildings();
        var codes = new CityBuildingCode[]{GRAY_HOUSE, BLUE_HOUSE, TAVERN, FORGE, CHAPEL, MILL, CASTLE};
        long[] credits = {1_500_000, 3_000_000, 10_000_000, 20_000_000, 35_000_000, 60_000_000, 100_000_000};
        long[] diamonds = {0, 0, 5, 10, 15, 25, 40};
        assertEquals(7, definitions.size());
        for (int i = 0; i < codes.length; i++) {
            var building = definitions.get(i);
            assertEquals(codes[i], building.code());
            assertEquals(i + 1, building.order());
            assertEquals(i == 0 ? null : codes[i - 1], building.prerequisiteCode());
            assertEquals(new WholeCurrencyAmounts(credits[i], diamonds[i]), building.cost());
            assertSame(building, catalog.get(codes[i]));
            assertSame(building, catalog.get(codes[i].code()));
        }
        assertEquals(229_500_000L, definitions.stream().mapToLong(b -> b.cost().credits()).sum());
        assertEquals(95L, definitions.stream().mapToLong(b -> b.cost().diamonds()).sum());
    }

    @Test
    void effectsMatchTableAndCastleDoesNotGrantAnyOtherReward() {
        assertEquals(new CityBuildingEffect.CreditIncome(18_000), catalog.get(GRAY_HOUSE).effect());
        assertEquals(new CityBuildingEffect.CreditIncome(36_000), catalog.get(BLUE_HOUSE).effect());
        assertEquals(new CityBuildingEffect.DiamondIncome(1), catalog.get(TAVERN).effect());
        assertEquals(new CityBuildingEffect.ToolGrant("city_pickaxe", 2.0), catalog.get(FORGE).effect());
        assertEquals(new CityBuildingEffect.ClickBonus(10), catalog.get(CHAPEL).effect());
        assertEquals(new CityBuildingEffect.DiamondIncome(2), catalog.get(MILL).effect());
        assertEquals(new CityBuildingEffect.Completion(), catalog.get(CASTLE).effect());
        assertEquals(4, catalog.getBuildings().stream().filter(CityBuildingDefinition::producesIncome).count());
    }

    @Test
    void catalogIsImmutableAndDoesNotExposeCityBuildingsOrPickaxeInShop() {
        assertThrows(UnsupportedOperationException.class, () -> catalog.getBuildings().clear());
        var shop = new ProductCatalogService().getCatalog();
        assertTrue(shop.items().stream().noneMatch(p -> p.productId().equals("city_pickaxe")));
        for (var building : catalog.getBuildings()) {
            assertTrue(shop.items().stream().noneMatch(p -> p.productId().equals(building.code().code())));
        }
    }

    @Test
    void unknownCodesFailExplicitlyAndCodesUseStableLowercaseJson() throws Exception {
        assertEquals("CITY_BUILDING_NOT_FOUND",
                assertThrows(BusinessException.class, () -> catalog.get("unknown")).getErrorCode());
        assertThrows(BusinessException.class, () -> catalog.get((String) null));
        assertThrows(BusinessException.class, () -> catalog.get((CityBuildingCode) null));
        assertThrows(IllegalArgumentException.class, () -> CityBuildingCode.fromCode("GRAY_HOUSE"));
        var mapper = new ObjectMapper();
        assertEquals("\"gray_house\"", mapper.writeValueAsString(GRAY_HOUSE));
        assertEquals(GRAY_HOUSE, mapper.readValue("\"gray_house\"", CityBuildingCode.class));
        for (var definition : catalog.getBuildings()) {
            String json = mapper.writeValueAsString(definition);
            assertTrue(mapper.readTree(json).path("effect").has("type"));
            assertEquals(definition, mapper.readValue(json, CityBuildingDefinition.class));
        }
    }

    @Test
    void effectSummaryCountsOnlyBuiltBuildingsAndNeverGrantsInventory() {
        var service = new CityEffectService(catalog);
        var empty = service.summarize(EnumSet.noneOf(CityBuildingCode.class));
        assertEquals(0, empty.production().creditsPerHour());
        assertEquals(0, empty.production().diamondsPerDay());
        assertEquals(0, empty.effects().clickDamageBonusPercent());
        assertFalse(empty.completed());
        var full = service.summarize(EnumSet.allOf(CityBuildingCode.class));
        assertEquals(54_000L, full.production().creditsPerHour());
        assertEquals(3, full.production().diamondsPerDay());
        assertEquals(10, full.effects().clickDamageBonusPercent());
        assertTrue(full.completed());
        assertFalse(service.summarize(EnumSet.complementOf(EnumSet.of(CASTLE))).completed());
        assertEquals(0, service.summarize(EnumSet.of(FORGE)).effects().clickDamageBonusPercent());
    }

    @Test
    void invalidDefinitionsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new CityBuildingEffect.CreditIncome(0));
        assertThrows(IllegalArgumentException.class, () -> new CityBuildingEffect.DiamondIncome(-1));
        assertThrows(IllegalArgumentException.class, () -> new CityBuildingEffect.ToolGrant("", 2));
        assertThrows(IllegalArgumentException.class, () -> new CityBuildingEffect.ToolGrant("tool", Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> new CityBuildingEffect.ClickBonus(0));
        assertThrows(IllegalArgumentException.class, () -> new CityBuildingDefinition(
                GRAY_HOUSE, 1, null, new WholeCurrencyAmounts(-1, 0), new CityBuildingEffect.Completion()));
        assertThrows(IllegalArgumentException.class, () -> new CityBuildingDefinition(
                GRAY_HOUSE, 1, GRAY_HOUSE, new WholeCurrencyAmounts(0, 0), new CityBuildingEffect.Completion()));
    }
}
