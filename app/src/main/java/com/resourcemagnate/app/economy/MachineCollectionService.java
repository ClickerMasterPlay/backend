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
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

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

        var machines = machineRepository.findAllByUserIdForUpdate(userId);
        PlayerProgress progress = progressRepository.findByUserId(userId)
                .orElseThrow(() -> new BusinessException(
                        "PROGRESS_NOT_FOUND", "Player progress not found"
                ));

        Instant now = clock.instant();
        // Separate tracking of resources and credits
        Map<String, Long> collectedResources = new HashMap<>();
        AtomicLong collectedCredits = new AtomicLong(0L);

        for (InventoryMachine machine : machines) {
            if (!machine.isInstalled()) {
                continue;
            }
            collectFromMachine(machine, progress, now, false,
                    collectedResources, collectedCredits);
        }

        if (!collectedResources.isEmpty() || collectedCredits.get() > 0) {
            progressRepository.saveAndFlush(progress);
            machineRepository.saveAll(machines);
        }

        return new MachineCollectionResponse(
                Map.copyOf(collectedResources),
                collectedCredits.get(),
                economyService.toBalance(progress),
                now
        );
    }

    @Transactional
    public MachineStateResponse install(UUID userId, String machineCode) {
        requireUser(userId);
        InventoryMachine machine = getMachineForUpdate(userId, machineCode);
        if (machine.isInstalled()) {
            throw new BusinessException(
                    "MACHINE_ALREADY_INSTALLED", "Machine is already installed"
            );
        }

        PlayerProgress progress = getProgress(userId);
        Instant now = clock.instant();
        machine.setInstalled(true);
        machine.setInstalledAt(now);
        machine.setLastCollectedAt(now);
        machineRepository.saveAndFlush(machine);

        return machineState(machine, Map.of(), 0L, progress);
    }

    @Transactional
    public MachineStateResponse uninstall(UUID userId, String machineCode) {
        requireUser(userId);
        InventoryMachine machine = getMachineForUpdate(userId, machineCode);
        if (!machine.isInstalled()) {
            throw new BusinessException(
                    "MACHINE_NOT_INSTALLED", "Machine is not installed"
            );
        }

        PlayerProgress progress = getProgress(userId);
        Instant now = clock.instant();
        // Collect any remaining production before uninstalling. This is the
        // final settlement: the machine stops at `now`, so credits are paid
        // through `now` (see collectFromMachine).
        Map<String, Long> uninstallResources = new HashMap<>();
        AtomicLong uninstallCredits = new AtomicLong(0L);
        collectFromMachine(machine, progress, now, true,
                uninstallResources, uninstallCredits);

        machine.setInstalled(false);
        // Save progress only if something was collected
        if (!uninstallResources.isEmpty() || uninstallCredits.get() > 0) {
            progressRepository.saveAndFlush(progress);
        }
        machineRepository.saveAndFlush(machine);

        return machineState(machine, uninstallResources, uninstallCredits.get(), progress);
    }

    private void collectFromMachine(
            InventoryMachine machine,
            PlayerProgress progress,
            Instant now,
            boolean finalSettlement,
            Map<String, Long> collectedResources,
            AtomicLong collectedCredits
    ) {
        ProductDefinition product = catalogService.get(
                ProductType.MACHINE, machine.getMachineCode()
        );
        MachineProductionCalculator.Accrual accrual =
                MachineProductionCalculator.calculate(
                        machine.getLastCollectedAt(),
                        now,
                        product.productionPerHour()
                );

        // Resources accrue in whole units only. amount == 0 means no full
        // unit yet: the cursor must not move and nothing is paid — except
        // the final settlement below, which still owes the credit tail.
        if (accrual.amount() > 0) {
            // Collect resources (stone, etc.) and write ledger entry
            economyService.addResource(
                    progress, product.producedResource(), accrual.amount()
            );
            // Write ledger for resource accrual
            economyService.recordResourceOperation(
                    machine.getUserId(),
                    LedgerOperationType.OFFLINE_REWARD,
                    product.producedResource(),
                    accrual.amount(),
                    progress.getCredits()
            );
            collectedResources.merge(
                    product.producedResource(),
                    accrual.amount(),
                    Math::addExact
            );
        }

        // Collect credits if configured and write ledger entry.
        // The credit window must end exactly where the cursor advances to:
        //   - regular collect: accrual.collectedThrough() — the same boundary
        //     stored in lastCollectedAt below. Ending it at `now` would leave
        //     the tail [collectedThrough, now] unpaid-but-credited here and
        //     then pay it again on the next collect (cursor starts from
        //     collectedThrough) — an unbounded source of duplicate credits.
        //   - final settlement (uninstall): `now`, because the machine stops
        //     and the cursor is reset to `now` — nothing will be paid later.
        Instant creditWindowEnd = finalSettlement ? now : accrual.collectedThrough();
        if (product.creditsPerHour() != null && product.creditsPerHour() > 0) {
            long creditsAccrued = MachineProductionCalculator.calculate(
                    machine.getLastCollectedAt(),
                    creditWindowEnd,
                    product.creditsPerHour()
            ).amount();
            if (creditsAccrued > 0) {
                economyService.creditCredits(progress, creditsAccrued);
                // Add to running total of collected credits
                collectedCredits.updateAndGet(current -> Math.addExact(current, creditsAccrued));
                economyService.recordCurrencyOperation(
                        machine.getUserId(),
                        LedgerOperationType.OFFLINE_REWARD,
                        creditsAccrued,
                        null,
                        machine.getMachineCode(),
                        null,
                        progress.getCredits()
                );
            }
        }

        // The cursor lands exactly at the credit window end: the resource
        // boundary for a regular collect, `now` for the final settlement.
        machine.setLastCollectedAt(creditWindowEnd);
    }

    private MachineStateResponse machineState(
            InventoryMachine machine,
            Map<String, Long> collectedResources,
            long collectedCredits,
            PlayerProgress progress
    ) {
        return new MachineStateResponse(
                machine.getMachineCode(),
                machine.isInstalled(),
                machine.getInstalledAt(),
                machine.getLastCollectedAt(),
                collectedResources,
                collectedCredits,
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
        return progressRepository.findByUserId(userId)
                .orElseThrow(() -> new BusinessException(
                        "PROGRESS_NOT_FOUND", "Player progress not found"
                ));
    }
}
