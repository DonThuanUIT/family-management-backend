package com.familyfund.notification.internal.listener;

import com.familyfund.event.api.event.DeathAnniversaryReminderIssuedDomainEvent;
import com.familyfund.event.api.event.EventOpenedDomainEvent;
import com.familyfund.event.api.event.EventScheduleChangedDomainEvent;
import com.familyfund.event.api.event.RegistrationReviewedDomainEvent;
import com.familyfund.event.api.event.RoleChangedDomainEvent;
import com.familyfund.event.api.event.TaskAssignedDomainEvent;
import com.familyfund.event.api.event.TaskProgressAlertIssuedDomainEvent;
import com.familyfund.event.api.event.TaskRejectedDomainEvent;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.api.dto.BranchSummaryDto;
import com.familyfund.identity.api.IdentityRoleCommandService;
import com.familyfund.identity.api.dto.AccountSummaryDto;
import com.familyfund.identity.api.event.JoinRequestReviewedDomainEvent;
import com.familyfund.identity.api.event.JoinRequestSubmittedDomainEvent;
import com.familyfund.notification.api.NotificationCategory;
import com.familyfund.notification.api.NotificationCommand;
import com.familyfund.notification.api.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Turns the public domain events of the {@code event} module into rows of the personal inbox (US-39).
 *
 * <p>Why a listener instead of a direct call: the {@code event} module must not depend on the notification module
 * (the notification module already depends on {@code event::api}, so the reverse edge would be a cycle). The
 * listener consumes only {@code event::api} events and resolves recipients through {@code identity::api} /
 * {@code genealogy::api}, keeping the modular boundaries intact.</p>
 *
 * <p>Recipients per event:</p>
 * <ul>
 *   <li><b>Event opened / schedule changed</b> — every active account of the clan (category {@code Event}).</li>
 *   <li><b>Task assigned</b> — the assigned member's account, plus the accounts of all members of the assigned
 *       branch when the task is branch-wide (category {@code Task}).</li>
 *   <li><b>Task progress alert</b> (US-08 24h warning, US-47 12h escalation) — the account that already received
 *       the alert (category {@code Task}).</li>
 *   <li><b>Role changed</b> — the target account (category {@code Event}).</li>
 *   <li><b>Join request submitted</b> (US-17) — clan heads, admins, and target branch representative
 *       (category {@code Event}).</li>
 *   <li><b>Join request reviewed</b> (US-17) — the applicant's account (category {@code Event}).</li>
 *   <li><b>Registration modification/cancellation reviewed</b> (US-06) — the representative member's account
 *       (category {@code Event}).</li>
 * </ul>
 *
 * <p>Every listener runs with {@code @Async} and {@code @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)}
 * so no phantom notifications are persisted when the publishing database transaction rolls back. Each notification is
 * written independently: a failure on one recipient is logged and does not stop the fan-out, and the listener never
 * rethrows into the publishing transaction.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.notification.inbox.enabled", havingValue = "true", matchIfMissing = true)
public class NotificationInboxListener {

    private static final DateTimeFormatter DATE_FORMAT =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(ZoneId.of("Asia/Ho_Chi_Minh"));
    private static final String REFERENCE_EVENT = "EVENT";
    private static final String REFERENCE_TASK = "TASK";
    private static final String REFERENCE_ROLE = "ROLE";
    private static final String REFERENCE_DEATH_ANNIVERSARY = "DEATH_ANNIVERSARY";
    private static final String REFERENCE_JOIN_REQUEST = "JOIN_REQUEST";
    private static final String REFERENCE_REGISTRATION = "REGISTRATION";

    private final NotificationService notificationService;
    private final IdentityRoleCommandService identityRoleCommandService;
    private final GenealogyQueryService genealogyQueryService;

    /** An event opened for registration: broadcast to the whole clan. */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onEventOpened(EventOpenedDomainEvent event) {
        if (event == null || isBlank(event.clanId())) {
            return;
        }
        String eventName = safeName(event.eventName(), event.eventId());
        String title = "Sự kiện mới: " + eventName;
        StringBuilder content = new StringBuilder("Sự kiện '").append(eventName).append("' đã mở đăng ký");
        if (event.eventDatetime() != null) {
            content.append(", diễn ra lúc ").append(DATE_FORMAT.format(event.eventDatetime()));
        }
        if (!isBlank(event.location())) {
            content.append(" tại ").append(event.location().trim());
        }
        content.append('.');
        broadcastToClan(event.clanId(), NotificationCategory.Event, title, content.toString(),
                REFERENCE_EVENT, event.eventId());
    }

