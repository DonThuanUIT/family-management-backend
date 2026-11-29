ALTER TABLE user_accounts ADD COLUMN session_version BIGINT NOT NULL DEFAULT 0;

CREATE TABLE account_password_recovery (
    account_id VARCHAR(20) PRIMARY KEY REFERENCES user_accounts(account_id) ON DELETE CASCADE,
    code_digest CHAR(64) NOT NULL UNIQUE,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    session_version BIGINT NOT NULL,
    issued_by VARCHAR(20) NOT NULL REFERENCES user_accounts(account_id) ON DELETE CASCADE
);
