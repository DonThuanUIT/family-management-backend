# Đặc Tả Kỹ Thuật & Hướng Dẫn Vận Hành US-68: API Kết Xuất Danh Sách Đóng Góp (Tiền Mặt, Hiện Vật & Tổng Tiền)

> **Trạng thái:** ✅ Đã hoàn thành (Backend — JSON + Excel/CSV/PDF), **đã xác minh trên CSDL thật** (integration suite 208/208)
> **Bounded Context sở hữu:** `com.familyfund.contribution` (đọc `genealogy::api`, `event::api`, `core`)
> **Migration:** **không có** — báo cáo chỉ đọc dữ liệu US-09/US-10 đã có
> **Endpoint:** `GET /api/v1/reports/contributions-list` (alias `GET /api/reports/contributions-list`)
> **Xuất tệp:** `GET /api/v1/reports/contributions-list/export?format=xlsx|csv|pdf` (Excel · CSV · PDF)
> **Số test tự động của tính năng:** **50 unit + 20 integration** (xem §5.5)

---

## 1. Tổng Quan Nghiệp Vụ (User Story & Acceptance Criteria)

### Mô tả User Story

Là **trưởng tộc / trưởng chi**, tôi muốn **kết xuất một bảng danh sách đóng góp** của dòng họ để đối chiếu sổ quỹ và công khai minh bạch: mỗi dòng cho biết **ai dâng cúng (họ tên)**, **bao nhiêu tiền mặt**, **hiện vật gồm gì (số lượng, đơn vị tính, giá trị quy đổi), tình trạng hiện vật ra sao**, và **tổng tiền** của dòng; kèm **tổng hợp toàn bộ** cho báo cáo.

Trước US-68, dữ liệu này đã tồn tại nhưng rải ở ba bảng (`contributions`, `cash_contributions`, `in_kind_contributions`) và chỉ xem được từng phiếu một hoặc từ lịch sử cá nhân (US-49) — không có bảng tổng hợp cho người quản lý quỹ.

### Tiêu chí chấp nhận (Acceptance Criteria - AC)

