# Đặc Tả Kỹ Thuật & Hướng Dẫn Vận Hành US-69: API Đóng Góp Theo Nhánh — Số Liệu Từng Chi Và Nhánh Con, So Sánh Giữa Các Chi Họ

> **Trạng thái:** ✅ Đã hoàn thành (Backend — JSON)
> **Bounded Context sở hữu:** `com.familyfund.contribution` (đọc `genealogy::api`, `event::api`, `core`)
> **Migration:** **không có** — báo cáo đọc dữ liệu US-09/US-10/US-11 đã có
> **Endpoint:** `GET /api/v1/reports/branch-contributions` (alias `GET /api/reports/branch-contributions`)
> **Xuất tệp:** `GET /api/v1/reports/branch-contributions/export?format=xlsx|csv|pdf` (nút **"Xuất PDF/Excel"** trên `BaoCaoDongGopTheoNhanhUI`)
> **Số test tự động của tính năng:** **30 unit + 16 integration**

---

## 1. Tổng Quan Nghiệp Vụ (User Story & Acceptance Criteria)

### Mô tả User Story

Là **trưởng tộc**, tôi muốn **so sánh mức đóng góp giữa các chi họ** trong một lần xem: mỗi chi hiển thị **đóng góp của chính chi đó** và **tổng đã cộng dồn toàn bộ nhánh con bên dưới**, kèm thứ hạng và tỷ trọng để biết chi nào đang đóng góp nhiều nhất.

Yêu cầu gốc: *"API GET /api/reports/branch-contributions gọi hàm `TinhTongDongGop()` lấy số liệu từng nhánh và các nhánh con, so sánh mức đóng góp giữa các chi họ."*

Hàm `TinhTongDongGop()` đó **đã tồn tại** từ US-11 dưới dạng `tinhTongDongGopDeQuy(branchId, maSuKien, year)` (cộng dồn đệ quy trên cây `family_branches`). US-69 không viết lại thuật toán, mà gọi đúng phép tính đó **cho mọi nhánh** rồi xếp hạng — và có một test hợp đồng chứng minh hai endpoint trả cùng một con số trên cùng một chi (`matchesRecursiveTotalOfUs11`).

### Tiêu chí chấp nhận (Acceptance Criteria - AC)

