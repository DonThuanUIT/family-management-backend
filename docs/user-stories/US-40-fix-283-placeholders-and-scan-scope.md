# Sửa Lỗi P0 #283: Nhắc Giỗ Bỏ Sót Tổ Tiên Placeholder & Chặn Quét Xuyên Dòng Họ

> **Loại:** Bug fix (P0 · security · event · backend · audit)
> **Ảnh hưởng:** US-40 (nhắc giỗ hằng ngày), US-48 (quét phiếu tạm ứng quá hạn), US-18 (hồ sơ placeholder)
> **Bounded Context:** `com.familyfund.event`, `com.familyfund.genealogy`, `com.familyfund.finance`
> **Migration:** **không có** — không đổi lược đồ
> **Nhánh:** `fix/US-40-death-anniversary-placeholders-and-scan-scope`
> **Số test tự động:** **20 unit test mới/sửa** — unit suite **1498/0**, integration suite **1133/0**, migration **2/2**, smoke **1/1**

---

## 1. Ba Lỗi Và Cách Sửa

### Lỗi 1 — Placeholder bị loại khỏi danh sách ứng viên ngày giỗ

`GenealogyQueryServiceImpl.isAnniversaryCandidate` lọc bỏ `is_placeholder = true`. Nhưng **mọi hồ sơ do quản lý tạo đều bắt đầu ở trạng thái placeholder** (US-18), và **tổ tiên khai thiên tạo lúc bootstrap dòng họ cũng là placeholder** (`GenealogyBootstrapServiceImpl` dòng 70). Hệ quả: phần lớn người đã khuất có ngày mất âm lịch **không bao giờ được nhắc giỗ** — đúng những người mà tính năng sinh ra để phục vụ.

Điều kiện đúng chỉ cần: **đã khuất** và **có chuỗi ngày âm lịch**. Việc hồ sơ đã được nhận (claim) hay chưa không liên quan đến việc dòng họ có nên được nhắc giỗ hay không.

### Lỗi 2 — Lịch âm: quét theo năm dương lịch làm mất tháng 11–12 âm lịch

`LunarAnniversaryResolver.resolveSolarDate` chỉ quét `01/01..31/12` của **một năm dương lịch**, và `DeathAnniversaryCalculator` thử "năm nay, nếu đã qua thì năm sau". Ngày âm lịch **không nằm gọn trong một năm dương lịch**: tháng 12 âm lịch rơi vào tháng 1–2 năm sau, tháng 1 âm lịch có thể rơi vào cuối tháng 12 năm trước. Vì vậy mọi ngày giỗ ở tháng 11–12 âm lịch **không bao giờ khớp** ở lượt quét tháng 12.

Thêm nữa, ngày giỗ **tháng nhuận** (`"15/04 Nhuận …"`) chỉ tồn tại ở những năm âm lịch có tháng nhuận đó (~3 năm một lần). Các năm còn lại trả về rỗng ⇒ gia đình mất nhắc giỗ cả năm.

**Cách sửa:**

| Thành phần | Trước | Sau |
| :--- | :--- | :--- |
| Phạm vi quét | `[01/01, 31/12]` của một năm | cửa sổ **±400 ngày** quanh ngày tham chiếu (`DEFAULT_SEARCH_DAYS`) |
| Tháng nhuận không tồn tại | trả rỗng | **fallback sang tháng thường cùng số** (tập tục giỗ vẫn cử hành) |
| API mới | — | `resolveNextOccurrence(...)` (mốc kế tiếp), `resolveOccurrencesInWindow(...)` (mọi mốc trong khoảng) |
| Giỗ ngày 30, tháng thiếu | không bao giờ khớp | làm vào **ngày cuối tháng** (29) |

400 ngày > một năm âm lịch (354–384 ngày) cộng độ lệch âm–dương, nên cửa sổ luôn chứa ít nhất một chu kỳ.

### Lỗi 2b — `covered = false` hard-code: lượt nhắc không biết sự kiện "Đám giỗ" đã tồn tại

`DeathAnniversaryIssuer` gán cứng `boolean covered = false` trước khi gọi calculator. Read-side
(`upcomingAnniversaries`) thì có gọi `AnniversaryEventMatcher`, nên hai bên nhìn thấy hai trạng thái khác nhau:
chi đã tạo sự kiện "Đám giỗ" vẫn tiếp tục bị nhắc tạo lại, và payload gợi ý vẫn được dựng dù không còn gì để tạo.

