# Đặc Tả Kỹ Thuật & Hướng Dẫn Vận Hành [US-12]: Đối Soát Chứng Từ Thực Chi & Duyệt Quyết Toán (Task #192)

Tài liệu này đặc tả thiết kế kiến trúc, mô hình dữ liệu, luồng nghiệp vụ chi tiết và API cho tính năng **[US-12] Backend: API đối soát chứng từ thực chi: duyệt từng chứng từ hợp lệ, tính chênh lệch (thực chi - tạm ứng), tự động sinh EXPENSE_SETTLEMENT_VOUCHER**.

---

## 1. Tổng Quan Nghiệp Vụ (User Story & Acceptance Criteria)

### Thông tin User Story
* **Mã User Story:** `US-12`
* **Task ID:** `#192 [US-12] Backend: API đối soát chứng từ thực chi: duyệt từng chứng từ hợp lệ, tính chênh lệch (thực chi - tạm ứng), tự động sinh EXPENSE_SETTLEMENT_VOUCHER.`
* **Parent Story:** `#191 US-12: Đối soát chứng từ thực chi và lập phiếu chi quyết toán`
* **Đối tượng sử dụng (Actors):**
  * **Thủ quỹ sự kiện (`EventTreasurer`):** Thủ quỹ được phân công trong ban tổ chức sự kiện thực hiện đối soát các chứng từ thực tế của người nhận tiền tạm ứng, xác nhận tính hợp lệ, phê duyệt số tiền thực chi và hoàn tất tất toán phiếu chi.
  * **Trưởng tộc (`ROLE_CLAN_HEAD`) & Quản trị viên (`ROLE_ADMIN`):** Có quyền duyệt và đối soát toàn quyền.

### Tiêu chí chấp nhận (Acceptance Criteria - AC)
1. **AC-01 (API Đối soát và duyệt quyết toán):**
   * Endpoint: `POST /api/settlements/reconcile` (alias: `POST /api/v1/settlements/reconcile`, `POST /api/settlements/{id}/reconcile`, `POST /api/settlements/{id}/approve`).
   * Payload: `ReconcileSettlementRequest` chứa `advanceVoucherId`, `actualExpenseAmount` (tùy chọn điều chỉnh/xác nhận), `expenseNotes` (ghi chú đối soát của thủ quỹ).
2. **AC-02 (Kiểm soát phân quyền - RBAC):**
   * Chỉ Thủ quỹ sự kiện (`EventTreasurer`), Trưởng tộc (`CLAN_HEAD`), hoặc Admin mới có quyền đối soát và duyệt quyết toán.
   * Ngăn chặn người dùng không có thẩm quyền truy cập (`403 Forbidden`).
3. **AC-03 (Tính toán chênh lệch & tự động sinh EXPENSE_SETTLEMENT_VOUCHER):**
   * Tính toán chênh lệch: `difference_amount = actual_expense_amount - advance_amount`:
     * `> 0`: Chi thêm (quỹ chi bù thêm cho người nhận ứng).
     * `< 0`: Hoàn trả quỹ (người nhận hoàn tiền thừa cho quỹ).
     * `= 0`: Khớp đúng số tiền.
   * Nếu phiếu quyết toán (`expense_settlement_vouchers`) chưa tồn tại, tự động sinh mới với mã định danh tiền tố `STL...`.
   * Cập nhật trạng thái `ExpenseSettlementVoucher.status` sang `Valid`, ghi nhận `treasurer_account_id` và thời điểm `settled_at = now()`.
4. **AC-04 (Cập nhật trạng thái phiếu tạm ứng sang Đã tất toán):**
   * Cập nhật `advance_vouchers.status` sang `DaTatToan`.
   * Ghi nhận `treasurer_account_id` và thời điểm `updated_at = now()`.
5. **AC-05 (Gửi thông báo kết quả phê duyệt cho người nhận tạm ứng):**
   * Phát thông báo `NotificationCategory.Finance` tới tài khoản của thành viên nhận tiền tạm ứng (`recipient_member_id`).
   * Tiêu đề: `Phiếu quyết toán đã được duyệt - Phiếu: {advanceVoucherId}`.
   * Nội dung: Chi tiết số tiền thực chi duyệt, chênh lệch và trạng thái đã tất toán.
6. **AC-06 (Ràng buộc toàn vẹn sự kiện):**
   * Không thể đối soát quyết toán nếu sự kiện đã đóng (`Closed`), phiếu tạm ứng chưa được giao tiền (`ChoGiaoTien`) hoặc đã bị hủy (`DaHuy`).

---

## 2. Thiết Kế Chi Tiết & Mã Nguồn

* **DTO Request:** `com.familyfund.finance.internal.dto.request.ReconcileSettlementRequest`
* **Controller:** `com.familyfund.finance.internal.controller.SettlementController`
  * `@PostMapping("/reconcile")`
  * `@PostMapping("/{id}/reconcile")`
  * `@PostMapping("/{id}/approve")`
* **Service:** `com.familyfund.finance.internal.service.SettlementService` & `SettlementServiceImpl`
  * Method `reconcileSettlement(ReconcileSettlementRequest request)`
