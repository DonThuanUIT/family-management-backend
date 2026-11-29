-- ==============================================================================
-- V32: Bổ sung trạng thái ChoDoiSoat cho advance_vouchers và hoàn thiện bảng expense_settlement_vouchers (US-54)
-- Engine: PostgreSQL 16+ (Fully Compatible with Neon Serverless Postgres)
-- ==============================================================================

-- 1. Cập nhật ràng buộc CHECK trên cột status của advance_vouchers để hỗ trợ 'ChoDoiSoat' / 'PendingReview'
ALTER TABLE advance_vouchers DROP CONSTRAINT IF EXISTS chk_advance_vouchers_status;

ALTER TABLE advance_vouchers ADD CONSTRAINT chk_advance_vouchers_status
    CHECK (status IN (
        'ChoGiaoTien', 'ChuaTatToan', 'ChoDoiSoat', 'DaTatToan', 'DaHuy', 'QuaHan',
        'PendingDisbursement', 'Disbursed', 'PendingReview', 'Settled', 'Cancelled', 'Overdue'
    ));

-- 2. Hoàn thiện cấu trúc bảng expense_settlement_vouchers (đã tạo ở V1)
-- Cho phép treasurer_account_id NULL khi thành viên mới nộp chứng từ chờ đối soát
ALTER TABLE expense_settlement_vouchers ALTER COLUMN treasurer_account_id DROP NOT NULL;

-- Bỏ DEFAULT CURRENT_TIMESTAMP của settled_at vì phiếu mới nộp chưa tất toán
ALTER TABLE expense_settlement_vouchers ALTER COLUMN settled_at DROP DEFAULT;

-- Bổ sung clan_id để quản lý đa dòng họ (multi-tenancy)
ALTER TABLE expense_settlement_vouchers ADD COLUMN IF NOT EXISTS clan_id VARCHAR(20) REFERENCES clans(clan_id) ON DELETE CASCADE;

-- Backfill clan_id từ advance_vouchers nếu có bản ghi cũ
UPDATE expense_settlement_vouchers esv
SET clan_id = av.clan_id
FROM advance_vouchers av
WHERE esv.advance_voucher_id = av.advance_voucher_id AND esv.clan_id IS NULL;

-- Bổ sung submitted_by_account_id
ALTER TABLE expense_settlement_vouchers ADD COLUMN IF NOT EXISTS submitted_by_account_id VARCHAR(20) REFERENCES user_accounts(account_id) ON DELETE RESTRICT;

-- Bổ sung audit timestamps
ALTER TABLE expense_settlement_vouchers ADD COLUMN IF NOT EXISTS created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE expense_settlement_vouchers ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP;

-- Mở rộng invoice_attachment_url thành TEXT
ALTER TABLE expense_settlement_vouchers ALTER COLUMN invoice_attachment_url TYPE TEXT;

-- 3. Cập nhật ràng buộc CHECK trên cột status của expense_settlement_vouchers
ALTER TABLE expense_settlement_vouchers DROP CONSTRAINT IF EXISTS expense_settlement_vouchers_status_check;
ALTER TABLE expense_settlement_vouchers DROP CONSTRAINT IF EXISTS chk_expense_settlement_vouchers_status;

ALTER TABLE expense_settlement_vouchers ADD CONSTRAINT chk_expense_settlement_vouchers_status
    CHECK (status IN (
        'ChoDoiSoat', 'PendingReview', 'Valid', 'HopLe', 'NeedsExplanation', 'CanGiaiTrinh', 'Settled', 'DaTatToan'
    ));

-- 4. Tạo indexes tối ưu hóa tra cứu phiếu quyết toán
CREATE INDEX IF NOT EXISTS idx_expense_settlement_advance_id ON expense_settlement_vouchers(advance_voucher_id);
CREATE INDEX IF NOT EXISTS idx_expense_settlement_clan_status ON expense_settlement_vouchers(clan_id, status);
