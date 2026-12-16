package com.familyfund.identity.internal.service;

import com.familyfund.core.audit.annotation.Audited;
import com.familyfund.core.audit.model.AuditAction;
import com.familyfund.core.audit.model.AuditEntityType;
import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.exception.InviteCodeException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.genealogy.api.CreateOnboardingBranchCommand;
import com.familyfund.genealogy.api.CreateOnboardingMemberCommand;
import com.familyfund.genealogy.api.GenealogyMemberCommandService;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.identity.api.BranchJoinRequestService;
import com.familyfund.identity.api.dto.JoinRequestResponse;
import com.familyfund.identity.api.dto.ApproveJoinRequest;
import com.familyfund.identity.api.dto.RejectJoinRequest;
import com.familyfund.identity.api.dto.SubmitJoinRequest;
import com.familyfund.identity.api.event.JoinRequestReviewedDomainEvent;
import com.familyfund.identity.api.event.JoinRequestSubmittedDomainEvent;
import com.familyfund.identity.internal.entity.AccountRole;
import com.familyfund.identity.internal.entity.AccountRoleId;
import com.familyfund.identity.internal.entity.AccountStatus;
import com.familyfund.identity.internal.entity.BranchJoinRequest;
import com.familyfund.identity.internal.entity.EmailOtpVerification;
import com.familyfund.identity.internal.entity.InvitationCode;
import com.familyfund.identity.internal.entity.JoinRequestApprovalStatus;
import com.familyfund.identity.internal.entity.ProposalType;
import com.familyfund.identity.internal.entity.UserAccount;
import com.familyfund.identity.internal.repository.AccountRoleRepository;
import com.familyfund.identity.internal.repository.BranchJoinRequestRepository;
import com.familyfund.identity.internal.repository.InvitationCodeRepository;
import com.familyfund.identity.internal.repository.UserAccountRepository;
import com.familyfund.identity.internal.util.AccountIdGenerator;
import com.familyfund.identity.internal.util.JoinRequestIdGenerator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collections;
import java.util.List;

