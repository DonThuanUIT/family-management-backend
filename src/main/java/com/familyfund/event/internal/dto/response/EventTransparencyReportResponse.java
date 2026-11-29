package com.familyfund.event.internal.dto.response;

import com.familyfund.event.api.dto.EventStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Read-only financial transparency report for a family event (US-14).
 *
 * <p>Summarizes cash contributions, converted in-kind contribution values, itemized verified
 * actual expenses, and resulting cash and overall surplus/deficit balances.</p>
 */
public record EventTransparencyReportResponse(
        String eventId,
        String eventName,
        String clanId,
        EventStatus eventStatus,
        Instant eventDatetime,
        String location,
        BigDecimal estimatedBudget,
        Instant closedAt,
        boolean readOnly,
        boolean isEventClosed,
        BigDecimal totalCashContribution,
        BigDecimal cashDirectAmount,
        BigDecimal bankTransferAmount,
        int cashContributionCount,
        BigDecimal totalInKindConvertedValue,
        int inKindContributionCount,
        BigDecimal totalRevenueValue,
        BigDecimal totalActualExpense,
        int actualExpenseCount,
        BigDecimal pendingExpenseAmount,
        int pendingExpenseCount,
        BigDecimal surplusOrDeficit,
        String balanceStatus,
        BigDecimal totalSurplusOrDeficit,
        String totalBalanceStatus,
        boolean isSurplus,
        boolean isDeficit,
        List<ActualExpenseItem> actualExpenses,
        Instant generatedAt
) {
    /**
     * Itemized detail of a verified/settled actual expense settlement voucher.
     */
    public record ActualExpenseItem(
            String settlementVoucherId,
            String advanceVoucherId,
            String taskId,
            String taskName,
            String recipientMemberId,
            String recipientMemberName,
            BigDecimal advanceAmount,
            BigDecimal actualExpenseAmount,
            BigDecimal differenceAmount,
            String status,
            String expenseNotes,
            String invoiceAttachmentUrl,
            Instant settledAt
    ) {}
}
