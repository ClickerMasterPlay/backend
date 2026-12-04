package com.resourcemagnate.app;

import com.resourcemagnate.app.economy.*;
import com.resourcemagnate.app.economy.catalog.ProductCatalogService;
import com.resourcemagnate.app.economy.dto.BalanceResponse;
import com.resourcemagnate.app.economy.dto.InventoryResponse;
import com.resourcemagnate.app.economy.dto.MachineCollectionResponse;
import com.resourcemagnate.app.economy.dto.MachineStateResponse;
import com.resourcemagnate.app.economy.dto.ToolEquipmentResponse;
import com.resourcemagnate.app.economy.model.InventoryMachine;
import com.resourcemagnate.app.economy.model.InventoryTool;
import com.resourcemagnate.app.economy.repository.InventoryMachineRepository;
import com.resourcemagnate.app.economy.repository.InventoryToolRepository;
import com.resourcemagnate.app.economy.repository.LedgerRepository;
import com.resourcemagnate.app.progress.PlayerProgress;
import com.resourcemagnate.app.progress.PlayerProgressRepository;
import com.resourcemagnate.app.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class InventoryAndMachineServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-26T12:00:00Z");

    @Mock private UserRepository userRepository;
    @Mock private PlayerProgressRepository progressRepository;
    @Mock private InventoryToolRepository toolRepository;
    @Mock private InventoryMachineRepository machineRepository;
    @Mock private LedgerRepository ledgerRepository;

    private InventoryService inventoryService;
    private MachineCollectionService collectionService;
    private ProductCatalogService catalog;
    private EconomyService economyService;
    private UUID userId;
    private PlayerProgress progress;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        catalog = new ProductCatalogService();
        economyService = new EconomyService(
                userRepository, progressRepository, ledgerRepository
        );
        inventoryService = new InventoryService(
                userRepository, toolRepository, machineRepository, catalog,
                progressRepository, clock
        );
        collectionService = new MachineCollectionService(
                userRepository,
                progressRepository,
                machineRepository,
                catalog,
                economyService,
                clock
        );

        userId = UUID.randomUUID();
        progress = new PlayerProgress();
        progress.setUserId(userId);
        progress.setCredits(100L);
        progress.setClickPower(1.0);
        progress.setResources(Map.of());
    }

    @Test
    void inventory_shouldReturnOwnedItemsAndCollectableProduction() {
        InventoryTool tool = new InventoryTool();
        tool.setUserId(userId);
        tool.setToolCode("iron_pickaxe");
        tool.setAcquiredAt(NOW.minusSeconds(10_000));

        InventoryMachine machine = machine(NOW.minusSeconds(7_200));
        when(userRepository.existsById(userId)).thenReturn(true);
        when(progressRepository.findByUserId(userId)).thenReturn(Optional.of(progress));
        when(toolRepository.findAllByUserIdOrderByAcquiredAtAsc(userId))
                .thenReturn(List.of(tool));
        when(machineRepository.findAllByUserIdOrderByAcquiredAtAsc(userId))
                .thenReturn(List.of(machine));

        InventoryResponse response = inventoryService.getInventory(userId);

        assertEquals(1, response.tools().size());
        assertEquals("iron_pickaxe", response.tools().getFirst().toolCode());
        assertEquals(1.8, response.tools().getFirst().powerMultiplier());
        assertEquals(false, response.tools().getFirst().equipped());
        assertEquals(1, response.machines().size());
        assertEquals("basic_miner", response.machines().getFirst().machineCode());
        assertEquals("stone", response.machines().getFirst().resourceCode());
        assertEquals(10L, response.machines().getFirst().productionPerHour());
        assertEquals(20L, response.machines().getFirst().collectableAmount());
    }

    @Test
    void equipTool_shouldPersistOwnedToolAndReturnEffectivePower() {
        progress.setClickPower(1.5);
        when(userRepository.existsById(userId)).thenReturn(true);
        when(toolRepository.existsByUserIdAndToolCode(userId, "iron_pickaxe"))
                .thenReturn(true);
        when(progressRepository.findByUserIdForUpdate(userId))
                .thenReturn(Optional.of(progress));

        ToolEquipmentResponse response = inventoryService.equipTool(
                userId, "iron_pickaxe"
        );

        assertEquals("iron_pickaxe", progress.getEquippedToolCode());
        assertEquals("iron_pickaxe", response.equippedToolCode());
        assertEquals(1.8, response.toolMultiplier());
        assertEquals(2.7, response.effectiveClickPower(), 1e-9);
        verify(progressRepository).saveAndFlush(progress);
    }

    @Test
    void collect_shouldAddResourcesAndPreservePartialProductionTime() {
        // 2h15m at 10/hour = 22 units, with 3 minutes kept for the next collection.
        InventoryMachine machine = machine(NOW.minusSeconds(8_100));
        when(userRepository.existsById(userId)).thenReturn(true);
        when(machineRepository.findAllByUserIdForUpdate(userId))
                .thenReturn(List.of(machine));
        when(progressRepository.findByUserId(userId)).thenReturn(Optional.of(progress));
        when(progressRepository.saveAndFlush(progress)).thenReturn(progress);

        MachineCollectionResponse response = collectionService.collect(userId);

        assertEquals(22L, response.collectedResources().get("stone"));
        assertEquals(22L, response.balance().resources().get("stone"));
        assertEquals(NOW.minusSeconds(180), machine.getLastCollectedAt());
        // Credit window ends at the same boundary as the cursor: 8100s - 180s
        // = 7920s at 36000 credits/hour (10/s) — not the full 8100s to `now`.
        assertEquals(79_200L, response.collectedCredits());
        assertEquals(100L + 79_200L, response.balance().credits());
        verify(progressRepository).saveAndFlush(progress);
        verify(machineRepository).saveAll(List.of(machine));
    }

    @Test
    void collect_shouldNotPayTheSameCreditWindowTwiceAcrossCollections() {
        // basic_miner: 1 stone per 360s, 36000 credits/hour = 10/second.
        // Collecting every 700s must credit each instant exactly once: the
        // credit window ends at the resource boundary (the cursor), never at
        // `now` — otherwise the tail [boundary, now] is credited now and
        // again on the next collect, whose window restarts from the cursor.
        Instant t0 = NOW.minusSeconds(700);
        InventoryMachine machine = machine(t0);
        when(userRepository.existsById(userId)).thenReturn(true);
        when(machineRepository.findAllByUserIdForUpdate(userId))
                .thenReturn(List.of(machine));
        when(progressRepository.findByUserId(userId)).thenReturn(Optional.of(progress));
        when(progressRepository.saveAndFlush(progress)).thenReturn(progress);

        // Collect #1 at t0+700s: 1 stone (360s), cursor -> t0+360s.
        MachineCollectionResponse first =
                serviceAt(t0.plusSeconds(700)).collect(userId);

        assertEquals(1L, first.collectedResources().get("stone"));
        assertEquals(3_600L, first.collectedCredits()); // 360s * 10/s, not 7000
        assertEquals(t0.plusSeconds(360), machine.getLastCollectedAt());

        // Collect #2 at t0+1400s: window [t0+360, t0+1400] = 1040s -> 2 stones,
        // cursor -> t0+1080s. Credits cover only [t0+360, t0+1080] = 720s —
        // the 320s tail stays pending for the next collect instead of being
        // paid a second time.
        MachineCollectionResponse second =
                serviceAt(t0.plusSeconds(1_400)).collect(userId);

        assertEquals(2L, second.collectedResources().get("stone"));
        assertEquals(7_200L, second.collectedCredits()); // 720s * 10/s, not 10400
        assertEquals(t0.plusSeconds(1_080), machine.getLastCollectedAt());

        // Invariant: total credited time == cursor advancement, i.e. no
        // instant was paid twice (buggy code: 7000 + 10400 = 17400 > 14000
        // for 1400s of real time).
        long creditedSeconds =
                (first.collectedCredits() + second.collectedCredits()) / 10;
        assertEquals(1_080L, creditedSeconds);
        assertEquals(100L + 10_800L, progress.getCredits());
    }

    @Test
    void collect_shouldNotWriteWhenNothingAccumulated() {
        InventoryMachine machine = machine(NOW.minusSeconds(100));
        when(userRepository.existsById(userId)).thenReturn(true);
        when(machineRepository.findAllByUserIdForUpdate(userId))
                .thenReturn(List.of(machine));
        when(progressRepository.findByUserId(userId)).thenReturn(Optional.of(progress));

        MachineCollectionResponse response = collectionService.collect(userId);

        assertEquals(Map.of(), response.collectedResources());
        assertEquals(new BalanceResponse(100L, Map.of()), response.balance());
        verify(progressRepository, never()).saveAndFlush(any());
        verify(machineRepository, never()).saveAll(any());
    }

    @Test
    void calculator_shouldProduceTenUnitsPerHour() {
        var accrual = MachineProductionCalculator.calculate(
                NOW.minusSeconds(9_000), NOW, 10
        );

        assertEquals(25L, accrual.amount());
        assertEquals(NOW, accrual.collectedThrough());
    }

    @Test
    void calculator_shouldCapOfflineProductionAtTwentyFourHours() {
        var accrual = MachineProductionCalculator.calculate(
                NOW.minusSeconds(72 * 3_600L), NOW, 10
        );

        assertEquals(240L, accrual.amount());
        assertEquals(NOW, accrual.collectedThrough());
    }

    @Test
    void install_shouldStartProductionFromCurrentTime() {
        InventoryMachine machine = machine(NOW.minusSeconds(7_200));
        machine.setInstalled(false);
        machine.setInstalledAt(null);
        when(userRepository.existsById(userId)).thenReturn(true);
        when(machineRepository.findByUserIdAndMachineCodeForUpdate(
                userId, "basic_miner"
        )).thenReturn(Optional.of(machine));
        when(progressRepository.findByUserId(userId)).thenReturn(Optional.of(progress));
        when(machineRepository.saveAndFlush(machine)).thenReturn(machine);

        MachineStateResponse response = collectionService.install(
                userId, "basic_miner"
        );

        assertEquals(true, response.installed());
        assertEquals(NOW, response.installedAt());
        assertEquals(NOW, response.lastCollectedAt());
        assertEquals(Map.of(), response.collectedResources());
    }

    @Test
    void uninstall_shouldCollectAccruedResourcesAndStopMachine() {
        InventoryMachine machine = machine(NOW.minusSeconds(7_200));
        when(userRepository.existsById(userId)).thenReturn(true);
        when(machineRepository.findByUserIdAndMachineCodeForUpdate(
                userId, "basic_miner"
        )).thenReturn(Optional.of(machine));
        when(progressRepository.findByUserId(userId)).thenReturn(Optional.of(progress));
        when(progressRepository.saveAndFlush(progress)).thenReturn(progress);
        when(machineRepository.saveAndFlush(machine)).thenReturn(machine);

        MachineStateResponse response = collectionService.uninstall(
                userId, "basic_miner"
        );

        assertEquals(false, response.installed());
        assertEquals(20L, response.collectedResources().get("stone"));
        assertEquals(20L, response.balance().resources().get("stone"));
        assertEquals(NOW, response.lastCollectedAt());
    }

    private InventoryMachine machine(Instant lastCollectedAt) {
        InventoryMachine machine = new InventoryMachine();
        machine.setUserId(userId);
        machine.setMachineCode("basic_miner");
        machine.setAcquiredAt(lastCollectedAt);
        machine.setLastCollectedAt(lastCollectedAt);
        machine.setInstalled(true);
        machine.setInstalledAt(lastCollectedAt);
        return machine;
    }

    /** Collection service pinned to a specific instant (multi-step scenarios). */
    private MachineCollectionService serviceAt(Instant instant) {
        return new MachineCollectionService(
                userRepository,
                progressRepository,
                machineRepository,
                catalog,
                economyService,
                Clock.fixed(instant, ZoneOffset.UTC)
        );
    }
}
