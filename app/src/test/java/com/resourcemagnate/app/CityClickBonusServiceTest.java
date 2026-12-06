package com.resourcemagnate.app;

import com.resourcemagnate.app.city.CityCatalogService;
import com.resourcemagnate.app.city.CityClickBonusService;
import com.resourcemagnate.app.city.repository.CityBuildingRepository;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CityClickBonusServiceTest {
    private final UUID userId = UUID.randomUUID();
    private final CityBuildingRepository buildings = mock(CityBuildingRepository.class);
    private final CityClickBonusService service = new CityClickBonusService(buildings, new CityCatalogService());

    @Test
    void noChapelPreservesExistingBatchRounding() {
        assertEquals(3L, service.damage(userId, 1, 2.5, 1));
        assertEquals(5L, service.damage(userId, 2, 2.5, 1));
        assertEquals(2.7, service.effectivePower(userId, 1.5, 1.8), 1e-12);
    }

    @Test
    void chapelIsAppliedOnceBeforeCeilWithoutBinaryFloatingPointExtraCredit() {
        when(buildings.existsByUserIdAndBuildingCode(userId, "chapel")).thenReturn(true);
        assertEquals(10, service.bonusPercent(userId));
        assertEquals(110L, service.damage(userId, 1, 100, 1));
        assertEquals(11L, service.damage(userId, 2, 2.5, 2));
        assertEquals(6L, service.damage(userId, 1, 2.5, 2));
        assertEquals(5.5, service.effectivePower(userId, 2.5, 2));
        assertEquals(1L, service.damage(userId, 1, Double.MIN_VALUE, 1));
    }

    @Test
    void invalidAndOverflowingDamageIsRejected() {
        assertThrows(IllegalStateException.class, () -> service.damage(userId, 1, Double.NaN, 1));
        assertThrows(IllegalStateException.class, () -> service.damage(userId, 1, 1, -1));
        assertThrows(IllegalArgumentException.class, () -> service.damage(userId, 0, 1, 1));
        assertThrows(IllegalStateException.class, () -> service.damage(userId, 50, Double.MAX_VALUE, 3));
        when(buildings.existsByUserIdAndBuildingCode(userId, "chapel")).thenReturn(true);
        assertThrows(IllegalStateException.class, () -> service.damage(userId, 50, Double.MAX_VALUE, 3));
    }
}
