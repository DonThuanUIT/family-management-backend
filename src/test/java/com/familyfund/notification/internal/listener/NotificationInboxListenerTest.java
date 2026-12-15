package com.familyfund.notification.internal.listener;

import org.junit.jupiter.api.Tag;

import com.familyfund.event.api.dto.AssignableRoleCode;
import com.familyfund.event.api.dto.RoleActionType;
import com.familyfund.event.api.event.DeathAnniversaryReminderIssuedDomainEvent;
import com.familyfund.event.api.event.EventOpenedDomainEvent;
import com.familyfund.event.api.event.EventScheduleChangedDomainEvent;
import com.familyfund.event.api.event.RegistrationReviewedDomainEvent;
import com.familyfund.event.api.event.RoleChangedDomainEvent;
import com.familyfund.event.api.event.TaskAssignedDomainEvent;
import com.familyfund.event.api.event.TaskProgressAlertIssuedDomainEvent;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.api.dto.BranchSummaryDto;
import com.familyfund.identity.api.IdentityRoleCommandService;
import com.familyfund.identity.api.dto.AccountSummaryDto;
import com.familyfund.identity.api.event.JoinRequestReviewedDomainEvent;
import com.familyfund.identity.api.event.JoinRequestSubmittedDomainEvent;
import com.familyfund.notification.api.NotificationCategory;
import com.familyfund.notification.api.NotificationCommand;
import com.familyfund.notification.api.NotificationService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests of {@link NotificationInboxListener} (US-39): which account receives which category for each
 * {@code event::api} domain event.
 */
@ExtendWith(MockitoExtension.class)
@Tag("unit")
class NotificationInboxListenerTest {

    private static final String CLAN = "CLAN_NTF_LST";
    private static final String EVENT_ID = "EVT_LST_01";
    private static final String TASK_ID = "TSK_LST_01";
    private static final String BRANCH_ID = "BR_LST_01";

    @Mock
    private NotificationService notificationService;
    @Mock
    private IdentityRoleCommandService identityRoleCommandService;
    @Mock
    private GenealogyQueryService genealogyQueryService;

    @InjectMocks
    private NotificationInboxListener listener;

    private AccountSummaryDto account(String accountId, String memberId) {
        return new AccountSummaryDto(accountId, memberId, "0900000000", null, "Active", Set.of());
    }

    private List<NotificationCommand> capturedCommands(int expected) {
        ArgumentCaptor<NotificationCommand> captor = ArgumentCaptor.forClass(NotificationCommand.class);
        verify(notificationService, times(expected)).notify(captor.capture());
        return captor.getAllValues();
    }

    // ------------------------------------------------------------------ events

    @Test
    @DisplayName("an opened event notifies every active account of the clan in the Event category")
    void eventOpenedFansOutToClan() {
        when(identityRoleCommandService.findActiveAccountsByClan(CLAN))
                .thenReturn(List.of(account("ACC_1", "MEM_1"), account("ACC_2", "MEM_2")));

        listener.onEventOpened(new EventOpenedDomainEvent(EVENT_ID, CLAN, "Giỗ tổ",
                Instant.parse("2026-04-20T03:00:00Z"), "10/03", "Nhà thờ họ", "ACC_HEAD"));

        List<NotificationCommand> commands = capturedCommands(2);
        assertThat(commands).extracting(NotificationCommand::recipientAccountId)
                .containsExactly("ACC_1", "ACC_2");
        assertThat(commands).allSatisfy(command -> {
            assertThat(command.category()).isEqualTo(NotificationCategory.Event);
            assertThat(command.clanId()).isEqualTo(CLAN);
            assertThat(command.referenceType()).isEqualTo("EVENT");
            assertThat(command.referenceId()).isEqualTo(EVENT_ID);
            assertThat(command.title()).isEqualTo("Sự kiện mới: Giỗ tổ");
            assertThat(command.content()).contains("Giỗ tổ").contains("Nhà thờ họ");
        });
    }

