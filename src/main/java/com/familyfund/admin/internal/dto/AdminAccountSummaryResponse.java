package com.familyfund.admin.internal.dto;

import java.time.Instant;
import java.util.List;

public record AdminAccountSummaryResponse(
        String accountId,
        String memberId,
        String fullName,
        String phoneNumber,
        String email,
        String clanId,
        String clanName,
        String accountStatus,
        List<String> roles,
        boolean globalAdmin,
        Instant createdAt
) {
}
