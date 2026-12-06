package com.resourcemagnate.app;

import com.resourcemagnate.app.economy.*;
import com.resourcemagnate.app.economy.catalog.ProductCatalogService;
import com.resourcemagnate.app.economy.catalog.ToolCatalogService;
import com.resourcemagnate.app.city.CityCatalogService;
import com.resourcemagnate.app.city.CityClickBonusService;
import com.resourcemagnate.app.city.repository.CityBuildingRepository;
import com.resourcemagnate.app.game.repository.ToolRepository;
import com.resourcemagnate.app.game.model.Tool;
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

import static org.junit.jupiter.api.Assertions.*;
import static com.resourcemagnate.app.DecimalAssertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class InventoryAndMachineServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-26T12:00:00Z");

    @Mock private UserRepository userRepository;
    @Mock private PlayerProgressRepository progressRepository;
    @Mock private InventoryToolRepository toolRepository;
    @Mock private InventoryMachineRepository machineRepository;
    @Mock private LedgerRepository ledgerRepository;
    @Mock private ToolRepository toolDefinitions;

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
                progressRepository, clock,
                new ToolCatalogService(toolDefinitions),
                new CityClickBonusService(mock(CityBuildingRepository.class), new CityCatalogService())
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
        progress.setDiamonds(3L);
        var iron = new Tool();
        iron.setCode("iron_pickaxe");
        iron.setPowerMultiplier(1.8);
        lenient().when(toolDefinitions.findById("iron_pickaxe")).thenReturn(Optional.of(iron));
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
        assertEquals(36000L, response.machines().getFirst().creditsPerHour());
        assertEquals(72000L, response.machines().getFirst().collectableCredits());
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
    void collect_shouldPayCreditsWithoutWaitingForAResourceStep() {
        InventoryMachine machine = machine(NOW.minusSeconds(8_100));
        when(userRepository.existsById(userId)).thenReturn(true);
        when(machineRepository.findAllByUserIdForUpdate(userId))
                .thenReturn(List.of(machine));
        when(progressRepository.findByUserIdForUpdate(userId)).thenReturn(Optional.of(progress));
        when(progressRepository.saveAndFlush(progress)).thenReturn(progress);

        MachineCollectionResponse response = collectionService.collect(userId);

        assertEquals(0L, response.collectedDiamonds());
        assertEquals(3L, response.balance().diamonds());
        assertEquals(NOW, machine.getLastCollectedAt());
        assertEquals(81_000L, response.collectedCredits());
        assertEquals(81_100L, response.balance().credits());
        verify(progressRepository).saveAndFlush(progress);
        verify(machineRepository).saveAll(List.of(machine));
    }

    @Test
    void collect_shouldNotPayTheSameCreditWindowTwiceAcrossCollections() {
        // After removing material production the cursor advances to each
        // paid credit boundary. Collecting twice must not pay any interval twice.
        Instant t0 = NOW.minusSeconds(700);
        InventoryMachine machine = machine(t0);
        when(userRepository.existsById(userId)).thenReturn(true);
        when(machineRepository.findAllByUserIdForUpdate(userId))
                .thenReturn(List.of(machine));
        when(progressRepository.findByUserIdForUpdate(userId)).thenReturn(Optional.of(progress));
        when(progressRepository.saveAndFlush(progress)).thenReturn(progress);

        MachineCollectionResponse first =
                serviceAt(t0.plusSeconds(700)).collect(userId);

        assertEquals(0L, first.collectedDiamonds());
        assertEquals(7_000L, first.collectedCredits());
        assertEquals(t0.plusSeconds(700), machine.getLastCollectedAt());

        MachineCollectionResponse second =
                serviceAt(t0.plusSeconds(1_400)).collect(userId);

        assertEquals(0L, second.collectedDiamonds());
        assertEquals(7_000L, second.collectedCredits());
        assertEquals(t0.plusSeconds(1_400), machine.getLastCollectedAt());

        long creditedSeconds =
                (first.collectedCredits() + second.collectedCredits()) / 10;
        assertEquals(1_400L, creditedSeconds);
        assertEquals(14_100L, progress.getCredits());
    }

    @Test
    void collect_shouldNotWriteWhenNothingAccumulated() {
        InventoryMachine machine = machine(NOW.minusMillis(50));
        when(userRepository.existsById(userId)).thenReturn(true);
        when(machineRepository.findAllByUserIdForUpdate(userId))
                .thenReturn(List.of(machine));
        when(progressRepository.findByUserIdForUpdate(userId)).thenReturn(Optional.of(progress));

        MachineCollectionResponse response = collectionService.collect(userId);

        assertEquals(0L, response.collectedCredits());
        assertEquals(new BalanceResponse(100L, 3L), response.balance());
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
        when(progressRepository.findByUserIdForUpdate(userId)).thenReturn(Optional.of(progress));
        when(machineRepository.saveAndFlush(machine)).thenReturn(machine);

        MachineStateResponse response = collectionService.install(
                userId, "basic_miner"
        );

        assertEquals(true, response.installed());
        assertEquals(NOW, response.installedAt());
        assertEquals(NOW, response.lastCollectedAt());
        assertEquals(0L, response.collectedCredits());
    }

    @Test
    void uninstall_shouldCollectAccruedCreditsAndStopMachine() {
        InventoryMachine machine = machine(NOW.minusSeconds(7_200));
        when(userRepository.existsById(userId)).thenReturn(true);
        when(machineRepository.findByUserIdAndMachineCodeForUpdate(
                userId, "basic_miner"
        )).thenReturn(Optional.of(machine));
        when(progressRepository.findByUserIdForUpdate(userId)).thenReturn(Optional.of(progress));
        when(progressRepository.saveAndFlush(progress)).thenReturn(progress);
        when(machineRepository.saveAndFlush(machine)).thenReturn(machine);

        MachineStateResponse response = collectionService.uninstall(
                userId, "basic_miner"
        );

        assertEquals(false, response.installed());
        assertEquals(72000L, response.collectedCredits());
        assertEquals(72100L, response.balance().credits());
        assertEquals(3L, response.balance().diamonds());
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