/**
 * Service implementation for managing branch join requests (US-17).
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class BranchJoinRequestServiceImpl implements BranchJoinRequestService {

    private final InvitationCodeRepository invitationCodeRepository;
    private final UserAccountRepository userAccountRepository;
    private final BranchJoinRequestRepository branchJoinRequestRepository;
    private final AccountRoleRepository accountRoleRepository;
    private final GenealogyQueryService genealogyQueryService;
    private final GenealogyMemberCommandService genealogyMemberCommandService;
    private final AccountIdGenerator accountIdGenerator;
    private final JoinRequestIdGenerator joinRequestIdGenerator;
    private final PasswordEncoder passwordEncoder;
    private final ApplicationEventPublisher eventPublisher;
    private final EmailOtpService emailOtpService;

    @Override
    @Transactional
    public JoinRequestResponse submitJoinRequest(String inviteCode, SubmitJoinRequest request) {
        // 1. Validate Invite Code (revoked / expired / exhausted each return their own error code)
        InvitationCode invitation =
                InviteCodeGuard.requireUsableForOnboarding(invitationCodeRepository, inviteCode);

        String clanId = invitation.getClanId();

        // 2. Validate User Account uniqueness
        String trimmedPhone = request.phoneNumber().trim();
        if (userAccountRepository.existsByPhoneNumber(trimmedPhone)) {
            throw new BadRequestException("Số điện thoại đã được đăng ký trong hệ thống");
        }

        String trimmedEmail = (request.email() != null && !request.email().isBlank())
                ? request.email().trim().toLowerCase()
                : null;
        if (trimmedEmail != null && userAccountRepository.existsByEmail(trimmedEmail)) {
            throw new BadRequestException("Email đã được đăng ký trong hệ thống");
        }
        if (request.emailOtp() != null && !request.emailOtp().isBlank() && emailOtpService != null) {
            if (trimmedEmail == null) {
                throw new BadRequestException("Vui lòng nhập địa chỉ email để xác thực mã OTP");
            }
            emailOtpService.verifyAndConsumeOtp(
                    trimmedEmail,
                    request.emailOtp().trim(),
                    EmailOtpVerification.PURPOSE_REGISTER_MEMBER
            );
        }

        // 3. Validate Genealogy Position Proposal
        String targetBranchId = request.targetBranchId().trim();
        if (!genealogyQueryService.existsBranch(clanId, targetBranchId)) {
            throw new ResourceNotFoundException("Nhánh gia phả", "branchId", targetBranchId);
        }

        if (invitation.getTargetBranchId() != null && !invitation.getTargetBranchId().isBlank()) {
            if (!invitation.getTargetBranchId().trim().equals(targetBranchId)) {
                throw new BadRequestException("Mã mời này chỉ áp dụng cho nhánh mục tiêu: " + invitation.getTargetBranchId());
            }
        }

        if (request.proposedGeneration() == null || request.proposedGeneration() < 1) {
            throw new BadRequestException("Đời thứ đề xuất phải lớn hơn hoặc bằng 1");
        }

        genealogyQueryService.findBranchByIdAndClanId(targetBranchId, clanId).ifPresent(branch -> {
            if (branch.generationLevel() == null) {
                return;
            }
            boolean hasRepresentative = branch.representativeMemberId() != null
                    && !branch.representativeMemberId().isBlank();
            int minGeneration = (request.proposalType() == ProposalType.NewChildBranch || hasRepresentative)
                    ? branch.generationLevel() + 1
                    : branch.generationLevel();
            if (request.proposedGeneration() < minGeneration) {
                throw new BadRequestException(
                        "Nhánh " + branch.branchName() + " (Đời " + branch.generationLevel()
                                + ") yêu cầu chọn từ Đời thứ " + minGeneration + " trở xuống");
            }
        });

        String proposedNewBranchName = null;
        if (request.proposalType() == ProposalType.NewChildBranch) {
            if (request.proposedNewBranchName() == null || request.proposedNewBranchName().trim().isBlank()) {
                throw new BadRequestException("Tên chi nhánh mới không được để trống khi đề xuất tạo nhánh mới");
            }
            proposedNewBranchName = request.proposedNewBranchName().trim();
        }

        // 4. Create and persist UserAccount in PendingApproval state
        String accountId = accountIdGenerator.generate();
        String encodedPassword = passwordEncoder.encode(request.password());

        UserAccount userAccount = UserAccount.builder()
                .accountId(accountId)
                .phoneNumber(trimmedPhone)
                .email(trimmedEmail)
                .passwordHash(encodedPassword)
                .accountStatus(AccountStatus.PendingApproval)
                .memberId(null)
                .build();

        UserAccount savedAccount = userAccountRepository.save(userAccount);

        // 5. Create and persist BranchJoinRequest in Pending state
        String requestId = joinRequestIdGenerator.generate();
        BranchJoinRequest joinRequest = BranchJoinRequest.builder()
                .requestId(requestId)
                .clanId(clanId)
                .userAccount(savedAccount)
                .inviteCode(invitation.getInviteCode())
                .fullName(request.fullName().trim())
                .dateOfBirth(request.dateOfBirth())
                .gender(request.gender().trim())
                .proposalType(request.proposalType())
                .targetBranchId(targetBranchId)
                .proposedNewBranchName(proposedNewBranchName)
                .proposedGeneration(request.proposedGeneration())
                .relationshipNote(request.relationshipNote() != null ? request.relationshipNote().trim() : null)
                .approvalStatus(JoinRequestApprovalStatus.Pending)
                .build();

        BranchJoinRequest savedRequest = branchJoinRequestRepository.save(joinRequest);
        log.info("Đã tạo yêu cầu gia nhập mới: requestId={}, accountId={}, clanId={}, targetBranchId={}",
                requestId, accountId, clanId, targetBranchId);

        String targetBranchName = genealogyQueryService.getBranchName(clanId, targetBranchId).orElse(null);

        // 6. Notify clan heads, admins, and the target branch representative after commit
        eventPublisher.publishEvent(new JoinRequestSubmittedDomainEvent(
                savedRequest.getRequestId(),
                savedAccount.getAccountId(),
                savedRequest.getFullName(),
                savedAccount.getPhoneNumber(),
                clanId,
                targetBranchId,
                targetBranchName,
                savedRequest.getProposalType() != null ? savedRequest.getProposalType().name() : null,
                savedRequest.getCreatedAt() != null ? savedRequest.getCreatedAt() : Instant.now()
        ));

        return JoinRequestResponse.fromEntity(savedRequest, targetBranchName);
    }

    @Override
    public Page<JoinRequestResponse> getJoinRequests(
            JoinRequestApprovalStatus status,
            String branchId,
            Pageable pageable,
            Authentication authentication
    ) {
        String clanId = TenantContext.getClanId();
        JoinRequestApprovalStatus targetStatus = status != null ? status : JoinRequestApprovalStatus.Pending;

        boolean isClanWideAdmin = isClanWideAdmin(authentication);

        Page<BranchJoinRequest> page;
        if (isClanWideAdmin) {
            if (branchId != null && !branchId.isBlank()) {
                page = branchJoinRequestRepository.findWithAccountByClanIdAndBranchIdsAndApprovalStatus(
                        clanId, List.of(branchId.trim()), targetStatus, pageable);
            } else {
                page = branchJoinRequestRepository.findWithAccountByClanIdAndApprovalStatus(
                        clanId, targetStatus, pageable);
            }
        } else {
            List<String> managedBranchIds = resolveManagedBranches(clanId, authentication);
            if (managedBranchIds.isEmpty()) {
                return Page.empty(pageable);
            }

            if (branchId != null && !branchId.isBlank()) {
                String cleanBranchId = branchId.trim();
                if (!managedBranchIds.contains(cleanBranchId)) {
                    throw new BadRequestException("Bạn không có quyền quản lý chi nhánh: " + cleanBranchId);
                }
                page = branchJoinRequestRepository.findWithAccountByClanIdAndBranchIdsAndApprovalStatus(
                        clanId, List.of(cleanBranchId), targetStatus, pageable);
            } else {
                page = branchJoinRequestRepository.findWithAccountByClanIdAndBranchIdsAndApprovalStatus(
                        clanId, managedBranchIds, targetStatus, pageable);
            }
        }

        return page.map(req -> {
            String branchName = genealogyQueryService.getBranchName(clanId, req.getTargetBranchId()).orElse(null);
            return JoinRequestResponse.fromEntity(req, branchName);
        });
    }

    @Override
    @Transactional
    @Audited(action = AuditAction.APPROVE, entityType = AuditEntityType.JOIN_REQUEST, entityId = "#requestId", description = "Phê duyệt đơn gia nhập dòng họ")
    public JoinRequestResponse approveJoinRequest(String requestId, ApproveJoinRequest request,
                                                  Authentication authentication) {
        String clanId = TenantContext.getClanId();
        String reviewerAccountId = resolveAccountId(authentication);

        BranchJoinRequest joinRequest = branchJoinRequestRepository
                .findWithAccountByRequestIdAndClanId(requestId, clanId)
                .orElseThrow(() -> new ResourceNotFoundException("Yêu cầu gia nhập", "requestId", requestId));

        if (joinRequest.getApprovalStatus() != JoinRequestApprovalStatus.Pending) {
            throw new BusinessRuleException("Yêu cầu này đã được xử lý (trạng thái: " + joinRequest.getApprovalStatus() + ")");
        }

        // 0. Resolve the position actually used: the approver may correct what the applicant proposed.
        String originalTargetBranchId = joinRequest.getTargetBranchId();
        String targetBranchId = resolveTargetBranchId(clanId, joinRequest, request);
        String newBranchName = resolveNewBranchName(joinRequest, request);

        // Enforce authority on BOTH the original requested branch and any overridden target branch
        verifyReviewerBranchAuthority(clanId, originalTargetBranchId, authentication);
        if (targetBranchId != null && !targetBranchId.equals(originalTargetBranchId)) {
            verifyReviewerBranchAuthority(clanId, targetBranchId, authentication);
        }

        // 0.5 Lock InvitationCode row with PESSIMISTIC_WRITE and check maxUses before creating member/branch
        InvitationCode lockedInvite = null;
        if (joinRequest.getInviteCode() != null && !joinRequest.getInviteCode().isBlank()) {
            lockedInvite = invitationCodeRepository.findByInviteCodeForUpdate(joinRequest.getInviteCode()).orElse(null);
            if (lockedInvite != null) {
                int used = lockedInvite.getUsedCount() != null ? lockedInvite.getUsedCount() : 0;
                if (lockedInvite.getMaxUses() != null && used >= lockedInvite.getMaxUses()) {
                    throw InviteCodeException.exhausted(InviteCodeGuard.ONBOARDING_LABEL, lockedInvite.getInviteCode());
                }
            }
        }

        // Record the corrected position on the request so the approved row matches the created member
        joinRequest.setTargetBranchId(targetBranchId);
        if (newBranchName != null) {
            joinRequest.setProposedNewBranchName(newBranchName);
        }

        // 1. Cross-module call to genealogy module
        String createdMemberId;
        if (joinRequest.getProposalType() == ProposalType.ExistingBranchLeaf) {
            CreateOnboardingMemberCommand cmd = CreateOnboardingMemberCommand.builder()
                    .clanId(clanId)
                    .branchId(targetBranchId)
                    .fullName(joinRequest.getFullName())
                    .dateOfBirth(joinRequest.getDateOfBirth())
                    .gender(joinRequest.getGender())
                    .generation(joinRequest.getProposedGeneration())
                    .build();
            createdMemberId = genealogyMemberCommandService.createMemberForExistingBranch(cmd);
        } else {
            CreateOnboardingBranchCommand cmd = CreateOnboardingBranchCommand.builder()
                    .clanId(clanId)
                    .parentBranchId(targetBranchId)
                    .newBranchName(newBranchName)
                    .memberFullName(joinRequest.getFullName())
                    .memberDateOfBirth(joinRequest.getDateOfBirth())
                    .memberGender(joinRequest.getGender())
                    .memberGeneration(joinRequest.getProposedGeneration())
                    .build();
            createdMemberId = genealogyMemberCommandService.createChildBranchAndMember(cmd);
        }

        // 2. Activate UserAccount and link memberId
        UserAccount account = joinRequest.getUserAccount();
        account.setMemberId(createdMemberId);
        account.setAccountStatus(AccountStatus.Active);
        userAccountRepository.save(account);

        // 3. Assign ROLE_MEMBER (and ROLE_BRANCH_HEAD when founding a new child branch)
        Instant roleAssignedAt = Instant.now();
        AccountRole memberRole = AccountRole.builder()
                .id(new AccountRoleId(account.getAccountId(), "ROLE_MEMBER"))
                .assignedAt(roleAssignedAt)
                .build();
        accountRoleRepository.save(memberRole);

        if (joinRequest.getProposalType() == ProposalType.NewChildBranch) {
            AccountRole branchHeadRole = AccountRole.builder()
                    .id(new AccountRoleId(account.getAccountId(), "ROLE_BRANCH_HEAD"))
                    .assignedAt(roleAssignedAt)
                    .build();
            accountRoleRepository.save(branchHeadRole);
        }

        // 4. Increment usedCount on the locked InvitationCode
        if (lockedInvite != null) {
            lockedInvite.setUsedCount((lockedInvite.getUsedCount() != null ? lockedInvite.getUsedCount() : 0) + 1);
            invitationCodeRepository.save(lockedInvite);
        }

        // 5. Update BranchJoinRequest status
        joinRequest.setApprovalStatus(JoinRequestApprovalStatus.Approved);
        joinRequest.setReviewedByAccountId(reviewerAccountId);
        joinRequest.setReviewedAt(Instant.now());
        BranchJoinRequest updatedRequest = branchJoinRequestRepository.save(joinRequest);

        log.info("Đã phê duyệt yêu cầu gia nhập: requestId={}, memberId={}, accountId={}, reviewer={}",
                requestId, createdMemberId, account.getAccountId(), reviewerAccountId);

        String branchName = genealogyQueryService.getBranchName(clanId, joinRequest.getTargetBranchId()).orElse(null);

        // 6. Notify the applicant of the outcome (async listener, never blocks or rolls back the approval)
        eventPublisher.publishEvent(new JoinRequestReviewedDomainEvent(
                updatedRequest.getRequestId(),
                account.getAccountId(),
                account.getPhoneNumber(),
                joinRequest.getFullName(),
                clanId,
                joinRequest.getTargetBranchId(),
                branchName,
                true,
                null,
                createdMemberId,
                reviewerAccountId,
                updatedRequest.getReviewedAt()));

        return JoinRequestResponse.fromEntity(updatedRequest, branchName);
    }

    @Override
    @Transactional
    @Audited(action = AuditAction.REJECT, entityType = AuditEntityType.JOIN_REQUEST, entityId = "#requestId", description = "Từ chối đơn gia nhập dòng họ")
    public JoinRequestResponse rejectJoinRequest(String requestId, RejectJoinRequest request, Authentication authentication) {
        String clanId = TenantContext.getClanId();
        String reviewerAccountId = resolveAccountId(authentication);

        BranchJoinRequest joinRequest = branchJoinRequestRepository
                .findWithAccountByRequestIdAndClanId(requestId, clanId)
                .orElseThrow(() -> new ResourceNotFoundException("Yêu cầu gia nhập", "requestId", requestId));

        if (joinRequest.getApprovalStatus() != JoinRequestApprovalStatus.Pending) {
            throw new BusinessRuleException("Yêu cầu này đã được xử lý (trạng thái: " + joinRequest.getApprovalStatus() + ")");
        }

        verifyReviewerBranchAuthority(clanId, joinRequest.getTargetBranchId(), authentication);

        // 1. Deactivate temporary UserAccount
        UserAccount account = joinRequest.getUserAccount();
        account.setAccountStatus(AccountStatus.Deactivated);
        userAccountRepository.save(account);

        // 2. Update BranchJoinRequest status to Rejected with reason
        joinRequest.setApprovalStatus(JoinRequestApprovalStatus.Rejected);
        joinRequest.setRejectionReason(request.rejectionReason().trim());
        joinRequest.setReviewedByAccountId(reviewerAccountId);
        joinRequest.setReviewedAt(Instant.now());
        BranchJoinRequest updatedRequest = branchJoinRequestRepository.save(joinRequest);

        log.info("Đã từ chối yêu cầu gia nhập: requestId={}, accountId={}, reviewer={}, reason={}",
                requestId, account.getAccountId(), reviewerAccountId, request.rejectionReason());

        String branchName = genealogyQueryService.getBranchName(clanId, joinRequest.getTargetBranchId()).orElse(null);

        // 3. Notify the applicant that the request was rejected, including the reason
        eventPublisher.publishEvent(new JoinRequestReviewedDomainEvent(
                updatedRequest.getRequestId(),
                account.getAccountId(),
                account.getPhoneNumber(),
                joinRequest.getFullName(),
                clanId,
                joinRequest.getTargetBranchId(),
                branchName,
                false,
                updatedRequest.getRejectionReason(),
                null,
                reviewerAccountId,
                updatedRequest.getReviewedAt()));

        return JoinRequestResponse.fromEntity(updatedRequest, branchName);
    }

    /**
     * Branch the approval will actually use: the approver's override when present, otherwise the applicant's
     * proposal. An override must exist inside the current clan (404) — the reviewer's authority over it is checked
     * by the caller, on the final branch rather than the proposed one.
     */
    private String resolveTargetBranchId(String clanId, BranchJoinRequest joinRequest, ApproveJoinRequest request) {
        String proposed = trimToNull(joinRequest.getTargetBranchId());
        String override = request != null ? trimToNull(request.targetBranchId()) : null;
        if (override == null) {
            return joinRequest.getTargetBranchId();
        }
        if (!genealogyQueryService.existsBranch(clanId, override)) {
            throw new ResourceNotFoundException("Nhánh gia đình", "branchId", override);
        }
        log.info("Người duyệt điều chỉnh nhánh của yêu cầu {}: {} -> {}",
                joinRequest.getRequestId(), proposed, override);
        return override;
    }

    /**
     * Name of the child branch to create for {@code NewChildBranch}; an approver may rename it, other proposal
     * types keep whatever was stored.
     */
    private String resolveNewBranchName(BranchJoinRequest joinRequest, ApproveJoinRequest request) {
        String override = request != null ? trimToNull(request.proposedNewBranchName()) : null;
        if (override == null) {
            return joinRequest.getProposedNewBranchName();
        }
        if (joinRequest.getProposalType() != ProposalType.NewChildBranch) {
            throw new BadRequestException("Chỉ có thể đặt tên chi nhánh mới khi đề xuất là NewChildBranch");
        }
        return override;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private boolean isClanWideAdmin(Authentication authentication) {
        if (authentication == null) {
            return false;
        }
        return authentication.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_CLAN_HEAD") || a.getAuthority().equals("ROLE_ADMIN"));
    }

    private String resolveAccountId(Authentication authentication) {
        if (authentication != null && authentication.getName() != null && !authentication.getName().isBlank()) {
            return authentication.getName();
        }
        return "ACC_ANONYMOUS";
    }

    private List<String> resolveManagedBranches(String clanId, Authentication authentication) {
        String accountId = resolveAccountId(authentication);
        return userAccountRepository.findById(accountId)
                .map(UserAccount::getMemberId)
                .filter(memberId -> !memberId.isBlank())
                .map(memberId -> genealogyQueryService.getBranchIdsManagedByMember(clanId, memberId))
                .orElse(Collections.emptyList());
    }

    private void verifyReviewerBranchAuthority(String clanId, String targetBranchId, Authentication authentication) {
        if (isClanWideAdmin(authentication)) {
            return;
        }

        List<String> managedBranchIds = resolveManagedBranches(clanId, authentication);
        if (!managedBranchIds.contains(targetBranchId)) {
            throw new BadRequestException("Bạn không có quyền phê duyệt/từ chối yêu cầu thuộc chi nhánh này");
        }
    }
}
