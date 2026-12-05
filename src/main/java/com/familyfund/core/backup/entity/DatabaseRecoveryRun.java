package com.familyfund.core.backup.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;

/**
 * One rehearsal of an archive (US-74). Maps {@code database_recovery_runs}.
 */
@Entity
@Table(name = "database_recovery_runs")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DatabaseRecoveryRun {

    @Id
    @Column(name = "recovery_id", length = 20, nullable = false)
    private String recoveryId;

    @Column(name = "backup_id", length = 20, nullable = false)
    private String backupId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 20, nullable = false)
    private RecoveryStatus status;

    @Column(name = "staging_schema", length = 63)
    private String stagingSchema;

    @Column(name = "integrity_ok")
    private Boolean integrityOk;

    @Column(name = "decryption_ok")
    private Boolean decryptionOk;

    @Column(name = "chain_valid")
    private Boolean chainValid;

    @Column(name = "table_count")
    private Integer tableCount;

    @Column(name = "row_count")
    private Long rowCount;

    @Column(name = "ledger_entry_count")
    private Integer ledgerEntryCount;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "mismatches", columnDefinition = "jsonb")
    private List<String> mismatches;

    @Column(name = "error_message", length = 1000)
    private String errorMessage;

    @Column(name = "requested_by", length = 20, nullable = false)
    private String requestedBy;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "duration_ms")
    private Long durationMs;
}