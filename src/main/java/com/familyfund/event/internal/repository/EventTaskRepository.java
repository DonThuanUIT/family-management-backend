package com.familyfund.event.internal.repository;

import com.familyfund.event.api.dto.TaskStatus;
import com.familyfund.event.internal.entity.EventTask;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Spring Data JPA Repository for `EventTask` (table `event_tasks`).
 */
@Repository
public interface EventTaskRepository extends JpaRepository<EventTask, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT task FROM EventTask task WHERE task.taskId = :taskId")
    Optional<EventTask> findByIdForUpdate(@Param("taskId") String taskId);

    Optional<EventTask> findByTaskId(String taskId);

    Optional<EventTask> findByTaskIdAndEvent_ClanId(String taskId, String clanId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT task FROM EventTask task WHERE task.taskId = :taskId AND task.event.clanId = :clanId")
    Optional<EventTask> findForUpdate(@Param("taskId") String taskId, @Param("clanId") String clanId);

    List<EventTask> findAllByEventIdOrderByDeadlineAsc(String eventId);

    List<EventTask> findAllByEvent_EventIdAndEvent_ClanIdOrderByDeadlineAsc(String eventId, String clanId);

    List<EventTask> findAllByEvent_EventIdAndEvent_ClanIdAndStatusOrderByDeadlineAsc(
            String eventId, String clanId, TaskStatus status);

    List<EventTask> findAllByEvent_EventIdAndEvent_ClanIdAndAssignedMemberIdOrderByDeadlineAsc(
            String eventId, String clanId, String assignedMemberId);

    List<EventTask> findAllByEvent_EventIdAndEvent_ClanIdAndAssignedBranchIdOrderByDeadlineAsc(
            String eventId, String clanId, String assignedBranchId);

    @Query(value = """
            SELECT EXISTS (
                SELECT 1 FROM contributions c
                JOIN in_kind_contributions i ON i.contribution_id = c.contribution_id
                WHERE c.event_id = :eventId AND i.processing_status = 'Pending'
            )
            """, nativeQuery = true)
    boolean hasPendingInKind(@Param("eventId") String eventId);

    @Query(value = """
            SELECT EXISTS (
                SELECT 1 FROM contributions c
                JOIN cash_contributions cc ON cc.contribution_id = c.contribution_id
                WHERE c.event_id = :eventId AND cc.payment_method = 'BankTransfer'
                  AND cc.is_reconciled IS NOT TRUE
            )
            """, nativeQuery = true)
    boolean hasUnreconciledBankTransfers(@Param("eventId") String eventId);

    boolean existsByTaskId(String taskId);

    long countByEvent_EventIdAndEvent_ClanId(String eventId, String clanId);

    /**
     * Finds every unfinished task whose deadline falls inside the window {@code (now, threshold]}.
     *
     * <p>US-08 background worker query: it runs on the scheduler thread, i.e. <b>outside</b> any HTTP
     * request, so there is no {@code TenantContext} and no {@code clan_id} filter on purpose — the
     * scan must cover every clan of the multi-tenant schema. Callers are responsible for resolving
     * the owning clan from the loaded event before notifying.</p>
     *
     * <p>Tasks completed ({@code completedStatus}) are excluded, as are tasks without an assigned
     * member (nobody to notify).</p>
     *
     * @param now             reference instant; only strictly future deadlines are considered
     * @param threshold       upper bound of the warning window (typically {@code now + 24h})
     * @param completedStatus terminal status excluded from the scan
     * @return unfinished assigned tasks ordered by the nearest deadline first
     */
    @Query("""
            SELECT t FROM EventTask t
            WHERE t.status <> :completedStatus
              AND t.assignedMemberId IS NOT NULL
              AND t.deadline > :now
              AND t.deadline <= :threshold
            ORDER BY t.deadline ASC
            """)
    List<EventTask> findUnfinishedTasksDueWithin(
            @Param("now") Instant now,
            @Param("threshold") Instant threshold,
            @Param("completedStatus") TaskStatus completedStatus);

    /**
     * Finds every unfinished task that went past its deadline at least {@code overdueBefore} ago,
     * i.e. {@code deadline <= overdueBefore} where {@code overdueBefore = now - 12h} (US-47 escalation).
     *
     * <p>Like {@link #findUnfinishedTasksDueWithin}, this runs on the scheduler thread outside any
     * HTTP request, so there is no {@code TenantContext} and no {@code clan_id} filter on purpose:
     * the scan covers every clan and the owning clan is resolved from the loaded event.</p>
     *
     * <p>Tasks are only candidates when somebody can be held responsible: the task carries either a
     * responsible branch ({@code assigned_branch_id}, whose representative is escalated to) or an
     * assigned member (whose home branch is used as a fallback). Completed tasks are excluded.</p>
     *
     * @param overdueBefore   upper bound of the deadline; typically {@code now - 12h}
     * @param completedStatus terminal status excluded from the scan
     * @return overdue unfinished tasks, the most overdue first
     */
    @Query("""
            SELECT t FROM EventTask t
            WHERE t.status <> :completedStatus
              AND t.deadline <= :overdueBefore
              AND (t.assignedBranchId IS NOT NULL OR t.assignedMemberId IS NOT NULL)
            ORDER BY t.deadline ASC
            """)
    List<EventTask> findUnfinishedTasksOverdueBefore(
            @Param("overdueBefore") Instant overdueBefore,
            @Param("completedStatus") TaskStatus completedStatus);

    /**
     * Projection chứa số liệu ngân sách dự kiến công việc (`advance_budget`),
     * tổng tạm ứng (`advance_amount`) và tổng thực chi (`actual_expense_amount`)
     * của từng hạng mục công việc thuộc sự kiện (US-37).
     */
    interface TaskBudgetAggregateProjection {
        String getTaskId();
        String getTaskName();
        String getTaskStatus();
        String getAssignedMemberId();
        String getAssignedBranchId();
        BigDecimal getAdvanceBudget();
        Integer getAdvanceVoucherCount();
        BigDecimal getTotalAdvanceAmount();
        Integer getSettlementVoucherCount();
        BigDecimal getTotalActualExpenseAmount();
        BigDecimal getVerifiedActualExpenseAmount();
        Integer getNeedsExplanationCount();
    }

    /**
     * Gom nhóm ngân sách công việc, tổng tạm ứng (`advance_vouchers`) và tổng thực chi (`expense_settlement_vouchers`)
     * theo từng hạng mục công việc (`task_id`) của sự kiện để ngăn ngừa lỗi cộng trùng `advance_budget` (US-37).
     */
    @Query(value = """
            SELECT
                et.task_id AS taskId,
                et.task_name AS taskName,
                et.status AS taskStatus,
                et.assigned_member_id AS assignedMemberId,
                et.assigned_branch_id AS assignedBranchId,
                COALESCE(et.advance_budget, 0) AS advanceBudget,
                CAST(COUNT(DISTINCT av.advance_voucher_id) AS integer) AS advanceVoucherCount,
                COALESCE(SUM(av.advance_amount), 0) AS totalAdvanceAmount,
                CAST(COUNT(DISTINCT esv.settlement_voucher_id) AS integer) AS settlementVoucherCount,
                COALESCE(SUM(esv.actual_expense_amount), 0) AS totalActualExpenseAmount,
                COALESCE(SUM(CASE WHEN esv.status IN ('Valid', 'Settled', 'HopLe', 'DaTatToan') THEN esv.actual_expense_amount ELSE 0 END), 0) AS verifiedActualExpenseAmount,
                CAST(COUNT(DISTINCT CASE WHEN esv.status IN ('NeedsExplanation', 'CanGiaiTrinh') THEN esv.settlement_voucher_id END) AS integer) AS needsExplanationCount
            FROM event_tasks et
            LEFT JOIN advance_vouchers av
                ON av.task_id = et.task_id
            LEFT JOIN expense_settlement_vouchers esv
                ON esv.advance_voucher_id = av.advance_voucher_id
            WHERE et.event_id = :eventId
            GROUP BY et.task_id, et.task_name, et.status, et.assigned_member_id, et.assigned_branch_id, et.advance_budget, et.deadline
            ORDER BY et.deadline ASC, et.task_id ASC
            """, nativeQuery = true)
    List<TaskBudgetAggregateProjection> aggregateTaskBudgetsByEventId(@Param("eventId") String eventId);

    /**
     * Projection for US-57 lock precheck: settlement vouchers requiring explanation.
     */
    interface UnresolvedSettlementProjection {
        String getSettlementVoucherId();
        String getAdvanceVoucherId();
        String getTaskId();
        String getTaskName();
        String getRecipientMemberId();
        BigDecimal getActualExpenseAmount();
        BigDecimal getDifferenceAmount();
        String getStatus();
        String getRejectionReason();
    }

    @Query(value = """
            SELECT
                esv.settlement_voucher_id AS settlementVoucherId,
                av.advance_voucher_id AS advanceVoucherId,
                et.task_id AS taskId,
                et.task_name AS taskName,
                av.recipient_member_id AS recipientMemberId,
                esv.actual_expense_amount AS actualExpenseAmount,
                esv.difference_amount AS differenceAmount,
                esv.status AS status,
                esv.rejection_reason AS rejectionReason
            FROM expense_settlement_vouchers esv
            JOIN advance_vouchers av ON esv.advance_voucher_id = av.advance_voucher_id
            JOIN event_tasks et ON av.task_id = et.task_id
            WHERE et.event_id = :eventId
              AND esv.status IN ('NeedsExplanation', 'CanGiaiTrinh')
            ORDER BY esv.created_at ASC
            """, nativeQuery = true)
    List<UnresolvedSettlementProjection> findUnresolvedSettlementsByEventId(@Param("eventId") String eventId);

    /**
     * Projection for US-57 lock precheck: advance vouchers not yet settled.
     */
    interface UnsettledAdvanceProjection {
        String getAdvanceVoucherId();
        String getTaskId();
        String getTaskName();
        String getRecipientMemberId();
        BigDecimal getAdvanceAmount();
        String getStatus();
        Instant getSettlementDeadline();
    }

    @Query(value = """
            SELECT
                av.advance_voucher_id AS advanceVoucherId,
                et.task_id AS taskId,
                et.task_name AS taskName,
                av.recipient_member_id AS recipientMemberId,
                av.advance_amount AS advanceAmount,
                CASE WHEN esv.status = 'Valid' AND esv.difference_amount <> 0
                     THEN 'ChoDoiSoat' ELSE av.status END AS status,
                av.settlement_deadline AS settlementDeadline
            FROM advance_vouchers av
            JOIN event_tasks et ON av.task_id = et.task_id
            LEFT JOIN expense_settlement_vouchers esv ON esv.advance_voucher_id = av.advance_voucher_id
            WHERE et.event_id = :eventId
              AND av.status NOT IN ('DaHuy', 'Cancelled')
              AND (av.status NOT IN ('DaTatToan', 'Settled')
                   OR (esv.status = 'Valid' AND esv.difference_amount <> 0))
            ORDER BY av.created_at ASC
            """, nativeQuery = true)
    List<UnsettledAdvanceProjection> findUnsettledAdvancesByEventId(@Param("eventId") String eventId);

    /**
     * Projection for US-14 transparency report: verified/settled actual expense details.
     */
    interface ActualExpenseDetailProjection {
        String getSettlementVoucherId();
        String getAdvanceVoucherId();
        String getTaskId();
        String getTaskName();
        String getRecipientMemberId();
        String getRecipientMemberName();
        BigDecimal getAdvanceAmount();
        BigDecimal getActualExpenseAmount();
        BigDecimal getDifferenceAmount();
        String getStatus();
        String getExpenseNotes();
        String getInvoiceAttachmentUrl();
        Instant getSettledAt();
    }

    /**
     * Retrieves verified/settled actual expense settlement vouchers for an event (US-14).
     */
    @Query(value = """
            SELECT
                esv.settlement_voucher_id AS settlementVoucherId,
                av.advance_voucher_id AS advanceVoucherId,
                et.task_id AS taskId,
                et.task_name AS taskName,
                av.recipient_member_id AS recipientMemberId,
                m.full_name AS recipientMemberName,
                av.advance_amount AS advanceAmount,
                esv.actual_expense_amount AS actualExpenseAmount,
                esv.difference_amount AS differenceAmount,
                esv.status AS status,
                esv.expense_notes AS expenseNotes,
                esv.invoice_attachment_url AS invoiceAttachmentUrl,
                COALESCE(esv.settled_at, esv.updated_at, esv.created_at) AS settledAt
            FROM expense_settlement_vouchers esv
            JOIN advance_vouchers av ON esv.advance_voucher_id = av.advance_voucher_id
            JOIN event_tasks et ON av.task_id = et.task_id
            LEFT JOIN members m ON av.recipient_member_id = m.member_id
            WHERE et.event_id = :eventId
              AND esv.status IN ('Valid', 'Settled', 'HopLe', 'DaTatToan')
            ORDER BY COALESCE(esv.settled_at, esv.updated_at, esv.created_at) ASC, esv.settlement_voucher_id ASC
            """, nativeQuery = true)
    List<ActualExpenseDetailProjection> findActualExpenseDetailsByEventId(@Param("eventId") String eventId);

    /**
     * Projection for US-14 transparency report: unverified/pending expense vouchers awaiting review or explanation.
     */
    interface PendingExpenseSummaryProjection {
        BigDecimal getPendingExpenseAmount();
        Integer getPendingExpenseCount();
    }

    /**
     * Summarizes unverified/pending expense vouchers for an event so members have visibility into pending settlements (US-14).
     */
    @Query(value = """
            SELECT
                COALESCE(SUM(esv.actual_expense_amount), 0) AS pendingExpenseAmount,
                CAST(COUNT(esv.settlement_voucher_id) AS integer) AS pendingExpenseCount
            FROM expense_settlement_vouchers esv
            JOIN advance_vouchers av ON esv.advance_voucher_id = av.advance_voucher_id
            JOIN event_tasks et ON av.task_id = et.task_id
            WHERE et.event_id = :eventId
              AND esv.status IN ('ChoDoiSoat', 'PendingReview', 'NeedsExplanation', 'CanGiaiTrinh')
            """, nativeQuery = true)
    PendingExpenseSummaryProjection summarizePendingExpensesByEventId(@Param("eventId") String eventId);

    // Background lifecycle scan across clans. A concurrent completion or refusal wins.
    @Modifying
    @Query("update EventTask t set t.status = :target where t.status = :source and t.deadline < :now")
    int transitionExpired(@Param("source") TaskStatus source, @Param("target") TaskStatus target,
                          @Param("now") Instant now);
}
