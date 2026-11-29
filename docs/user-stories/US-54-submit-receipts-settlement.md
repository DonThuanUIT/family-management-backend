# Đặc Tả Kỹ Thuật & Hướng Dẫn Vận Hành [US-54]: Nộp Chứng Từ Quyết Toán Thực Chi & Gửi Đối Soát (Task #189)

Tài liệu này đặc tả toàn diện thiết kế kiến trúc, mô hình dữ liệu, luồng nghiệp vụ chi tiết và quy trình kiểm thử End-to-End (E2E) cho tính năng **[US-54] Backend: API `POST /api/settlements/submit-receipts` upload ảnh hóa đơn/chứng từ vào `CHUNG_TU_CHI`, ghi nhận `actual_expense_amount`, đổi trạng thái sang 'Chờ đối soát' (`ChoDoiSoat`) và notify Thủ quỹ**.

---

## 1. Tổng Quan Nghiệp Vụ (User Story & Acceptance Criteria)

### Thông tin User Story
* **Mã User Story:** `US-54`
* **Task ID:** `#189 [US-54] Backend: API POST /api/settlements/submit-receipts upload ảnh hóa đơn/chứng từ vào CHUNG_TU_CHI, ghi nhận actual_expense_amount, đổi trạng thái sang 'Chờ đối soát' và notify Thủ quỹ`
* **Parent Story:** `#188 US-54: Nộp chứng từ, hóa đơn chi tiêu thực tế và gửi quyết toán`
* **Đối tượng sử dụng (Actors):**
  * **Thành viên nhận tạm ứng (`recipient_member`):** Thành viên dòng họ đã nhận tiền tạm ứng theo phiếu `advance_vouchers` để thực hiện công việc sự kiện, sau khi chi tiêu thực tế sẽ nộp hóa đơn, chứng từ và số tiền thực chi.
  * **Ban tổ chức sự kiện / Trưởng tộc / Quản trị viên:** Có quyền nộp hoặc cập nhật chứng từ thay mặt thành viên nếu cần thiết.
  * **Thủ quỹ sự kiện (`EventTreasurer`):** Nhận thông báo tức thời ngay khi chứng từ được nộp để tiến hành đối soát, kiểm tra tính hợp lệ và hoàn tất tất toán.

### Tiêu chí chấp nhận (Acceptance Criteria - AC)
1. **AC-01 (API Nộp chứng từ quyết toán):**
   * Endpoint: `POST /api/settlements/submit-receipts` và alias `POST /api/v1/settlements/submit-receipts`.
   * Hỗ trợ cả 2 định dạng:
     * `multipart/form-data`: Cho phép tải lên trực tiếp danh sách tệp ảnh hóa đơn/chứng từ (`files`, `file`) cùng các tham số `advanceVoucherId`, `actualExpenseAmount`, `expenseNotes`, `invoiceAttachmentUrl`.
     * `application/json`: Cho phép nộp dữ liệu với đường dẫn chứng từ đã có.
2. **AC-02 (Upload ảnh hóa đơn/chứng từ vào `CHUNG_TU_CHI`):**
   * Tệp đính kèm được lưu vào bucket/thư mục `CHUNG_TU_CHI` thông qua `StorageRegistry` (kết nối Supabase Storage).
   * Cấu trúc khóa lưu trữ chuẩn: `CHUNG_TU_CHI/{clanId}/{advanceVoucherId}/{uuid}.(jpg|png|pdf)`.
3. **AC-03 (Ghi nhận số tiền thực chi & tính toán chênh lệch):**
   * Ghi nhận `actual_expense_amount` vào bảng `expense_settlement_vouchers`.
   * Tính toán tự động `difference_amount = actual_expense_amount - advance_amount`:
     * `> 0`: Chi thêm (Dòng họ cần chi bù thêm cho thành viên).
     * `< 0`: Hoàn trả (Thành viên hoàn lại tiền thừa cho quỹ).
     * `= 0`: Khớp đúng số tiền tạm ứng.
4. **AC-04 (Chuyển trạng thái sang 'Chờ đối soát' - `ChoDoiSoat`):**
   * Cập nhật trạng thái phiếu tạm ứng (`advance_vouchers.status`) sang `ChoDoiSoat`.
   * Khởi tạo hoặc cập nhật phiếu quyết toán (`expense_settlement_vouchers.status`) ở trạng thái `ChoDoiSoat`.