| Mã | Tiêu chí | Cách kiểm chứng |
| :--- | :--- | :--- |
| **AC-01** | `GET /api/v1/reports/branch-contributions` trả **số liệu từng nhánh** của dòng họ hiện hành, gồm cả nhánh không có đóng góp (hiển thị 0). | `returnsReport`, `includesEmptyBranch`, `listsBranchWithoutContributions` |
| **AC-02** | Mỗi nhánh có **đóng góp trực tiếp** (`direct*`) và **tổng cộng dồn nhánh con** (`descendants*`), tách riêng **tiền mặt** và **hiện vật quy đổi**. | `rollsUpDescendantBranches`, `splitsCashAndInKind` |
| **AC-03** | `recursiveTotalAmount = directTotalAmount + descendantsTotalAmount` và **bằng đúng** `tinhTongDongGopDeQuy` (US-11) của cùng nhánh. | `matchesRecursiveTotalOfUs11` |
| **AC-04** | Cộng dồn đúng **mọi cấp** (test dùng cây 3 cấp T1 → T2 → T3 + nhánh gốc thứ hai), không chỉ một cấp con. | `rollsUpTheClanTree` |
| **AC-05** | **So sánh được giữa các chi**: `rank` theo tổng đệ quy (đồng hạng giữ cùng số) và `sharePercent` trên tổng phạm vi, 2 chữ số thập phân. | `ranksAndComputesShare`, `tiesShareRank` |
| **AC-06** | `summary` có tổng phạm vi (`clanCashAmount`, `clanInKindAmount`, `clanTotalAmount`), `branchCount`, `contributingBranchCount`, `averagePerBranch`, nhánh dẫn đầu (`topBranchId/Name/Amount`). | `returnsReport`, `rollsUpTheClanTree` |
| **AC-07** | Danh sách **phẳng** nhưng đủ `parentBranchId`, `depth`, `leaf`, `childBranchCount` để client dựng lại cây; sắp xếp theo tổng đệ quy giảm dần. | `exposesHierarchyFields`, `ranksAndComputesShare` |
| **AC-08** | Lọc theo `eventId` (hoặc alias `maSuKien`) và `year` (1900..2100, tính theo UTC như US-11); bộ lọc được **echo lại** kèm `eventName`. | `filtersByEvent`, `filtersByYear`, `acceptsMaSuKienAlias` |
| **AC-09** | `branchId` giới hạn báo cáo trong **cây nhánh** đó (nhánh + toàn bộ nhánh con); tổng và tỷ trọng tính lại theo phạm vi mới. | `scopesToBranchSubtree` |
| **AC-10** | Thiếu dữ liệu thì trả báo cáo rỗng (không null, không chia cho 0): dòng họ chưa có nhánh, hoặc cả dòng họ chưa đóng góp. | `handlesClanWithoutBranches`, `handlesZeroClanTotal` |
| **AC-11** | **Cách ly dòng họ**: đóng góp của dòng họ khác không lọt vào bất kỳ dòng nào; `eventId` của dòng họ khác → **404**. | `rejectsForeignEvent`, seed `CTB_69_FOREIGN` 99.000.000 |
| **AC-12** | **Trưởng chi** chỉ thấy chi mình và các nhánh con (`filters.scopedToOwner = true`), tổng tính trên phạm vi của họ; yêu cầu chi khác → **403**. | `branchHeadSeesOwnSubtreeOnly`, `branchHeadSeesOwnSubtree`, `branchHeadCannotReportForeignBranch` |
| **AC-13** | Chỉ `CLAN_HEAD`, `BRANCH_HEAD`, `ADMIN`: thành viên thường **403**, ẩn danh **401**; tài khoản chưa liên kết hồ sơ **403**. | `rejectsPlainMember`, `rejectsAnonymous`, `callerWithoutMemberProfileIsDenied` |
| **AC-14** | Tham số sai → **400** nêu tên tham số (`year=abc`, `year=1800`); `branchId`/`eventId` không tồn tại → **404**. | `rejectsMalformedYear`, `validatesYear`, `rejectsUnknownBranch` |
| **AC-15** | Không thêm bảng/cột: báo cáo read-only trên schema hiện có; không N+1 (1 truy vấn gom + 1 cây nhánh + 1 truy vấn đếm thành viên). | `git diff` (không migration), `ArchitectureTest` |
| **AC-16** | **Xuất tệp** `GET /api/v1/reports/branch-contributions/export?format=xlsx\|csv\|pdf`: tệp chứa **toàn bộ** phạm vi báo cáo (tiêu đề, bộ lọc, bảng từng chi với trực tiếp/nhánh con/tổng đệ quy/tiền mặt/hiện vật/tỷ trọng/hạng và dòng tổng); render từ đúng response của bản JSON nên hai bản không thể lệch số. Cùng phân quyền với bản JSON (MEMBER 403, Trưởng chi chỉ tải được phạm vi của mình). | `exportsTheSameReport`, `exportReflectsScope`, `exportsBranchReportAsExcel`, `exportsBranchReportAsPdf`, `exportGuardsAccessAndScope` |

---

## 2. Thiết Kế Kiến Trúc & Ranh Giới Bounded Context

### Vì sao đặt ở `contribution`, path `/reports`

