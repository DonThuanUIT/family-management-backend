package com.familyfund.core.backup.dto;

import com.familyfund.core.backup.entity.DatabaseBackupRun;

import java.time.Instant;
import java.util.Map;

/**
 * One row of the backup history screen (US-74).
 */
public record BackupRunResponse(
        String backupId,
        String triggerType,
        String status,
        String archiveFormat,
        String cipherAlgorithm,
        String keyFingerprint,
        String fileName,
        Long fileSizeBytes,
        Long payloadSizeBytes,
        String payloadSha256,
        String sha256Digest,
        Integer tableCount,
        Long rowCount,
        Integer ledgerEntryCount,
        Integer ledgerClanCount,
        Map<String, String> ledgerHeads,
        Boolean chainValid,
        Long durationMs,
        String requestedBy,
        String errorMessage,
        Instant startedAt,
        Instant completedAt,
        boolean downloadable
) {

    public static BackupRunResponse from(DatabaseBackupRun run) {
        return new BackupRunResponse(
                run.getBackupId(),
                run.getTriggerType() == null ? null : run.getTriggerType().name(),
                run.getStatus() == null ? null : run.getStatus().name(),
                run.getArchiveFormat(),
                run.getCipherAlgorithm(),
                run.getKeyFingerprint(),
                run.getFileName(),
                run.getFileSizeBytes(),
                run.getPayloadSizeBytes(),
                run.getPayloadSha256(),
                run.getSha256Digest(),
                run.getTableCount(),
                run.getRowCount(),
                run.getLedgerEntryCount(),
                run.getLedgerClanCount(),
                run.getLedgerHeads(),
                run.getChainValid(),
                run.getDurationMs(),
                run.getRequestedBy(),
                run.getErrorMessage(),
                run.getStartedAt(),
                run.getCompletedAt(),
                run.isDownloadable());
    }
}