Nay issuer hỏi matcher trước khi tính (ngày giỗ lấy từ `resolveNextOccurrence`), rồi truyền `covered` vào calculator —
cùng một nguồn sự thật cho cả cron lẫn API.

### Lỗi 2c — `lunarYear` ghi bằng năm dương lịch

Bảng `death_anniversary_reminders` có khoá idempotency `(member_id, lunar_year, milestone_days)` (V24), nhưng issuer
ghi `lunarYear = anniversaryYear` (năm dương lịch). Với giỗ tháng 11–12 âm lịch, ngày giỗ rơi vào năm dương lịch sau:
khoá sẽ đổi theo năm dương lịch, nên cùng một ngày giỗ có thể bị nhắc **hai lần** (một lần theo năm âm, một lần theo
năm dương của ngày đã quy đổi). Nay `lunarYear` lấy từ converter tại đúng ngày giỗ.

### Lỗi 2d — Giỗ ngày 30 của tháng thiếu

Tháng âm lịch có 29 hoặc 30 ngày. Giỗ ghi "30" ở tháng chỉ có 29 ngày (khoảng nửa số năm) **không bao giờ khớp**.
Theo tập tục, giỗ được làm vào **ngày cuối tháng** (29). Đã bổ sung nhánh này vào resolver.

### Lỗi 3 — Hai endpoint quét chạy xuyên mọi dòng họ

`POST /api/v1/events/death-anniversaries/scan` và `POST /api/v1/advances/scan-overdue` gọi thẳng bản quét **xuyên dòng họ** (`TenantContext.clear()` + `findAll…`). Một trưởng tộc mang token của dòng họ mình có thể:

* chuyển trạng thái phiếu tạm ứng của **mọi dòng họ khác** sang `QuaHan`, và
* bắn cảnh báo tới thành viên của **mọi dòng họ khác**.

**Cách sửa:** cả hai endpoint chạy trong dòng họ của người gọi; bản xuyên dòng họ chỉ còn cho cron job.

---

## 2. Chi Tiết Kỹ Thuật

### 2.1. `LunarAnniversaryResolver`

```java
public record Occurrence(LocalDate solarDate, boolean leapMonth) {}

Optional<Occurrence> resolveNextOccurrence(LunarAnniversary a, LocalDate from, LunarCalendarPort c);
Optional<Occurrence> resolveNextOccurrence(LunarAnniversary a, LocalDate from, int searchDays, LunarCalendarPort c);
List<Occurrence>     resolveOccurrencesInWindow(LunarAnniversary a, LocalDate from, LocalDate to, LunarCalendarPort c);
```

Thứ tự giải:

1. **Khớp chính xác** (cùng ngày, tháng, cờ nhuận) — trường hợp bình thường.
2. Nếu là ngày giỗ **tháng nhuận** và năm âm lịch đó **không có** tháng nhuận ấy ⇒ lấy **tháng thường cùng số**.
3. Không có ⇒ rỗng (ví dụ ngày 30 của tháng âm lịch luôn thiếu ngày 30 trong mọi năm gần đó).

`resolveSolarDate(anniversary, year, converter)` **giữ nguyên** cho các caller cần khớp chính xác theo năm; tài liệu của nó đã ghi rõ hạn chế và trỏ sang API mới.

### 2.2. `DeathAnniversaryCalculator`

```java
// trước: for (year : {today.year, today.year+1}) { resolveSolarDate(...) }
// sau:
LunarAnniversaryResolver.Occurrence occurrence = resolver.resolveNextOccurrence(parsed, today, lunar).orElse(null);
```

### 2.3. `GenealogyQueryServiceImpl`

```java
private static boolean isAnniversaryCandidate(Member member) {
    return Member.STATUS_DECEASED.equalsIgnoreCase(member.getStatus())
            && member.getDeathDateLunar() != null
            && !member.getDeathDateLunar().isBlank();
}
```

### 2.4. `DeathAnniversaryService` — entry point theo dòng họ

```java
int scanAndSendReminders(LocalDate today);                         // cron: mọi dòng họ
int scanAndSendRemindersForClan(String clanId, LocalDate today);   // HTTP: đúng một dòng họ
```

Cả hai dùng chung `runPass(candidates, referenceDay)` nên hành vi (cô lập lỗi từng thành viên, idempotency theo mốc) giống hệt nhau; chỉ khác danh sách ứng viên.

