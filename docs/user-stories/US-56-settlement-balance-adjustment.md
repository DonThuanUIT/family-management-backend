# Đặc Tả Kỹ Thuật & Hướng Dẫn Vận Hành [US-56]: Xác Nhận Hoàn Ứng / Chi Bù & Đóng Quyết Toán 'Settled' (Task #198)

Tài liệu này đặc tả toàn diện thiết kế kiến trúc, mô hình dữ liệu, luồng nghiệp vụ chi tiết và API cho tính năng **[US-56] Backend: API xác nhận đã nhận lại tiền thừa (hoàn ứng) hoặc đã chi bù tiền thiếu: đóng khoản tạm ứng sang 'Settled' (Đã tất toán), cập nhật quỹ sự kiện và ghi sổ cái**.

---

## 1. Tổng Quan Nghiệp Vụ (User Story & Acceptance Criteria)

### Thông tin User Story
* **Mã User Story:** `US-56`
* **Task ID:** `#198 [US-56] Backend: API xác nhận đã nhận lại tiền thừa (hoàn ứng) hoặc đã chi bù tiền thiếu: đóng khoản tạm ứng sang 'Settled' (Đã tất toán), cập nhật quỹ sự kiện và ghi sổ cái.`
* **Parent Story:** `#197 US-56: Ghi nhận hoàn trả tiền thừa hoặc chi bù tiền thiếu của khoản quyết toán`
* **Đối tượng sử dụng (Actors):**
  * **Thủ quỹ sự kiện (`EventTreasurer`):** Sau khi đối soát hóa đơn (US-12), thủ quỹ thực hiện thu lại tiền tạm ứng còn thừa từ người phụ trách, hoặc chi trả bù thêm phần tiền thiếu nếu chi phí thực tế vượt tạm ứng. Sau khi thu/chi tiền chênh lệch, thủ quỹ bấm xác nhận để chốt sổ dứt điểm khoản chi sang trạng thái `Settled`.
  * **Trưởng tộc (`ROLE_CLAN_HEAD`) & Quản trị viên (`ROLE_ADMIN`):** Toàn quyền kiểm soát và duyệt tất toán.
  * **Thành viên nhận tạm ứng (`recipient_member`):** Nhận được thông báo xác nhận đã hoàn tất tất toán, không còn nợ tạm ứng với dòng họ.

### Tiêu chí chấp nhận (Acceptance Criteria - AC)
1. **AC-01 (API Xác nhận chênh lệch hoàn ứng / chi bù):**
   * Endpoint: `POST /api/settlements/confirm-balance`
   * Alias: `POST /api/settlements/{id}/confirm-balance`, `POST /api/settlements/{id}/settle`.
   * Payload: `ConfirmSettlementBalanceRequest` (`advanceVoucherId`, `amount`, `paymentMethod`, `notes`).
2. **AC-02 (Xử lý chênh lệch theo chiều tiền):**
   * **Nếu `differenceAmount < 0` (Thừa tiền tạm ứng):** Ghi nhận thành viên đã hoàn trả tiền thừa lại cho quỹ sự kiện.
   * **Nếu `differenceAmount > 0` (Thiếu tiền - Chi thêm):** Ghi nhận thủ quỹ đã xuất tiền chi bù thêm cho thành viên.
   * **Nếu `differenceAmount == 0` (Khớp đúng):** Xác nhận khớp đúng không cần thu/chi bù.
3. **AC-03 (Chuyển trạng thái sang `Settled` & `DaTatToan`):**
   * Cập nhật `expense_settlement_vouchers.status = ExpenseSettlementStatus.Settled`.
   * Cập nhật `settled_at = now()`, `treasurer_account_id = currentAccountId`.
   * Cập nhật `advance_vouchers.status = AdvanceVoucherStatus.DaTatToan`.
4. **AC-04 (Kiểm soát phân quyền & Điều kiện chặn):**
   * Chỉ Thủ quỹ sự kiện (`EventRole.EventTreasurer`), Trưởng tộc, hoặc Admin mới có quyền xác nhận.
   * Chặn thao tác nếu phiếu quyết toán đang ở trạng thái `NeedsExplanation` (bắt buộc phải giải trình xong trước khi tất toán) hoặc sự kiện đã `Closed`.
5. **AC-05 (Gửi thông báo hoàn tất tất toán):**
   * Gửi `NotificationCategory.Finance` tới tài khoản thành viên nhận tạm ứng thông báo khoản tạm ứng đã chính thức tất toán xong (`Settled`).

---

## 2. Thiết Kế Chi Tiết & Mã Nguồn

* **DTO Request:** `com.familyfund.finance.internal.dto.request.ConfirmSettlementBalanceRequest`
* **Controller:** `com.familyfund.finance.internal.controller.SettlementController`
  * `@PostMapping("/confirm-balance")`
  * `@PostMapping("/{id}/confirm-balance")`
  * `@PostMapping("/{id}/settle")`
* **Service:** `com.familyfund.finance.internal.service.SettlementService` & `SettlementServiceImpl`
  * Method: `confirmSettlementBalance(ConfirmSettlementBalanceRequest request)`
