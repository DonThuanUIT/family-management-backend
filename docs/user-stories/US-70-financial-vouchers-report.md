# Đặc Tả Kỹ Thuật & Hướng Dẫn Vận Hành US-70: API Tổng Hợp Chứng Từ Tài Chính Sự Kiện (Tạm Ứng · Thu Công Đức · Chi Quyết Toán · Cân Đối Thu — Chi)

> **Trạng thái:** ✅ Đã hoàn thành (Backend — JSON + xuất tệp)
> **Bounded Context sở hữu:** `com.familyfund.event` (báo cáo đặt cạnh US-14; đọc bảng của `finance`/`contribution` bằng truy vấn native read-only, đúng tiền lệ US-14/US-52)
> **Migration:** **không có** — bảng kê chứng từ chỉ đọc dữ liệu đã có
> **Endpoint:**
> `GET /api/v1/reports/financial-vouchers?eventId=...` (alias `GET /api/reports/financial-vouchers`)
> `GET /api/v1/reports/financial-vouchers/export?eventId=...&format=xlsx|csv|pdf`
> **Số test tự động:** **19 unit + 9 integration**

---

## 1. Tổng Quan Nghiệp Vụ

### Mô tả User Story

Là **trưởng tộc / ban tổ chức sự kiện**, tôi muốn **một bảng kê duy nhất** liệt kê toàn bộ chứng từ tài chính của một sự kiện — **phiếu tạm ứng**, **phiếu thu công đức**, **phiếu chi quyết toán** — với mã phiếu, ngày lập, người liên quan, số tiền và trạng thái tất toán, kèm **kiểm tra cân đối thu — chi** để biết sự kiện còn dư hay thiếu bao nhiêu.

Yêu cầu gốc: *"API GET /api/reports/financial-vouchers tổng hợp toàn bộ chứng từ tài chính sự kiện: phiếu tạm ứng, phiếu thu công đức, phiếu chi quyết toán, kiểm tra cân đối thu - chi."*

Yêu cầu frontend (màn hình **Báo cáo Chứng từ Tài chính Sự kiện**): *"bảng kê chứng từ theo loại, mã phiếu, ngày lập, người liên quan, số tiền, trạng thái tất toán."*

### Tiêu chí chấp nhận (Acceptance Criteria)

