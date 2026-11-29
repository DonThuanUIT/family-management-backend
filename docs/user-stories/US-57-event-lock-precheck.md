# Đặc Tả Kỹ Thuật & Hướng Dẫn Vận Hành [US-57]: Quét Tự Động & Liệt Kê Tồn Đọng Trước Khi Khóa Sổ Sự Kiện (Task #201)

Tài liệu này đặc tả toàn diện thiết kế kiến trúc, mô hình dữ liệu, luồng nghiệp vụ chi tiết và API cho tính năng **[US-57] Backend: API GET `/api/events/{id}/lock-precheck` quét tự động: chặn khóa sổ nếu còn khoản 'NeedsExplanation', còn tạm ứng chưa tất toán, hoặc hiện việc chưa xử lý; trả về danh sách chi tiết**.

---

## 1. Tổng Quan Nghiệp Vụ (User Story & Acceptance Criteria)

### Thông tin User Story
* **Mã User Story:** `US-57`
* **Task ID:** `#201 [US-57] Backend: API GET /api/events/{id}/lock-precheck quét tự động: chặn khóa sổ nếu còn khoản 'NeedsExplanation', còn tạm ứng chưa tất toán, hoặc hiện việc chưa xử lý; trả về danh sách chi tiết.`
* **Parent Story:** `#200 US-57: Kiểm tra điều kiện trước khi khóa sổ và liệt kê tồn đọng`
* **Đối tượng sử dụng (Actors):**
  * **Trưởng ban tổ chức (`HeadOfOrganizer`), Thủ quỹ sự kiện (`EventTreasurer`), Trưởng tộc (`ROLE_CLAN_HEAD`), Quản trị viên (`ROLE_ADMIN`):** Kiểm tra danh sách tồn đọng tài chính và tiến độ công việc trước khi quyết định đóng sự kiện.

### Tiêu chí chấp nhận (Acceptance Criteria - AC)
1. **AC-01 (API Quét tự động Pre-check):**
   * Endpoint: `GET /api/v1/events/{eventId}/lock-precheck` (alias: `/precheck-close`, `/close-precheck`).
   * Phân quyền: Trưởng ban tổ chức, Thủ quỹ sự kiện, Trưởng tộc hoặc Admin.
2. **AC-02 (Liệt kê chi tiết 3 nhóm tồn đọng cốt lõi):**
   * **Nhóm 1: Các khoản chi cần giải trình (`NeedsExplanation` / `CanGiaiTrinh`):** Liệt kê mã phiếu quyết toán, mã tạm ứng, công việc, người nhận tiền, số tiền thực chi, lý do bị từ chối.
   * **Nhóm 2: Các khoản tạm ứng chưa tất toán (`unsettledAdvanceVouchers`):** Liệt kê các phiếu `advance_vouchers` chưa hoàn tất tất toán (khác `DaTatToan`, `Settled`, `DaHuy`), số tiền tạm ứng, hạn quyết toán.
   * **Nhóm 3: Các hạng mục công việc chưa hoàn thành (`uncompletedTasks`):** Liệt kê các công việc `event_tasks` có trạng thái chưa hoàn thành (khác `Completed`, `Cancelled`), người phụ trách, hạn chót deadline.
3. **AC-03 (Đánh giá cờ `canClose`):**
   * `canClose = true` khi và chỉ khi:
     * `needsExplanationCount == 0`
     * `unsettledAdvanceCount == 0`
     * `uncompletedTaskCount == 0`
     * Sự kiện chưa bị đóng trước đó.
   * Nếu có bất kỳ tồn đọng nào, `canClose = false` và trả về `summaryMessage` tổng hợp rõ ràng lý do chặn.
4. **AC-04 (Tích hợp chặn khóa sổ trong Event Lifecycle):**
   * Khi Ban tổ chức gọi lệnh đóng sự kiện (`PUT /events/{id}/close` hoặc đổi status sang `Closed`), hệ thống tự động chạy qua pre-check này. Nếu `canClose == false`, lập tức trả về mã lỗi `400 Bad Request` kèm chi tiết tồn đọng.

---

## 2. Thiết Kế Chi Tiết & Mã Nguồn

* **DTO Response:** `com.familyfund.event.internal.dto.response.EventLockPrecheckResponse`
* **Repository Projections:** `EventTaskRepository`
  * `findUnresolvedSettlementsByEventId(eventId)`
  * `findUnsettledAdvancesByEventId(eventId)`
* **Controller:** `com.familyfund.event.internal.controller.EventController`
  * `@GetMapping("/{eventId}/lock-precheck")`
* **Service:** `com.familyfund.event.internal.service.EventService` & `EventServiceImpl`
  * Method: `getLockPrecheck(String eventId)`
