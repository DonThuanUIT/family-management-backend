ALTER TABLE members
    ADD COLUMN IF NOT EXISTS parent_member_id VARCHAR(20) REFERENCES members(member_id) ON DELETE SET NULL;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conname = 'chk_members_parent_not_self'
          AND conrelid = 'members'::regclass
    ) THEN
        ALTER TABLE members
            ADD CONSTRAINT chk_members_parent_not_self
            CHECK (parent_member_id IS NULL OR parent_member_id <> member_id);
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_members_parent_member_id ON members(parent_member_id);