| Mã | Tiêu chí | Cách kiểm chứng |
| :--- | :--- | :--- |
| **AC-01** | `GET /api/v1/reports/financial-vouchers?eventId=` trả **bảng kê toàn bộ chứng từ** của sự kiện, gồm ba loại: `Advance` (phiếu tạm ứng), `Contribution` (phiếu thu công đức), `Settlement` (phiếu chi quyết toán). | `listsAllVoucherTypes`, `listsAllVoucherTypes` (IT) |
| **AC-02** | Mỗi dòng có đúng các cột màn hình cần: `voucherType`, `voucherCode` (mã phiếu), `issuedAt` (ngày lập), `relatedPersonName` (người liên quan), `amount` (số tiền), `status` + `settled` (trạng thái tất toán). | `returnsLedger`, `listsAllVoucherTypes` |
| **AC-03** | Trạng thái **phiếu tạm ứng được suy ra**: đã có phiếu chi ⇒ trạng thái phiếu chi; chưa có và quá `settlement_deadline` ⇒ `Overdue`; còn lại ⇒ `PendingSettlement`. | `derivesAdvanceSettlementState`, `derivesAdvanceStates` |
| **AC-04** | Phiếu thu hiện vật **đã trả lại** vẫn xuất hiện trong bảng kê (để thấy lý do) nhưng **không** được tính vào tổng thu — cùng quy tắc US-14. | `listsReturnedInKindWithoutCountingIt` |
| **AC-05** | **Kiểm tra cân đối**: `totalIncome = cashIncome + inKindIncome`, `totalExpense` = phiếu chi `Valid`/`Settled`, `pendingExpense` = phiếu chi `ChoDoiSoat`/`PendingReview`/`NeedsExplanation`, `balance = totalIncome - totalExpense`, `balanceStatus` ∈ `SURPLUS`/`DEFICIT`/`BALANCED`. | `computesBalance`, `labelsDeficitAndBalanced`, `balanceMatchesTransparencyReport` |
| **AC-06** | Cân đối của **báo cáo này khớp tuyệt đối** với báo cáo minh bạch US-14 của cùng sự kiện (thu, chi, chờ đối soát, trạng thái). | `balanceMatchesTransparencyReport` (đối chiếu trực tiếp `EventService#getTransparencyReport`) |
| **AC-07** | `summary.byType` gom theo loại: số chứng từ, tổng tiền, số đã tất toán ("bảng kê theo loại"). | `aggregatesByType`, `listsAllVoucherTypes` |
| **AC-08** | Lọc theo `voucherType` (`Advance`/`Contribution`/`Settlement`, không phân biệt hoa thường); bộ lọc **chỉ** thu hẹp danh sách, **không** làm đổi cân đối. | `filtersByType`, `validatesVoucherType`, `filtersByVoucherType` |
| **AC-09** | Phân trang `page`/`size` (mặc định 50, chặn 200); `page.totalElements` là số chứng từ **sau lọc**, không phải số dòng trả về. | `paginates`, `paginates` (IT) |
| **AC-10** | Sắp xếp mới nhất trước (`issuedAt DESC`), cùng ngày thì theo mã phiếu. | truy vấn `ORDER BY`, `listsAllVoucherTypes` |
| **AC-11** | **Cách ly dòng họ**: sự kiện của dòng họ khác ⇒ **404**; không có chứng từ nào của dòng họ khác lọt vào bảng kê. | `rejectsForeignEvent`, `validatesEvent` |
| **AC-12** | Chỉ `CLAN_HEAD`, `BRANCH_HEAD`, `ADMIN`; thành viên thường **403**, ẩn danh **401**. | `guardsAccess` |
| **AC-13** | Thiếu `eventId` ⇒ **400**; `page`/`size` không phải số ⇒ **400** nêu tên tham số; `voucherType` lạ ⇒ **400**. | `requiresEventId`, `rejectsMalformedPaging`, `propagatesServiceErrors` |
| **AC-14** | **Xuất tệp** `…/export?format=xlsx|csv|pdf`: gồm khối **kiểm tra cân đối thu — chi** và khối **bảng kê chứng từ** + dòng tổng; cùng bộ lọc với bản JSON, không phân trang. | `exportsReport`, `exportsFile`, `exportsLedger` |
| **AC-15** | Không thêm bảng/cột; **một** truy vấn cho cả ba loại chứng từ (UNION ALL) thay vì N+1; không tạo phụ thuộc Java vòng giữa các module. | `git diff`, `ArchitectureTest`, `findVouchersByEventId` |

---

## 2. Thiết Kế Kiến Trúc & Ranh Giới Module

### Vì sao đặt ở `event`, dùng truy vấn native

Chứng từ thuộc ba module khác nhau: `advance_vouchers` + `expense_settlement_vouchers` (finance), `contributions` (contribution), còn sự kiện + công việc (`event_tasks`) thuộc `event`. Báo cáo phải đứng ở đâu đó mà **không** tạo phụ thuộc vòng (`event` ⇄ `finance`).

Tiền lệ trong repo: US-14 và US-52 đã đọc đúng các bảng này từ module `event` bằng native projection (`EventRepository#aggregateContributionsByEventId`, `EventTaskRepository#findActualExpenseDetailsByEventId`, `summarizePendingExpensesByEventId`). US-70 theo đúng khuôn đó:

* `event` **không** thêm `finance::api` hay `contribution::api`; `ArchitectureTest` không đổi.
* Truy vấn chỉ đọc (`@Transactional(readOnly = true)`), không ghi, không thay đổi hợp đồng của module nào.
* Một `UNION ALL` trả cả ba loại chứng từ trong **một** round-trip, cùng bộ cột — tầng service chỉ sắp xếp/cộng.

### Danh Mục File

| Tầng | File | Vai trò |
| :--- | :--- | :--- |
| Repository | `event/internal/repository/FinancialVoucherReportRepository.java` | `findVouchersByEventId` (UNION 3 loại, `ORDER BY issuedAt DESC`), `summarizeIncome` (tổng thu theo công thức US-14) + projection |
| Service | `event/internal/service/FinancialVouchersReportService.java` / `…Impl.java` | Chuẩn hoá tham số, suy ra trạng thái tất toán, tính cân đối, phân trang, dựng tài liệu xuất tệp |
| Controller | `event/internal/controller/FinancialVouchersReportController.java` | `GET /api/v1/reports/financial-vouchers` + `/export` (alias `/api/reports/...`) |
| DTO | `event/internal/dto/response/FinancialVoucherRow.java` | Một dòng bảng kê |
| DTO | `event/internal/dto/response/FinancialVouchersReportSummary.java` | Cân đối thu — chi + tổng theo loại |
| DTO | `event/internal/dto/response/FinancialVouchersReportResponse.java` | Body: `event`, `filters`, `summary`, `vouchers`, `page` |
| Core (dùng chung) | `core/export/TabularReportExporter` | Render xlsx/csv/pdf (tái dùng từ US-69/US-14) |

