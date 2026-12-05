# Đặc Tả Kỹ Thuật & Hướng Dẫn Vận Hành [US-14]: Báo Cáo Minh Bạch Thu Chi Sự Kiện (Read-Only)

Tài liệu này đặc tả toàn diện thiết kế kiến trúc, cơ chế truy vấn tổng hợp đa nguồn, công thức tính thặng dư/thâm hụt và hướng dẫn kiểm thử cho tính năng **[US-14] Backend: API `GET /api/events/{id}/transparency-report` trả về tổng thu tiền mặt, tổng quy đổi hiện vật, chi tiết các khoản chi thực tế, thặng dư/thâm hụt (chế độ Read-only)**.

---

## 1. Tổng Quan Nghiệp Vụ (User Story & Acceptance Criteria)

### Mô tả User Story
* **Mã User Story:** `US-14`
* **Đối tượng sử dụng (Actors):**
  * **Toàn thể thành viên dòng họ (`ROLE_MEMBER`), Trưởng nhánh (`ROLE_BRANCH_HEAD`), Trưởng tộc (`ROLE_CLAN_HEAD`), Quản trị viên (`ROLE_ADMIN`):** Truy cập chế độ xem minh bạch Read-only đối với tình hình thu - chi của bất kỳ sự kiện nào thuộc dòng họ.
* **Mục tiêu (Goal):** Cung cấp bức tranh tài chính minh bạch, trung thực của sự kiện bao gồm tổng thu tiền mặt, tổng quy đổi hiện vật, danh sách chi tiết từng khoản chi thực tế kèm chứng từ đối soát, và chỉ số thặng dư/thâm hụt cuối cùng.
* **Giá trị mang lại (Value):** Xây dựng niềm tin cộng đồng dòng họ thông qua cơ chế công khai tài chính tự động, không thể sửa đổi trên giao diện báo cáo (`readOnly = true`), bảo đảm tính toàn vẹn dữ liệu đa dòng họ (`X-Clan-Id`).
* **Mức độ ưu tiên:** Bắt buộc (Must-Have).

### Tiêu chí chấp nhận (Acceptance Criteria - AC)
1. **AC-01 (Endpoint & Read-Only Mode):**
   * Endpoint chính: `GET /api/events/{id}/transparency-report` (hỗ trợ canonical `/api/v1/events/{id}/transparency-report` và alias `/transparency`).
   * Phân quyền: Mở cho tất cả thành viên hợp lệ thuộc dòng họ (`CLAN_HEAD`, `BRANCH_HEAD`, `MEMBER`, `ADMIN`), kiểm tra cô lập đa dòng họ thông qua `TenantContext.getClanId()`.
   * Giao dịch chạy ở chế độ `@Transactional(readOnly = true)`, cờ `readOnly = true` luôn trả về trong response.
2. **AC-02 (Tổng Thu Tiền Mặt - Cash Revenue):**
   * Tổng hợp từ bảng `contributions` (`contribution_type = 'Cash'`) kết nối `cash_contributions`:
     * `totalCashContribution`: Tổng tiền thu được.
     * `cashDirectAmount`: Tiền mặt đóng trực tiếp (`payment_method = 'Cash'`).
     * `bankTransferAmount`: Tiền chuyển khoản ngân hàng (`payment_method = 'BankTransfer'`).
     * `cashContributionCount`: Số lượt đóng góp tiền mặt.
3. **AC-03 (Tổng Quy Đổi Hiện Vật - In-Kind Converted Revenue):**
   * Tổng hợp `converted_monetary_value` từ bảng `in_kind_contributions` thuộc sự kiện.
   * **Quy tắc loại trừ:** Các hiện vật có trạng thái `processing_status = 'Returned'` (đã hoàn trả lại người đóng góp) **không được tính** vào tổng giá trị quy đổi thu về.
   * `totalRevenueValue = totalCashContribution + totalInKindConvertedValue`.
4. **AC-04 (Chi Tiết Các Khoản Chi Thực Tế - Actual Expenses Breakdown):**
   * Liệt kê từng khoản quyết toán đã xác thực / tất toán (`expense_settlement_vouchers.status IN ('Valid', 'Settled', 'HopLe', 'DaTatToan')`), gắn với mã tạm ứng (`advanceVoucherId`), hạng mục công việc (`taskName`), người phụ trách (`recipientMemberName`), số tiền tạm ứng, thực chi (`actualExpenseAmount`), chênh lệch (`differenceAmount`), ghi chú, đường dẫn hóa đơn (`invoiceAttachmentUrl`) và thời điểm tất toán (`settledAt`).
   * Các khoản mới nộp đang chờ đối soát hoặc cần giải trình (`ChoDoiSoat`, `PendingReview`, `NeedsExplanation`, `CanGiaiTrinh`) không cộng khống vào `totalActualExpense`, mà được thống kê riêng qua `pendingExpenseAmount` và `pendingExpenseCount`.
