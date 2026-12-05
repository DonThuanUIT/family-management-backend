# Đặc Tả Kỹ Thuật & Hướng Dẫn Vận Hành US-71: API Dòng Tiền Quỹ Theo Năm — Sức Khỏe Tài Chính Dòng Họ

> **Trạng thái:** ✅ Đã hoàn thành (Backend — JSON + xuất tệp)
> **Bounded Context sở hữu:** `com.familyfund.finance` (đọc Sổ cái bất biến `immutable_ledgers`)
> **Migration:** **không có** — báo cáo chỉ đọc sổ cái đã có
> **Endpoint:**
> `GET /api/v1/reports/annual-fund-flow?fromYear=&toYear=` (alias `GET /api/reports/annual-fund-flow`)
> `GET /api/v1/reports/annual-fund-flow/export?format=xlsx|csv|pdf`
> **Số test tự động:** **16 unit + 7 integration**

---

## 1. Tổng Quan Nghiệp Vụ

### Mô tả User Story

Là **trưởng tộc**, tôi muốn nhìn **sức khỏe tài chính của dòng họ qua nhiều năm**: mỗi năm quỹ nhận bao nhiêu (**tổng thu quỹ**), chi bao nhiêu cho **việc lớn**, phần **thặng dư sự kiện được kết chuyển** vào quỹ là bao nhiêu, và **số dư cuối kỳ** của năm đó — tất cả **khớp với sổ cái**, kèm biểu đồ đường biến động số dư Quỹ chung để thấy xu hướng.

Yêu cầu gốc: *"API GET /api/reports/annual-fund-flow tổng hợp số liệu Sổ cái theo năm: tổng thu quỹ, tổng chi việc lớn, thặng dư sự kiện kết chuyển, số dư cuối kỳ từng năm."*

Yêu cầu frontend (màn hình **Báo cáo Sức khỏe Tài chính Dòng họ**): *"bảng cân đối tài chính nhiều năm, biểu đồ đường biến động số dư Quỹ chung theo thời gian, khớp với sổ cái."*

### Tiêu chí chấp nhận (Acceptance Criteria)

