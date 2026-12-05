package com.familyfund.core.backup.dto;

import com.familyfund.core.backup.entity.DatabaseRecoveryRun;

import java.time.Instant;
import java.util.List;

/**
 * Result of a recovery rehearsal (US-74): "bản sao lưu này có phục hồi được không?".
 */
public record RecoveryRunResponse(
        String recoveryId,
        String backupId,
        String status,
        String stagingSchema,
        Boolean integrityOk,
        Boolean decryptionOk,
        Boolean chainValid,
        Integer tableCount,
        Long rowCount,
        Integer ledgerEntryCount,
        List<String> mismatches,
        String errorMessage,
        String requestedBy,
        Instant startedAt,
        Instant completedAt,
        Long durationMs
) {

    public static RecoveryRunResponse from(DatabaseRecoveryRun run) {
        return new RecoveryRunResponse(
                run.getRecoveryId(),
                run.getBackupId(),
                run.getStatus() == null ? null : run.getStatus().name(),
                run.getStagingSchema(),
                run.getIntegrityOk(),
                run.getDecryptionOk(),
                run.getChainValid(),
                run.getTableCount(),
                run.getRowCount(),
                run.getLedgerEntryCount(),
                run.getMismatches() == null ? List.of() : run.getMismatches(),
                run.getErrorMessage(),
                run.getRequestedBy(),
                run.getStartedAt(),
                run.getCompletedAt(),
                run.getDurationMs());
    }
}