5. **AC-05 (Tính Toán Thặng Dư / Thâm Hụt - Surplus / Deficit):**
   * `surplusOrDeficit = totalCashContribution - totalActualExpense` (Thặng dư/thâm hụt tiền mặt thuần thu-chi).
   * `totalSurplusOrDeficit = totalRevenueValue - totalActualExpense` (Thặng dư/thâm hụt tổng hợp tính cả quy đổi hiện vật).
   * Gán nhãn trạng thái `balanceStatus` / `totalBalanceStatus`: `SURPLUS` (`> 0`), `DEFICIT` (`< 0`), `BALANCED` (`= 0`) cùng cờ `isSurplus`, `isDeficit`.
6. **AC-06 (Tuân Thủ Spring Modulith):**
   * Truy vấn tổng hợp sử dụng Native Projection Read-only tại `EventRepository` và `EventTaskRepository` trong module `com.familyfund.event`, không tạo phụ thuộc vòng Java tới `finance` hay `contribution`.

---

## 2. Thiết Kế Kiến Trúc & Mã Nguồn

* **Controller:** `com.familyfund.event.internal.controller.EventController#getTransparencyReport`
* **Service:** `com.familyfund.event.internal.service.EventService` & `EventServiceImpl#getTransparencyReport`
* **DTO Response:** `com.familyfund.event.internal.dto.response.EventTransparencyReportResponse` (và nested record `ActualExpenseItem`)
* **Repositories:**
  * `EventRepository#aggregateContributionsByEventId`
  * `EventTaskRepository#findActualExpenseDetailsByEventId`
  * `EventTaskRepository#summarizePendingExpensesByEventId`

---

## 3. Chiến Lược Kiểm Thử

1. **Unit Tests:** `EventTransparencyReportServiceTest` (4 kịch bản: Thặng dư `SURPLUS`, Thâm hụt `DEFICIT` trên sự kiện `Closed`, Cân bằng `BALANCED` khi rỗng, lỗi `400/404`).
2. **Controller MockMvc Tests:** `EventControllerTest` (kiểm tra route `/api/events/{id}/transparency-report`, `/api/v1/events/{id}/transparency-report`, và `404`).
3. **E2E PostgreSQL Integration Test:** `EventTransparencyReportIntegrationTest` (dữ liệu thật trên Neon/PostgreSQL với đóng góp tiền mặt, chuyển khoản, hiện vật Consumed/AddedToCommonAssets/Returned, quyết toán Settled/Valid/ChoDoiSoat và kiểm tra cô lập `X-Clan-Id`).
4. **Spring Modulith Architecture Test:** `ArchitectureTest#verifyModularity`.

## 7. Tải / In Bản Báo Cáo (Xuất Excel · CSV · PDF)

Báo cáo minh bạch có thêm endpoint tệp cho nút **"tải/in bản báo cáo"** của `BaoCaoTaiChinhUI`:

```text
GET /api/v1/events/{eventId}/transparency-report/export?format=xlsx|csv|pdf
GET /api/v1/events/{eventId}/transparency/export?format=xlsx|csv|pdf        (alias)
```

* **Nguồn dữ liệu:** đúng `EventTransparencyReportResponse` mà endpoint JSON trả về — `EventTransparencyExportService` chỉ
  dựng lại bố cục in, không truy vấn lại, nên bản in và bản xem trên giao diện không thể lệch số.
* **Nội dung tệp:** tiêu đề + thông tin sự kiện (dòng họ, tên/mã sự kiện, thời gian, địa điểm, trạng thái, ngân sách dự
  toán, chế độ chỉ đọc, thời điểm xuất); khối **TỔNG HỢP THU CHI** (tổng thu tiền mặt, tiền mặt trực tiếp, chuyển khoản,
  số lượt, tổng quy đổi hiện vật, số lượt, TỔNG THU, tổng chi thực tế, số khoản, chờ đối soát, thặng dư/thâm hụt tiền mặt
  và tổng hợp kèm nhãn `SURPLUS`/`DEFICIT`/`BALANCED`); khối **CHI TIẾT CÁC KHOẢN CHI ĐÃ TẤT TOÁN** (mã quyết toán, mã tạm
  ứng, hạng mục, người phụ trách, tạm ứng, thực chi, chênh lệch, trạng thái, ngày tất toán, ghi chú) + dòng tổng.
* **Phân quyền:** giống bản xem — `CLAN_HEAD`, `BRANCH_HEAD`, `MEMBER`, `ADMIN`; cách ly dòng họ giữ nguyên (sự kiện của
  dòng họ khác → 404).
* **Định dạng:** `xlsx` (mặc định, số tiền là ô số thật để cộng được trong Excel), `csv` (UTF-8 BOM), `pdf` (A4 ngang khi
  nhiều cột). Trả `Content-Disposition: attachment`, `Cache-Control: no-store`.
* **Dùng chung hạ tầng:** `com.familyfund.core.export.TabularReportExporter` (POI + commons-csv + OpenPDF — không thêm
  dependency), được US-69 tái sử dụng.

**Kiểm thử:** `EventTransparencyExportServiceTest` (4 unit: csv đủ số liệu, xlsx mở lại được, pdf hợp lệ, sự kiện không có
khoản chi) + 2 test controller (`EventControllerTest`) + 3 integration (`EventTransparencyReportIntegrationTest`: xlsx thật,
csv chứa số liệu, 404 khi khác dòng họ).

