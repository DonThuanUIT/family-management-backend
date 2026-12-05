package com.familyfund.core.backup.entity;

/**
 * Lifecycle of a backup archive (US-74). Values match {@code chk_database_backup_runs_status} in V39.
 */
public enum BackupStatus {
    /** Rows written, archive being captured. */
    RUNNING,
    /** Archive sealed, hashed and (optionally) rehearsed. */
    COMPLETED,
    /** Capture failed; {@code error_message} says why. */
    FAILED,
    /** Archive file removed by the retention job; history row kept for the audit trail. */
    PURGED
}