* Tiền đóng góp và **ghi công từng thành viên** (`contribution_member_details`) thuộc module `contribution` → module sở hữu báo cáo là `contribution`.
* `/api/v1/reports/branch-contributions` (alias `/api/reports/...`) đặt cạnh `contributions-list` (US-68) vì đây là **báo cáo**, không phải tài nguyên nhánh. Endpoint chi tiết một nhánh vẫn ở `/api/v1/contributions/branches/{branchId}/recursive-summary` (US-11) — US-69 **không** thay thế nó mà bổ sung góc nhìn so sánh toàn dòng họ.
* Không sửa `BranchContributionService` của US-11: báo cáo mới **gọi lại đúng phép tính** qua dữ liệu và đường đi riêng, và có test đối chiếu hai kết quả.

### Ba nguồn dữ liệu, tất cả qua `api` hoặc bảng của chính module

| Nhu cầu | Nguồn | Vì sao |
| :--- | :--- | :--- |
| Cây nhánh (tên, cha, đời, số thành viên) | **mới** `GenealogyQueryService#findBranchForest(clanId)` | Báo cáo cần cả **rừng nhánh** của dòng họ, không phải một cây con; `findBranchSubtree` chỉ trả một gốc |
| Đóng góp trực tiếp theo nhánh | **mới** `ContributionMemberDetailRepository#aggregateDirectContributionsByClan` | Bản `…ByBranchSubtree` phải chạy N lần cho N nhánh; bản clan-wide chạy **một lần** và bỏ neo `rootBranchId` |
| Sự kiện lọc + tên sự kiện | `EventQueryService#findEventSummary` (đã có) | Kiểm tra sự kiện thuộc dòng họ (404 nếu không) và echo `eventName` |

### Danh Mục File Mã Nguồn

| Tầng | File | Vai trò |
| :--- | :--- | :--- |
| API (genealogy) | `genealogy/api/GenealogyQueryService.java` | **+** `findBranchForest(String clanId)` |
| Impl | `genealogy/internal/service/GenealogyQueryServiceImpl.java` | Cài `findBranchForest` từ `findAllByClanIdWithRepresentative` + ghép cây trong bộ nhớ (nhánh mồ côi thành gốc riêng, không bị bỏ) |
| Internal | `contribution/internal/repository/ContributionMemberDetailRepository.java` | **+** `aggregateDirectContributionsByClan(clanId, eventId, year)` (native, cùng nguồn với US-11) |
| Internal | `contribution/internal/service/BranchContributionsReportService.java` | Hợp đồng báo cáo |
| Internal | `contribution/internal/service/BranchContributionsReportServiceImpl.java` | Cộng dồn hậu duyệt, xếp hạng, tỷ trọng, phân quyền theo chi |
| Internal | `contribution/internal/controller/BranchContributionsReportController.java` | `GET /branch-contributions` (2 mapping `/api/v1/reports`, `/api/reports`) |
| Internal | `contribution/internal/dto/response/BranchContributionsReportResponse.java` | Body: `generatedAt`, `filters`, `summary`, `branches` |
| Internal | `contribution/internal/dto/response/BranchContributionReportRow.java` | Một dòng so sánh của một nhánh |
| Internal | `contribution/internal/dto/response/BranchContributionsReportSummary.java` | Tổng phạm vi + nhánh dẫn đầu |
| Core (dùng chung) | `core/export/TabularReportExporter.java` + `ReportDocument`/`ReportSection`/`ReportColumn`/`ReportCell` | Render `.xlsx` (POI), `.csv` (UTF-8 BOM), `.pdf` (OpenPDF) cho mọi báo cáo dạng bảng — dùng lại ở US-14 |

---

## 3. Thiết Kế Dữ Liệu (không migration)

### Nguồn của từng cột

