package com.familyfund.finance.internal.service;

import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.event.api.EventQueryService;
import com.familyfund.event.api.dto.EventRole;
import com.familyfund.event.api.dto.EventSummaryDto;
import com.familyfund.event.api.dto.EventTaskSummaryDto;
import com.familyfund.event.api.dto.TaskStatus;
import com.familyfund.finance.api.dto.AdvanceVoucherStatus;
import com.familyfund.finance.internal.dto.request.ConfirmDisbursementRequest;
import com.familyfund.finance.internal.dto.request.CreateAdvanceVoucherRequest;
import com.familyfund.finance.internal.dto.response.AdvanceVoucherResponse;
import com.familyfund.finance.internal.entity.AdvanceVoucher;
import com.familyfund.finance.internal.repository.AdvanceVoucherRepository;
import com.familyfund.finance.internal.util.AdvanceVoucherIdGenerator;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.api.dto.MemberSummaryDto;
import com.familyfund.identity.api.IdentityRoleCommandService;
import com.familyfund.identity.api.dto.AccountSummaryDto;
import com.familyfund.notification.api.NotificationCategory;
import com.familyfund.notification.api.NotificationCommand;
import com.familyfund.notification.api.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Service implementation for managing event advance vouchers (US-46).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdvanceVoucherServiceImpl implements AdvanceVoucherService {

    private final AdvanceVoucherRepository advanceVoucherRepository;
    private final AdvanceVoucherIdGenerator advanceVoucherIdGenerator;
    private final EventQueryService eventQueryService;
    private final GenealogyQueryService genealogyQueryService;
    private final IdentityRoleCommandService identityRoleCommandService;
    private final NotificationService notificationService;
    private final CurrentUserProvider currentUserProvider;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AdvanceVoucherResponse createAdvanceVoucher(CreateAdvanceVoucherRequest request) {
        String clanId = TenantContext.getClanId();

        // 1. Kiểm tra sự tồn tại của hạng mục công việc (task)
        EventTaskSummaryDto task = eventQueryService.findTaskSummary(request.taskId())
                .orElseThrow(() -> new ResourceNotFoundException("Hạng mục công việc", "taskId", request.taskId()));

        // Kiểm tra đa dòng họ (multi-tenancy)
        if (clanId != null && !clanId.isBlank() && task.clanId() != null && !clanId.equals(task.clanId())) {
            throw new ResourceNotFoundException("Hạng mục công việc", "taskId", request.taskId());
        }
        String effectiveClanId = task.clanId() != null ? task.clanId() : clanId;

        // 2. Kiểm tra trạng thái sự kiện & công việc: không cho lập phiếu khi sự kiện đã đóng hoặc công việc chưa giao / đã xong
        if (eventQueryService.isEventClosed(task.eventId())) {
            throw new BusinessRuleException("Không thể lập phiếu tạm ứng cho sự kiện đã đóng (Closed)");
        }
        if (task.status() == TaskStatus.Unassigned) {
            throw new BusinessRuleException("Công việc chưa được phân công, không thể lập phiếu tạm ứng");
        }
        if (task.status() == TaskStatus.Completed) {
            throw new BusinessRuleException("Công việc đã hoàn thành, không thể lập thêm phiếu tạm ứng");
        }

        // 3. Phân quyền theo ngữ cảnh BTC: CLAN_HEAD / ADMIN hoặc nhân sự BTC sự kiện (HeadOfOrganizer, OrganizerMember, EventTreasurer)
        validateBtcAuthorization(task.eventId(), effectiveClanId);

        // 4. Kiểm tra thành viên nhận tiền (recipientMemberId) tồn tại trong cùng dòng họ và khớp người được giao việc (nếu giao cá nhân)
        MemberSummaryDto recipientMember = genealogyQueryService.findMemberSummary(request.recipientMemberId())
                .orElseThrow(() -> new ResourceNotFoundException("Thành viên nhận tiền tạm ứng", "recipientMemberId", request.recipientMemberId()));
        if (effectiveClanId != null && !effectiveClanId.equals(recipientMember.clanId())) {
            throw new ResourceNotFoundException("Thành viên nhận tiền tạm ứng", "recipientMemberId", request.recipientMemberId());
        }
        if (task.assignedMemberId() != null && !task.assignedMemberId().isBlank()
                && !task.assignedMemberId().equals(recipientMember.memberId())) {
            throw new BusinessRuleException("Người nhận tạm ứng phải là người được phân công thực hiện công việc này");
        }

        // 4b. Kiểm tra tổng số tiền tạm ứng không vượt quá định mức tạm ứng của công việc (nếu có định mức > 0)
        if (task.advanceBudget() != null && task.advanceBudget().compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal existingTotal = advanceVoucherRepository.findAllByTaskIdOrderByCreatedAtDesc(task.taskId()).stream()
                    .filter(v -> v.getStatus() != AdvanceVoucherStatus.DaHuy)
                    .map(AdvanceVoucher::getAdvanceAmount)
                    .filter(java.util.Objects::nonNull)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (existingTotal.add(request.advanceAmount()).compareTo(task.advanceBudget()) > 0) {
                throw new BusinessRuleException("Tổng số tiền tạm ứng vượt quá định mức tạm ứng của công việc");
            }
        }

        // 5. Kiểm tra tính hợp lệ của mốc thời gian: hạn nộp chứng từ phải sau ngày nhận tiền
        if (request.settlementDeadline().isBefore(request.receivedDate())) {
            throw new BusinessRuleException("Hạn nộp chứng từ quyết toán phải sau ngày nhận tiền tạm ứng");
        }

        // 6. Phát sinh hoặc xác thực mã phiếu tạm ứng (ADV...)
        String voucherId;
        if (request.advanceVoucherId() != null && !request.advanceVoucherId().isBlank()) {
            voucherId = request.advanceVoucherId().trim();
            if (advanceVoucherRepository.existsById(voucherId)) {
                throw new BusinessRuleException("Mã phiếu tạm ứng đã tồn tại: " + voucherId);
            }
        } else {
            voucherId = generateUniqueAdvanceVoucherId();
        }

        String creatorAccountId = currentUserProvider.currentAccountId().orElse("SYSTEM");

        AdvanceVoucher voucher = AdvanceVoucher.builder()
                .advanceVoucherId(voucherId)
                .taskId(task.taskId())
                .clanId(effectiveClanId)
                .recipientMemberId(recipientMember.memberId())
                .advanceAmount(request.advanceAmount())
                .receivedDate(request.receivedDate())
                .settlementDeadline(request.settlementDeadline())
                .commitmentNotes(request.commitmentNotes() != null ? request.commitmentNotes().trim() : null)
                .createdByAccountId(creatorAccountId)
                .status(AdvanceVoucherStatus.ChoGiaoTien)
                .build();

        AdvanceVoucher saved = advanceVoucherRepository.save(voucher);
        log.info("US-46: Lập phiếu tạm ứng {} (số tiền: {}, người nhận: {}) cho task {}",
                saved.getAdvanceVoucherId(), saved.getAdvanceAmount(), saved.getRecipientMemberId(), saved.getTaskId());

        // Thông báo cho người nhận (Category Finance)
        notifyRecipientOnCreated(saved, task.taskName());

        return toResponse(saved, task);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AdvanceVoucherResponse confirmDisbursement(String advanceVoucherId, ConfirmDisbursementRequest request) {
        String clanId = TenantContext.getClanId();

        AdvanceVoucher voucher = advanceVoucherRepository.findForSettlementUpdate(advanceVoucherId)
                .orElseThrow(() -> new ResourceNotFoundException("Phiếu tạm ứng", "advanceVoucherId", advanceVoucherId));

        if (clanId != null && !clanId.isBlank() && voucher.getClanId() != null && !clanId.equals(voucher.getClanId())) {
            throw new ResourceNotFoundException("Phiếu tạm ứng", "advanceVoucherId", advanceVoucherId);
        }

        EventTaskSummaryDto task = eventQueryService.findTaskSummary(voucher.getTaskId())
                .orElseThrow(() -> new ResourceNotFoundException("Hạng mục công việc", "taskId", voucher.getTaskId()));

        // Kiểm tra sự kiện đã đóng
        if (eventQueryService.isEventClosed(task.eventId())) {
            throw new BusinessRuleException("Không thể xác nhận giao tiền cho sự kiện đã đóng (Closed)");
        }

        // Phân quyền Thủ quỹ: CLAN_HEAD, ADMIN hoặc vai trò EventTreasurer trong sự kiện
        validateTreasurerAuthorization(task.eventId(), voucher.getClanId());

        if (currentUserProvider.currentMemberId().filter(id -> id.equals(voucher.getRecipientMemberId())).isPresent()) {
            throw new AccessDeniedException("Không thể tự xác nhận giải ngân cho khoản tạm ứng của chính mình");
        }

        // Kiểm tra trạng thái: chỉ phiếu đang ở ChoGiaoTien mới được xác nhận giao tiền (allowlist)
        if (voucher.getStatus() != AdvanceVoucherStatus.ChoGiaoTien) {
            throw new BusinessRuleException(
                    "Chỉ phiếu tạm ứng ở trạng thái ChoGiaoTien mới được xác nhận giao tiền (hiện tại: "
                            + voucher.getStatus() + ")");
        }

        String treasurerAccountId = currentUserProvider.currentAccountId().orElse("SYSTEM");
        Instant disbursedAt = (request != null && request.disbursedAt() != null) ? request.disbursedAt() : Instant.now();

        voucher.setStatus(AdvanceVoucherStatus.ChuaTatToan);
        voucher.setTreasurerAccountId(treasurerAccountId);
        voucher.setDisbursedAt(disbursedAt);
        if (request != null && request.notes() != null && !request.notes().isBlank()) {
            voucher.setDisbursementNotes(request.notes().trim());
        }

        AdvanceVoucher updated = advanceVoucherRepository.save(voucher);
        log.info("US-46: Thủ quỹ {} xác nhận đã giao tiền phiếu tạm ứng {}, chuyển trạng thái sang ChuaTatToan",
                treasurerAccountId, updated.getAdvanceVoucherId());

        // Thông báo cho người nhận (Category Finance)
        notifyRecipientOnDisbursed(updated, task.taskName());

        return toResponse(updated, task);
    }

    @Override
    @Transactional(readOnly = true)
    public AdvanceVoucherResponse getAdvanceVoucherById(String advanceVoucherId) {
        String clanId = TenantContext.getClanId();
        AdvanceVoucher voucher = advanceVoucherRepository.findForSettlementUpdate(advanceVoucherId)
                .orElseThrow(() -> new ResourceNotFoundException("Phiếu tạm ứng", "advanceVoucherId", advanceVoucherId));

        if (clanId != null && !clanId.isBlank() && voucher.getClanId() != null && !clanId.equals(voucher.getClanId())) {
            throw new ResourceNotFoundException("Phiếu tạm ứng", "advanceVoucherId", advanceVoucherId);
        }

        EventTaskSummaryDto task = eventQueryService.findTaskSummary(voucher.getTaskId()).orElse(null);
        if (!canReadVoucher(voucher, task, clanId)) {
            throw new AccessDeniedException("Bạn không có quyền xem phiếu tạm ứng này");
        }
        return toResponse(voucher, task);
    }

    @Override
    @Transactional(readOnly = true)
    public List<AdvanceVoucherResponse> searchAdvanceVouchers(String eventId, String taskId, String recipientMemberId, AdvanceVoucherStatus status) {
        String clanId = TenantContext.getClanId();
        List<AdvanceVoucher> list = advanceVoucherRepository.findByFilter(clanId, taskId, recipientMemberId, status);

        return list.stream()
                .map(v -> {
                    EventTaskSummaryDto task = eventQueryService.findTaskSummary(v.getTaskId()).orElse(null);
                    return java.util.Map.entry(v, task);
                })
                .filter(entry -> eventId == null || eventId.isBlank()
                        || (entry.getValue() != null && eventId.equals(entry.getValue().eventId())))
                .filter(entry -> canReadVoucher(entry.getKey(), entry.getValue(), clanId))
                .map(entry -> toResponse(entry.getKey(), entry.getValue()))
                .toList();
    }

    // ------------------------------------------------------------------------- Helpers & Validation

    @Override
    @Transactional
    public void sendSettlementReminder(String voucherId, String customMessage) {
        String clanId = TenantContext.getClanId();
        AdvanceVoucher voucher = advanceVoucherRepository.findForSettlementUpdate(voucherId)
                .filter(candidate -> clanId.equals(candidate.getClanId()))
                .orElseThrow(() -> new ResourceNotFoundException("Phiếu tạm ứng", "advanceVoucherId", voucherId));
        EventTaskSummaryDto task = eventQueryService.findTaskSummary(voucher.getTaskId())
                .filter(candidate -> clanId.equals(candidate.clanId()))
                .orElseThrow(() -> new ResourceNotFoundException("Công việc", "taskId", voucher.getTaskId()));
        if (!isAuthorizedBranchHead(voucher)) {
            validateBtcAuthorization(task.eventId(), clanId);
        }
        if (voucher.getStatus() != AdvanceVoucherStatus.QuaHan || eventQueryService.isEventClosed(task.eventId())) {
            throw new BusinessRuleException("Chỉ có thể đôn đốc phiếu quá hạn của sự kiện chưa khóa sổ");
        }

        AccountSummaryDto recipient = identityRoleCommandService.findAccountByMemberId(voucher.getRecipientMemberId())
                .orElseThrow(() -> new BusinessRuleException("Người nhận tạm ứng chưa có tài khoản để nhận thông báo"));
        String content = customMessage == null || customMessage.isBlank()
                ? "Phiếu tạm ứng " + voucherId + " cho công việc “" + task.taskName()
                    + "” đã quá hạn. Vui lòng nộp chứng từ hoặc hoàn lại tiền tạm ứng."
                : customMessage.strip();
        notificationService.notify(NotificationCommand.builder()
                .clanId(clanId)
                .recipientAccountId(recipient.accountId())
                .category(NotificationCategory.Finance)
                .title("Đôn đốc quyết toán phiếu " + voucherId)
                .content(content)
                .referenceType("ADVANCE_VOUCHER")
                .referenceId(voucherId)
                .build());
    }

    private boolean canReadVoucher(AdvanceVoucher voucher, EventTaskSummaryDto task, String clanId) {
        if (currentUserProvider.hasAuthority(SystemRoles.ADMIN)
                || currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)) {
            return true;
        }
        String callerMemberId = currentUserProvider.currentMemberId().orElse(null);
        if (callerMemberId != null && callerMemberId.equals(voucher.getRecipientMemberId())) {
            return true;
        }
        if (isAuthorizedBranchHead(voucher)) {
            return true;
        }
        if (task != null && task.eventId() != null) {
            try {
                validateBtcAuthorization(task.eventId(), clanId);
                return true;
            } catch (AccessDeniedException ignored) {
                // fall through
            }
            try {
                validateTreasurerAuthorization(task.eventId(), clanId);
                return true;
            } catch (AccessDeniedException ignored) {
                // fall through
            }
        }
        return false;
    }

    private boolean isAuthorizedBranchHead(AdvanceVoucher voucher) {
        if (!currentUserProvider.hasAuthority(SystemRoles.BRANCH_HEAD)) return false;
        String callerMemberId = currentUserProvider.currentMemberId().orElse(null);
        if (callerMemberId == null) return false;
        java.util.Set<String> managedBranches = new java.util.HashSet<>();
        List<String> explicit = genealogyQueryService.getBranchIdsManagedByMember(voucher.getClanId(), callerMemberId);
        if (explicit != null) {
            managedBranches.addAll(explicit);
        }
        genealogyQueryService.findMemberSummary(callerMemberId)
                .filter(member -> voucher.getClanId().equals(member.clanId()))
                .map(MemberSummaryDto::branchId)
                .ifPresent(managedBranches::add);
        if (managedBranches.isEmpty()) return false;
        return genealogyQueryService.findMemberSummary(voucher.getRecipientMemberId())
                .filter(member -> voucher.getClanId().equals(member.clanId()))
                .map(MemberSummaryDto::branchId)
                .filter(managedBranches::contains)
                .isPresent();
    }

    private void validateBtcAuthorization(String eventId, String clanId) {
        if (currentUserProvider.hasAuthority(SystemRoles.ADMIN)) {
            return;
        }
        if (currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)) {
            return;
        }
        Optional<String> memberIdOpt = currentUserProvider.currentMemberId();
        if (memberIdOpt.isEmpty()) {
            throw new AccessDeniedException("Người dùng chưa liên kết hồ sơ thành viên dòng họ để thực hiện thao tác BTC");
        }
        Set<EventRole> roles = eventQueryService.getMemberRolesInEvent(eventId, memberIdOpt.get());
        boolean hasBtcRole = roles.contains(EventRole.HeadOfOrganizer)
                || roles.contains(EventRole.OrganizerMember)
                || roles.contains(EventRole.EventTreasurer);
        if (!hasBtcRole) {
            throw new AccessDeniedException("Chỉ Ban tổ chức sự kiện mới có quyền lập phiếu tạm ứng kinh phí");
        }
    }

    private void validateTreasurerAuthorization(String eventId, String clanId) {
        if (currentUserProvider.hasAuthority(SystemRoles.ADMIN)) {
            return;
        }
        if (currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)) {
            return;
        }
        Optional<String> memberIdOpt = currentUserProvider.currentMemberId();
        if (memberIdOpt.isEmpty()) {
            throw new AccessDeniedException("Người dùng chưa liên kết hồ sơ thành viên dòng họ để xác nhận giao tiền");
        }
        Set<EventRole> roles = eventQueryService.getMemberRolesInEvent(eventId, memberIdOpt.get());
        if (!roles.contains(EventRole.EventTreasurer)) {
            throw new AccessDeniedException("Chỉ Thủ quỹ sự kiện mới có quyền xác nhận đã giao tiền tạm ứng");
        }
    }

    private void notifyRecipientOnCreated(AdvanceVoucher voucher, String taskName) {
        try {
            identityRoleCommandService.findAccountByMemberId(voucher.getRecipientMemberId()).ifPresent(account ->
                    notificationService.notify(NotificationCommand.builder()
                            .clanId(voucher.getClanId())
                            .recipientAccountId(account.accountId())
                            .category(NotificationCategory.Finance)
                            .title("Phiếu tạm ứng mới đã được lập: " + voucher.getAdvanceVoucherId())
                            .content("Phiếu tạm ứng số tiền " + voucher.getAdvanceAmount().toPlainString() + "đ cho công việc '"
                                    + taskName + "' đã được lập và đang chờ Thủ quỹ chi tiền.")
                            .referenceType("ADVANCE_VOUCHER")
                            .referenceId(voucher.getAdvanceVoucherId())
                            .build()));
        } catch (RuntimeException ex) {
            log.warn("US-46: Không thể gửi thông báo lập phiếu tạm ứng {}: {}", voucher.getAdvanceVoucherId(), ex.getMessage());
        }
    }

    private void notifyRecipientOnDisbursed(AdvanceVoucher voucher, String taskName) {
        try {
            identityRoleCommandService.findAccountByMemberId(voucher.getRecipientMemberId()).ifPresent(account ->
                    notificationService.notify(NotificationCommand.builder()
                            .clanId(voucher.getClanId())
                            .recipientAccountId(account.accountId())
                            .category(NotificationCategory.Finance)
                            .title("Thủ quỹ đã giao tiền tạm ứng: " + voucher.getAdvanceAmount().toPlainString() + "đ")
                            .content("Phiếu tạm ứng " + voucher.getAdvanceVoucherId() + " cho công việc '" + taskName
                                    + "' đã được giao tiền (Chưa tất toán). Hạn nộp chứng từ quyết toán: " + voucher.getSettlementDeadline() + ".")
                            .referenceType("ADVANCE_VOUCHER")
                            .referenceId(voucher.getAdvanceVoucherId())
                            .build()));
        } catch (RuntimeException ex) {
            log.warn("US-46: Không thể gửi thông báo giao tiền tạm ứng {}: {}", voucher.getAdvanceVoucherId(), ex.getMessage());
        }
    }

    private AdvanceVoucherResponse toResponse(AdvanceVoucher v, EventTaskSummaryDto task) {
        String taskName = task != null ? task.taskName() : null;
        String eventId = task != null ? task.eventId() : null;
        String eventName = null;
        if (eventId != null) {
            eventName = eventQueryService.findEventSummary(eventId)
                    .map(EventSummaryDto::eventName)
                    .orElse(null);
        }

        String recipientName = genealogyQueryService.findMemberSummary(v.getRecipientMemberId())
                .map(MemberSummaryDto::fullName)
                .orElse(v.getRecipientMemberId());

        String creatorName = v.getCreatedByAccountId();
        String treasurerName = v.getTreasurerAccountId();

        return new AdvanceVoucherResponse(
                v.getAdvanceVoucherId(),
                v.getTaskId(),
                taskName,
                eventId,
                eventName,
                v.getClanId(),
                v.getRecipientMemberId(),
                recipientName,
                v.getAdvanceAmount(),
                v.getReceivedDate(),
                v.getSettlementDeadline(),
                v.getCommitmentNotes(),
                v.getCreatedByAccountId(),
                creatorName,
                v.getStatus(),
                v.getTreasurerAccountId(),
                treasurerName,
                v.getDisbursedAt(),
                v.getDisbursementNotes(),
                v.getOverdueAt(),
                v.getCreatedAt(),
                v.getUpdatedAt()
        );
    }

    private String generateUniqueAdvanceVoucherId() {
        for (int i = 0; i < 5; i++) {
            String candidate = advanceVoucherIdGenerator.generate();
            if (!advanceVoucherRepository.existsById(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Không thể sinh mã phiếu tạm ứng duy nhất sau 5 lần thử");
    }
}