5. **AC-05 (Gửi thông báo tới Thủ quỹ sự kiện):**
   * Gửi `NotificationCommand` với nhóm `NotificationCategory.Finance` tới Thủ quỹ sự kiện (và thủ quỹ đã giao tiền).
   * Nội dung thông báo hiển thị rõ tên người nhận, mã phiếu tạm ứng, số tiền thực chi và trạng thái chuyển sang "Chờ đối soát".
6. **AC-06 (Kiểm soát phân quyền & Ràng buộc nghiệp vụ):**
   * Chỉ người nhận tạm ứng hoặc BTC sự kiện (`HeadOfOrganizer`, `OrganizerMember`, `EventTreasurer`), `ROLE_CLAN_HEAD`, `ROLE_ADMIN` mới có quyền nộp chứng từ.
   * Không thể nộp chứng từ nếu phiếu chưa được giao tiền (`ChoGiaoTien`), đã tất toán (`DaTatToan`), đã bị hủy (`DaHuy`) hoặc sự kiện đã đóng (`Closed`).

---

## 2. Thiết Kế Kiến Trúc & Bounded Context (Spring Modulith)

Tính năng nằm trong module **`com.familyfund.finance`**:
* **API Package (`com.familyfund.finance.api`):**
  * `dto/AdvanceVoucherStatus.java`: Bổ sung trạng thái `ChoDoiSoat`.
  * `dto/ExpenseSettlementStatus.java`: Định nghĩa trạng thái phiếu quyết toán (`ChoDoiSoat`, `PendingReview`, `Valid`, `NeedsExplanation`, `Settled`).
* **Internal Package (`com.familyfund.finance.internal`):**
  * `controller/SettlementController.java`: Tiếp nhận request nộp chứng từ (JSON & Multipart).
  * `service/SettlementService.java` & `SettlementServiceImpl.java`: Điều phối nghiệp vụ kiểm tra quyền, lưu ảnh vào `CHUNG_TU_CHI`, tính chênh lệch, đổi trạng thái và gửi thông báo.
  * `entity/ExpenseSettlementVoucher.java`: Entity ánh xạ bảng `expense_settlement_vouchers`.
  * `repository/ExpenseSettlementVoucherRepository.java`: Truy vấn và lưu vết phiếu quyết toán.
  * `util/SettlementVoucherIdGenerator.java`: Phát sinh mã phiếu quyết toán định danh duy nhất tiền tố `STL...`.

---

## 3. Database Migration (Flyway V32)

Tệp migration: `src/main/resources/db/migration/V32__add_chodoisoat_and_expense_settlements.sql`
* Cập nhật check constraint trên `advance_vouchers.status` hỗ trợ `'ChoDoiSoat'`.
* Hoàn thiện bảng `expense_settlement_vouchers`: cho phép `treasurer_account_id` NULL ban đầu khi chờ đối soát, bỏ default `settled_at`, thêm `clan_id`, `submitted_by_account_id`, timestamps, mở rộng `invoice_attachment_url TEXT` và cập nhật ràng buộc status.

---

## 4. Kết Quả Kiểm Thử Tự Động (100% Pass)

* **`SettlementVoucherIdGeneratorTest`**: 2 tests pass (định dạng `STL...` <= 20 ký tự, sinh mã duy nhất).
* **`SettlementServiceImplTest`**: 8 tests pass (kiểm tra phân quyền, tính chênh lệch dương/âm, đổi trạng thái sang `ChoDoiSoat`, gửi thông báo category Finance, xử lý lỗi trạng thái).
* **`SettlementControllerTest`**: 6 tests pass (kiểm thử REST API cả JSON và Multipart, validate dữ liệu).
* **`SettlementIntegrationTest`**: 3 tests pass (kiểm thử tích hợp cơ sở dữ liệu thực, upload chứng từ vào `CHUNG_TU_CHI`, tra cứu theo `advanceVoucherId`).
* **Spring Modulith `ArchitectureTest`**: Pass 100%, bảo đảm không có phụ thuộc vòng và ranh giới module toàn vẹn.