    /** An event's schedule or location changed: broadcast to the whole clan. */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onEventScheduleChanged(EventScheduleChangedDomainEvent event) {
        if (event == null || isBlank(event.clanId())) {
            return;
        }
        String eventName = safeName(event.eventName(), event.eventId());
        String title = "Thay đổi lịch trình: " + eventName;
        String content = isBlank(event.contentChanges())
                ? "Sự kiện '" + eventName + "' vừa được cập nhật lịch trình."
                : event.contentChanges().trim();
        broadcastToClan(event.clanId(), NotificationCategory.Event, title, content,
                REFERENCE_EVENT, event.eventId());
    }

    /** A task was assigned to a member and/or a branch. */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onTaskAssigned(TaskAssignedDomainEvent event) {
        if (event == null || isBlank(event.clanId()) || isBlank(event.taskId())) {
            return;
        }
        Set<String> accountIds = new LinkedHashSet<>();

        if (!isBlank(event.assignedMemberId())) {
            identityRoleCommandService.findAccountByMemberId(event.assignedMemberId().trim())
                    .map(AccountSummaryDto::accountId)
                    .ifPresent(accountIds::add);
        }
        if (!isBlank(event.assignedBranchId())) {
            genealogyQueryService.findBranchByIdAndClanId(event.assignedBranchId().trim(),event.clanId())
                .map(com.familyfund.genealogy.api.dto.BranchSummaryDto::representativeMemberId)
                .flatMap(identityRoleCommandService::findAccountByMemberId)
                .map(AccountSummaryDto::accountId).ifPresent(accountIds::add);
            List<String> branchMemberIds = genealogyQueryService
                    .getMemberIdsByBranch(event.clanId().trim(), event.assignedBranchId().trim());
            if (branchMemberIds != null && !branchMemberIds.isEmpty()) {
                identityRoleCommandService.findAccountsByMemberIds(branchMemberIds).values().stream()
                        .map(AccountSummaryDto::accountId)
                        .forEach(accountIds::add);
            }
        }
        if (accountIds.isEmpty()) {
            log.debug("US-39: task [{}] has no account to notify", event.taskId());
            return;
        }

        String taskName = safeName(event.taskName(), event.taskId());
        String eventName = safeName(event.eventName(), event.eventId());
        String title = "Bạn được giao việc: " + taskName;
        StringBuilder content = new StringBuilder("Sự kiện '").append(eventName)
                .append("': công việc '").append(taskName).append("'");
        if (event.deadline() != null) {
            content.append(", hạn chót ").append(DATE_FORMAT.format(event.deadline()));
        }
        content.append('.');

        accountIds.forEach(accountId -> notifyQuietly(NotificationCommand.builder()
                .clanId(event.clanId().trim())
                .recipientAccountId(accountId)
                .category(NotificationCategory.Task)
                .title(title)
                .content(content.toString())
                .referenceType(REFERENCE_TASK)
                .referenceId(event.taskId())
                .build()));
    }

    /** US-44: reuse the existing inbox after the task refusal commits. */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onTaskRejected(TaskRejectedDomainEvent event) {
        if (event == null || isBlank(event.clanId()) || isBlank(event.taskId())) {
            return;
        }
        Set<String> recipients = new LinkedHashSet<>();
        if (!isBlank(event.createdByAccountId())) {
            recipients.add(event.createdByAccountId());
        }
        for (String id : event.organizerMemberIds()) {
            identityRoleCommandService.findAccountByMemberId(id).map(AccountSummaryDto::accountId).ifPresent(recipients::add);
        }
        recipients.forEach(id -> notifyQuietly(NotificationCommand.builder().clanId(event.clanId()).recipientAccountId(id)
                .category(NotificationCategory.Task).title("Công việc bị từ chối: " + event.taskName())
                .content("Công việc '" + event.taskName() + "' đã trở về Chưa giao. Lý do: " + event.reason())
                .referenceType(REFERENCE_TASK).referenceId(event.taskId()).build()));
    }

    /** A 24h progress warning (US-08) or a 12h overdue escalation (US-47) was issued. */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onTaskProgressAlertIssued(TaskProgressAlertIssuedDomainEvent event) {
        if (event == null || isBlank(event.clanId()) || isBlank(event.recipientAccountId())) {
            return;
        }
        notifyQuietly(NotificationCommand.builder()
                .clanId(event.clanId().trim())
                .recipientAccountId(event.recipientAccountId().trim())
                .category(NotificationCategory.Task)
                .title(isBlank(event.title()) ? "Cảnh báo tiến độ công việc" : event.title().trim())
                .content(isBlank(event.content()) ? "Công việc '" + safeName(event.taskName(), event.taskId()) + "'"
                        : event.content().trim())
                .referenceType(REFERENCE_TASK)
                .referenceId(event.taskId())
                .build());
    }

