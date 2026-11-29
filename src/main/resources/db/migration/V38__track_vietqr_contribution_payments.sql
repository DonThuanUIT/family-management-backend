ALTER TABLE contributions ALTER COLUMN receiver_account_id DROP NOT NULL;

CREATE TABLE vietqr_contribution_payments (
    payment_id VARCHAR(32) PRIMARY KEY,
    clan_id VARCHAR(20) NOT NULL,
    event_id VARCHAR(20) NOT NULL REFERENCES events(event_id),
    payer_member_id VARCHAR(20) NOT NULL REFERENCES members(member_id),
    requested_by VARCHAR(20) NOT NULL REFERENCES user_accounts(account_id),
    amount NUMERIC(18,2) NOT NULL CHECK (amount > 0),
    bank_account_number VARCHAR(50) NOT NULL,
    allocations_json TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    contribution_id VARCHAR(20) UNIQUE REFERENCES contributions(contribution_id),
    bank_transaction_code VARCHAR(100) UNIQUE,
    CONSTRAINT vietqr_payment_confirmation_pair CHECK (
        (contribution_id IS NULL) = (bank_transaction_code IS NULL)
    )
);

CREATE INDEX idx_vietqr_contribution_payments_event
    ON vietqr_contribution_payments(clan_id, event_id, created_at)
    WHERE contribution_id IS NULL;