    @Test
    @DisplayName("an opened event in a clan without accounts produces no notification")
    void eventOpenedWithoutAccountsDoesNothing() {
        when(identityRoleCommandService.findActiveAccountsByClan(CLAN)).thenReturn(List.of());

        listener.onEventOpened(new EventOpenedDomainEvent(EVENT_ID, CLAN, "Giỗ tổ", null, null, null, "ACC_HEAD"));

        verifyNoInteractions(notificationService);
    }

    @Test
    @DisplayName("an event with a blank clan id is ignored")
    void eventOpenedWithoutClanIsIgnored() {
        listener.onEventOpened(new EventOpenedDomainEvent(EVENT_ID, "  ", "Giỗ tổ", null, null, null, null));

        verifyNoInteractions(notificationService, identityRoleCommandService);
    }

    @Test
    @DisplayName("a schedule change forwards the change summary to the whole clan")
    void scheduleChangedFansOutContentChanges() {
        when(identityRoleCommandService.findActiveAccountsByClan(CLAN))
                .thenReturn(List.of(account("ACC_1", "MEM_1")));

        listener.onEventScheduleChanged(new EventScheduleChangedDomainEvent(
                EVENT_ID, CLAN, "Giỗ tổ", "Đổi giờ", "Lịch trình dời sang 08:00", "ACC_HEAD"));

        NotificationCommand command = capturedCommands(1).getFirst();
        assertThat(command.category()).isEqualTo(NotificationCategory.Event);
        assertThat(command.title()).isEqualTo("Thay đổi lịch trình: Giỗ tổ");
        assertThat(command.content()).isEqualTo("Lịch trình dời sang 08:00");
    }

    @Test
    @DisplayName("a schedule change without a summary still sends a generic body")
    void scheduleChangedWithoutSummaryUsesFallbackBody() {
        when(identityRoleCommandService.findActiveAccountsByClan(CLAN))
                .thenReturn(List.of(account("ACC_1", "MEM_1")));

        listener.onEventScheduleChanged(new EventScheduleChangedDomainEvent(
                EVENT_ID, CLAN, "Giỗ tổ", null, "  ", null));

        assertThat(capturedCommands(1).getFirst().content())
                .isEqualTo("Sự kiện 'Giỗ tổ' vừa được cập nhật lịch trình.");
    }

    // ------------------------------------------------------------------ tasks

    @Test
    @DisplayName("a task assignment notifies the assignee and the assigned branch, without duplicates")
    void taskAssignedNotifiesAssigneeAndBranch() {
        when(identityRoleCommandService.findAccountByMemberId("MEM_ASSIGNEE"))
                .thenReturn(Optional.of(account("ACC_ASSIGNEE", "MEM_ASSIGNEE")));
        when(genealogyQueryService.getMemberIdsByBranch(CLAN, BRANCH_ID))
                .thenReturn(List.of("MEM_ASSIGNEE", "MEM_OTHER"));
        when(identityRoleCommandService.findAccountsByMemberIds(List.of("MEM_ASSIGNEE", "MEM_OTHER")))
                .thenReturn(Map.of(
                        "MEM_ASSIGNEE", account("ACC_ASSIGNEE", "MEM_ASSIGNEE"),
                        "MEM_OTHER", account("ACC_OTHER", "MEM_OTHER")));

        listener.onTaskAssigned(new TaskAssignedDomainEvent(EVENT_ID, CLAN, "Giỗ tổ", TASK_ID,
                "Chuẩn bị mâm cỗ", "MEM_ASSIGNEE", BRANCH_ID, new BigDecimal("3500000.00"),
                Instant.parse("2026-04-20T03:00:00Z"), "ACC_HEAD"));

        List<NotificationCommand> commands = capturedCommands(2);
        assertThat(commands).extracting(NotificationCommand::recipientAccountId)
                .containsExactly("ACC_ASSIGNEE", "ACC_OTHER");
        assertThat(commands).allSatisfy(command -> {
            assertThat(command.category()).isEqualTo(NotificationCategory.Task);
            assertThat(command.referenceType()).isEqualTo("TASK");
            assertThat(command.referenceId()).isEqualTo(TASK_ID);
            assertThat(command.title()).isEqualTo("Bạn được giao việc: Chuẩn bị mâm cỗ");
            assertThat(command.content()).contains("Giỗ tổ").contains("Chuẩn bị mâm cỗ").contains("20/04/2026");
        });
    }

