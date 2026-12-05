package com.familyfund.core.backup.service;

import com.familyfund.core.backup.dto.BackupArtifact;
import com.familyfund.core.backup.dto.BackupOverviewResponse;
import com.familyfund.core.backup.dto.BackupPageResponse;
import com.familyfund.core.backup.dto.BackupRunResponse;
import com.familyfund.core.backup.entity.BackupTriggerType;
import com.familyfund.core.backup.entity.DatabaseBackupRun;

import java.time.Instant;

/**
 * Backup lifecycle (US-74): weekly automatic capture, on-demand capture, history, download and retention.
 */
public interface BackupService {

    /**
     * Captures an encrypted archive now.
     *
     * @param triggerType  SCHEDULED (cron) or MANUAL (admin button)
     * @param requestedBy  account that asked for it, {@code null} for the cron job
     * @param auditScene   short description used in the audit trail
     */
    BackupRunResponse capture(BackupTriggerType triggerType, String requestedBy, String auditScene);

    BackupPageResponse list(int page, int size);

    BackupRunResponse get(String backupId);

    /**
     * Encrypted bytes of a completed archive.
     */
    com.familyfund.core.backup.dto.BackupArtifact download(String backupId);

    BackupOverviewResponse overview();

    /**
     * Deletes archives older than the configured retention and marks their rows PURGED.
     *
     * @return number of archives removed
     */
    int purgeExpired(Instant now);

    /**
     * Latest completed archive, the target of "phục hồi về điểm sao lưu gần nhất".
     */
    DatabaseBackupRun latestCompleted();

    /**
     * Fails loudly when encryption is not configured, so every entry point answers the same 400.
     */
    void requireEncryptionConfigured();
}