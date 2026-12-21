package com.familyfund.admin.internal.dto;

import java.math.BigDecimal;
import java.time.Instant;

public record AdminClanSummaryResponse(
        String clanId,
        String clanName,
        String ancestorName,
        String originLocation,
        Integer establishedYear,
        String clanStatus,
        long memberCount,
        long branchCount,
        long accountCount,
        long eventCount,
        BigDecimal currentFundBalance,
        Instant createdAt
) {
}
