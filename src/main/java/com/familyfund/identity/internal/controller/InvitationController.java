package com.familyfund.identity.internal.controller;

import com.familyfund.core.dto.ApiResponse;
import com.familyfund.genealogy.api.OnboardingBranchTreeNode;
import com.familyfund.identity.api.BranchJoinRequestService;
import com.familyfund.identity.api.InvitationService;
import com.familyfund.identity.api.dto.CreateGeneralInviteRequest;
import com.familyfund.identity.api.dto.InviteCodeResponse;
import com.familyfund.identity.api.dto.JoinRequestResponse;
import com.familyfund.identity.api.dto.SubmitJoinRequest;
import com.familyfund.identity.api.dto.UpdateInvitationRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;

/**
 * REST Controller for Managing Clan Invitations & Join Requests (US-16, US-17).
 */
@RestController
@RequestMapping("/api/v1/invitations")
@RequiredArgsConstructor
public class InvitationController {

    private final InvitationService invitationService;
    private final BranchJoinRequestService branchJoinRequestService;

    /**
     * Creates a general clan invitation code and shareable link (US-16).
     * Restricted to Clan Head (ROLE_CLAN_HEAD), Branch Head (ROLE_BRANCH_HEAD, scoped to managed subtree), or Admin (ROLE_ADMIN).
     */
    @PostMapping("/general")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN')")
    public ResponseEntity<ApiResponse<InviteCodeResponse>> createGeneralInvite(
            @Valid @RequestBody CreateGeneralInviteRequest request,
            Authentication authentication
    ) {
        String currentAccountId = resolveAccountId(authentication);
        InviteCodeResponse response = invitationService.createGeneralClanInvite(request, currentAccountId);

        URI location = URI.create("/api/v1/invitations/" + response.getInviteCode());
        return ResponseEntity.created(location)
                .body(ApiResponse.success(response, "Tạo mã mời chung gia phả thành công"));
    }

    /**
     * Lists all active general clan invitations.
     * Restricted to Clan Head (ROLE_CLAN_HEAD), Branch Head (ROLE_BRANCH_HEAD, scoped to managed subtree), or Admin (ROLE_ADMIN).
     */
    @GetMapping("/general")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN')")
    public ResponseEntity<ApiResponse<List<InviteCodeResponse>>> getActiveGeneralInvites() {
        List<InviteCodeResponse> invites = invitationService.getActiveGeneralInvites();
        return ResponseEntity.ok(ApiResponse.success(invites, "Lấy danh sách mã mời thành công"));
    }

    @GetMapping("/manage")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN')")
    public ResponseEntity<ApiResponse<List<InviteCodeResponse>>> getManagedInvites() {
        return ResponseEntity.ok(ApiResponse.success(invitationService.getManagedInvites()));
    }

    /**
     * Retrieves invitation code details for preview (Public access for US-17 onboarding).
     */
    @GetMapping("/{inviteCode}")
    public ResponseEntity<ApiResponse<InviteCodeResponse>> getInviteByCode(@PathVariable String inviteCode) {
        InviteCodeResponse invite = invitationService.getInviteByCode(inviteCode);
        return ResponseEntity.ok(ApiResponse.success(invite, "Lấy thông tin mã mời thành công"));
    }

    /**
     * Retrieves the sanitized onboarding branch tree for prospective members (US-17).
     * Public access without authentication.
     */
    @GetMapping("/{inviteCode}/tree")
    public ResponseEntity<ApiResponse<OnboardingBranchTreeNode>> getOnboardingBranchTree(@PathVariable String inviteCode) {
        OnboardingBranchTreeNode tree = invitationService.getOnboardingBranchTree(inviteCode);
        return ResponseEntity.ok(ApiResponse.success(tree, "Lấy cây phả hệ gia nhập thành công"));
    }

    /**
     * Submits a self-service join proposal using a general clan invite code (US-17).
     * Public access for prospective members to submit their onboarding registration.
     */
    @PostMapping("/{inviteCode}/join")
    public ResponseEntity<ApiResponse<JoinRequestResponse>> submitJoinRequest(
            @PathVariable String inviteCode,
            @Valid @RequestBody SubmitJoinRequest request
    ) {
        JoinRequestResponse response = branchJoinRequestService.submitJoinRequest(inviteCode, request);
        URI location = URI.create("/api/v1/join-requests/" + response.requestId());
        return ResponseEntity.created(location)
                .body(ApiResponse.success(response, "Gửi đơn đề xuất gia nhập dòng họ thành công"));
    }

    /**
     * Deactivates an invitation code early.
     * Restricted to Clan Head (ROLE_CLAN_HEAD), Branch Head (ROLE_BRANCH_HEAD, scoped to managed subtree), or Admin (ROLE_ADMIN).
     */
    @PatchMapping("/{inviteCode}/deactivate")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN')")
    public ResponseEntity<ApiResponse<Void>> deactivateInvite(
            @PathVariable String inviteCode,
            Authentication authentication
    ) {
        String currentAccountId = resolveAccountId(authentication);
        invitationService.deactivateInviteCode(inviteCode, currentAccountId);
        return ResponseEntity.ok(ApiResponse.success(null, "Vô hiệu hóa mã mời thành công"));
    }

    /**
     * Updates the mutable attributes of an invitation code: activation flag, expiry and maximum uses.
     * Restricted to Clan Head (ROLE_CLAN_HEAD), Branch Head (ROLE_BRANCH_HEAD, scoped to managed subtree), or Admin (ROLE_ADMIN).
     */
    @PatchMapping("/{inviteCode}")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN')")
    public ResponseEntity<ApiResponse<InviteCodeResponse>> updateInvite(
            @PathVariable String inviteCode,
            @Valid @RequestBody UpdateInvitationRequest request,
            Authentication authentication
    ) {
        String currentAccountId = resolveAccountId(authentication);
        InviteCodeResponse response = invitationService.updateInviteCode(inviteCode, request, currentAccountId);
        return ResponseEntity.ok(ApiResponse.success(response, "Cập nhật mã mời thành công"));
    }

    /**
     * Replaces a general clan invitation with a freshly generated code; the previous code is revoked.
     * Restricted to Clan Head (ROLE_CLAN_HEAD), Branch Head (ROLE_BRANCH_HEAD, scoped to managed subtree), or Admin (ROLE_ADMIN).
     */
    @PostMapping("/{inviteCode}/regenerate")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN')")
    public ResponseEntity<ApiResponse<InviteCodeResponse>> regenerateInvite(
            @PathVariable String inviteCode,
            @Valid @RequestBody(required = false) UpdateInvitationRequest request,
            Authentication authentication
    ) {
        String currentAccountId = resolveAccountId(authentication);
        InviteCodeResponse response = invitationService.regenerateInviteCode(inviteCode, request, currentAccountId);

        URI location = URI.create("/api/v1/invitations/" + response.getInviteCode());
        return ResponseEntity.created(location)
                .body(ApiResponse.success(response, "Tái tạo mã mời thành công"));
    }

    private String resolveAccountId(Authentication authentication) {
        if (authentication != null && authentication.getName() != null && !authentication.getName().isBlank()) {
            return authentication.getName();
        }
        return "ACC_ANONYMOUS";
    }
}