| Mã | Tiêu chí | Cách kiểm chứng |
| :--- | :--- | :--- |
| **AC-01** | `GET /api/v1/reports/contributions-list` trả **danh sách đóng góp** của dòng họ hiện hành, mới nhất trước. | `ContributionsReportControllerTest`, `ContributionsReportIntegrationTest` |
| **AC-02** | Mỗi dòng có **họ tên người dâng cúng** (`memberFullName`), `memberId`, chi/nhánh của người đó. | `mapsCashRow`, `mapsInKindRow` |
| **AC-03** | Dòng **tiền mặt**: `cashAmount`, `paymentMethod`, `receiptNumber`. | `mapsCashRow` |
| **AC-04** | Dòng **hiện vật**: `itemName`, `quantity`, `unit`, `estimatedValue`, `convertedMonetaryValue`, `conversionMethod`, **`inKindStatus`**. | `mapsInKindRow` |
| **AC-05** | Mỗi dòng có **tổng tiền** `totalMonetaryValue` (giá trị ghi sổ của phiếu, đúng cho cả hai loại). | `mapsCashRow`, `mapsInKindRow` |
| **AC-06** | Có **tổng hợp** trên **toàn bộ tập đã lọc** (không chỉ trang hiện tại): `cashTotal`, `inKindTotal`, `grandTotal`, số lượng theo loại. | `summarizesTotals`, `paginatesWhileTotalsStayGlobal` |
| **AC-07** | Lọc được theo `eventId`, `from`/`to` (ngày, tính cả hai đầu, giờ Việt Nam), `type` (`Cash`/`InKind`), `branchId`; bộ lọc được **echo lại** trong response. | `filtersBy*`, `echoesFilters` |
| **AC-08** | Phân trang `page`/`size` (mặc định 20, **chặn 200**), có `totalElements`/`totalPages`. | `returnsPaginationMetadata`, `list_GuardsPagination` |
| **AC-09** | **Cách ly dòng họ**: chỉ đóng góp thuộc sự kiện của dòng họ hiện hành xuất hiện (cả trong rows lẫn totals); `eventId` của dòng họ khác → **404**. | `scopesByTenantEvents`, `isolatesTenant`, `rejectsForeignEvent` |
| **AC-10** | **Trưởng chi chỉ thấy đóng góp của chi mình quản lý**; lọc sang chi khác → **403**. Trưởng tộc/Admin thấy toàn dòng họ. | `branchHeadScopesToManagedBranches`, `branchHeadCannotReadForeignBranch`, `branchHeadSeesOwnBranchOnly` |
| **AC-11** | Không có N+1: mỗi trang chỉ tốn số truy vấn cố định (page + 2 batch con + batch tên thành viên + batch tên sự kiện + danh sách chi). | `descendant...`/`maps*` (mock kiểm chứng lời gọi batch) |
| **AC-12** | Chỉ `CLAN_HEAD`, `BRANCH_HEAD`, `ADMIN` gọi được; thành viên thường **403**, ẩn danh **401**. | `rejectsAnonymous`, `rejectsPlainMember` |
| **AC-13** | Tham số sai định dạng ngày (`from`, `to`) hoặc `type` lạ → **400** kèm thông điệp nêu tên tham số. | `list_RejectsMalformedFrom`, `summarize/exists…`, `rejectsUnknownType` |
| **AC-14** | Không thêm bảng/cột mới: báo cáo là read-only trên schema hiện có. | `git diff` (không có file migration), `ArchitectureTest` |
| **AC-15** | **Xuất tệp**: `GET …/contributions-list/export?format=xlsx\|csv\|pdf` trả tệp đính kèm (`Content-Disposition: attachment`) chứa **toàn bộ** tập đã lọc (không phải một trang), có tiêu đề, bộ lọc đang áp dụng, dòng tiêu đề cột, từng phiếu và dòng tổng cộng. | `ContributionsReportExportServiceTest`, `exportsExcelFile`, `exportsPdfFile`, `exportsCsvFile` |
| **AC-16** | Xuất tệp dùng **cùng** phân quyền và cách ly dòng họ với bản JSON: `MEMBER` → 403, dòng họ khác không lọt vào tệp; `format` lạ → 400; quá 10 000 phiếu → 400 yêu cầu lọc hẹp hơn (không cắt bớt âm thầm). | `exportGuardsAccessAndFormat`, `exportRespectsTenantIsolation`, `exportRejectsOversizedReport` |

---

## 2. Thiết Kế Kiến Trúc & Ranh Giới Bounded Context

### Vì sao đặt ở `contribution` và path `/reports`

* Dữ liệu nguồn 100% thuộc `contribution` (`contributions` + hai bảng con) → module sở hữu là `contribution`.
* Đường dẫn `/api/v1/reports/contributions-list` (kèm alias `/api/reports/...`, cùng kiểu với báo cáo US-14) vì đây là **báo cáo**, không phải một tài nguyên đóng góp; nhờ vậy không đụng vào `ContributionsController` hiện có.
* Controller **không** trả `Page<T>` thô mà trả một body báo cáo có `filters` + `summary` + `rows` + `page`: đây là ấn phẩm in/xuất, cần đủ ngữ cảnh trong một response.

### Hai lời gọi cross-module cần thiết (đều qua `api`)

| Nhu cầu | Vì sao không tự làm | Giải pháp |
| :--- | :--- | :--- |
| Lọc theo dòng họ | `contributions` chỉ có `event_id`, không có `clan_id`; join thẳng bảng `events` sẽ rò rỉ `event.internal` | Thêm `EventQueryService#findEventIdsByClan(clanId)` |
| Tên người dâng cúng | `members` thuộc `genealogy`; tra từng người sẽ N+1 | Thêm `GenealogyQueryService#findMemberSummaries(Collection)` (batch) |

