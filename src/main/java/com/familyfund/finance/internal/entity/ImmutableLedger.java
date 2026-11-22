package com.familyfund.finance.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Entity mapping table `immutable_ledgers` (US-13, US-58).
 * Represents an immutable, insert-only financial audit ledger with cryptographic SHA-256 hash chaining.
 */
@Entity
@Table(name = "immutable_ledgers")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ImmutableLedger {

    @Id
    @Column(name = "transaction_id", length = 20, nullable = false)
    private String transactionId;

    @Column(name = "clan_id", length = 20, nullable = false)
    private String clanId;

    @Column(name = "event_id", length = 20)
    private String eventId;

    @Column(name = "adjustment_request_id", length = 20)
    private String adjustmentRequestId;

    @Column(name = "original_transaction_id", length = 20)
    private String originalTransactionId;

    @Column(name = "transaction_type", length = 30, nullable = false)
    private String transactionType;

    @Column(name = "amount", precision = 18, scale = 2, nullable = false)
    private BigDecimal amount;

    @Column(name = "running_balance", precision = 18, scale = 2, nullable = false)
    private BigDecimal runningBalance;

    @Column(name = "description", columnDefinition = "TEXT", nullable = false)
    private String description;

    @Column(name = "created_by_account_id", length = 20, nullable = false)
    private String createdByAccountId;

    @Column(name = "approved_by_account_id", length = 20, nullable = false)
    private String approvedByAccountId;

    @Column(name = "record_hash", length = 64, nullable = false, unique = true)
    private String recordHash;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }
}
