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
import java.util.Map;

/**
 * One archive of the whole database (US-74). Maps {@code database_backup_runs}.
 *
 * <p>Instance-level row: it has no {@code clan_id} because a backup covers every clan (see the V39 header).</p>
 */
@Entity
@Table(name = "database_backup_runs")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DatabaseBackupRun {

    @Id
    @Column(name = "backup_id", length = 20, nullable = false)
    private String backupId;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_type", length = 20, nullable = false)
    private BackupTriggerType triggerType;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 20, nullable = false)
    private BackupStatus status;

    @Column(name = "archive_format", length = 20, nullable = false)
    private String archiveFormat;

    @Column(name = "schema_version", length = 10, nullable = false)
    private String schemaVersion;

    @Column(name = "cipher_algorithm", length = 30, nullable = false)
    private String cipherAlgorithm;

    @Column(name = "key_fingerprint", length = 64, nullable = false)
    private String keyFingerprint;

    @Column(name = "artifact_path", length = 500)
    private String artifactPath;

    @Column(name = "file_name", length = 200)
    private String fileName;

    @Column(name = "file_size_bytes")
    private Long fileSizeBytes;

    @Column(name = "payload_size_bytes")
    private Long payloadSizeBytes;

    /** SHA-256 of the plaintext (gzipped? no: uncompressed JSON) body, verified after decryption. */
    @Column(name = "payload_sha256", length = 64)
    private String payloadSha256;

    /** SHA-256 of the encrypted archive file on disk (= the bytes served by the download endpoint). */
    @Column(name = "sha256_digest", length = 64)
    private String sha256Digest;

    @Column(name = "table_count")
    private Integer tableCount;

    @Column(name = "row_count")
    private Long rowCount;

    @Column(name = "ledger_entry_count")
    private Integer ledgerEntryCount;

    @Column(name = "ledger_clan_count")
    private Integer ledgerClanCount;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "ledger_heads", columnDefinition = "jsonb")
    private Map<String, String> ledgerHeads;

    @Column(name = "chain_valid")
    private Boolean chainValid;

    @Column(name = "duration_ms")
    private Long durationMs;

    @Column(name = "error_message", length = 1000)
    private String errorMessage;

    @Column(name = "requested_by", length = 20)
    private String requestedBy;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    public boolean isDownloadable() {
        return status == BackupStatus.COMPLETED && artifactPath != null;
    }
}