### 2.5. Guard tenant — vì sao không phải "kiểm tra blank"

`TenantContext.getClanId()` **không bao giờ trả về rỗng**: nó fallback về `CLAN_DEFAULT`. Nếu guard chỉ kiểm tra `isBlank()`, một request thiếu `X-Clan-Id` sẽ quét **pseudo-tenant `CLAN_DEFAULT`** — đúng loại lỗi mà issue này muốn chặn. Vì vậy cả ba tầng (controller nhắc giỗ, controller phiếu tạm ứng, service) đều từ chối `CLAN_DEFAULT`:

```java
if (clanId == null || clanId.isBlank() || TenantContext.DEFAULT_CLAN_ID.equals(clanId.trim())) {
    throw new BusinessRuleException("Thiếu ngữ cảnh dòng họ (X-Clan-Id) …");
}
```

---

## 3. Ma Trận Kiểm Thử

| # | Kịch bản | Kỳ vọng | Test |
| :--- | :--- | :--- | :--- |
| 1 | Ngày giỗ tháng 12 âm lịch, tham chiếu 01/12 dương | tìm được mốc trong tháng 1–2 năm sau | `resolvesLunarMonthTwelveAcrossTheYearBoundary` |
| 2 | Mốc kế tiếp luôn ≥ ngày tham chiếu và < +400 ngày | đúng | `nextOccurrenceIsForwardLooking` |
| 3 | Tháng nhuận, năm **không** có tháng nhuận đó | fallback tháng thường, cờ `leapMonth=false` | `leapMonthFallsBackToOrdinaryMonth`, `leapMonthAnniversary` |
| 4 | Tháng nhuận, năm **có** tháng nhuận đó | chọn đúng tháng nhuận | `leapMonthPrefersTheRealLeapMonth` |
| 5 | Ngày giỗ tháng thường | không bao giờ khớp tháng nhuận | `ordinaryMonthDoesNotMatchLeapMonth` |
| 6 | Ngày 30 tháng 2 âm lịch (không tồn tại) | rỗng, không ném lỗi | `impossibleDayResolvesToEmpty` |
| 7 | Tham số null | rỗng | `nullInputsResolveToEmpty` |
| 8 | Liệt kê mốc trong khoảng 2 năm | đúng ngày/tháng, sắp xếp tăng dần | `listsOccurrencesInWindow` |
| 8b | Giỗ ngày 30, tháng âm lịch chỉ có 29 ngày | rơi vào ngày 29 (ngày cuối tháng) | `dayThirtyOfShortMonthFallsBackToTheLastDay` |
| 9 | Ứng viên ngày giỗ gồm placeholder đã khuất | **có mặt** (trước đây bị loại) | `anniversaryCandidatesIncludePlaceholders` |
| 10 | Ứng viên loại người còn sống / thiếu ngày âm | không có mặt | `anniversaryCandidatesIncludePlaceholders` |
| 11 | Quét theo dòng họ | chỉ gọi `findDeceasedMembersWithAnniversary(clan)`, **không** gọi bản `findAll…` | `scanForClanStaysInsideTheClan` |
| 12 | Quét với clanId null/blank/`CLAN_DEFAULT` | ném `BusinessRuleException`, không chạm issuer | `scanForClanRejectsMissingTenant` |
| 13 | `POST …/death-anniversaries/scan` | 200, `data.clanId`, **không** gọi bản xuyên dòng họ | `scan_ReturnsCount` |
| 14 | `POST …/death-anniversaries/scan` thiếu tenant | **400** nêu `X-Clan-Id` | `scan_RejectsMissingTenant` |
| 15 | `POST …/advances/scan-overdue` | 200, quét theo `scanAndProcessOverdueVouchersForClan` | `scanOverdueVouchers_returns200` |
| 16 | `POST …/advances/scan-overdue` thiếu tenant | **400** | `scanOverdueVouchers_requiresTenant` |
| 17 | Lượt nhắc hỏi matcher thay vì hard-code `covered = false` | matcher được gọi với clan + nhãn âm lịch | `consultsTheEventMatcher` |
| 18 | Sự kiện đã tồn tại | calculator nhận `covered = true` | `passesCoveredFlag` |
| 19 | Ghi sổ nhắc cho giỗ tháng 11–12 âm | `lunarYear` = năm âm lịch, không phải năm dương | `recordsLunarYear` |
| 20 | `scanAndProcessOverdueVouchersForClan` với clanId rỗng/`CLAN_DEFAULT` | ném lỗi, **không** rơi về bản xuyên dòng họ | `scanAndProcessOverdueVouchersForClan_rejectsMissingTenant` |

