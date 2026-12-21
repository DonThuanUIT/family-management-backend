package com.familyfund.admin.internal.dto;

import java.math.BigDecimal;
import java.util.List;

public record AdminDashboardSummaryResponse(
        long totalClans,
        long activeClans,
        long suspendedClans,
        long totalAccounts,
        long activeAccounts,
        long totalGlobalAdmins,
        long totalMembers,
        long totalEvents,
        long totalAuditLogs,
        BigDecimal totalCommonFundBalance,
        List<AdminClanSummaryResponse> recentClans
) {
}