    @Test
    @DisplayName("a task assignment to members without accounts produces no notification")
    void taskAssignedWithoutAccountsDoesNothing() {
        when(identityRoleCommandService.findAccountByMemberId("MEM_ASSIGNEE")).thenReturn(Optional.empty());
        when(genealogyQueryService.getMemberIdsByBranch(CLAN, BRANCH_ID)).thenReturn(List.of());

        listener.onTaskAssigned(new TaskAssignedDomainEvent(EVENT_ID, CLAN, "Giỗ tổ", TASK_ID,
                "Chuẩn bị mâm cỗ", "MEM_ASSIGNEE", BRANCH_ID, null, null, "ACC_HEAD"));

        verifyNoInteractions(notificationService);
    }

    @Test
    @DisplayName("a progress alert reuses the title/content rendered by the issuer")
    void taskProgressAlertReusesIssuerText() {
        listener.onTaskProgressAlertIssued(new TaskProgressAlertIssuedDomainEvent(
                CLAN, EVENT_ID, TASK_ID, "Chuẩn bị mâm cỗ", "Reminder24H",
                "Cảnh báo tiến độ: Chuẩn bị mâm cỗ",
                "Công việc còn 24 giờ, phụ trách: Nguyễn Văn Em",
                "MEM_ASSIGNEE", "ACC_ASSIGNEE"));

        NotificationCommand command = capturedCommands(1).getFirst();
        assertThat(command.recipientAccountId()).isEqualTo("ACC_ASSIGNEE");
        assertThat(command.category()).isEqualTo(NotificationCategory.Task);
        assertThat(command.title()).isEqualTo("Cảnh báo tiến độ: Chuẩn bị mâm cỗ");
        assertThat(command.content()).isEqualTo("Công việc còn 24 giờ, phụ trách: Nguyễn Văn Em");
        assertThat(command.referenceId()).isEqualTo(TASK_ID);
    }

    @Test
    @DisplayName("a progress alert without a recipient account is ignored")
    void taskProgressAlertWithoutAccountIsIgnored() {
        listener.onTaskProgressAlertIssued(new TaskProgressAlertIssuedDomainEvent(
                CLAN, EVENT_ID, TASK_ID, "Chuẩn bị mâm cỗ", "OverdueAlert12H",
                "title", "content", null, null));

        verifyNoInteractions(notificationService);
    }

    // ------------------------------------------------------------------ roles

    @Test
    @DisplayName("a role change notifies the target account directly")
    void roleChangedUsesTargetAccount() {
        listener.onRoleChanged(new RoleChangedDomainEvent("AUD_1", CLAN, "ACC_ACTOR", "MEM_TARGET",
                "ACC_TARGET", RoleActionType.ASSIGN, AssignableRoleCode.HeadOfOrganizer,
                null, "EVT_1", "Giỗ tổ", "desc", Instant.now()));

        NotificationCommand command = capturedCommands(1).getFirst();
        assertThat(command.recipientAccountId()).isEqualTo("ACC_TARGET");
        assertThat(command.category()).isEqualTo(NotificationCategory.Event);
        assertThat(command.referenceType()).isEqualTo("ROLE");
        assertThat(command.content()).contains("HeadOfOrganizer").contains("Giỗ tổ");
    }

    @Test
    @DisplayName("a role change without a target account falls back to the member lookup")
    void roleChangedFallsBackToMember() {
        when(identityRoleCommandService.findAccountByMemberId("MEM_TARGET"))
                .thenReturn(Optional.of(account("ACC_FROM_MEMBER", "MEM_TARGET")));

        listener.onRoleChanged(new RoleChangedDomainEvent("AUD_2", CLAN, "ACC_ACTOR", "MEM_TARGET",
                null, RoleActionType.REVOKE, AssignableRoleCode.ROLE_BRANCH_HEAD,
                null, null, null, null, Instant.now()));

        NotificationCommand command = capturedCommands(1).getFirst();
        assertThat(command.recipientAccountId()).isEqualTo("ACC_FROM_MEMBER");
        assertThat(command.content()).contains("bị thu hồi");
    }