| Mã | Tiêu chí | Cách kiểm chứng |
| :--- | :--- | :--- |
| **AC-01** | `GET /api/v1/reports/annual-fund-flow` trả **một dòng cho mỗi năm tài chính**, tăng dần, trong khoảng `fromYear..toYear`. | `returnsYearlyBalanceSheet`, `returnsReport` |
| **AC-02** | Mỗi năm có **tổng thu quỹ** (`totalIncome`), **tổng chi** (`totalExpense`) và **chi việc lớn** (`commonFundExpense` = các bút toán `CommonFundDisbursement`). | `returnsYearlyBalanceSheet` |
| **AC-03** | **Thặng dư sự kiện kết chuyển** (`eventSurplusTotal`) = tổng các bút toán `SurplusTransfer` của năm, **giữ dấu** (âm = thâm hụt) kèm `eventCount` số sự kiện. | `returnsYearlyBalanceSheet` |
| **AC-04** | **Số dư cuối kỳ** của năm = `running_balance` của bút toán **mới nhất** trong năm (không phải tổng suy diễn), và **số dư đầu kỳ** = số dư cuối kỳ của năm liền trước. | `chainsOpeningBalances`, `matchesLedgerRunningBalance` |
| **AC-05** | Chọn `fromYear` giữa chuỗi vẫn trả **đúng số dư đầu kỳ** của năm đó (không reset về 0). | `keepsOpeningBalanceWhenFiltering`, `filtersByYearRange` |
| **AC-06** | Mỗi năm có cờ `consistent` = (`đầu kỳ + thu - chi == cuối kỳ`); sai lệch **được báo**, không bị che. | `flagsInconsistentYear` |
| **AC-07** | **Biểu đồ đường**: `balanceTrend` trả chuỗi tháng (`YYYY-MM`) với thu/chi trong tháng và số dư cuối tháng; điểm cuối kỳ của năm trùng `closingBalance` của năm. | `exposesMonthlyTrend`, `returnsBalanceTrend` |
| **AC-08** | `summary` tổng hợp cả khoảng: số năm, số dư đầu kỳ của năm đầu, tổng thu/chi, tổng thặng dư, tổng chi việc lớn, số dư cuối kỳ của năm cuối, `consistent` toàn khoảng. | `summarizesRange` |
| **AC-09** | Năm tính theo **giờ Việt Nam** (`Asia/Ho_Chi_Minh`), không theo UTC — giao dịch 23:30 ngày 31/12 giờ VN thuộc đúng năm đó. | truy vấn `AT TIME ZONE`, `returnsYearlyBalanceSheet` |
| **AC-10** | `fromYear <= toYear`, mỗi năm trong 1900..2100; sai ⇒ **400** nêu tên tham số. | `rejectsInvertedRange`, `validatesYearBounds`, `validatesYears` |
| **AC-11** | Sổ cái rỗng ⇒ báo cáo rỗng nhưng đúng cấu trúc (không null, `consistent = true`). | `handlesEmptyLedger` |
| **AC-12** | Chỉ `CLAN_HEAD` và `ADMIN` (quỹ chung toàn dòng họ); `BRANCH_HEAD`/`MEMBER` **403**, ẩn danh **401**. | `guardsAccess` |
| **AC-13** | **Xuất tệp** `…/export?format=xlsx|csv|pdf`: khối bảng cân đối nhiều năm + dòng tổng và khối chuỗi tháng. | `exportsReport`, `exportsFile`, `exportsReport` (IT) |
| **AC-14** | Không thêm bảng/cột; **hai** truy vấn native (theo năm, theo tháng), không N+1; không phụ thuộc vòng module. | `git diff`, `ArchitectureTest` |

---

## 2. Thiết Kế Kiến Trúc

### Vì sao đặt ở `finance`

Toàn bộ số liệu nằm trong `immutable_ledgers` — bảng do module `finance` sở hữu. Báo cáo không cần dữ liệu của module khác, nên nó ở lại `finance` và chỉ đọc bảng của chính mình: không thêm phụ thuộc, `ArchitectureTest` không đổi.

### Quy ước dấu trong sổ cái (do các service ghi sổ quy định)

| Loại bút toán | Ý nghĩa | Dấu |
| :--- | :--- | :--- |
| `SurplusTransfer` | Kết chuyển thặng dư (âm nếu thặng dư âm/thâm hụt) của một sự kiện | theo giá trị |
| `CommonFundDisbursement` | Chi từ quỹ chung cho việc lớn | **âm** |
| `AdjustmentTransaction` | Bút toán bù trừ sau kiểm toán | theo hướng điều chỉnh |
| `OpeningBalanceCarryForward` | Khoá số dư đầu kỳ năm mới | `0` (chỉ mang `running_balance`) |

Vì vậy: `totalIncome` = tổng các bút toán dương; `totalExpense` = tổng trị tuyệt đối các bút toán âm; `commonFundExpense` = trị tuyệt đối tổng `CommonFundDisbursement`.

### Danh Mục File

| Tầng | File | Vai trò |
| :--- | :--- | :--- |
| Repository | `finance/internal/repository/AnnualFundFlowReportRepository.java` | `aggregateByYear`, `findClosingBalancesByYear`, `findMonthlyBalances` (native) |
| Service | `finance/internal/service/AnnualFundFlowReportService.java` / `…Impl.java` | Ghép số dư đầu/cuối kỳ, tổng hợp khoảng năm, cờ `consistent`, dựng tài liệu xuất tệp |
| Controller | `finance/internal/controller/AnnualFundFlowReportController.java` | `GET /api/v1/reports/annual-fund-flow` + `/export` (alias `/api/reports/...`) |
| DTO | `AnnualFundFlowYear.java` | Một năm của bảng cân đối |
| DTO | `MonthlyFundBalancePoint.java` | Một điểm trên biểu đồ đường |
| DTO | `AnnualFundFlowReportResponse.java` | Body: `filters`, `summary`, `years`, `balanceTrend` |
| Core (dùng chung) | `core/export/TabularReportExporter` | Render xlsx/csv/pdf |