---

## 3. Nguồn Dữ Liệu Từng Cột

| Cột response | Nguồn |
| :--- | :--- |
| `voucherType` | hằng số theo nhánh UNION: `Advance` / `Contribution` / `Settlement` |
| `voucherId` | `advance_voucher_id` / `contribution_id` / `settlement_voucher_id` |
| `voucherCode` | mã phiếu: mã tạm ứng, `receipt_number` (số biên lai) của phiếu thu, mã quyết toán |
| `issuedAt` | `received_date` / `contribution_date` / `COALESCE(settled_at, created_at)` |
| `relatedPersonName` | `members.full_name` của người nhận tạm ứng hoặc người dâng cúng |
| `amount` | `advance_amount` / (`cash_contributions.amount` hoặc `in_kind_contributions.converted_monetary_value`) / `actual_expense_amount` |
| `status` | `advance_vouchers.status` (đã suy ra) / `Received` hoặc `processing_status` / `expense_settlement_vouchers.status` |
| `settled` | xem bảng quy tắc bên dưới |
| `referenceLabel` | `event_tasks.task_name` (tạm ứng, quyết toán) hoặc `events.event_name` (phiếu thu) |
| `paymentMethod`, `notes`, `invoiceUrl`, `settlementDeadline` | cột tương ứng của từng loại chứng từ |

### Quy tắc "đã tất toán"

| Loại | `settled = true` khi |
| :--- | :--- |
| `Settlement` | `status ∈ {Valid, Settled}` |
| `Advance` | có phiếu chi đã sinh ra nó (`status` không còn `PendingSettlement`/`Overdue`) |
| `Contribution` | tiền mặt: `Received`; hiện vật: `Consumed`, `AddedToCommonAssets`, `Returned` |

---

## 4. Luồng Nghiệp Vụ

```mermaid
sequenceDiagram
    autonumber
    participant C as Client (trưởng tộc/BTC)
    participant Ctl as FinancialVouchersReportController
    participant Svc as FinancialVouchersReportServiceImpl
    participant Ev as EventRepository
    participant Repo as FinancialVoucherReportRepository

    C->>Ctl: GET /api/v1/reports/financial-vouchers?eventId=&voucherType=&page=&size=
    Ctl->>Ctl: parse page/size (400 nếu không phải số), clamp
    Ctl->>Svc: getFinancialVouchers(eventId, voucherType, page, size)
    Svc->>Ev: findByEventIdAndClanId (404 nếu không thuộc dòng họ)
    Svc->>Repo: findVouchersByEventId (UNION 3 loại)
    Svc->>Repo: summarizeIncome (tiền mặt + hiện vật, loại Returned)
    Svc->>Svc: suy ra settled, tính cân đối, byType, phân trang
    Svc-->>Ctl: vouchers + summary + page
    Ctl-->>C: 200 ApiResponse
```

### Công thức cân đối (khớp US-14)

```
cashIncome      = Σ cash_contributions.amount (contribution_type = 'Cash')
inKindIncome    = Σ in_kind_contributions.converted_monetary_value (processing_status <> 'Returned')
totalIncome     = cashIncome + inKindIncome
totalExpense    = Σ actual_expense_amount (status ∈ {Valid, Settled})
pendingExpense  = Σ actual_expense_amount (status ∈ {ChoDoiSoat, PendingReview, NeedsExplanation})
balance         = totalIncome - totalExpense
balanceStatus   = SURPLUS (>0) | DEFICIT (<0) | BALANCED (0)
```

### Phân quyền

| Người gọi | Kết quả |
| :--- | :--- |
| `ROLE_CLAN_HEAD`, `ROLE_BRANCH_HEAD`, `ROLE_ADMIN` | 200 |
| `ROLE_MEMBER` | 403 (thành viên vẫn xem được tổng hợp công khai ở US-14) |
| Không token | 401 |
| Sự kiện của dòng họ khác | 404 |