    @Test
    @DisplayName("a role change for a member with no account is ignored")
    void roleChangedWithoutAccountIsIgnored() {
        when(identityRoleCommandService.findAccountByMemberId("MEM_TARGET")).thenReturn(Optional.empty());

        listener.onRoleChanged(new RoleChangedDomainEvent("AUD_3", CLAN, "ACC_ACTOR", "MEM_TARGET",
                null, RoleActionType.ASSIGN, AssignableRoleCode.OrganizerMember,
                null, null, null, null, Instant.now()));

        verifyNoInteractions(notificationService);
    }

    // ------------------------------------------------------------------ death anniversaries (US-40)

    @Test
    @DisplayName("a death-anniversary reminder fills the inbox of every resolved recipient")
    void deathAnniversaryReminderFansOut() {
        listener.onDeathAnniversaryReminderIssued(new DeathAnniversaryReminderIssuedDomainEvent(
                CLAN, "MEM_GIO", "Cụ Nguyễn Văn An", BRANCH_ID, "Chi Một",
                java.time.LocalDate.of(2026, 4, 2), 2026, "15/02 Bính Ngọ", 14, 14,
                "Nhắc giỗ Cụ Nguyễn Văn An — còn 14 ngày",
                "Ngày giỗ Cụ Nguyễn Văn An: 15/02 Bính Ngọ, rơi vào 2026-04-02 — còn 14 ngày.",
                List.of("ACC_REP", "ACC_MEMBER")));

        List<NotificationCommand> commands = capturedCommands(2);
        assertThat(commands).extracting(NotificationCommand::recipientAccountId)
                .containsExactly("ACC_REP", "ACC_MEMBER");
        assertThat(commands).allSatisfy(command -> {
            assertThat(command.category()).isEqualTo(NotificationCategory.Event);
            assertThat(command.clanId()).isEqualTo(CLAN);
            assertThat(command.title()).isEqualTo("Nhắc giỗ Cụ Nguyễn Văn An — còn 14 ngày");
            assertThat(command.content()).contains("15/02 Bính Ngọ").contains("còn 14 ngày");
            assertThat(command.referenceType()).isEqualTo("DEATH_ANNIVERSARY");
            assertThat(command.referenceId()).isEqualTo("MEM_GIO");
        });
    }

    @Test
    @DisplayName("a death-anniversary reminder without recipients writes nothing")
    void deathAnniversaryReminderWithoutRecipients() {
        listener.onDeathAnniversaryReminderIssued(new DeathAnniversaryReminderIssuedDomainEvent(
                CLAN, "MEM_GIO", "Cụ Nguyễn Văn An", BRANCH_ID, "Chi Một",
                java.time.LocalDate.of(2026, 4, 2), 2026, "15/02 Bính Ngọ", 3, 3,
                "title", "content", List.of()));

        verifyNoInteractions(notificationService);
    }

    @Test
    @DisplayName("a death-anniversary reminder with a blank clan is ignored")
    void deathAnniversaryReminderWithoutClan() {
        listener.onDeathAnniversaryReminderIssued(new DeathAnniversaryReminderIssuedDomainEvent(
                "  ", "MEM_GIO", "Cụ Nguyễn Văn An", BRANCH_ID, "Chi Một",
                java.time.LocalDate.of(2026, 4, 2), 2026, "15/02 Bính Ngọ", 3, 3,
                "title", "content", List.of("ACC_REP")));

        verifyNoInteractions(notificationService);
    }

    // ------------------------------------------------------------------ resilience