---

## 3. Truy Vấn & Công Thức

### Theo năm

```sql
SELECT EXTRACT(YEAR FROM created_at AT TIME ZONE 'Asia/Ho_Chi_Minh')::int AS year,
       SUM(CASE WHEN amount > 0 THEN amount ELSE 0 END)                      AS totalIncome,
       SUM(CASE WHEN amount < 0 THEN -amount ELSE 0 END)                     AS totalExpense,
       SUM(CASE WHEN transaction_type='SurplusTransfer' THEN amount ELSE 0 END)        AS eventSurplusTotal,
       SUM(CASE WHEN transaction_type='CommonFundDisbursement' THEN -amount ELSE 0 END) AS commonFundExpense,
       SUM(CASE WHEN transaction_type='AdjustmentTransaction' THEN amount ELSE 0 END)   AS adjustmentTotal,
       COUNT(*), COUNT(DISTINCT CASE WHEN transaction_type='SurplusTransfer' THEN event_id END),
       BOOL_OR(transaction_type='OpeningBalanceCarryForward')                 AS sealed
FROM immutable_ledgers WHERE clan_id = :clanId
GROUP BY EXTRACT(YEAR FROM created_at AT TIME ZONE 'Asia/Ho_Chi_Minh')
```

### Số dư cuối kỳ từng năm (bút toán mới nhất của năm)

```sql
SELECT DISTINCT ON (EXTRACT(YEAR FROM created_at AT TIME ZONE 'Asia/Ho_Chi_Minh'))
       EXTRACT(YEAR ...)::int AS year, running_balance AS closingBalance
FROM immutable_ledgers WHERE clan_id = :clanId
ORDER BY EXTRACT(YEAR ...), created_at DESC, transaction_id DESC
```

### Chuỗi tháng (biểu đồ đường)

`WITH monthly AS (SUM theo tháng), closing AS (DISTINCT ON tháng → running_balance)` rồi JOIN theo tháng.

### Kiểm tra khớp sổ cái

```
consistent(năm) = (openingBalance + totalIncome - totalExpense == closingBalance)
openingBalance(năm đầu) = 0; openingBalance(năm n) = closingBalance(năm n-1)
```

`closingBalance` lấy từ `running_balance` của bút toán cuối năm — chính là con số đã được bảo vệ bằng chuỗi băm SHA-256 (NFR-01), nên báo cáo "khớp với sổ cái" theo cả nghĩa số học và nghĩa kiểm toán.

---

## 4. Luồng Nghiệp Vụ

```mermaid
sequenceDiagram
    autonumber
    participant C as Client (trưởng tộc/admin)
    participant Ctl as AnnualFundFlowReportController
    participant Svc as AnnualFundFlowReportServiceImpl
    participant Repo as AnnualFundFlowReportRepository

    C->>Ctl: GET /api/v1/reports/annual-fund-flow?fromYear=&toYear=
    Ctl->>Ctl: parseYear (400 nếu không phải số)
    Ctl->>Svc: getAnnualFundFlow(from, to)
    Svc->>Svc: validate 1900..2100, from <= to
    Svc->>Repo: aggregateByYear(clanId)
    Svc->>Repo: findClosingBalancesByYear(clanId)
    Svc->>Repo: findMonthlyBalances(clanId)
    Svc->>Svc: ghép đầu kỳ ← cuối kỳ năm trước, lọc khoảng, tính summary + consistent
    Svc-->>Ctl: years + balanceTrend + summary
    Ctl-->>C: 200 ApiResponse
```

### Phân quyền

