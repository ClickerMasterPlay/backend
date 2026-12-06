package com.resourcemagnate.app.economy.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;
import java.math.BigDecimal;

@Entity
@Table(name = "ledger")
@Getter
@Setter
@NoArgsConstructor
public class LedgerEntry {

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "operation_type", nullable = false, length = 32)
    private LedgerOperationType operationType;

    @Column(nullable = false, columnDefinition = "numeric")
    private BigDecimal amount;

    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public void setAmount(long amount) { this.amount = BigDecimal.valueOf(amount); }

    @Enumerated(EnumType.STRING)
    @Column(name = "product_type", length = 32)
    private ProductType productType;

    @Column(name = "product_id", length = 100)
    private String productId;

    @Column(name = "purchase_id")
    private UUID purchaseId;

    /** Shared audit ID for a city build or collection, not a shop purchase FK. */
    @Column(name = "city_operation_id")
    private UUID cityOperationId;

    @Column(name = "diamond_amount", nullable = false)
    private Long diamondAmount = 0L;

    /** Null only on historical entries whose diamond balance was not recorded. */
    @Column(name = "diamonds_balance_after")
    private Long diamondsBalanceAfter;

    @Column(name = "balance_after", nullable = false, columnDefinition = "numeric")
    private BigDecimal balanceAfter;

    public void setBalanceAfter(BigDecimal balanceAfter) { this.balanceAfter = balanceAfter; }
    public void setBalanceAfter(long balanceAfter) { this.balanceAfter = BigDecimal.valueOf(balanceAfter); }

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