    @Test
    @DisplayName("a failure for one recipient does not stop the fan-out")
    void failureOnOneRecipientIsIsolated() {
        when(identityRoleCommandService.findActiveAccountsByClan(CLAN))
                .thenReturn(List.of(account("ACC_1", "MEM_1"), account("ACC_2", "MEM_2")));
        when(notificationService.notify(any(NotificationCommand.class)))
                .thenThrow(new IllegalStateException("db down"))
                .thenReturn("NTC_2");

        listener.onEventOpened(new EventOpenedDomainEvent(EVENT_ID, CLAN, "Giỗ tổ", null, null, null, "ACC_HEAD"));

        verify(notificationService, times(2)).notify(any(NotificationCommand.class));
    }

    // ------------------------------------------------------------------ review events (issue #289)

    @Test
    @DisplayName("a submitted join request notifies clan head, admin, and branch representative without duplicates")
    void joinRequestSubmittedNotifiesReviewers() {
        AccountSummaryDto clanHead = new AccountSummaryDto("ACC_HEAD", "MEM_HEAD", "0900000001", null, "Active", Set.of("ROLE_CLAN_HEAD"));
        AccountSummaryDto admin = new AccountSummaryDto("ACC_ADMIN", "MEM_ADMIN", "0900000002", null, "Active", Set.of("ROLE_ADMIN"));
        AccountSummaryDto member = new AccountSummaryDto("ACC_MEMBER", "MEM_MEMBER", "0900000003", null, "Active", Set.of("ROLE_MEMBER"));
        AccountSummaryDto branchRep = new AccountSummaryDto("ACC_REP", "MEM_REP", "0900000004", null, "Active", Set.of("ROLE_BRANCH_HEAD"));

        when(identityRoleCommandService.findActiveAccountsByClan(CLAN))
                .thenReturn(List.of(clanHead, admin, member));
        when(genealogyQueryService.findBranchByIdAndClanId(BRANCH_ID, CLAN))
                .thenReturn(Optional.of(new BranchSummaryDto(BRANCH_ID, CLAN, "Chi Một", 1, "MEM_REP", "Trưởng chi")));
        when(identityRoleCommandService.findAccountByMemberId("MEM_REP"))
                .thenReturn(Optional.of(branchRep));

        listener.onJoinRequestSubmitted(new JoinRequestSubmittedDomainEvent(
                "JR_NEW_01", "ACC_APP", "Huỳnh CDE", "0867838376", CLAN,
                BRANCH_ID, "Chi Một", "ExistingBranchLeaf", Instant.now()));

        List<NotificationCommand> commands = capturedCommands(3);
        assertThat(commands).extracting(NotificationCommand::recipientAccountId)
                .containsExactly("ACC_HEAD", "ACC_ADMIN", "ACC_REP");
        assertThat(commands).allSatisfy(command -> {
            assertThat(command.clanId()).isEqualTo(CLAN);
            assertThat(command.category()).isEqualTo(NotificationCategory.Event);
            assertThat(command.referenceType()).isEqualTo("JOIN_REQUEST");
            assertThat(command.referenceId()).isEqualTo("JR_NEW_01");
            assertThat(command.title()).isEqualTo("Đơn xin gia nhập mới: Huỳnh CDE");
            assertThat(command.content()).contains("Huỳnh CDE").contains("Chi Một");
        });
    }

    @Test
    @DisplayName("a submitted join request deduplicates when branch representative is also clan head")
    void joinRequestSubmittedDeduplicatesClanHeadAndBranchRep() {
        AccountSummaryDto clanHead = new AccountSummaryDto("ACC_HEAD", "MEM_HEAD", "0900000001", null, "Active", Set.of("ROLE_CLAN_HEAD"));
        when(identityRoleCommandService.findActiveAccountsByClan(CLAN)).thenReturn(List.of(clanHead));
        when(genealogyQueryService.findBranchByIdAndClanId(BRANCH_ID, CLAN))
                .thenReturn(Optional.of(new BranchSummaryDto(BRANCH_ID, CLAN, "Nhánh Gốc", 1, "MEM_HEAD", "Trưởng tộc")));
        when(identityRoleCommandService.findAccountByMemberId("MEM_HEAD"))
                .thenReturn(Optional.of(clanHead));

        listener.onJoinRequestSubmitted(new JoinRequestSubmittedDomainEvent(
                "JR_NEW_02", "ACC_APP", "Huỳnh CDE", "0867838376", CLAN,
                BRANCH_ID, "Nhánh Gốc", "ExistingBranchLeaf", Instant.now()));

        List<NotificationCommand> commands = capturedCommands(1);
        assertThat(commands.getFirst().recipientAccountId()).isEqualTo("ACC_HEAD");
    }

