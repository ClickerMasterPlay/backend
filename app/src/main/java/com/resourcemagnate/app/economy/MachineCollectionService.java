package com.resourcemagnate.app.economy;

import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.economy.catalog.ProductCatalogService;
import com.resourcemagnate.app.economy.catalog.ProductDefinition;
import com.resourcemagnate.app.economy.dto.MachineCollectionResponse;
import com.resourcemagnate.app.economy.dto.MachineStateResponse;
import com.resourcemagnate.app.economy.model.InventoryMachine;
import com.resourcemagnate.app.economy.model.LedgerOperationType;
import com.resourcemagnate.app.economy.model.ProductType;
import com.resourcemagnate.app.economy.repository.InventoryMachineRepository;
import com.resourcemagnate.app.progress.PlayerProgress;
import com.resourcemagnate.app.progress.PlayerProgressRepository;
import com.resourcemagnate.app.user.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class MachineCollectionService {

    private final UserRepository userRepository;
    private final PlayerProgressRepository progressRepository;
    private final InventoryMachineRepository machineRepository;
    private final ProductCatalogService catalogService;
    private final EconomyService economyService;
    private final Clock clock;

    @Transactional
    public MachineCollectionResponse collect(UUID userId) {
        requireUser(userId);

        PlayerProgress progress = getProgress(userId);
        var machines = machineRepository.findAllByUserIdForUpdate(userId);

        Instant now = clock.instant();
        long collectedCredits = 0;

        for (InventoryMachine machine : machines) {
            if (!machine.isInstalled()) {
                continue;
            }
            collectedCredits = Math.addExact(collectedCredits, collectFromMachine(machine, progress, now));
        }

        if (collectedCredits > 0) {
            progressRepository.saveAndFlush(progress);
            machineRepository.saveAll(machines);
        }

        return new MachineCollectionResponse(
                collectedCredits,
                0L,
                economyService.toBalance(progress),
                now
        );
    }

    @Transactional
    public MachineStateResponse install(UUID userId, String machineCode) {
        requireUser(userId);
        PlayerProgress progress = getProgress(userId);
        InventoryMachine machine = getMachineForUpdate(userId, machineCode);
        if (machine.isInstalled()) {
            throw new BusinessException(
                    "MACHINE_ALREADY_INSTALLED", "Machine is already installed"
            );
        }

        Instant now = clock.instant();
        machine.setInstalled(true);
        machine.setInstalledAt(now);
        machine.setLastCollectedAt(now);
        machineRepository.saveAndFlush(machine);

        return machineState(machine, 0L, progress);
    }

    @Transactional
    public MachineStateResponse uninstall(UUID userId, String machineCode) {
        requireUser(userId);
        PlayerProgress progress = getProgress(userId);
        InventoryMachine machine = getMachineForUpdate(userId, machineCode);
        if (!machine.isInstalled()) {
            throw new BusinessException(
                    "MACHINE_NOT_INSTALLED", "Machine is not installed"
            );
        }

        Instant now = clock.instant();
        long uninstallCredits = collectFromMachine(machine, progress, now);

        machine.setInstalled(false);
        machine.setLastCollectedAt(now);
        if (uninstallCredits > 0) {
            progressRepository.saveAndFlush(progress);
        }
        machineRepository.saveAndFlush(machine);

        return machineState(machine, uninstallCredits, progress);
    }

    private long collectFromMachine(
            InventoryMachine machine,
            PlayerProgress progress,
            Instant now
    ) {
        ProductDefinition product = catalogService.get(
                ProductType.MACHINE, machine.getMachineCode()
        );
        MachineProductionCalculator.Accrual accrual =
                MachineProductionCalculator.calculate(
                        machine.getLastCollectedAt(),
                        now,
                        product.creditsPerHour()
                );

        if (accrual.amount() > 0) {
            economyService.creditCredits(progress, accrual.amount());
            economyService.recordCurrencyOperation(
                    machine.getUserId(), LedgerOperationType.OFFLINE_REWARD, accrual.amount(),
                    null, machine.getMachineCode(), null, progress.getCredits(), progress.getDiamonds());
        }
        // Keep sub-credit time for the next collection; never pay the same interval twice.
        machine.setLastCollectedAt(accrual.collectedThrough());
        return accrual.amount();
    }

    private MachineStateResponse machineState(
            InventoryMachine machine,
            long collectedCredits,
            PlayerProgress progress
    ) {
        return new MachineStateResponse(
                machine.getMachineCode(),
                machine.isInstalled(),
                machine.getInstalledAt(),
                machine.getLastCollectedAt(),
                collectedCredits,
                0L,
                economyService.toBalance(progress)
        );
    }

    private void requireUser(UUID userId) {
        if (userId == null) {
            throw new BusinessException("VALIDATION_ERROR", "Authentication is required");
        }
        if (!userRepository.existsById(userId)) {
            throw new BusinessException("USER_NOT_FOUND", "User not found");
        }
    }

    private InventoryMachine getMachineForUpdate(UUID userId, String machineCode) {
        if (machineCode == null || machineCode.isBlank()) {
            throw new BusinessException("VALIDATION_ERROR", "Machine code is required");
        }
        return machineRepository.findByUserIdAndMachineCodeForUpdate(userId, machineCode)
                .orElseThrow(() -> new BusinessException(
                        "MACHINE_NOT_OWNED", "Machine is not owned by the player"
                ));
    }

    private PlayerProgress getProgress(UUID userId) {
        // All currency-mutating machine operations acquire the player lock first.
        return progressRepository.findByUserIdForUpdate(userId)
                .orElseThrow(() -> new BusinessException(
                        "PROGRESS_NOT_FOUND", "Player progress not found"
                ));
    }
}
