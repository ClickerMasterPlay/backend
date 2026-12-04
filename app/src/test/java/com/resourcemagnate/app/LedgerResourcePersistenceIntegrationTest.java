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
class LedgerResourcePersistenceIntegrationTest {

    @Autowired private AuthService authService;
    @Autowired private EconomyService economyService;
    @Autowired private LedgerRepository ledgerRepository;

    @Test
    void resourceAccrualMustNotPolluteCreditAmountColumn() {
        UUID userId = authService.createGuest().getUserId();

        economyService.recordResourceOperation(
                userId, LedgerOperationType.OFFLINE_REWARD, "stone", 240L, 500L
        );
        economyService.recordCurrencyOperation(
                userId, LedgerOperationType.CLICK_REWARD, 100L,
                null, "stone", null, 600L
        );

        LedgerEntry resourceRow = ledgerRepository.findAll().stream()
                .filter(e -> "stone".equals(e.getResourceCode()))
                .findFirst().orElseThrow();
        assertEquals(0L, resourceRow.getAmount());
        assertEquals(240L, resourceRow.getResourceAmount());

        long creditDelta = ledgerRepository.findAll().stream()
                .filter(e -> e.getResourceCode() == null)
                .mapToLong(LedgerEntry::getAmount).sum();
        assertEquals(100L, creditDelta);
    }

    @Test
    void databaseRejectsResourceRowWithCreditAmount() {
        UUID userId = authService.createGuest().getUserId();

        LedgerEntry invalid = new LedgerEntry();
        invalid.setId(UUID.randomUUID());
        invalid.setUserId(userId);
        invalid.setOperationType(LedgerOperationType.OFFLINE_REWARD);
        invalid.setAmount(240L); // forbidden: credit amount on a resource row
        invalid.setResourceCode("stone");
        invalid.setResourceAmount(240L);
        invalid.setBalanceAfter(0L);

        assertThrows(Exception.class, () -> ledgerRepository.saveAndFlush(invalid));
    }
}