| Cột response | Nguồn | Ghi chú |
| :--- | :--- | :--- |
| `branchId`, `branchName`, `parentBranchId`, `generationLevel`, `directMemberCount` | `family_branches` + `members` qua `GenealogyQueryService#findBranchForest` | 1 lần/request |
| `directCashAmount`, `directInKindAmount`, `directTotalAmount` | `contribution_member_details.recorded_amount` + `contributions.contribution_type` | tiền **ghi công** cho thành viên thuộc nhánh |
| `directContributingMemberCount`, `directContributionCount` | `COUNT(DISTINCT member_id)`, `COUNT(DISTINCT contribution_id)` | đếm trực tiếp, không cộng dồn (một phiếu có thể ghi công nhiều nhánh) |
| `descendants*`, `recursive*` | tính trong bộ nhớ khi duyệt cây | = `tinhTongDongGopDeQuy` của nhánh |
| `sharePercent`, `rank` | tính trên tổng **phạm vi báo cáo** | phạm vi = dòng họ / cây nhánh / phạm vi Trưởng chi |

### Truy vấn clan-wide

```sql
SELECT mb.branch_id,
       SUM(cmd.recorded_amount),
       SUM(CASE WHEN c.contribution_type = 'Cash'   THEN cmd.recorded_amount ELSE 0 END),
       SUM(CASE WHEN c.contribution_type = 'InKind' THEN cmd.recorded_amount ELSE 0 END),
       COUNT(DISTINCT cmd.member_id), COUNT(DISTINCT cmd.contribution_id)
FROM contribution_member_details cmd
JOIN contributions c ON c.contribution_id = cmd.contribution_id
JOIN events e        ON e.event_id = c.event_id
JOIN members mb      ON mb.member_id = cmd.member_id
LEFT JOIN in_kind_contributions ikc ON ikc.contribution_id = c.contribution_id
WHERE e.clan_id = :clanId
  AND (:eventId IS NULL OR c.event_id = :eventId)
  AND (:year    IS NULL OR EXTRACT(YEAR FROM c.contribution_date AT TIME ZONE 'UTC') = :year)
  AND (c.contribution_type <> 'InKind' OR ikc.processing_status IS NULL OR ikc.processing_status <> 'Returned')
GROUP BY mb.branch_id
```

Cùng quy tắc với US-11: hiện vật **đã trả lại** (`Returned`) không được tính; năm tính theo **UTC** cho khớp endpoint cũ.

---

## 4. Luồng Nghiệp Vụ Chi Tiết

### 4.1. Sơ đồ tuần tự

```mermaid
sequenceDiagram
    autonumber
    participant C as Client (trưởng tộc / trưởng chi)
    participant Ctl as BranchContributionsReportController
    participant Svc as BranchContributionsReportServiceImpl
    participant Ev as EventQueryService
    participant Gen as GenealogyQueryService
    participant Repo as ContributionMemberDetailRepository

    C->>Ctl: GET /api/v1/reports/branch-contributions?eventId=&year=&branchId=
    Ctl->>Ctl: parseYear (400 nếu không phải số)
    Ctl->>Svc: getBranchContributions(eventId, year, branchId)
    Svc->>Ev: findEventSummary(eventId)  (404 nếu không thuộc dòng họ)
    Svc->>Gen: findBranchForest(clanId)
    Gen-->>Svc: cây nhánh (tên, cha, đời, số thành viên)
    Svc->>Svc: kiểm tra branchId tồn tại (404)
    alt người gọi là Trưởng chi
        Svc->>Gen: getBranchIdsManagedByMember + findMemberSummary
        Note over Svc: phạm vi = các chi mình quản lý + nhánh con
    end
    Svc->>Repo: aggregateDirectContributionsByClan(clanId, eventId, year)
    Repo-->>Svc: đóng góp trực tiếp theo nhánh
    Svc->>Svc: cộng dồn hậu duyệt + xếp hạng + tỷ trọng
    Svc-->>Ctl: branches[] + summary + filters
    Ctl-->>C: 200 ApiResponse<BranchContributionsReportResponse>
```

### 4.2. Quy tắc tính toán