| Người gọi | Kết quả |
| :--- | :--- |
| `ROLE_CLAN_HEAD`, `ROLE_ADMIN` | 200 |
| `ROLE_BRANCH_HEAD`, `ROLE_MEMBER` | 403 (quỹ chung toàn dòng họ; Trưởng chi không quản lý quỹ này) |
| Không token | 401 |

---

## 5. Kiểm Thử & Vận Hành

### 5.1. Ma trận HTTP

| # | Request | Quyền | Kỳ vọng |
| :--- | :--- | :--- | :--- |
| 1 | `GET …/annual-fund-flow` | CLAN_HEAD | **200** bảng nhiều năm + trend + summary |
| 2 | `?fromYear=2026` | CLAN_HEAD | **200**, 1 năm, đầu kỳ = cuối kỳ 2025 |
| 3 | `?fromYear=2025&toYear=2026` | CLAN_HEAD | **200**, 2 năm |
| 4 | `?fromYear=2026&toYear=2025` | CLAN_HEAD | **400** `'fromYear' phải nhỏ hơn hoặc bằng 'toYear'` |
| 5 | `?fromYear=1800` | CLAN_HEAD | **400** `1900..2100` |
| 6 | `?fromYear=abc` | CLAN_HEAD | **400** `Tham số 'fromYear' phải là số nguyên` |
| 7 | bất kỳ | BRANCH_HEAD | **403** |
| 8 | bất kỳ | MEMBER | **403** |
| 9 | không token | — | **401** |
| 10 | `GET …/annual-fund-flow/export` | CLAN_HEAD | **200** `.xlsx` đính kèm |
| 11 | `…/export?format=pdf` | CLAN_HEAD | **200** `application/pdf` |
| 12 | `POST` cùng path | — | **405** |

### 5.2. cURL

```bash
BASE=http://localhost:8080/api/v1
TOKEN=$(curl -s -X POST "$BASE/auth/login" -H 'Content-Type: application/json' \
  -d '{"loginIdentifier":"0901234567","password":"<mat-khau>"}' \
  | python -c 'import sys,json;print(json.load(sys.stdin)["data"]["accessToken"])')

curl -s "$BASE/reports/annual-fund-flow" -H "Authorization: Bearer $TOKEN"
curl -s "$BASE/reports/annual-fund-flow?fromYear=2025&toYear=2026" -H "Authorization: Bearer $TOKEN"
curl -s -OJ "$BASE/reports/annual-fund-flow/export?format=pdf" -H "Authorization: Bearer $TOKEN"
```

### 5.3. Mẫu phản hồi (rút gọn)

```json
{
  "success": true,
  "data": {
    "generatedAt": "2026-12-05T03:00:00Z",
    "filters": { "fromYear": null, "toYear": null },
    "summary": {
      "yearCount": 2, "openingBalance": 0, "totalIncome": 9000000, "totalExpense": 4000000,
      "eventSurplusTotal": 9000000, "commonFundExpense": 3500000, "closingBalance": 5000000, "consistent": true
    },
    "years": [
      {
        "year": 2025, "openingBalance": 0, "eventSurplusTotal": 5000000, "adjustmentTotal": 0,
        "commonFundExpense": 2000000, "totalIncome": 5000000, "totalExpense": 2000000,
        "closingBalance": 3000000, "eventCount": 1, "entryCount": 3, "sealed": false, "consistent": true
      },
      {
        "year": 2026, "openingBalance": 3000000, "eventSurplusTotal": 4000000, "adjustmentTotal": -500000,
        "commonFundExpense": 1500000, "totalIncome": 4000000, "totalExpense": 2000000,
        "closingBalance": 5000000, "eventCount": 1, "entryCount": 4, "sealed": true, "consistent": true
      }
    ],
    "balanceTrend": [
      { "period": "2025-06", "year": 2025, "month": 6, "income": 5000000, "expense": 0, "closingBalance": 5000000 }
    ]
  }
}
```

### 5.4. Kiểm thử tự động của tính năng