Tên chi/nhánh dùng `findAllBranchesByClanId` (đã có), tên sự kiện dùng `findEventNamesByIds` (đã có từ US-62).

### Danh Mục File Mã Nguồn

| Tầng | File | Vai trò |
| :--- | :--- | :--- |
| API (event) | `event/api/EventQueryService.java` | **+** `findEventIdsByClan(String)` |
| API (genealogy) | `genealogy/api/GenealogyQueryService.java` | **+** `findMemberSummaries(Collection<String>)` |
| Internal | `contribution/internal/controller/ContributionsReportController.java` | Endpoint `GET /contributions-list` (2 mapping: `/api/v1/reports`, `/api/reports`) |
| Internal | `contribution/internal/service/ContributionsReportService.java` | Hợp đồng đọc báo cáo |
| Internal | `contribution/internal/service/ContributionsReportServiceImpl.java` | Chuẩn hoá filter, phân quyền theo chi, query + batch + tổng hợp |
| Internal | `contribution/internal/dto/response/ContributionsReportResponse.java` | Body: `generatedAt`, `filters`, `summary`, `rows`, `page` |
| Internal | `contribution/internal/dto/response/ContributionReportRow.java` | Một dòng báo cáo (cột tiền + cột hiện vật) |
| Internal | `contribution/internal/dto/response/ContributionsReportSummary.java` | `cashTotal` / `inKindTotal` / `grandTotal` + đếm |
| Internal | `contribution/internal/service/ContributionsReportExportService.java` | Render `.xlsx` (Apache POI), `.csv` (commons-csv, UTF-8 BOM) và `.pdf` (OpenPDF, khổ A4 ngang) dùng chung một bộ cột |
| Internal | `contribution/internal/dto/response/ContributionsReportExportFile.java` | `content` + `filename` + `contentType` để controller gắn header |
| Internal | `contribution/internal/repository/ContributionRepository.java` | **+** `searchForReport(...)` (page) và `summarizeForReport(...)` (GROUP BY type) |
| Impl | `event/internal/service/EventQueryServiceImpl.java` | Cài `findEventIdsByClan` |
| Impl | `genealogy/internal/service/GenealogyQueryServiceImpl.java` | Cài `findMemberSummaries` |

---

## 3. Thiết Kế Dữ Liệu (không migration)

### Nguồn dữ liệu của từng cột báo cáo

| Cột response | Nguồn | Ghi chú |
| :--- | :--- | :--- |
| `contributionId`, `contributionDate`, `eventId`, `contributionType`, `totalMonetaryValue` | `contributions` | bảng cha, mọi dòng đều có |
| `cashAmount`, `paymentMethod`, `receiptNumber` | `cash_contributions` (join theo `contribution_id`) | chỉ dòng `Cash` |
| `itemName`, `quantity`, `unit`, `estimatedValue`, `convertedMonetaryValue`, `conversionMethod`, `inKindStatus` | `in_kind_contributions` | chỉ dòng `InKind` |
| `memberFullName`, `branchId` | `members` (qua `genealogy::api`) | batch 1 lần/trang |
| `branchName` | `family_branches` (qua `findAllBranchesByClanId`) | 1 lần/request |
| `eventName` | `events` (qua `findEventNamesByIds`) | batch 1 lần/trang |

Giá trị enum lấy nguyên văn từ CHECK constraint của CSDL (không đổi tên):

* `contributions.contribution_type IN ('Cash','InKind')`
* `cash_contributions.payment_method IN ('Cash','BankTransfer')`
* `in_kind_contributions.conversion_method IN ('BtcBenchmark','Invoice','Agreement')`
* `in_kind_contributions.processing_status IN ('Pending','Consumed','Returned','AddedToCommonAssets')`

### Hai truy vấn của báo cáo