---

## 5. Kiểm Thử & Vận Hành

### 5.1. Ma trận HTTP

| # | Request | Quyền | Kỳ vọng |
| :--- | :--- | :--- | :--- |
| 1 | `GET …/financial-vouchers?eventId=EVT_1` | CLAN_HEAD | **200** đủ 3 loại + cân đối |
| 2 | `?voucherType=Contribution` | CLAN_HEAD | **200**, chỉ phiếu thu; cân đối giữ nguyên |
| 3 | `?voucherType=settlement` (chữ thường) | CLAN_HEAD | **200** |
| 4 | `?voucherType=Receipt` | CLAN_HEAD | **400** `Chỉ chấp nhận: Advance, Contribution, Settlement` |
| 5 | `?size=5000&page=-3` | CLAN_HEAD | **200**, `size=200`, `page=0` |
| 6 | `?page=abc` | CLAN_HEAD | **400** `Tham số 'page' phải là số nguyên` |
| 7 | thiếu `eventId` | CLAN_HEAD | **400** `Tham số 'eventId' là bắt buộc` |
| 8 | `?eventId=<sự kiện dòng họ khác>` | CLAN_HEAD | **404** |
| 9 | bất kỳ | BRANCH_HEAD | **200** |
| 10 | bất kỳ | MEMBER | **403** |
| 11 | không token | — | **401** |
| 12 | `GET …/financial-vouchers/export` | CLAN_HEAD | **200** `.xlsx` đính kèm |
| 13 | `…/export?format=pdf` | CLAN_HEAD | **200** `application/pdf` |
| 14 | `…/export?format=docx` | CLAN_HEAD | **400** |
| 15 | `POST` cùng path | — | **405** |

### 5.2. cURL

```bash
BASE=http://localhost:8080/api/v1
TOKEN=$(curl -s -X POST "$BASE/auth/login" -H 'Content-Type: application/json' \
  -d '{"loginIdentifier":"0901234567","password":"<mat-khau>"}' \
  | python -c 'import sys,json;print(json.load(sys.stdin)["data"]["accessToken"])')

# Bảng kê toàn bộ chứng từ + cân đối thu chi
curl -s "$BASE/reports/financial-vouchers?eventId=EVT_GIO_TO_2026" -H "Authorization: Bearer $TOKEN"

# Chỉ phiếu chi quyết toán
curl -s "$BASE/reports/financial-vouchers?eventId=EVT_GIO_TO_2026&voucherType=Settlement" \
  -H "Authorization: Bearer $TOKEN"

# Xuất tệp
curl -s -OJ "$BASE/reports/financial-vouchers/export?eventId=EVT_GIO_TO_2026" -H "Authorization: Bearer $TOKEN"
curl -s -OJ "$BASE/reports/financial-vouchers/export?eventId=EVT_GIO_TO_2026&format=pdf" -H "Authorization: Bearer $TOKEN"
```

> Endpoint chỉ đọc — chạy cURL trên DB dev dùng chung là an toàn.

### 5.3. Mẫu phản hồi (rút gọn)

```json
{
  "success": true,
  "data": {
    "generatedAt": "2026-03-12T03:00:00Z",
    "event": { "eventId": "EVT_70", "eventName": "Giỗ Tổ 2026", "status": "Ongoing" },
    "filters": { "voucherType": null },
    "summary": {
      "totalIncome": 4500000, "cashIncome": 3000000, "inKindIncome": 1500000,
      "totalExpense": 1800000, "pendingExpense": 600000,
      "balance": 2700000, "balanceStatus": "SURPLUS", "balanced": false,
      "voucherCount": 8, "advanceCount": 3, "contributionCount": 3, "settlementCount": 2,
      "byType": [
        { "voucherType": "Advance", "count": 3, "totalAmount": 3500000, "settledCount": 1 },
        { "voucherType": "Contribution", "count": 3, "totalAmount": 5000000, "settledCount": 2 },
        { "voucherType": "Settlement", "count": 2, "totalAmount": 2400000, "settledCount": 1 }
      ]
    },
    "vouchers": [
      {
        "voucherType": "Advance", "voucherId": "ADV_70_3", "voucherCode": "ADV_70_3",
        "issuedAt": "2026-03-03T02:00:00Z", "relatedPersonName": "Lê Văn Nhận",
        "amount": 500000, "status": "PendingSettlement", "settled": false,
        "referenceLabel": "Thuê loa đài", "settlementDeadline": "2026-12-31T02:00:00Z"
      }
    ],
    "page": { "page": 0, "size": 50, "totalElements": 8, "totalPages": 1 }
  }
}
```