| Khái niệm | Công thức |
| :--- | :--- |
| Đóng góp trực tiếp của nhánh | `Σ contribution_member_details.recorded_amount` của thành viên **thuộc đúng nhánh đó** |
| Tổng đệ quy của nhánh | `direct + Σ (tổng đệ quy của từng nhánh con)` — hậu duyệt, có `visited` chống chu trình |
| Tổng phạm vi | `Σ` tổng đệ quy của các **gốc trong phạm vi** (không cộng trùng: con đã nằm trong cha) |
| `sharePercent` | `recursiveTotalAmount / tổng phạm vi × 100`, làm tròn HALF_UP 2 chữ số; tổng phạm vi = 0 → 0 |
| `rank` | Sắp giảm dần theo `recursiveTotalAmount`; **bằng nhau thì cùng hạng** (1, 2, 2, 4) |
| `depth` | Khoảng cách tới gốc **của phạm vi đang xem** (khi `branchId` được truyền, nhánh đó là depth 0) |

### 4.3. Quy tắc phân quyền & phạm vi

| Người gọi | Phạm vi | `scopedToOwner` |
| :--- | :--- | :--- |
| `ROLE_CLAN_HEAD`, `ROLE_ADMIN` | Toàn dòng họ | `false` |
| `ROLE_BRANCH_HEAD` | Các chi mình là `representative_id` (và chi của chính mình) **+ toàn bộ nhánh con** | `true` |
| `ROLE_BRANCH_HEAD` + `branchId` ngoài phạm vi | — | **403** |
| `ROLE_MEMBER` | — | **403** (`@PreAuthorize`; dùng US-49 cho báo cáo cá nhân) |
| Tài khoản chưa liên kết hồ sơ | — | **403** |

---

## 5. Kiểm Thử & Vận Hành

### 5.1. Ma trận HTTP

| # | Request | Quyền | Kỳ vọng |
| :--- | :--- | :--- | :--- |
| 1 | `GET /api/v1/reports/branch-contributions` | CLAN_HEAD | **200** đủ 4 nhánh + summary |
| 2 | `?eventId=EVT_1` | CLAN_HEAD | **200**, chỉ đóng góp của sự kiện đó, echo `eventName` |
| 3 | `?maSuKien=EVT_1` | CLAN_HEAD | **200** (alias cũ) |
| 4 | `?year=2026` | CLAN_HEAD | **200**, chỉ đóng góp năm 2026 (UTC) |
| 5 | `?year=2025` | CLAN_HEAD | **200**, chỉ đóng góp năm 2025 |
| 6 | `?year=abc` | CLAN_HEAD | **400** `Tham số 'year' phải là số nguyên` |
| 7 | `?year=1800` | CLAN_HEAD | **400** `1900..2100` |
| 8 | `?branchId=BR_T2` | CLAN_HEAD | **200**, chỉ BR_T2 + BR_T3; tổng tính lại |
| 9 | `?branchId=BR_NOPE` | CLAN_HEAD | **404** |
| 10 | `?eventId=<sự kiện dòng họ khác>` | CLAN_HEAD | **404** |
| 11 | bất kỳ | BRANCH_HEAD | **200**, chỉ cây của mình, `scopedToOwner=true` |
| 12 | `?branchId=<chi khác>` | BRANCH_HEAD | **403** |
| 13 | bất kỳ | MEMBER | **403** |
| 14 | không token | — | **401** |
| 15 | `POST` cùng path | — | **405** |
| 16 | `GET …/export` (không `format`) | CLAN_HEAD | **200** `.xlsx`, `Content-Disposition: attachment` |
| 17 | `GET …/export?format=pdf` | CLAN_HEAD | **200** `application/pdf` |
| 18 | `GET …/export?format=csv` | BRANCH_HEAD | **200**, chỉ chứa các chi thuộc phạm vi của họ |
| 19 | `GET …/export` | MEMBER | **403** |

### 5.2. cURL mẫu

