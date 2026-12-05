package com.familyfund.core.backup.entity;

/**
 * Outcome of a recovery rehearsal (US-74). Values match {@code chk_database_recovery_runs_status} in V39.
 */
public enum RecoveryStatus {
    /** Archive is being decrypted and loaded into the staging schema. */
    RUNNING,
    /** Every table reloaded with matching row counts and the staged ledger chain is intact. */
    PASSED,
    /** Integrity, decryption, row counts or the chain check failed. */
    FAILED
}