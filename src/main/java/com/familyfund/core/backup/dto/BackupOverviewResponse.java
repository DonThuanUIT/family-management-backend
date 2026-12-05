package com.familyfund.core.backup.dto;

import java.time.Instant;

/**
 * Header card of the "Quản trị Sao lưu & Phục hồi" screen (US-74): is the feature usable, when did it last run,
 * when does it run next, and how long archives are kept.
 */
public record BackupOverviewResponse(
        boolean encryptionConfigured,
        boolean schedulerEnabled,
        String schedule,
        String scheduleZone,
        Instant nextScheduledRunAt,
        BackupRunResponse latestCompleted,
        BackupRunResponse latestRun,
        long completedBackupCount,
        int retentionDays,
        String directory
) {
}