```sql
-- 1) Trang dữ liệu (JPQL, ORDER BY trong query)
SELECT c FROM Contribution c
WHERE c.eventId IN :eventIds
  AND (:type IS NULL OR c.contributionType = :type)
  AND (:fromInstant IS NULL OR c.contributionDate >= :fromInstant)
  AND (:toInstant IS NULL OR c.contributionDate < :toInstant)
  AND (:filterMembers = false OR c.payerMemberId IN :memberIds)
ORDER BY c.contributionDate DESC, c.contributionId DESC

-- 2) Tổng hợp trên toàn bộ tập đã lọc
SELECT c.contributionType, COUNT(c), COALESCE(SUM(c.totalMonetaryValue), 0)
FROM Contribution c
WHERE <cùng điều kiện>
GROUP BY c.contributionType
```

**Vì sao có `filterMembers` + id sentinel:** JPQL không có cách "bỏ qua" một mệnh đề `IN`; khi không lọc theo chi, caller truyền `__ALL__` và `filterMembers = false`. Đây là chỗ dễ sai nhất nên có test riêng (`unfilteredReportBindsSentinel`).

**Vì sao totals không join bảng con:** `contributions.total_monetary_value` đã là giá trị tiền của **cả hai** loại (được ghi lúc tạo phiếu, US-09/US-10), nên tổng chỉ cần một bảng — nhanh và không thể lệch do join nhân bản dòng.

---

## 4. Luồng Nghiệp Vụ Chi Tiết

### 4.1. Sơ đồ tuần tự

```mermaid
sequenceDiagram
    autonumber
    participant C as Client (trưởng tộc/chi)
    participant Ctl as ContributionsReportController
    participant Svc as ContributionsReportServiceImpl
    participant Sec as CurrentUserProvider
    participant Ev as EventQueryService
    participant Gen as GenealogyQueryService
    participant Repo as ContributionRepository

    C->>Ctl: GET /api/v1/reports/contributions-list?from=&to=&type=&branchId=
    Ctl->>Ctl: parseDate(from/to), page/size (cap 200)
    Ctl->>Svc: getContributionsList(...)
    Svc->>Svc: validate from <= to, parse type
    Svc->>Ev: findEventIdsByClan(clanId)  (hoặc findEventSummary(eventId) nếu có filter)
    Svc->>Sec: hasAuthority(CLAN_HEAD/ADMIN)? currentMemberId()
    alt không phải trưởng tộc
        Svc->>Gen: getBranchIdsManagedByMember + findMemberSummary + getMemberIdsByBranch
        Note over Svc: chỉ thấy thành viên các chi mình quản lý
    end
    Svc->>Repo: searchForReport(eventIds, type, from, to, filterMembers, memberIds, page)
    Repo-->>Svc: Page<Contribution>
    Svc->>Repo: summarizeForReport(cùng filter)
    Repo-->>Svc: [type, count, sum]
    Svc->>Gen: findMemberSummaries(memberIds) + findAllBranchesByClanId
    Svc->>Ev: findEventNamesByIds(eventIds)
    Svc-->>Ctl: rows + summary + page + filters
    Ctl-->>C: 200 ApiResponse<ContributionsReportResponse>
```

### 4.2. Quy tắc phân quyền & hiển thị

| Người gọi | Phạm vi thấy được | Ghi chú |
| :--- | :--- | :--- |
| `ROLE_CLAN_HEAD`, `ROLE_ADMIN` | Toàn dòng họ | `visibilityScope = null` |
| `ROLE_BRANCH_HEAD` | Chỉ thành viên thuộc (các) chi họ làm `representative_id`, cộng chi của chính họ | `visibilityScope = hợp các member của chi đó` |
| `ROLE_BRANCH_HEAD` + `branchId` của chi khác | — | **403** (`AccessDeniedException`) |
| `ROLE_MEMBER` | — | **403** ở `@PreAuthorize` (dùng `my-history` US-49) |
| Tài khoản chưa liên kết hồ sơ thành viên | — | **403** (không xác định được chi) |

### 4.3. Ý nghĩa "tình trạng hiện vật"

`inKindStatus` = `in_kind_contributions.processing_status`:

