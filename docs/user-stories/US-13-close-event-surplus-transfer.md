# Đặc Tả Kỹ Thuật & Hướng Dẫn Vận Hành [US-13 & US-58]: Khóa Sổ Sự Kiện & Tự Động Kết Chuyển Thặng Dư Vào Sổ Cái Bất Biến (Task #204 & Task #207)

Tài liệu này đặc tả toàn diện thiết kế kiến trúc, mô hình dữ liệu, luồng nghiệp vụ chi tiết và API cho 2 tính năng:
* **[US-13] Backend: API `POST /api/events/{id}/close`: kiểm tra qua US-57, đổi status=Closed, khóa cứng quyền thêm/sửa thu chi, gọi SoCaiBatBien ghi nhận thặng dư, hạ quyền BTC/Thủ quỹ về Read-Only (Task #204)**.
* **[US-58] Backend: Logic kết chuyển tự động trong transaction khóa sổ: tạo bản ghi `SurplusTransfer` trong `IMMUTABLE_LEDGER`, tăng `running_balance` Quỹ chung đúng bằng thặng dư; nếu thâm hụt tạo đề xuất xử lý (Task #207)**.

---

## 1. Tổng Quan Nghiệp Vụ (User Story & Acceptance Criteria)

### Thông tin User Story
* **Mã User Story:** `US-13` (Task #204) & `US-58` (Task #207)
* **Parent Story:** 
  * `#203 US-13: Khóa sổ sự kiện sau khi toàn bộ thu chi hoàn tất`
  * `#206 US-58: Kết chuyển toàn bộ tiền thặng dư của sự kiện vào quỹ chung`
* **Đối tượng sử dụng (Actors):**
  * **Trưởng tộc (`ROLE_CLAN_HEAD`), Quản trị viên (`ROLE_ADMIN`), Trưởng ban tổ chức (`HeadOfOrganizer`):** Thực hiện lệnh đóng sự kiện chính thức sau khi lễ hội, ngày giỗ kết thúc.

### Tiêu chí chấp nhận (Acceptance Criteria - AC)
1. **AC-01 (API Khóa sổ sự kiện):**
   * Endpoint: `POST /api/events/{id}/close` (alias: `POST /api/v1/events/{id}/close`, `PUT /api/v1/events/{id}/close`).
   * Phân quyền: Trưởng ban tổ chức (`HeadOfOrganizer`), Trưởng tộc (`CLAN_HEAD`), hoặc Admin.
2. **AC-02 (Kiểm tra điều kiện qua US-57 Pre-check):**
   * Gọi tự động `getLockPrecheck(eventId)`.
   * Nếu còn bất kỳ khoản chi nào cần giải trình (`NeedsExplanation`), khoản tạm ứng chưa tất toán, hoặc công việc chưa hoàn thành:
     $\rightarrow$ Chặn ngay lập tức và ném lỗi `400 Bad Request` kèm thông điệp chi tiết.
3. **AC-03 (Khóa cứng quyền & Hạ nhân sự về Read-Only):**
   * Cập nhật `events.status = Closed` và `closed_at = now()`.
   * Cập nhật toàn bộ bản ghi `event_personnel` của sự kiện: `is_read_only = true` (đóng băng quyền chỉnh sửa thu chi, tạm ứng, nhân sự).
4. **AC-04 (Tự động kết chuyển thặng dư vào Sổ cái bất biến - US-58):**
   * Tính toán thặng dư tài chính:
     $$\text{Surplus} = \text{Tổng dự toán / ngân sách sự kiện} - \text{Tổng thực chi hợp lệ đã duyệt}$$
   * Nếu $\text{Surplus} > 0$:
     * Tạo bản ghi mới trong bảng `immutable_ledgers` với:
       * `transaction_type = 'SurplusTransfer'`
       * `amount = surplus`
       * `running_balance = previous_balance + surplus`
       * `record_hash = SHA-256(previous_hash + ...)` (chuỗi băm bảo mật chống giả mạo)
       * Ghi nhận người phê duyệt (`approved_by_account_id`).
   * Nếu $\text{Surplus} < 0$: Ghi nhận cảnh báo thâm hụt và ghi log đề xuất xử lý bù trừ.
5. **AC-05 (Tính toàn vẹn Transaction):**
   * Toàn bộ thao tác kiểm tra, đổi status `Closed`, hạ quyền Read-Only và ghi Sổ cái `SurplusTransfer` được bọc trong một `@Transactional` duy nhất, đảm bảo tính nguyên tử (Atomicity).

---

## 2. Thiết Kế Chi Tiết & Mã Nguồn

* **Entity:** `com.familyfund.finance.internal.entity.ImmutableLedger` (bảng `immutable_ledgers`)
* **Repository:** `com.familyfund.finance.internal.repository.ImmutableLedgerRepository`
* **Public Service API:** `com.familyfund.finance.api.ImmutableLedgerCommandService`
* **Service Implementation:** `com.familyfund.finance.internal.service.ImmutableLedgerCommandServiceImpl`
* **ID Generator:** `com.familyfund.finance.internal.util.LedgerTransactionIdGenerator` (format `TX-YYYYMMDD-XXXXXX`)
* **Controller:** `com.familyfund.event.internal.controller.EventController` (`POST /api/events/{id}/close`)
* **Service:** `com.familyfund.event.internal.service.EventServiceImpl` (`updateEventStatus` / `closeEvent`)
