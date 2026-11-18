# Đặc Tả Kỹ Thuật & Hướng Dẫn Vận Hành [US-55]: Từ Chối Chứng Từ Chi, Đổi Status 'NeedsExplanation' & Bật Cờ Chặn Khóa Sổ Sự Kiện (Task #195)

Tài liệu này đặc tả toàn diện thiết kế kiến trúc, mô hình dữ liệu, luồng nghiệp vụ chi tiết và API cho tính năng **[US-55] Backend: API từ chối chứng từ chi: đổi status sang 'NeedsExplanation', lưu lý do từ chối, bật cờ chặn khóa sổ sự kiện và gửi thông báo yêu cầu nộp lại minh chứng hoặc hoàn ứng**.

---

## 1. Tổng Quan Nghiệp Vụ (User Story & Acceptance Criteria)

### Thông tin User Story
* **Mã User Story:** `US-55`
* **Task ID:** `#195 [US-55] Backend: API từ chối chứng từ chi: đổi status sang 'NeedsExplanation', lưu lý do từ chối, bật cờ chặn khóa sổ sự kiện và gửi thông báo yêu cầu nộp lại minh chứng hoặc hoàn ứng.`
* **Parent Story:** `#194 US-55: Từ chối chứng từ/hóa đơn không hợp lệ kèm lý do`
* **Đối tượng sử dụng (Actors):**
  * **Thủ quỹ sự kiện (`EventTreasurer`):** Thủ quỹ sự kiện thực hiện kiểm tra các hóa đơn/chứng từ thực tế của người nhận tiền tạm ứng, nếu phát hiện hóa đơn thiếu minh bạch, sai lệch nội dung, vượt định mức vô lý hoặc không hợp lệ thì thực hiện từ chối kèm lý do cụ thể.
  * **Trưởng tộc (`ROLE_CLAN_HEAD`) & Quản trị viên (`ROLE_ADMIN`):** Toàn quyền kiểm soát và xử lý từ chối chứng từ chi.
  * **Thành viên nhận tạm ứng (`recipient_member`):** Nhận được thông báo nêu rõ lý do từ chối, yêu cầu nộp lại minh chứng hợp lệ hoặc hoàn trả tạm ứng cho ban tổ chức.

### Tiêu chí chấp nhận (Acceptance Criteria - AC)
1. **AC-01 (API Từ chối chứng từ quyết toán):**
   * Endpoint: `POST /api/settlements/reject` (alias: `POST /api/v1/settlements/reject`, `POST /api/settlements/{id}/reject`, `POST /api/v1/settlements/{id}/reject`).
   * Payload: `RejectSettlementRequest` chứa:
     * `advanceVoucherId`: Mã phiếu tạm ứng (hoặc mã phiếu quyết toán).
     * `rejectionReason`: Lý do từ chối (bắt buộc `@NotBlank`, tối đa 1000 ký tự).
2. **AC-02 (Cập nhật trạng thái 'NeedsExplanation' & lưu lý do từ chối):**
   * Cập nhật bản ghi `expense_settlement_vouchers`:
     * `status = ExpenseSettlementStatus.NeedsExplanation`.
     * `rejection_reason = request.rejectionReason`.
     * `treasurer_account_id = currentAccountId`.
     * `updated_at = now()`.
   * Nếu phiếu quyết toán chưa tồn tại, tự động tạo mới với trạng thái `NeedsExplanation` và lý do từ chối.
3. **AC-03 (Bật cờ chặn khóa sổ sự kiện - Business Invariant):**
   * Khi Ban tổ chức thực hiện đóng sự kiện (`PUT /api/v1/events/{id}/status` sang `Closed` hoặc `PUT /api/v1/events/{id}/close`):
     * Hệ thống tổng hợp các khoản chi qua `aggregateTaskBudgetsByEventId(eventId)`.
     * Nếu tồn tại bất kỳ phiếu nào có trạng thái `NeedsExplanation` (`needsExplanationCount > 0`), hệ thống lập tức chặn lệnh đóng và trả về mã lỗi `400 Bad Request` kèm thông báo:
       `"Sự kiện còn khoản chi chưa giải trình hợp lệ (NeedsExplanation), không thể khóa sổ"`.
4. **AC-04 (Gửi thông báo yêu cầu nộp lại minh chứng hoặc hoàn ứng):**
   * Phát thông báo `NotificationCategory.Finance` tới tài khoản thành viên nhận tạm ứng (`recipient_member_id`).
   * Tiêu đề: `Chứng từ quyết toán bị từ chối - Yêu cầu giải trình: {advanceVoucherId}`.
   * Nội dung: Nêu rõ lý do từ chối và yêu cầu thành viên nộp lại minh chứng hợp lệ hoặc hoàn tiền tạm ứng cho dòng họ.
5. **AC-05 (Kiểm soát phân quyền - RBAC):**
   * Chỉ Thủ quỹ sự kiện (`EventTreasurer`) được phân công trong sự kiện đó, Trưởng tộc (`CLAN_HEAD`), hoặc Admin mới có quyền từ chối chứng từ chi (`403 Forbidden` nếu người dùng khác thao tác).
   * Không thể từ chối chứng từ khi sự kiện đã đóng (`Closed`) hoặc phiếu tạm ứng chưa được giao tiền (`ChoGiaoTien`) / đã hủy (`DaHuy`).

---

## 2. Thiết Kế Chi Tiết & Mã Nguồn

* **DTO Request:** `com.familyfund.finance.internal.dto.request.RejectSettlementRequest`
* **Controller:** `com.familyfund.finance.internal.controller.SettlementController`
  * `@PostMapping("/reject")`
  * `@PostMapping("/{id}/reject")`
* **Event Controller (Chặn khóa sổ):** `com.familyfund.event.internal.controller.EventController`
  * `@PutMapping("/{eventId}/close")`
* **Service:** `com.familyfund.finance.internal.service.SettlementService` & `SettlementServiceImpl`
  * Method `rejectSettlement(RejectSettlementRequest request)`
* **Event Service (Chặn khóa sổ):** `com.familyfund.event.internal.service.EventServiceImpl`
  * Method `updateEventStatus(eventId, request)`: Kiểm tra `aggregateTaskBudgetsByEventId(eventId)`, chặn chuyển sang `Closed` nếu `needsExplanationCount > 0`.