| Giá trị | Nghĩa nghiệp vụ |
| :--- | :--- |
| `Pending` | Đã nhận, chưa xử lý (mặc định khi tạo) |
| `Consumed` | Đã dùng cho sự kiện (mâm cỗ, lễ vật) |
| `Returned` | Đã trả lại người dâng cúng |
| `AddedToCommonAssets` | Nhập vào tài sản chung của dòng họ (`clan_assets`) |

Trong tệp **PDF** (bản in cho người đọc), các giá trị này được dịch sang nhãn tiếng Việt — *Chờ xử lý / Đã dùng / Đã trả lại / Nhập tài sản chung* — vì 15 cột trên khổ A4 ngang không đủ chỗ cho `AddedToCommonAssets`; tệp **Excel/CSV** giữ nguyên giá trị máy đọc để còn đối chiếu với CSDL.

Tình trạng **vật lý** của tài sản sau khi nhập kho (`clan_assets.current_condition`, US-52) là khái niệm khác và không nằm trong endpoint này.

---

## 5. Kiểm Thử & Vận Hành

### 5.1. Ma trận HTTP

| # | Request | Quyền | Kỳ vọng |
| :--- | :--- | :--- | :--- |
| 1 | `GET /api/v1/reports/contributions-list` | CLAN_HEAD | **200** rows + summary + page |
| 2 | `?type=Cash` | CLAN_HEAD | **200**, chỉ dòng tiền mặt; totals theo filter |
| 3 | `?type=InKind` | CLAN_HEAD | **200**, chỉ dòng hiện vật |
| 4 | `?eventId=EVT_1` | CLAN_HEAD | **200**; `filters.eventId` echo lại |
| 5 | `?eventId=<sự kiện dòng họ khác>` | CLAN_HEAD | **404** |
| 6 | `?from=2026-03-11&to=2026-03-12` | CLAN_HEAD | **200**, chỉ đóng góp trong khoảng |
| 7 | `?from=2026-12-31&to=2026-01-01` | CLAN_HEAD | **400** `'from' phải nhỏ hơn hoặc bằng 'to'` |
| 8 | `?from=01-01-2026` | CLAN_HEAD | **400** `Tham số 'from' phải có định dạng yyyy-MM-dd` |
| 9 | `?type=Barter` | CLAN_HEAD | **400** `Chỉ chấp nhận: Cash, InKind` |
| 10 | `?size=5000&page=-3` | CLAN_HEAD | **200**, `size=200`, `page=0` |
| 11 | `?branchId=<chi mình quản lý>` | BRANCH_HEAD | **200**, chỉ member của chi đó |
| 12 | `?branchId=<chi khác>` | BRANCH_HEAD | **403** |
| 13 | bất kỳ | MEMBER | **403** |
| 14 | không token | — | **401** |
| 15 | `POST` cùng path | — | **405** |
| 16 | `GET …/export` (không `format`) | CLAN_HEAD | **200** `.xlsx`, `Content-Disposition: attachment` |
| 17 | `GET …/export?format=csv` | CLAN_HEAD | **200** `text/csv; charset=UTF-8`, có BOM UTF-8 |
| 18 | `GET …/export?format=pdf` | CLAN_HEAD | **200** `application/pdf` (A4 ngang) |
| 19 | `GET …/export?format=docx` | CLAN_HEAD | **400** `Chỉ chấp nhận: xlsx, csv, pdf` |
| 20 | `GET …/export` | MEMBER | **403** |
| 21 | `GET …/export?eventId=<dòng họ khác>` | CLAN_HEAD | **404** |

### 5.2. cURL mẫu

