package com.familyfund.admin.internal.service;

import com.familyfund.admin.internal.dto.AdminAccountPageResponse;
import com.familyfund.admin.internal.dto.AdminAccountSummaryResponse;
import com.familyfund.admin.internal.dto.AdminClanPageResponse;
import com.familyfund.admin.internal.dto.AdminClanSummaryResponse;
import com.familyfund.admin.internal.dto.AdminDashboardSummaryResponse;
import com.familyfund.admin.internal.dto.UpdateAccountStatusRequest;
import com.familyfund.admin.internal.dto.UpdateClanStatusRequest;

public interface SystemAdminService {

    AdminDashboardSummaryResponse getDashboardSummary();

    AdminClanPageResponse listClans(String keyword, String status, int page, int size);

    AdminClanSummaryResponse updateClanStatus(String clanId, UpdateClanStatusRequest request);

    AdminAccountPageResponse listAccounts(String keyword, String clanId, String role, String status, int page, int size);

    AdminAccountSummaryResponse updateAccountStatus(String accountId, UpdateAccountStatusRequest request);

    AdminAccountSummaryResponse grantAdminRole(String accountId);

    AdminAccountSummaryResponse revokeAdminRole(String accountId);
}