    /** A role was assigned or revoked. */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onRoleChanged(RoleChangedDomainEvent event) {
        if (event == null || isBlank(event.clanId())) {
            return;
        }
        String accountId = !isBlank(event.targetAccountId())
                ? event.targetAccountId().trim()
                : identityRoleCommandService.findAccountByMemberId(event.targetMemberId())
                        .map(AccountSummaryDto::accountId)
                        .orElse(null);
        if (isBlank(accountId)) {
            log.debug("US-39: role change [{}] has no linked account to notify", event.auditId());
            return;
        }

        String roleCode = event.roleCode() == null ? "" : event.roleCode().name();
        String action = event.actionType() == null ? "" : event.actionType().name().toUpperCase(Locale.ROOT);
        String title = "Vai trò của bạn đã thay đổi";
        String content = "Vai trò " + roleCode + (action.contains("REVOKE") ? " đã bị thu hồi" : " vừa được gán")
                + (isBlank(event.scopeName()) ? "." : " cho '" + event.scopeName().trim() + "'.");

        notifyQuietly(NotificationCommand.builder()
                .clanId(event.clanId().trim())
                .recipientAccountId(accountId)
                .category(NotificationCategory.Event)
                .title(title)
                .content(content)
                .referenceType(REFERENCE_ROLE)
                .referenceId(event.targetMemberId())
                .build());
    }

    /**
     * A death-anniversary reminder was issued by the daily job (US-40): one inbox row per recipient account that the
     * {@code event} module resolved (branch representative + members of the branch).
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onDeathAnniversaryReminderIssued(DeathAnniversaryReminderIssuedDomainEvent event) {
        if (event == null || isBlank(event.clanId()) || event.recipientAccountIds() == null) {
            return;
        }
        event.recipientAccountIds().forEach(accountId -> notifyQuietly(NotificationCommand.builder()
                .clanId(event.clanId().trim())
                .recipientAccountId(accountId)
                .category(NotificationCategory.Event)
                .title(isBlank(event.title()) ? "Nhắc ngày giỗ" : event.title().trim())
                .content(isBlank(event.content()) ? "Sắp tới ngày giỗ của thành viên trong dòng họ." : event.content().trim())
                .referenceType(REFERENCE_DEATH_ANNIVERSARY)
                .referenceId(event.memberId())
                .build()));
    }

    /** A new branch join request was submitted (US-17): notify clan heads, admins, and target branch representative. */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onJoinRequestSubmitted(JoinRequestSubmittedDomainEvent event) {
        if (event == null || isBlank(event.clanId()) || isBlank(event.requestId())) {
            return;
        }
        String clanId = event.clanId().trim();
        Set<String> recipientAccountIds = new LinkedHashSet<>();

        List<AccountSummaryDto> activeAccounts = identityRoleCommandService.findActiveAccountsByClan(clanId);
        if (activeAccounts != null) {
            for (AccountSummaryDto account : activeAccounts) {
                if (account != null && account.roles() != null
                        && (account.roles().contains("ROLE_CLAN_HEAD") || account.roles().contains("ROLE_ADMIN"))) {
                    recipientAccountIds.add(account.accountId());
                }
            }
        }

        if (!isBlank(event.targetBranchId())) {
            genealogyQueryService.findBranchByIdAndClanId(event.targetBranchId().trim(), clanId)
                    .map(BranchSummaryDto::representativeMemberId)
                    .filter(memberId -> !isBlank(memberId))
                    .flatMap(identityRoleCommandService::findAccountByMemberId)
                    .map(AccountSummaryDto::accountId)
                    .ifPresent(recipientAccountIds::add);
        }

        if (recipientAccountIds.isEmpty()) {
            log.debug("US-39: join request [{}] has no reviewer account to notify", event.requestId());
            return;
        }

        String applicantName = safeName(event.fullName(), event.phoneNumber());
        String title = "Đơn xin gia nhập mới: " + applicantName;
        String content = applicantName + " vừa gửi đơn xin gia nhập dòng họ"
                + (isBlank(event.targetBranchName()) ? "" : " vào nhánh '" + event.targetBranchName().trim() + "'")
                + ". Vui lòng xem xét và phê duyệt.";

        recipientAccountIds.forEach(accountId -> notifyQuietly(NotificationCommand.builder()
                .clanId(clanId)
                .recipientAccountId(accountId)
                .category(NotificationCategory.Event)
                .title(title)
                .content(content)
                .referenceType(REFERENCE_JOIN_REQUEST)
                .referenceId(event.requestId())
                .build()));
    }

