package com.familyfund.finance.internal.entity;

import com.familyfund.finance.api.dto.ExpenseSettlementStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Entity mapping table `expense_settlement_vouchers` (US-54).
 */
@Entity
@Table(name = "expense_settlement_vouchers")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ExpenseSettlementVoucher {

    @Id
    @Column(name = "settlement_voucher_id", length = 20, nullable = false)
    private String settlementVoucherId;

    @Column(name = "advance_voucher_id", length = 20, nullable = false, unique = true)
    private String advanceVoucherId;

    @Column(name = "clan_id", length = 20)
    private String clanId;

    @Column(name = "actual_expense_amount", precision = 18, scale = 2, nullable = false)
    private BigDecimal actualExpenseAmount;

    @Column(name = "difference_amount", precision = 18, scale = 2, nullable = false)
    private BigDecimal differenceAmount;

    @Column(name = "invoice_attachment_url", columnDefinition = "TEXT")
    private String invoiceAttachmentUrl;

    @Column(name = "expense_notes", columnDefinition = "TEXT")
    private String expenseNotes;

    @Column(name = "treasurer_account_id", length = 20)
    private String treasurerAccountId;

    @Column(name = "submitted_by_account_id", length = 20)
    private String submittedByAccountId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 25, nullable = false)
    @Builder.Default
    private ExpenseSettlementStatus status = ExpenseSettlementStatus.ChoDoiSoat;

    @Column(name = "rejection_reason", columnDefinition = "TEXT")
    private String rejectionReason;

    @Column(name = "settled_at")
    private Instant settledAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        if (createdAt == null) {
            createdAt = now;
        }
        if (updatedAt == null) {
            updatedAt = now;
        }
        if (status == null) {
            status = ExpenseSettlementStatus.ChoDoiSoat;
        }
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = Instant.now();
    }
}