```bash
BASE=http://localhost:8080/api/v1
TOKEN=$(curl -s -X POST "$BASE/auth/login" -H 'Content-Type: application/json' \
  -d '{"loginIdentifier":"0901234567","password":"<mat-khau>"}' \
  | python -c 'import sys,json;print(json.load(sys.stdin)["data"]["accessToken"])')

# Báo cáo đầy đủ (mặc định 20 dòng/trang)
curl -s "$BASE/reports/contributions-list" -H "Authorization: Bearer $TOKEN"

# Lọc theo sự kiện + loại + khoảng ngày, in 100 dòng
curl -s "$BASE/reports/contributions-list?eventId=EVT_GIO_TO_2026&type=InKind&from=2026-01-01&to=2026-12-31&size=100" \
  -H "Authorization: Bearer $TOKEN"

# Chỉ chi mình quản lý
curl -s "$BASE/reports/contributions-list?branchId=BR_CHI_1" -H "Authorization: Bearer $TOKEN"

# Xuất tệp (mặc định .xlsx) — ĐÂY là nút "Xuất Excel / PDF" trên UI
curl -s -OJ "$BASE/reports/contributions-list/export?format=xlsx" -H "Authorization: Bearer $TOKEN"
curl -s -OJ "$BASE/reports/contributions-list/export?format=pdf&eventId=EVT_GIO_TO_2026" -H "Authorization: Bearer $TOKEN"
curl -s "$BASE/reports/contributions-list/export?format=csv&from=2026-01-01&to=2026-12-31"   -H "Authorization: Bearer $TOKEN" -o bao-cao-dong-gop.csv
```

> **Lưu ý:** endpoint này chỉ đọc, không ghi gì vào CSDL, nên chạy cURL trên DB dev dùng chung là an toàn.

### 5.3. Log kỳ vọng

Không có log riêng (read-only); lỗi 4xx đi qua `GlobalExceptionHandler` với `message` nêu rõ tham số.

### 5.4. Chạy test trong repo này (CI-01)

Repo đã bật cổng chất lượng **CI-01**: test cần CSDL **bắt buộc** chạy qua launcher dựng PostgreSQL dùng một lần trong Docker.

```bash
# DB-free (unit + MockMvc) — chạy được mọi lúc
./gradlew.bat test -PciSuite=unit --no-daemon

# Cần CSDL thật (Docker phải đang chạy)
python -B scripts/test-db.py run --suite integration
```

Unit test có `@Tag("unit")`, integration có `@Tag("integration")` — thiếu tag thì suite sẽ cố chạy và guard CI-01 chặn context.

### 5.5. Kiểm thử tự động của tính năng

| Lớp test | Tag | Số test | Nội dung |
| :--- | :--- | :---: | :--- |
| `ContributionsReportServiceImplTest` | `unit` | 28 | Map cột tiền/hiện vật, fallback tên, tổng hợp, 5 filter, 400/404, phân quyền theo chi (4 test), sentinel, metadata, **xuất tệp: gom toàn bộ tập, phân trang 500, chặn >10 000, validate format trước khi query** |
| `ContributionsReportControllerTest` | `unit` | 13 | Hợp đồng JSON (rows/summary/page), pass-through filter, cap size/normalize page, 400 ngày & type, 404, alias path, 405, **header tệp xuất + format pass-through + 400 format/ngày** |
| `ContributionsReportExportServiceTest` | `unit` | 9 | Render thật: `.xlsx` mở lại bằng POI (tiêu đề, header, 2 dòng, dòng tổng), `.csv` có BOM + đủ cột, `.pdf` bắt đầu `%PDF` và kết thúc `%%EOF`, format mặc định/không phân biệt hoa thường, 400 cho 4 format lạ, báo cáo rỗng vẫn ra tệp hợp lệ |
| `ContributionsReportIntegrationTest` | `integration` | 20 | Spring Security + `TenantFilter` + JPA + Flyway thật: rows & totals, cách ly dòng họ, filter theo event/type/ngày/chi, 404/400/401/403, phân trang, quyền trưởng chi, **xuất xlsx/pdf/csv thật + 403/400** |
| **Tổng** | | **70** | |