    @Test
    @DisplayName("a submitted join request missing clan or requestId is ignored")
    void joinRequestSubmittedMissingKeysIgnored() {
        listener.onJoinRequestSubmitted(new JoinRequestSubmittedDomainEvent(
                "  ", "ACC_APP", "Huỳnh CDE", "0867838376", CLAN,
                BRANCH_ID, "Chi Một", "ExistingBranchLeaf", Instant.now()));
        listener.onJoinRequestSubmitted(new JoinRequestSubmittedDomainEvent(
                "JR_NEW_03", "ACC_APP", "Huỳnh CDE", "0867838376", "  ",
                BRANCH_ID, "Chi Một", "ExistingBranchLeaf", Instant.now()));

        verifyNoInteractions(notificationService);
    }

    @Test
    @DisplayName("an approved join request notifies the applicant with the branch name")
    void joinRequestApprovedNotifiesApplicant() {
        listener.onJoinRequestReviewed(new JoinRequestReviewedDomainEvent(
                "JR_01", "ACC_APP", "0900000001", "Nguyễn Văn Tân", CLAN,
                BRANCH_ID, "Chi Một", true, null, "MEM_NEW", "ACC_HEAD", Instant.now()));

        NotificationCommand command = capturedCommands(1).getFirst();
        assertThat(command.clanId()).isEqualTo(CLAN);
        assertThat(command.recipientAccountId()).isEqualTo("ACC_APP");
        assertThat(command.category()).isEqualTo(NotificationCategory.Event);
        assertThat(command.referenceType()).isEqualTo("JOIN_REQUEST");
        assertThat(command.referenceId()).isEqualTo("JR_01");
        assertThat(command.title()).isEqualTo("Đơn gia nhập dòng họ đã được phê duyệt");
        assertThat(command.content()).contains("Chi Một");
    }

    @Test
    @DisplayName("a rejected join request notifies the applicant with the rejection reason")
    void joinRequestRejectedNotifiesApplicantWithReason() {
        listener.onJoinRequestReviewed(new JoinRequestReviewedDomainEvent(
                "JR_02", "ACC_APP", "0900000001", "Nguyễn Văn Tân", CLAN,
                BRANCH_ID, "Chi Một", false, "Chưa đủ thông tin xác minh", null, "ACC_HEAD", Instant.now()));

        NotificationCommand command = capturedCommands(1).getFirst();
        assertThat(command.category()).isEqualTo(NotificationCategory.Event);
        assertThat(command.referenceType()).isEqualTo("JOIN_REQUEST");
        assertThat(command.referenceId()).isEqualTo("JR_02");
        assertThat(command.title()).isEqualTo("Đơn gia nhập dòng họ bị từ chối");
        assertThat(command.content()).contains("Chưa đủ thông tin xác minh");
    }

    @Test
    @DisplayName("a join request review missing clan or account is ignored")
    void joinRequestReviewMissingRequiredFieldsIgnored() {
        listener.onJoinRequestReviewed(new JoinRequestReviewedDomainEvent(
                "JR_03", "  ", "0900000001", "Nguyễn Văn Tân", CLAN,
                BRANCH_ID, "Chi Một", true, null, "MEM_NEW", "ACC_HEAD", Instant.now()));
        listener.onJoinRequestReviewed(new JoinRequestReviewedDomainEvent(
                "JR_04", "ACC_APP", "0900000001", "Nguyễn Văn Tân", "  ",
                BRANCH_ID, "Chi Một", true, null, "MEM_NEW", "ACC_HEAD", Instant.now()));

        verifyNoInteractions(notificationService);
    }

