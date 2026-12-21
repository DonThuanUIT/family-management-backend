package com.familyfund.admin.internal.dto;

import java.util.List;

public record AdminAccountPageResponse(
        List<AdminAccountSummaryResponse> items,
        int page,
        int size,
        long totalElements,
        int totalPages
) {
}
