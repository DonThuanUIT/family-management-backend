ALTER TABLE clan_assets
    DROP CONSTRAINT clan_assets_quantity_check,
    ADD CONSTRAINT clan_assets_quantity_check CHECK (quantity >= 0);

ALTER TABLE audit_logs
    DROP CONSTRAINT chk_audit_entity_type,
    ADD CONSTRAINT chk_audit_entity_type
        CHECK (entity_type IN ('ROLE', 'JOIN_REQUEST', 'BRANCH', 'MEMBER', 'EVENT', 'EVENT_PERSONNEL', 'CLAN_ASSET'));
