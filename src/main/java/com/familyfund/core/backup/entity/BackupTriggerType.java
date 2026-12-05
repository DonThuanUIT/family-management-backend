package com.familyfund.core.backup.entity;

/**
 * How a backup run was started (US-74). Values match the {@code chk_database_backup_runs_trigger} constraint in V39.
 */
public enum BackupTriggerType {
    /** Weekly cron job. */
    SCHEDULED,
    /** Started by an administrator from the backup screen. */
    MANUAL
}