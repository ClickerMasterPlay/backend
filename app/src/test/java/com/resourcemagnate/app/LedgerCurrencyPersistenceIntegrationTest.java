package com.resourcemagnate.app;

import com.resourcemagnate.app.auth.AuthService;
import com.resourcemagnate.app.economy.EconomyService;
import com.resourcemagnate.app.economy.model.LedgerEntry;
import com.resourcemagnate.app.economy.model.LedgerOperationType;
import com.resourcemagnate.app.economy.repository.LedgerRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Verifies the ledger invariant: SUM(ledger.amount) over credit operations
 * equals the credit balance delta, while resource accruals carry their
 * quantity only in resource_amount (V16 constraint).
 */
@SpringBootTest
@Transactional
class LedgerCurrencyPersistenceIntegrationTest {

    @Autowired private AuthService authService;
    @Autowired private EconomyService economyService;
    @Autowired private LedgerRepository ledgerRepository;

    @Test
    void diamondAccrualMustNotPolluteCreditAmountColumn() {
        UUID userId = authService.createGuest().getUserId();

        economyService.recordDiamondOperation(
                userId, LedgerOperationType.OFFLINE_REWARD, 240L, 500L, 240L
        );
        economyService.recordCurrencyOperation(
                userId, LedgerOperationType.CLICK_REWARD, 100L,
                null, "stone", null, 600L, 240L
        );

        LedgerEntry resourceRow = ledgerRepository.findAll().stream()
                .filter(e -> userId.equals(e.getUserId()) && e.getDiamondAmount() > 0)
                .findFirst().orElseThrow();
        assertEquals(0L, resourceRow.getAmount());
        assertEquals(240L, resourceRow.getDiamondAmount());

        long creditDelta = ledgerRepository.findAll().stream()
                .filter(e -> userId.equals(e.getUserId()))
                .mapToLong(LedgerEntry::getAmount).sum();
        assertEquals(100L, creditDelta);
    }

    @Test
    void databaseRejectsNegativeDiamondBalanceAfter() {
        UUID userId = authService.createGuest().getUserId();

        LedgerEntry invalid = new LedgerEntry();
        invalid.setId(UUID.randomUUID());
        invalid.setUserId(userId);
        invalid.setOperationType(LedgerOperationType.OFFLINE_REWARD);
        invalid.setAmount(0L);
        invalid.setDiamondAmount(240L);
        invalid.setDiamondsBalanceAfter(-1L);
        invalid.setBalanceAfter(0L);

        assertThrows(Exception.class, () -> ledgerRepository.saveAndFlush(invalid));
    }
}