> **Trạng thái kiểm chứng:** 50 unit test (28 + 13 + 9) **xanh** trong unit suite **1220 test / 0 failure / 211 class**; 20 integration test của lớp này **xanh** trong integration suite **208 test / 0 failure / 30 class** chạy trên PostgreSQL 16 dựng một lần qua `python -B scripts/test-db.py run --suite integration` (CI-01/CI-02: manifest verified, container + network đã dọn sau run).
>
> **Hai lỗi thật do integration suite bắt được** (unit test không thể thấy):
> 1. **PostgreSQL không suy ra được kiểu của tham số NULL**: `(:fromInstant IS NULL OR c.contributionDate >= :fromInstant)` → `could not determine data type of parameter $4` (HTTP 500). Đã đổi sang cờ boolean `:filterType` cho `type` và **luôn truyền instant thật** (`Instant.EPOCH` / `9999-12-31T23:59:59Z`) cho khoảng ngày.
> 2. **`@CreationTimestamp` ghi đè `contribution_date` khi seed**: entity set `Instant` trong builder nhưng Hibernate tự sinh thời điểm insert, nên test lọc theo khoảng ngày 03/2026 không thấy dòng nào. Integration test giờ `UPDATE` lại `contribution_date` bằng native query sau khi seed (kèm `flush`/`clear`).

---

## 6. Phạm Vi, Giới Hạn & Các Bước Tiếp Theo

### Trong phạm vi US-68

* `GET /api/v1/reports/contributions-list` (+ alias `/api/reports/...`), JSON, phân trang, 4 bộ lọc.
* Đủ cột theo yêu cầu: họ tên người dâng cúng, tiền mặt, hiện vật (số lượng, ĐVT, giá trị quy đổi), tình trạng hiện vật, tổng tiền theo dòng và tổng hợp.
* Phân quyền theo chi cho `BRANCH_HEAD`; cách ly dòng họ tuyệt đối.
* Không migration, không N+1.

### Giới hạn đã biết

| Giới hạn | Lý do / hướng xử lý |
| :--- | :--- |
| Xuất tệp giới hạn **10 000 phiếu/lần** | Bảo vệ bộ nhớ và thời gian render; vượt ngưỡng trả 400 kèm hướng dẫn lọc theo sự kiện/khoảng ngày/chi thay vì cắt bớt âm thầm. File lớn hơn cần luồng streaming (SXSSF) |
| PDF dùng font hệ thống (Arial/DejaVu) | Giống `ReceiptPdfService` (US-49): font được dò trong `C:\Windows\Fonts` rồi `/usr/share/fonts`; môi trường không có cả hai sẽ rơi về Helvetica (mất dấu tiếng Việt) — container hiện có DejaVu |
| Chưa lọc theo **tên người dâng cúng** (`keyword`) | Cần thêm API tìm member theo tên (unaccent) bên `genealogy::api`; hiện đã lọc theo chi/sự kiện/thời gian |
| `size` tối đa 200, chưa có "xuất tất cả" | Tránh response khổng lồ; khi cần in toàn bộ, thêm luồng export streaming |
| Trưởng chi chỉ thấy chi mình; **không** thấy tổng toàn dòng họ | Cố ý: tránh lộ số liệu quỹ của chi khác |
| Chưa tính phần **phân bổ công đức** (`contribution_member_details`) | Báo cáo theo **phiếu** (ai dâng cúng), không theo người được ghi công; US-49 đã xử lý phần "công đức của tôi" |
| Không gộp đóng góp theo hộ gia đình | Mỗi phiếu là một dòng; gộp theo hộ cần thêm khái niệm household |

### Bước tiếp theo đề xuất

1. ~~Xuất Excel/CSV~~ → **đã làm** ở AC-15 (`format=xlsx|csv|pdf`); bước tiếp theo là streaming cho báo cáo >10 000 dòng.
2. **Lọc theo tên** người dâng cúng + tìm kiếm không dấu.
3. **Cột "công đức"**: join `contribution_member_details` để hiện phần được ghi công cho từng thành viên.
4. **Tổng hợp theo chi** (`groupBy=branch`) cho báo cáo cấp dòng họ.
