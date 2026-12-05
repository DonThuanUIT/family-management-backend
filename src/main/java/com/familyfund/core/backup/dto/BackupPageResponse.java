package com.familyfund.core.backup.dto;

import java.util.List;

/**
 * Paginated backup history (US-74). Mirrors the {@code page/size/totalItems} convention used by the audit screen.
 */
public record BackupPageResponse(
        List<BackupRunResponse> items,
        int page,
        int size,
        long totalItems,
        int totalPages
) {
}