```bash
BASE=http://localhost:8080/api/v1
TOKEN=$(curl -s -X POST "$BASE/auth/login" -H 'Content-Type: application/json' \
  -d '{"loginIdentifier":"0901234567","password":"<mat-khau>"}' \
  | python -c 'import sys,json;print(json.load(sys.stdin)["data"]["accessToken"])')

# So sánh toàn dòng họ (mọi sự kiện, mọi năm)
curl -s "$BASE/reports/branch-contributions" -H "Authorization: Bearer $TOKEN"

# Một sự kiện, một năm
curl -s "$BASE/reports/branch-contributions?eventId=EVT_GIO_TO_2026&year=2026" -H "Authorization: Bearer $TOKEN"

# Chỉ trong cây nhánh "Chi Hai"
curl -s "$BASE/reports/branch-contributions?branchId=BR_CHI_2" -H "Authorization: Bearer $TOKEN"

# Tải báo cáo — nút "Xuất PDF/Excel"
curl -s -OJ "$BASE/reports/branch-contributions/export?format=xlsx" -H "Authorization: Bearer $TOKEN"
curl -s -OJ "$BASE/reports/branch-contributions/export?format=pdf&year=2026" -H "Authorization: Bearer $TOKEN"
```

> Endpoint chỉ đọc — chạy cURL trên DB dev dùng chung là an toàn.

### 5.3. Mẫu phản hồi (rút gọn)

```json
{
  "success": true,
  "data": {
    "generatedAt": "2026-03-12T03:00:00Z",
    "filters": { "eventId": null, "eventName": null, "year": null, "branchId": null, "scopedToOwner": false },
    "summary": {
      "branchCount": 4, "contributingBranchCount": 3,
      "clanCashAmount": 4200000, "clanInKindAmount": 3000000, "clanTotalAmount": 7200000,
      "averagePerBranch": 1800000,
      "topBranchId": "BR_T1", "topBranchName": "Chi Trưởng", "topBranchAmount": 6000000
    },
    "branches": [
      {
        "branchId": "BR_T1", "branchName": "Chi Trưởng", "parentBranchId": null,
        "generationLevel": 1, "depth": 0, "leaf": false, "childBranchCount": 1,
        "directMemberCount": 4, "directContributingMemberCount": 1, "directContributionCount": 1,
        "directCashAmount": 1000000, "directInKindAmount": 0, "directTotalAmount": 1000000,
        "descendantsCashAmount": 2000000, "descendantsInKindAmount": 3000000, "descendantsTotalAmount": 5000000,
        "recursiveCashAmount": 3000000, "recursiveInKindAmount": 3000000, "recursiveTotalAmount": 6000000,
        "sharePercent": 83.33, "rank": 1
      }
    ]
  }
}
```

### 5.4. Chạy test trong repo này (CI-01)

```bash
# DB-free (unit + MockMvc) — chạy được mọi lúc
./gradlew.bat test -PciSuite=unit --no-daemon

# Cần CSDL thật (Docker phải đang chạy)
python -B scripts/test-db.py run --suite integration
```

### 5.5. Kiểm thử tự động của tính năng

