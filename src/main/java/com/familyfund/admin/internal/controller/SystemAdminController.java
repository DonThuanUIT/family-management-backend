package com.familyfund.admin.internal.controller;

import com.familyfund.admin.internal.dto.AdminAccountPageResponse;
import com.familyfund.admin.internal.dto.AdminAccountSummaryResponse;
import com.familyfund.admin.internal.dto.AdminClanPageResponse;
import com.familyfund.admin.internal.dto.AdminClanSummaryResponse;
import com.familyfund.admin.internal.dto.AdminDashboardSummaryResponse;
import com.familyfund.admin.internal.dto.UpdateAccountStatusRequest;
import com.familyfund.admin.internal.dto.UpdateClanStatusRequest;
import com.familyfund.admin.internal.service.SystemAdminService;
import com.familyfund.core.dto.ApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Global System Admin Portal REST API (S4-06).
 * Strictly restricted to {@code ROLE_ADMIN}.
 */
@RestController
@RequestMapping({"/api/v1/admin", "/api/admin"})
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class SystemAdminController {

    private final SystemAdminService systemAdminService;

    @GetMapping("/dashboard")
    public ResponseEntity<ApiResponse<AdminDashboardSummaryResponse>> getDashboardSummary() {
        return ResponseEntity.ok(ApiResponse.success(
                systemAdminService.getDashboardSummary(),
                "Lấy thống kê tổng quan hệ thống thành công"));
    }

    @GetMapping("/clans")
    public ResponseEntity<ApiResponse<AdminClanPageResponse>> listClans(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                systemAdminService.listClans(keyword, status, page, size),
                "Lấy danh sách dòng họ thành công"));
    }

    @PatchMapping("/clans/{clanId}/status")
    public ResponseEntity<ApiResponse<AdminClanSummaryResponse>> updateClanStatus(
            @PathVariable String clanId,
            @Valid @RequestBody UpdateClanStatusRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                systemAdminService.updateClanStatus(clanId, request),
                "Cập nhật trạng thái dòng họ thành công"));
    }

    @GetMapping("/accounts")
    public ResponseEntity<ApiResponse<AdminAccountPageResponse>> listAccounts(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String clanId,
            @RequestParam(required = false) String role,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                systemAdminService.listAccounts(keyword, clanId, role, status, page, size),
                "Lấy danh sách tài khoản hệ thống thành công"));
    }

    @PatchMapping("/accounts/{accountId}/status")
    public ResponseEntity<ApiResponse<AdminAccountSummaryResponse>> updateAccountStatus(
            @PathVariable String accountId,
            @Valid @RequestBody UpdateAccountStatusRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                systemAdminService.updateAccountStatus(accountId, request),
                "Cập nhật trạng thái tài khoản thành công"));
    }

    @PostMapping("/accounts/{accountId}/admin-role")
    public ResponseEntity<ApiResponse<AdminAccountSummaryResponse>> grantAdminRole(
            @PathVariable String accountId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                systemAdminService.grantAdminRole(accountId),
                "Cấp quyền ROLE_ADMIN thành công"));
    }

    @DeleteMapping("/accounts/{accountId}/admin-role")
    public ResponseEntity<ApiResponse<AdminAccountSummaryResponse>> revokeAdminRole(
            @PathVariable String accountId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                systemAdminService.revokeAdminRole(accountId),
                "Thu hồi quyền ROLE_ADMIN thành công"));
    }
}
