package com.familyfund.event.internal.dto.response;

import com.familyfund.event.api.dto.EventStatus;
import com.familyfund.event.api.dto.TaskStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Precheck report evaluated before closing/locking an event (US-57).
 * Identifies blocking bottlenecks: NeedsExplanation vouchers, unsettled advances, unfinished tasks.
 */
public record EventLockPrecheckResponse(
        String eventId,
        String eventName,
        EventStatus status,
        boolean canClose,
        String summaryMessage,
        int needsExplanationCount,
        List<PendingSettlementItem> needsExplanationVouchers,
        int unsettledAdvanceCount,
        List<UnsettledAdvanceItem> unsettledAdvanceVouchers,
        int uncompletedTaskCount,
        List<UncompletedTaskItem> uncompletedTasks,
        Instant checkedAt
) {
    public record PendingSettlementItem(
            String settlementVoucherId,
            String advanceVoucherId,
            String taskId,
            String taskName,
            String recipientMemberId,
            String recipientMemberName,
            BigDecimal actualExpenseAmount,
            BigDecimal differenceAmount,
            String status,
            String rejectionReason
    ) {}

    public record UnsettledAdvanceItem(
            String advanceVoucherId,
            String taskId,
            String taskName,
            String recipientMemberId,
            String recipientMemberName,
            BigDecimal advanceAmount,
            String status,
            Instant settlementDeadline
    ) {}

    public record UncompletedTaskItem(
            String taskId,
            String taskName,
            TaskStatus status,
            String assignedMemberId,
            String assignedMemberName,
            Instant deadline
    ) {}
}