### 5.4. Kiểm thử tự động của tính năng

| Lớp test | Tag | Số test | Nội dung |
| :--- | :--- | :---: | :--- |
| `FinancialVouchersReportServiceImplTest` | `unit` | 12 | Gom 3 loại, suy ra `settled` cho tạm ứng/thu/chi, cân đối SURPLUS/DEFICIT/BALANCED, `byType`, lọc `voucherType` (không đổi cân đối), phân trang, 400 thiếu `eventId`/`voucherType`, 404 sự kiện lạ, dựng tài liệu xuất tệp |
| `FinancialVouchersReportControllerTest` | `unit` | 7 | Hợp đồng JSON, forward filter/paging, cap size 200 & page âm, 400 page/size, 400 thiếu eventId, 400 voucherType, 404, header tệp, 405 |
| `FinancialVouchersReportIntegrationTest` | `integration` | 9 | PostgreSQL thật: UNION 3 loại (8 chứng từ), trạng thái tạm ứng Settled/Overdue/PendingSettlement, hiện vật `Returned` vẫn liệt kê nhưng không vào tổng thu, **cân đối khớp `EventService#getTransparencyReport` (US-14)**, lọc loại, phân trang, 400/404/401/403, xuất xlsx + pdf thật |
| **Tổng** | | **28** | |

> **Trạng thái kiểm chứng:** 19 unit test **xanh** (unit suite tổng **1284 test / 0 failure / 217 class**); 9 integration test **xanh** trong integration suite **236 test / 0 failure** chạy trên PostgreSQL 16 dựng một lần qua launcher CI-01 (container + network đã dọn sau run), gồm phép đối chiếu cân đối với báo cáo minh bạch US-14.

### 5.5. Chạy test

```bash
./gradlew.bat test -PciSuite=unit --no-daemon          # DB-free
python -B scripts/test-db.py run --suite integration    # cần Docker
```

---

## 6. Phạm Vi, Giới hạn & Bước Tiếp Theo

### Trong phạm vi

* Bảng kê 3 loại chứng từ của một sự kiện, đúng bộ cột màn hình cần.
* Kiểm tra cân đối thu — chi khớp US-14 (có test đối chiếu).
* Lọc theo loại, phân trang, xuất xlsx/csv/pdf.
* Phân quyền theo vai trò, cách ly dòng họ, không migration.

### Giới hạn đã biết

| Giới hạn | Lý do / hướng xử lý |
| :--- | :--- |
| Báo cáo theo **một sự kiện** mỗi lần gọi | Chứng từ luôn thuộc một sự kiện; muốn tổng hợp nhiều sự kiện thì gọi lặp hoặc thêm tham số `from`/`to` |
| `summary` **không** đổi theo `voucherType` | Cố ý: lọc "chỉ xem phiếu chi" không được làm sai cân đối thu chi |
| Chưa có cột **số dư từng phiếu** (đã tạm ứng bao nhiêu, còn lại bao nhiêu) | Đã có `amount` + `status`; nếu cần đối chiếu từng phiếu thì bổ sung `settledAmount`/`remainingAmount` |
| Không bao gồm **phiếu chi quỹ chung** (`common_fund_disbursements`) | Ngoài phạm vi "chứng từ sự kiện"; nếu cần thì thêm nhánh UNION thứ tư |
| Tệp xuất giới hạn 10 000 dòng (`MAX_PAGE_SIZE`) | Bảng kê một sự kiện thường vài chục chứng từ; ngưỡng này chỉ để chặn dữ liệu bất thường |

### Bước tiếp theo

1. Thêm **số dư từng phiếu tạm ứng** (`advance - actual` + trạng thái hoàn ứng) vào dòng bảng kê.
2. Bổ sung **phiếu chi quỹ chung** và **phiếu thu ngoài sự kiện** nếu ban quản trị cần một sổ chứng từ hợp nhất.
3. Đối chiếu **ngân sách dự toán vs thực chi** theo công việc ngay trên màn hình này (đã có dữ liệu ở US-52).
4. Thêm **bộ lọc khoảng ngày** cho bảng kê dài.