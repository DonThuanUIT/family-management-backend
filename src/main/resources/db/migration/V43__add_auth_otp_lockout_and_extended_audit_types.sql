-- V43: Add registration OTP challenges, account login lockout columns,
-- and extend audit_logs constraints/column lengths for security & finance auditing (#270, #273, #274).

CREATE TABLE IF NOT EXISTS registration_otp_challenges (
    challenge_id VARCHAR(36) PRIMARY KEY,
    destination VARCHAR(120) NOT NULL,
    channel VARCHAR(10) NOT NULL CHECK (channel IN ('PHONE', 'EMAIL')),
    code_digest CHAR(64) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    consumed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_reg_otp_destination_created
    ON registration_otp_challenges(destination, created_at DESC);

ALTER TABLE user_accounts
    ADD COLUMN IF NOT EXISTS failed_login_attempts INT NOT NULL DEFAULT 0;

ALTER TABLE user_accounts
    ADD COLUMN IF NOT EXISTS locked_until TIMESTAMPTZ;

ALTER TABLE audit_logs
    ALTER COLUMN entity_id TYPE VARCHAR(64);

ALTER TABLE audit_logs
    DROP CONSTRAINT IF EXISTS chk_audit_action_type;

ALTER TABLE audit_logs
    ADD CONSTRAINT chk_audit_action_type
    CHECK (action_type IN (
        'ASSIGN', 'REVOKE', 'APPROVE', 'REJECT',
        'CREATE', 'UPDATE', 'DELETE', 'STATUS_CHANGE',
        'ASSIGN_PERSONNEL', 'DOWNLOAD', 'RESTORE'
    ));

ALTER TABLE audit_logs
    DROP CONSTRAINT IF EXISTS chk_audit_entity_type;

ALTER TABLE audit_logs
    ADD CONSTRAINT chk_audit_entity_type
    CHECK (entity_type IN (
        'ROLE', 'JOIN_REQUEST', 'BRANCH', 'MEMBER',
        'EVENT', 'EVENT_PERSONNEL', 'CLAN', 'SECURITY',
        'BACKUP', 'FINANCE_DISBURSEMENT', 'LEDGER_ADJUSTMENT', 'CLAN_ASSET'
    ));
