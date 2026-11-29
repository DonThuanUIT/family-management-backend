package com.familyfund.finance.internal.dto.response;

import com.familyfund.finance.api.dto.AdvanceVoucherStatus;
import com.familyfund.finance.api.dto.ExpenseSettlementStatus;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Response DTO representing an expense settlement voucher and its advance voucher context (US-54).
 */
public record SettlementResponse(
        String settlementVoucherId,
        String advanceVoucherId,
        String taskId,
        String taskName,
        String eventId,
        String eventName,
        String clanId,
        String recipientMemberId,
        String recipientName,
        BigDecimal advanceAmount,
        BigDecimal actualExpenseAmount,
        BigDecimal differenceAmount,
        String invoiceAttachmentUrl,
        String expenseNotes,
        AdvanceVoucherStatus advanceVoucherStatus,
        ExpenseSettlementStatus settlementStatus,
        String submittedByAccountId,
        String treasurerAccountId,
        String treasurerName,
        String rejectionReason,
        Instant settledAt,
        Instant createdAt,
        Instant updatedAt
) {}
