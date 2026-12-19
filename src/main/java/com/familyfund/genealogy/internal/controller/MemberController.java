package com.familyfund.genealogy.internal.controller;

import com.familyfund.core.dto.ApiResponse;
import com.familyfund.genealogy.internal.dto.request.AssignMemberRequest;
import com.familyfund.genealogy.internal.dto.request.CreateMemberRequest;
import com.familyfund.genealogy.internal.dto.request.MemberSearchCriteria;
import com.familyfund.genealogy.internal.dto.request.UpdateLifeStatusRequest;
import com.familyfund.genealogy.internal.dto.request.UpdateMemberDemographicsRequest;
import com.familyfund.genealogy.internal.dto.response.MemberResponse;
import com.familyfund.genealogy.internal.service.GenealogyService;
import com.familyfund.genealogy.internal.service.MemberService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Member endpoints of the genealogy bounded context.
 *
 * <p>Creation is nested under the owning branch ({@code POST /api/v1/branches/{branchId}/members})
 * so the resource hierarchy of the API mirrors {@code members.branch_id -> family_branches.branch_id}.
 * The class deliberately has no class-level {@code @RequestMapping}: endpoints live under
 * different resource roots ({@code /branches} and {@code /members}).</p>
 */
@RestController
@RequiredArgsConstructor
public class MemberController {

    private final GenealogyService genealogyService;
    private final MemberService memberService;

    @PutMapping("/api/v1/members/{memberId}/contact")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN')")
    public ResponseEntity<ApiResponse<MemberResponse>> updateContact(@PathVariable String memberId,
            @Valid @RequestBody com.familyfund.genealogy.internal.dto.request.UpdateMemberContactRequest request) {
        return ResponseEntity.ok(ApiResponse.success(memberService.updateContact(memberId, request), "Đã cập nhật liên lạc"));
    }

    @PutMapping("/api/v1/members/{memberId}/demographics")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN')")
    public ResponseEntity<ApiResponse<MemberResponse>> updateDemographics(
            @PathVariable String memberId,
            @Valid @RequestBody UpdateMemberDemographicsRequest request) {
        return ResponseEntity.ok(ApiResponse.success(memberService.updateDemographics(memberId, request),
                "Cập nhật nhân khẩu thành công"));
    }

    /**
     * Creates a placeholder member profile inside the given branch of the current clan.
     *
     * @param branchId branch that receives the member, taken from the path
     * @return {@code 201 Created} with the persisted member
     */
    @PostMapping("/api/v1/branches/{branchId}/members")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN')")
    public ResponseEntity<ApiResponse<MemberResponse>> createMember(
            @PathVariable String branchId,
            @Valid @RequestBody CreateMemberRequest request) {
        MemberResponse response = memberService.createMember(branchId, request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(response, "Member created successfully"));
    }

    @GetMapping("/api/v1/branches/{branchId}/members")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'MEMBER', 'ADMIN')")
    public ResponseEntity<ApiResponse<List<MemberResponse>>> getBranchMembers(
            @PathVariable String branchId) {
        List<MemberResponse> response = memberService.getMembersByBranch(branchId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/api/v1/members")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'MEMBER', 'ADMIN')")
    public ResponseEntity<ApiResponse<List<MemberResponse>>> getClanMembers() {
        List<MemberResponse> response = memberService.getMembersByClan();
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping({"/api/v1/members/search", "/api/members/search"})
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'MEMBER', 'ADMIN')")
    public ResponseEntity<ApiResponse<List<MemberResponse>>> searchMembers(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String memberId,
            @RequestParam(required = false) String fullName,
            @RequestParam(required = false) Integer generation,
            @RequestParam(required = false) String branchId,
            @RequestParam(required = false) String status) {
        MemberSearchCriteria criteria = MemberSearchCriteria.of(keyword, memberId, fullName, generation, branchId, status);
        List<MemberResponse> response = memberService.searchMembers(criteria);
        return ResponseEntity.ok(ApiResponse.success(response, "Member search completed successfully"));
    }

    @PutMapping("/api/v1/members/{memberId}/assign-branch")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'ADMIN')")
    public ResponseEntity<ApiResponse<Void>> assignMemberToBranch(
            @PathVariable String memberId,
            @Valid @RequestBody AssignMemberRequest request) {
        genealogyService.assignMemberToBranch(memberId, request.branchId());
        return ResponseEntity.ok(ApiResponse.success(null, "Member assigned to family branch successfully"));
    }

    /**
     * Cập nhật tình trạng sống / đã mất, ngày mất và tính ngày giỗ âm lịch (US-27).
     *
     * @param memberId ID của thành viên
     * @param request  payload tình trạng sống/đã mất
     * @return hồ sơ thành viên sau khi cập nhật
     */
    @PutMapping("/api/v1/members/{memberId}/life-status")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN')")
    public ResponseEntity<ApiResponse<MemberResponse>> updateLifeStatus(
            @PathVariable String memberId,
            @Valid @RequestBody UpdateLifeStatusRequest request) {
        MemberResponse response = memberService.updateLifeStatus(memberId, request);
        return ResponseEntity.ok(ApiResponse.success(response, "Cập nhật tình trạng thành viên thành công"));
    }
}