| Lớp test | Tag | Số test | Nội dung |
| :--- | :--- | :---: | :--- |
| `AnnualFundFlowReportServiceImplTest` | `unit` | 10 | Ghép đầu kỳ từ năm trước, lọc `fromYear` giữ đúng đầu kỳ, summary khoảng, cờ `consistent` khi sổ lệch, chuỗi tháng + lọc theo năm, 400 đảo khoảng/năm ngoài biên, sổ rỗng, dựng tài liệu xuất tệp |
| `AnnualFundFlowReportControllerTest` | `unit` | 6 | Hợp đồng JSON, forward năm, 400 năm sai, 400 đảo khoảng, header tệp, 405 |
| `AnnualFundFlowReportIntegrationTest` | `integration` | 7 | PostgreSQL thật + trigger V34: 6 bút toán qua 2 năm (surplus, chi việc lớn, khoá đầu kỳ, bù trừ), số dư đầu/cuối kỳ, **đối chiếu `closingBalance` với `running_balance` trong sổ**, chuỗi tháng dừng đúng số dư hiện tại, lọc năm, 400/401/403, xuất xlsx + pdf |
| **Tổng** | | **23** | |

> **Trạng thái kiểm chứng:** 16 unit test **xanh** (unit suite tổng **1300 test / 0 failure / 219 class**); 7 integration test **xanh** trong integration suite **243 test / 0 failure** chạy trên PostgreSQL 16 dựng một lần qua launcher CI-01 (container + network đã dọn), gồm phép đối chiếu `closingBalance` với `running_balance` trong sổ cái.

### 5.5. Chạy test

```bash
./gradlew.bat test -PciSuite=unit --no-daemon
python -B scripts/test-db.py run --suite integration
```

---

## 6. Phạm Vi, Giới hạn & Bước Tiếp Theo

### Trong phạm vi

* Bảng cân đối nhiều năm đúng yêu cầu: tổng thu quỹ, tổng chi việc lớn, thặng dư sự kiện kết chuyển, số dư cuối kỳ.
* Chuỗi tháng cho biểu đồ đường số dư Quỹ chung.
* Khớp sổ cái: số dư cuối kỳ = `running_balance`; cờ `consistent` tự kiểm tra từng năm.
* Lọc khoảng năm, xuất xlsx/csv/pdf, không migration, hai truy vấn.

### Giới hạn đã biết

| Giới hạn | Lý do / hướng xử lý |
| :--- | :--- |
| Chuỗi tháng **chỉ có tháng phát sinh bút toán** | Tháng trống không được nội suy; client vẽ đường nối hai điểm liền kề hoặc tự bổ sung tháng trống nếu muốn đường phẳng |
| Báo cáo theo **quỹ chung**, không tách theo chi | Sổ cái là quỹ toàn dòng họ; số liệu theo chi nằm ở báo cáo đóng góp theo nhánh (US-69) |
| "Chi việc lớn" = các bút toán `CommonFundDisbursement` | Đúng định nghĩa quỹ chung (US-60); chi trong sự kiện đã nằm ở thặng dư kết chuyển, không tính trùng |
| Chưa có **so sánh cùng kỳ năm trước** (% tăng trưởng) | Client tự tính từ `years[]`; có thể thêm `growthPercent` nếu cần |
| Năm theo giờ VN, không có tham số timezone | Nhất quán với toàn bộ báo cáo khác của dòng họ |

### Bước tiếp theo

1. **Chỉ số tăng trưởng**: % thay đổi thu/chi/số dư so với năm trước.
2. **Dự phóng**: trung bình 3 năm gần nhất để gợi ý mức chi việc lớn năm tới.
3. **Đối chiếu kiểm toán**: liên kết `sealed` với bản ghi `ledger_annual_audits` (US-63) để mở chi tiết từng lần khoá sổ.
4. **Biểu đồ cột thu/chi theo tháng** trên cùng dữ liệu `balanceTrend` (đã có `income`/`expense` từng tháng).