### Chạy test

```bash
./gradlew.bat test -PciSuite=unit --no-daemon
python -B scripts/test-db.py run --suite integration
python -B scripts/test-db.py run --suite migration
python -B scripts/test-db.py run --suite smoke
```

### Ghi chú môi trường (không thuộc logic của issue)

Trong lúc chạy integration suite trên máy Windows, toàn bộ 1133 test đỏ với
`FATAL: invalid value for parameter "TimeZone": "Asia/Saigon"`. Nguyên nhân: JDBC driver gửi timezone mặc định của
JVM lên kết nối, Windows trả alias cũ `Asia/Saigon`, còn tzdata trong image `pgvector/pgvector:pg16` hiện tại không
còn nhận alias đó. Đã sửa bằng `systemProperty("user.timezone", "Asia/Ho_Chi_Minh")` cho mọi task `Test` trong
`build.gradle.kts` — suite không còn phụ thuộc tz database của máy chạy. Trên CI (Ubuntu) lỗi này không xuất hiện,
nhưng ghim timezone vẫn đúng vì test phải cho cùng kết quả ở mọi máy.

---

## 4. Hợp Đồng API Thay Đổi

| Endpoint | Thay đổi |
| :--- | :--- |
| `POST /api/v1/events/death-anniversaries/scan` | Thêm `400` khi thiếu ngữ cảnh dòng họ; response có thêm `data.clanId`; phạm vi = dòng họ của người gọi |
| `POST /api/v1/advances/scan-overdue` | Thêm `400` khi thiếu ngữ cảnh dòng họ; phạm vi = dòng họ của người gọi |
| `GET /api/v1/events/death-anniversaries` | Không đổi hợp đồng, nhưng **giờ trả cả ngày giỗ của tổ tiên placeholder** — đây là thay đổi hành vi người dùng sẽ thấy |

`docker/swagger/openapi.yaml` đã cập nhật cả hai path + parameter tái sử dụng `ClanIdHeader` (Redocly lint/bundle exit 0).

---

## 5. Rủi Ro & Lưu Ý Khi Triển Khai

| Điểm | Ghi chú |
| :--- | :--- |
| **Lượt quét đầu tiên sau deploy** | Số ứng viên tăng vọt (toàn bộ tổ tiên placeholder). Cron 07:00 sẽ gửi nhắc cho các mốc 14/3 ngày đang tới hạn — đúng ý đồ, nhưng nên báo trước cho trưởng các chi. |
| **Idempotency** | Không đổi: khoá `(member_id, lunar_year, milestone_days)` vẫn chặn gửi trùng, nên chạy bù nhiều lần không sinh thông báo thừa. |
| **Ngày giỗ tháng nhuận** | Fallback sang tháng thường là tập tục phổ biến, nhưng là **quyết định nghiệp vụ**. Nếu dòng họ muốn "năm không có tháng nhuận thì bỏ qua", chỉ cần đổi một nhánh trong `resolveNextOccurrence`. |
| **`CLAN_DEFAULT`** | Bị từ chối ở các endpoint quét. Nếu môi trường dev đang dựa vào pseudo-tenant này để chạy thử, phải gửi `X-Clan-Id` thật. |
| **Cron** | Không đổi: vẫn quét xuyên dòng họ vì chạy ngoài request, không có tenant. |

---

## 6. Việc Chưa Làm (ngoài phạm vi issue)

* `AnniversaryEventMatcher` vẫn so khớp nhãn âm lịch theo **chuỗi** (`"15/02 Giáp Thìn"`), nên một sự kiện tạo cho năm khác vẫn có thể tính là "đã có sự kiện" nếu nhãn trùng. Issue không nêu; nên xem lại khi có thời gian.
* Chưa có endpoint liệt kê "ngày giỗ đang bị bỏ sót" để đối soát sau khi sửa.
* Chưa có integration test end-to-end cho lượt quét theo dòng họ trên PostgreSQL thật (unit test đã phủ logic; integration suite hiện có của US-40 vẫn xanh).