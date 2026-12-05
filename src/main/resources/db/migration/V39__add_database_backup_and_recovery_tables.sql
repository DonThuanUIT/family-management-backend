-- ==============================================================================
-- V39: Automated weekly database backup + disaster-recovery verification (US-74)
--
-- Both tables are instance-level infrastructure, not tenant-scoped business data:
-- a backup or a recovery rehearsal covers the whole PostgreSQL database (every
-- clan), and only ROLE_ADMIN may read or trigger one. That is why they carry no
-- clan_id discriminator, unlike the tenant-scoped tables guarded by V5.
-- ==============================================================================

CREATE TABLE database_backup_runs (
    backup_id          VARCHAR(20)  NOT NULL,
    trigger_type       VARCHAR(20)  NOT NULL,
    status             VARCHAR(20)  NOT NULL,
    archive_format     VARCHAR(20)  NOT NULL,
    schema_version     VARCHAR(10)  NOT NULL,
    cipher_algorithm   VARCHAR(30)  NOT NULL,
    key_fingerprint    VARCHAR(64)  NOT NULL,
    artifact_path      VARCHAR(500),
    file_name          VARCHAR(200),
    file_size_bytes    BIGINT,
    payload_size_bytes BIGINT,
    payload_sha256     VARCHAR(64),
    sha256_digest      VARCHAR(64),
    table_count        INTEGER,
    row_count          BIGINT,
    ledger_entry_count INTEGER,
    ledger_clan_count  INTEGER,
    ledger_heads       JSONB,
    chain_valid        BOOLEAN,
    duration_ms        BIGINT,
    error_message      VARCHAR(1000),
    requested_by       VARCHAR(20),
    started_at         TIMESTAMP WITH TIME ZONE NOT NULL,
    completed_at       TIMESTAMP WITH TIME ZONE,
    CONSTRAINT pk_database_backup_runs PRIMARY KEY (backup_id),
    CONSTRAINT fk_database_backup_runs_requester FOREIGN KEY (requested_by)
        REFERENCES user_accounts (account_id),
    CONSTRAINT chk_database_backup_runs_trigger CHECK (trigger_type IN ('SCHEDULED', 'MANUAL')),
    CONSTRAINT chk_database_backup_runs_status
        CHECK (status IN ('RUNNING', 'COMPLETED', 'FAILED', 'PURGED')),
    CONSTRAINT chk_database_backup_runs_format CHECK (archive_format IN ('JSON_GZ')),
    CONSTRAINT chk_database_backup_runs_fingerprint
        CHECK (key_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT chk_database_backup_runs_digest
        CHECK (sha256_digest IS NULL OR sha256_digest ~ '^[0-9a-f]{64}$'),
    CONSTRAINT chk_database_backup_runs_payload_digest
        CHECK (payload_sha256 IS NULL OR payload_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT chk_database_backup_runs_finished
        CHECK (status <> 'COMPLETED'
               OR (completed_at IS NOT NULL AND file_size_bytes IS NOT NULL
                   AND sha256_digest IS NOT NULL AND payload_sha256 IS NOT NULL
                   AND artifact_path IS NOT NULL))
);

CREATE INDEX idx_database_backup_runs_trigger_started
    ON database_backup_runs (trigger_type, started_at DESC);
CREATE INDEX idx_database_backup_runs_status_started
    ON database_backup_runs (status, started_at DESC);

COMMENT ON TABLE database_backup_runs IS
    'US-74: lịch sử các bản sao lưu CSDL (cron hằng tuần + thủ công). Tệp .json.gz được mã hóa AES-256-GCM.';
COMMENT ON COLUMN database_backup_runs.payload_sha256 IS
    'SHA-256 của nội dung JSON chưa nén (trước khi gzip+mã hóa): cho phép kiểm tra tính toàn vẹn sau khi giải mã mà không phụ thuộc định dạng số của JSON.';
COMMENT ON COLUMN database_backup_runs.key_fingerprint IS
    'SHA-256 của khóa mã hóa (không phải khóa): cho phép biết bản sao lưu được mã hóa bằng khóa nào.';
COMMENT ON COLUMN database_backup_runs.ledger_heads IS
    'Đầu chuỗi hash của Sổ cái theo từng dòng họ tại thời điểm sao lưu, dùng để đối chiếu khi phục hồi.';

CREATE TABLE database_recovery_runs (
    recovery_id        VARCHAR(20)  NOT NULL,
    backup_id          VARCHAR(20)  NOT NULL,
    status             VARCHAR(20)  NOT NULL,
    staging_schema     VARCHAR(63),
    integrity_ok       BOOLEAN,
    decryption_ok      BOOLEAN,
    chain_valid        BOOLEAN,
    table_count        INTEGER,
    row_count          BIGINT,
    ledger_entry_count INTEGER,
    mismatches         JSONB,
    error_message      VARCHAR(1000),
    requested_by       VARCHAR(20)  NOT NULL,
    started_at         TIMESTAMP WITH TIME ZONE NOT NULL,
    completed_at       TIMESTAMP WITH TIME ZONE,
    duration_ms        BIGINT,
    CONSTRAINT pk_database_recovery_runs PRIMARY KEY (recovery_id),
    CONSTRAINT fk_database_recovery_runs_backup FOREIGN KEY (backup_id)
        REFERENCES database_backup_runs (backup_id) ON DELETE CASCADE,
    CONSTRAINT fk_database_recovery_runs_requester FOREIGN KEY (requested_by)
        REFERENCES user_accounts (account_id),
    CONSTRAINT chk_database_recovery_runs_status
        CHECK (status IN ('RUNNING', 'PASSED', 'FAILED'))
);

CREATE INDEX idx_database_recovery_runs_backup
    ON database_recovery_runs (backup_id, started_at DESC);

COMMENT ON TABLE database_recovery_runs IS
    'US-74: lịch sử các lần phục hồi thử (diễn tập DR). Bản sao lưu được nạp vào schema tạm để kiểm chứng rồi hủy.';