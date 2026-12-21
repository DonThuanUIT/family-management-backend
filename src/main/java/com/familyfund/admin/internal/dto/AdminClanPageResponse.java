package com.familyfund.admin.internal.dto;

import java.util.List;

public record AdminClanPageResponse(
        List<AdminClanSummaryResponse> items,
        int page,
        int size,
        long totalElements,
        int totalPages
) {
}