    @Test
    @DisplayName("an approved registration review notifies the representative member's account")
    void registrationApprovedNotifiesRepresentative() {
        when(identityRoleCommandService.findAccountByMemberId("MEM_REP"))
                .thenReturn(Optional.of(account("ACC_REP", "MEM_REP")));

        listener.onRegistrationReviewed(new RegistrationReviewedDomainEvent(
                "REG_01", EVENT_ID, CLAN, "MEM_REP", true, "ACC_HEAD", null, Instant.now()));

        NotificationCommand command = capturedCommands(1).getFirst();
        assertThat(command.clanId()).isEqualTo(CLAN);
        assertThat(command.recipientAccountId()).isEqualTo("ACC_REP");
        assertThat(command.category()).isEqualTo(NotificationCategory.Event);
        assertThat(command.referenceType()).isEqualTo("REGISTRATION");
        assertThat(command.referenceId()).isEqualTo("REG_01");
        assertThat(command.title()).isEqualTo("Yêu cầu thay đổi đăng ký sự kiện đã được duyệt");
        assertThat(command.content()).contains("REG_01");
    }

    @Test
    @DisplayName("a rejected registration review includes the rejection reason")
    void registrationRejectedNotifiesRepresentativeWithReason() {
        when(identityRoleCommandService.findAccountByMemberId("MEM_REP"))
                .thenReturn(Optional.of(account("ACC_REP", "MEM_REP")));

        listener.onRegistrationReviewed(new RegistrationReviewedDomainEvent(
                "REG_02", EVENT_ID, CLAN, "MEM_REP", false, "ACC_HEAD", "Đã chốt số lượng mâm cỗ", Instant.now()));

        NotificationCommand command = capturedCommands(1).getFirst();
        assertThat(command.title()).isEqualTo("Yêu cầu thay đổi đăng ký sự kiện bị từ chối");
        assertThat(command.content()).contains("REG_02").contains("Đã chốt số lượng mâm cỗ");
    }

    @Test
    @DisplayName("a registration review for a member without an account or missing keys is ignored")
    void registrationReviewWithoutAccountOrKeysIgnored() {
        when(identityRoleCommandService.findAccountByMemberId("MEM_NO_ACC")).thenReturn(Optional.empty());

        listener.onRegistrationReviewed(new RegistrationReviewedDomainEvent(
                "REG_03", EVENT_ID, CLAN, "MEM_NO_ACC", true, "ACC_HEAD", null, Instant.now()));
        listener.onRegistrationReviewed(new RegistrationReviewedDomainEvent(
                "REG_04", EVENT_ID, "  ", "MEM_REP", true, "ACC_HEAD", null, Instant.now()));
        listener.onRegistrationReviewed(new RegistrationReviewedDomainEvent(
                "REG_05", EVENT_ID, CLAN, "  ", true, "ACC_HEAD", null, Instant.now()));

        verifyNoInteractions(notificationService);
    }

    // ------------------------------------------------------------------ transaction contract (issue #289)

    @Test
    @DisplayName("every handler method uses @Async and @TransactionalEventListener(AFTER_COMMIT), never plain @EventListener")
    void allHandlersUseAsyncAfterCommit() {
        List<Method> handlers = Arrays.stream(NotificationInboxListener.class.getDeclaredMethods())
                .filter(m -> m.getName().startsWith("on"))
                .toList();

        assertThat(handlers).hasSize(10);
        assertThat(handlers).allSatisfy(method -> {
            assertThat(method.getAnnotation(EventListener.class))
                    .as("handler %s must not use plain @EventListener", method.getName())
                    .isNull();
            assertThat(method.getAnnotation(Async.class))
                    .as("handler %s must be @Async", method.getName())
                    .isNotNull();
            TransactionalEventListener txListener = method.getAnnotation(TransactionalEventListener.class);
            assertThat(txListener)
                    .as("handler %s must use @TransactionalEventListener", method.getName())
                    .isNotNull();
            assertThat(txListener.phase()).isEqualTo(TransactionPhase.AFTER_COMMIT);
            assertThat(txListener.fallbackExecution()).isFalse();
        });
    }
}
