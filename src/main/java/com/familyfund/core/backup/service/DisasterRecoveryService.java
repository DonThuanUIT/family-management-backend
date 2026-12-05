package com.familyfund.core.backup.service;

import com.familyfund.core.backup.dto.RecoveryRunResponse;

import java.util.List;

/**
 * Disaster-recovery rehearsal (US-74).
 *
 * <p>"Phục hồi về điểm sao lưu gần nhất" is executed as a verified rehearsal: the archive is decrypted and reloaded
 * into a throwaway {@code recovery_stage_*} schema, its ledger hash chain is re-inspected there, and every table's row
 * count is compared with the manifest. The production schema is never written to, because the immutable ledger can
 * neither be truncated nor rewritten (V34 triggers) and the rows it references cannot be deleted (FK
 * {@code ON DELETE RESTRICT}). Promoting a rehearsal to a real cutover is an operational step documented in
 * {@code docs/user-stories/US-74-database-backup-and-disaster-recovery.md}.</p>
 */
public interface DisasterRecoveryService {

    /**
     * Rehearses one archive.
     *
     * @param backupId    archive to verify
     * @param requestedBy account that triggered it ({@code ROLE_ADMIN})
     */
    RecoveryRunResponse rehearse(String backupId, String requestedBy);

    /**
     * Rehearses the most recent completed archive — the "nearest backup point".
     */
    RecoveryRunResponse rehearseLatest(String requestedBy);

    List<RecoveryRunResponse> history(String backupId);

    List<RecoveryRunResponse> recent(int limit);
}