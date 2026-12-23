-- ==============================================================================
-- V47: Global System Admin Support & Clan Status Lifecycle (S4-06)
-- ==============================================================================

-- 1. Add clan_status column for Global System Admin clan lifecycle management
ALTER TABLE clans
    ADD COLUMN IF NOT EXISTS clan_status VARCHAR(20) NOT NULL DEFAULT 'Active'
        CHECK (clan_status IN ('Active', 'Suspended'));

-- 2. Ensure ROLE_ADMIN exists in system_roles
INSERT INTO system_roles (role_id, role_name, description)
VALUES ('ROLE_ADMIN', 'System Admin', 'Global System Administrator across all clans')
ON CONFLICT (role_id) DO NOTHING;

-- 3. Seed independent Global System Admin account for dev/demo (member_id = NULL)
--    Password matches V6 demo seed ('123456') and is automatically deactivated in
--    production by DemoAccountProductionGuard when app.security.disable-demo-accounts=true.
INSERT INTO user_accounts (
    account_id,
    member_id,
    phone_number,
    email,
    password_hash,
    account_status
)
VALUES (
    'ACC_GLOBAL_ADMIN',
    NULL,
    '0900000001',
    'admin@gtvn.vn',
    '$2a$10$Qm3GcpGYz4Vhu.P48QULFOL0Wx5PUi8hiz0eXipEDiM6ROYVDRpzm',
    'Active'
)
ON CONFLICT DO NOTHING;

INSERT INTO account_roles (account_id, role_id)
SELECT 'ACC_GLOBAL_ADMIN', 'ROLE_ADMIN'
WHERE EXISTS (
    SELECT 1
    FROM user_accounts
    WHERE account_id = 'ACC_GLOBAL_ADMIN'
)
ON CONFLICT (account_id, role_id) DO NOTHING;
