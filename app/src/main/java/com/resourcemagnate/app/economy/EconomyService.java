package com.resourcemagnate.app.economy;

import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.economy.dto.BalanceResponse;
import com.resourcemagnate.app.economy.model.LedgerEntry;
import com.resourcemagnate.app.economy.model.LedgerOperationType;
import com.resourcemagnate.app.economy.model.ProductType;
import com.resourcemagnate.app.economy.repository.LedgerRepository;
import com.resourcemagnate.app.progress.PlayerProgress;
import com.resourcemagnate.app.progress.PlayerProgressRepository;
import com.resourcemagnate.app.user.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;
import java.math.BigDecimal;

@Service
@RequiredArgsConstructor
public class EconomyService {

    private final UserRepository userRepository;
    private final PlayerProgressRepository progressRepository;
    private final LedgerRepository ledgerRepository;

    @Transactional(readOnly = true)
    public BalanceResponse getBalance(UUID userId) {
        if (!userRepository.existsById(userId)) {
            throw new BusinessException("USER_NOT_FOUND", "User not found");
        }

        PlayerProgress progress = progressRepository.findByUserId(userId)
                .orElseThrow(() -> new BusinessException(
                        "PROGRESS_NOT_FOUND", "Player progress not found"
                ));
        return toBalance(progress);
    }

    public void debitCredits(PlayerProgress progress, long amount) {
        if (amount < 0) {
            throw new IllegalArgumentException("Debit amount must not be negative");
        }
        BigDecimal current = requireValidCredits(progress);
        if (current.compareTo(BigDecimal.valueOf(amount)) < 0) {
            throw new BusinessException(
                    "INSUFFICIENT_FUNDS",
                    "Insufficient credits: required " + amount + ", available " + current
            );
        }
        progress.setCredits(current.subtract(BigDecimal.valueOf(amount)));
    }

    public void creditCredits(PlayerProgress progress, long amount) {
        creditCredits(progress, BigDecimal.valueOf(amount));
    }

    public void creditCredits(PlayerProgress progress, BigDecimal amount) {
        if (amount == null || amount.signum() < 0) {
            throw new IllegalArgumentException("Credit amount must not be negative");
        }
        progress.setCredits(Credits.balance(requireValidCredits(progress).add(amount)));
    }

    public void creditDiamonds(PlayerProgress progress, long amount) {
        if (amount < 0) {
            throw new IllegalArgumentException("Credit amount must not be negative");
        }
        try {
            progress.setDiamonds(Math.addExact(requireValidDiamonds(progress), amount));
        } catch (ArithmeticException ex) {
            throw new IllegalStateException("Diamonds balance overflow", ex);
        }
    }

    public void debitDiamonds(PlayerProgress progress, long amount) {
        if (amount < 0) throw new IllegalArgumentException("Debit amount must not be negative");
        long current = requireValidDiamonds(progress);
        if (current < amount) {
            throw new BusinessException("INSUFFICIENT_FUNDS",
                    "Insufficient diamonds: required " + amount + ", available " + current);
        }
        progress.setDiamonds(current - amount);
    }

    public void increaseClickPower(PlayerProgress progress, double increase) {
        double current = progress.getClickPower() == null ? 1.0 : progress.getClickPower();
        double updated = current + increase;
        if (!Double.isFinite(increase) || increase <= 0 || !Double.isFinite(updated)) {
            throw new IllegalArgumentException("Invalid click power increase");
        }
        progress.setClickPower(updated);
    }

    public LedgerEntry recordCurrencyOperation(
            UUID userId,
            LedgerOperationType operationType,
            BigDecimal amount,
            ProductType productType,
            String productId,
            UUID purchaseId,
            BigDecimal balanceAfter,
            long diamondsBalanceAfter
    ) {
        LedgerEntry entry = new LedgerEntry();
        entry.setId(UUID.randomUUID());
        entry.setUserId(userId);
        entry.setOperationType(operationType);
        entry.setAmount(amount);
        entry.setProductType(productType);
        entry.setProductId(productId);
        entry.setPurchaseId(purchaseId);
        entry.setBalanceAfter(balanceAfter);
        entry.setDiamondsBalanceAfter(diamondsBalanceAfter);
        return ledgerRepository.save(entry);
    }

    public LedgerEntry recordDiamondOperation(
            UUID userId,
            LedgerOperationType operationType,
            long diamondAmount,
            BigDecimal creditBalanceAfter,
            long diamondsBalanceAfter
    ) {
        LedgerEntry entry = new LedgerEntry();
        entry.setId(UUID.randomUUID());
        entry.setUserId(userId);
        entry.setOperationType(operationType);
        entry.setAmount(0L);
        entry.setDiamondAmount(diamondAmount);
        entry.setBalanceAfter(creditBalanceAfter);
        entry.setDiamondsBalanceAfter(diamondsBalanceAfter);
        return ledgerRepository.save(entry);
    }

    public BalanceResponse toBalance(PlayerProgress progress) {
        return new BalanceResponse(requireValidCredits(progress), requireValidDiamonds(progress));
    }

    public LedgerEntry recordCurrencyOperation(
            UUID userId, LedgerOperationType type, long amount, ProductType productType,
            String productId, UUID purchaseId, BigDecimal balanceAfter, long diamondsAfter
    ) {
        return recordCurrencyOperation(userId, type, BigDecimal.valueOf(amount), productType,
                productId, purchaseId, balanceAfter, diamondsAfter);
    }

    public LedgerEntry recordCityOperation(
            UUID userId, LedgerOperationType type, long credits, long diamonds,
            String buildingCode, UUID operationId, BalanceResponse balance
    ) {
        if ((type != LedgerOperationType.CITY_BUILD && type != LedgerOperationType.CITY_INCOME)
                || operationId == null) {
            throw new IllegalArgumentException("Invalid city ledger operation");
        }
        LedgerEntry entry = new LedgerEntry();
        entry.setId(UUID.randomUUID());
        entry.setUserId(userId);
        entry.setOperationType(type);
        entry.setAmount(credits);
        entry.setDiamondAmount(diamonds);
        entry.setProductId(buildingCode);
        entry.setCityOperationId(operationId);
        entry.setBalanceAfter(balance.credits());
        entry.setDiamondsBalanceAfter(balance.diamonds());
        return ledgerRepository.save(entry);
    }

    private BigDecimal requireValidCredits(PlayerProgress progress) {
        return Credits.balance(progress.getCredits());
    }

    private long requireValidDiamonds(PlayerProgress progress) {
        Long diamonds = progress.getDiamonds();
        if (diamonds == null || diamonds < 0) throw new IllegalStateException("Invalid diamonds balance");
        return diamonds;
    }
}