| Lớp test | Tag | Số test | Nội dung |
| :--- | :--- | :---: | :--- |
| `BranchContributionsReportServiceImplTest` | `unit` | 19 | Cộng dồn 3 cấp đúng số tuyệt đối, tách tiền mặt/hiện vật, share & rank (kể cả đồng hạng), depth/parent, filter event/year (400/404), phạm vi `branchId`, phân quyền Trưởng chi (3 test), dòng họ không có nhánh, tổng = 0, tham số rỗng, **xuất tệp: dựng document từ đúng response + phạm vi Trưởng chi trong header tệp** |
| `BranchContributionsReportControllerTest` | `unit` | 11 | Hợp đồng JSON (rows/summary/filters), alias `maSuKien` và ưu tiên `eventId`, forward `year`/`branchId`, 400 year sai, 404, 400 từ service, 405, **header tệp xuất + forward filter/format + 400 year ở nhánh export** |
| `BranchContributionsReportIntegrationTest` | `integration` | 16 | PostgreSQL thật + Security + TenantFilter: cây 3 cấp + nhánh gốc thứ hai, **đối chiếu với `tinhTongDongGopDeQuy` (US-11)**, tách tiền/hiện vật, nhánh rỗng, lọc event/year/`branchId`, 404 event & branch, 400 year, Trưởng chi chỉ thấy cây của mình + 403, MEMBER 403, anonymous 401, **xuất xlsx/pdf/csv thật + 403 + phạm vi Trưởng chi trong tệp** |
| `TabularReportExporterTest` (core, dùng chung) | `unit` | 9 | Render cả 3 định dạng: xlsx mở lại bằng POI (tiêu đề/khối/header/số tiền dạng số/dòng tổng), csv BOM + định dạng tiền & %, pdf `%PDF`…`%%EOF`, format mặc định/không phân biệt hoa thường, 400 format lạ, tài liệu rỗng, ô null |
| **Tổng** | | **55** | |

> **Trạng thái kiểm chứng:** 30 unit test của tính năng **xanh** (unit suite tổng **1265 test / 0 failure / 215 class**); 16 integration test **xanh** trong integration suite **227 test / 0 failure** chạy trên PostgreSQL 16 dựng một lần qua launcher CI-01 (container + network đã dọn sau run).

---

## 6. Phạm Vi, Giới Hạn & Các Bước Tiếp Theo

### Trong phạm vi US-69

* `GET /api/v1/reports/branch-contributions` (+ alias `/api/reports/...`), JSON.
* Số liệu **từng nhánh và các nhánh con** (mọi cấp), tách tiền mặt/hiện vật, cộng dồn khớp US-11.
* **So sánh giữa các chi**: xếp hạng + tỷ trọng + nhánh dẫn đầu + trung bình mỗi chi.
* Phân quyền theo chi, cách ly dòng họ, không migration, không N+1.

### Giới hạn đã biết

| Giới hạn | Lý do / hướng xử lý |
| :--- | :--- |
| Tệp xuất không phân trang nhưng **cũng không có giới hạn dòng** | Báo cáo theo nhánh chỉ có số dòng bằng số nhánh của dòng họ (hàng chục), nên không cần cắt; nếu một dòng họ có hàng nghìn nhánh thì cần thêm ngưỡng như báo cáo đóng góp (10 000) |
| Số liệu theo **ghi công** (`contribution_member_details`) | Cùng nguồn với US-11 nên hai API khớp nhau; nếu một phiếu chưa phân bổ cho thành viên nào thì không xuất hiện — đúng quy ước hiện có của hệ thống |
| `directContributionCount` không cộng dồn | Một phiếu có thể ghi công cho nhiều nhánh; cộng dồn sẽ đếm trùng nên chỉ trả số đếm trực tiếp |
| Chưa so sánh **theo kỳ** (quý/năm trước) | Hiện lọc được theo `year`; so sánh nhiều kỳ cần thêm tham số `compareYear` |
| Chưa có bình quân trên đầu người | `directMemberCount` đã có, client tự chia; nếu cần chỉ số chuẩn hoá thì thêm `averagePerMember` |
| `rank` là hạng trong **phạm vi đang xem** | Với Trưởng chi, hạng chỉ có nghĩa trong cây của họ (cố ý, tránh lộ thứ hạng toàn dòng họ) |

### Bước tiếp theo đề xuất

2. **So sánh nhiều kỳ**: `compareYear` hoặc `from/to` để thấy chi nào tăng/giảm.
3. **Chỉ số chuẩn hoá**: đóng góp bình quân/đầu người, để chi nhỏ không bị thiệt khi so sánh tổng.
4. **Biểu đồ**: endpoint trả sẵn `depth` + `parentBranchId` nên frontend vẽ được cả bảng xếp hạng và cây.