    /** A branch join request was approved or rejected (US-17): notify the applicant after commit. */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onJoinRequestReviewed(JoinRequestReviewedDomainEvent event) {
        if (event == null || isBlank(event.clanId()) || isBlank(event.accountId())) {
            return;
        }
        String title;
        String content;
        if (event.approved()) {
            title = "Đơn gia nhập dòng họ đã được phê duyệt";
            content = "Đơn gia nhập dòng họ của bạn đã được phê duyệt"
                    + (isBlank(event.targetBranchName()) ? "." : " vào nhánh '" + event.targetBranchName().trim() + "'.");
        } else {
            title = "Đơn gia nhập dòng họ bị từ chối";
            content = "Đơn gia nhập dòng họ của bạn đã bị từ chối"
                    + (isBlank(event.rejectionReason()) ? "." : ". Lý do: " + event.rejectionReason().trim() + ".");
        }
        notifyQuietly(NotificationCommand.builder()
                .clanId(event.clanId().trim())
                .recipientAccountId(event.accountId().trim())
                .category(NotificationCategory.Event)
                .title(title)
                .content(content)
                .referenceType(REFERENCE_JOIN_REQUEST)
                .referenceId(event.requestId())
                .build());
    }

    /** A registration modification/cancellation request was reviewed (US-06): notify the representative after commit. */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onRegistrationReviewed(RegistrationReviewedDomainEvent event) {
        if (event == null || isBlank(event.clanId()) || isBlank(event.representativeMemberId())) {
            return;
        }
        String accountId = identityRoleCommandService.findAccountByMemberId(event.representativeMemberId().trim())
                .map(AccountSummaryDto::accountId)
                .orElse(null);
        if (isBlank(accountId)) {
            log.debug("US-39: registration review [{}] has no linked account to notify", event.registrationId());
            return;
        }
        String regLabel = safeName(event.registrationId(), event.eventId());
        String title;
        String content;
        if (event.approved()) {
            title = "Yêu cầu thay đổi đăng ký sự kiện đã được duyệt";
            content = "Yêu cầu thay đổi/huỷ đăng ký sự kiện (mã đăng ký: " + regLabel
                    + ") của bạn đã được Ban tổ chức phê duyệt.";
        } else {
            title = "Yêu cầu thay đổi đăng ký sự kiện bị từ chối";
            content = "Yêu cầu thay đổi/huỷ đăng ký sự kiện (mã đăng ký: " + regLabel
                    + ") của bạn đã bị từ chối"
                    + (isBlank(event.rejectionReason()) ? "." : ". Lý do: " + event.rejectionReason().trim() + ".");
        }
        notifyQuietly(NotificationCommand.builder()
                .clanId(event.clanId().trim())
                .recipientAccountId(accountId)
                .category(NotificationCategory.Event)
                .title(title)
                .content(content)
                .referenceType(REFERENCE_REGISTRATION)
                .referenceId(event.registrationId())
                .build());
    }

    // ------------------------------------------------------------------ helpers
    private void broadcastToClan(String clanId, NotificationCategory category, String title, String content,
                                 String referenceType, String referenceId) {
        List<AccountSummaryDto> accounts = identityRoleCommandService.findActiveAccountsByClan(clanId.trim());
        if (accounts.isEmpty()) {
            log.debug("US-39: clan [{}] has no active account to notify", clanId);
            return;
        }
        accounts.forEach(account -> notifyQuietly(NotificationCommand.builder()
                .clanId(clanId.trim())
                .recipientAccountId(account.accountId())
                .category(category)
                .title(title)
                .content(content)
                .referenceType(referenceType)
                .referenceId(referenceId)
                .build()));
    }

    private void notifyQuietly(NotificationCommand command) {
        try {
            notificationService.notify(command);
        } catch (RuntimeException ex) {
            log.warn("US-39: cannot persist notification for account {}: {}",
                    command.recipientAccountId(), ex.getMessage());
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String safeName(String name, String fallback) {
        return isBlank(name) ? (fallback == null ? "" : fallback) : name.trim();
    }
}
