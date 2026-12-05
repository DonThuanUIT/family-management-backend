# Đặc Tả Kỹ Thuật & Hướng Dẫn Vận Hành US-74: Sao Lưu CSDL Tự Động Hằng Tuần (AES-256) & Phục Hồi Sau Thảm Họa

> **Trạng thái:** ✅ Đã hoàn thành (Backend — cron + REST + tệp mã hóa)
> **Bounded Context sở hữu:** `com.familyfund.core.backup` (hạ tầng dùng chung, cấp CSDL)
> **Migration:** `V39__add_database_backup_and_recovery_tables.sql`
> **Endpoints:**
> `GET  /api/v1/admin/backups/overview`
> `GET  /api/v1/admin/backups?page=&size=`
> `POST /api/v1/admin/backups`
> `GET  /api/v1/admin/backups/{backupId}`
> `GET  /api/v1/admin/backups/{backupId}/download`
> `POST /api/v1/admin/backups/{backupId}/restore`
> `POST /api/v1/admin/backups/restore-latest`
> `GET  /api/v1/admin/backups/{backupId}/recoveries`
> `GET  /api/v1/admin/backups/recoveries?limit=`
> (alias không tiền tố phiên bản: `/api/admin/backups/...`)

---

## 1. Tổng Quan Nghiệp Vụ

### Mô tả User Story

Mỗi tuần, hệ thống **tự động sao lưu toàn bộ CSDL**, **mã hóa AES-256** và lưu lại bản ghi có thể đối soát. Quản trị viên có màn hình **Quản trị Sao lưu & Phục hồi**: xem lịch sử các bản sao lưu, bấm **tạo sao lưu thủ công**, **tải tệp mã hóa** và bấm **phục hồi an toàn** về điểm sao lưu gần nhất — với điều kiện **không làm hỏng tính toàn vẹn chuỗi hash của Sổ cái**.

Yêu cầu gốc: *"Xây dựng kịch bản Cron Job sao lưu CSDL tự động hằng tuần (mã hóa AES-256), cơ chế phục hồi về điểm sao lưu gần nhất (Disaster Recovery) bảo đảm không làm hỏng tính toàn vẹn chuỗi hash sổ cái."*

Yêu cầu frontend: *"Giao diện Quản trị Sao lưu & Phục hồi cho Admin: xem lịch sử các bản backup, nút tạo sao lưu thủ công, tải file backup mã hóa và nút phục hồi an toàn."*

### Vì sao "phục hồi" ở đây là **phục hồi có kiểm chứng**, không phải xóa-và-nạp-lại

Đây là quyết định thiết kế quan trọng nhất của tính năng, và nó xuất phát từ chính lược đồ CSDL:

1. `immutable_ledgers` chặn **UPDATE / DELETE / TRUNCATE** bằng trigger (V34), nên không tồn tại câu lệnh hợp lệ nào để "nạp đè" Sổ cái.
2. `immutable_ledgers` tham chiếu `events`, `ledger_adjustment_requests`, `common_fund_disbursement_requests` với **`ON DELETE RESTRICT`** (cũng V34), nên `TRUNCATE events` sẽ bị Postgres từ chối — hoặc `CASCADE` sẽ kéo theo Sổ cái và bị trigger chặn.

Vì vậy một lệnh "truncate rồi nạp lại" **không thể** chạy trên bất kỳ CSDL đã có bút toán nào. Cơ chế đúng là:

> Giải mã → nạp bản sao lưu vào **schema tạm** (`recovery_stage_*`) → Postgres tự kiểm tra kiểu dữ liệu và ràng buộc CHECK khi nạp → **kiểm tra lại chuỗi hash trong schema tạm** → đối chiếu số dòng từng bảng với manifest → ghi kết quả `PASSED/FAILED` → **xóa schema tạm**.

Dữ liệu production **không bị ghi một dòng nào**. Việc chuyển sang CSDL thật (cutover) là bước vận hành có quy trình, dùng chính tệp `.ffbk` đã tải về — xem §6.3.

### Tiêu chí chấp nhận (Acceptance Criteria)

| Mã | Tiêu chí | Cách kiểm chứng |
| :--- | :--- | :--- |
| **AC-01** | Cron job chạy **hằng tuần** (mặc định 02:00 thứ Hai, `Asia/Ho_Chi_Minh`), tạo bản sao lưu và ghi bản ghi `SCHEDULED`. | `WeeklyBackupSchedulerTest`, `runsScheduledCapture` |
| **AC-02** | Không cấu hình `APP_BACKUP_PASSPHRASE` ⇒ **không tạo** bản sao lưu (không bao giờ ghi tệp chưa mã hóa). | `skipsWithoutPassphrase`, `refusesWithoutPassphrase`, `refusesUnconfiguredEncryption` |
| **AC-03** | Tệp sao lưu là **AES-256-GCM**, có header tự mô tả (`FFBK`, version, salt, IV), salt+IV ngẫu nhiên mỗi lần. | `AesGcmArchiveCipherTest` (12 test) |
| **AC-04** | Sửa một byte trong tệp ⇒ giải mã **thất bại** (GCM tag), không trả dữ liệu rác. | `rejectsTamperedCiphertext`, `rejectsTamperedHeader`, `rejectsWrongPassphrase` |
| **AC-05** | Bản sao lưu phủ **toàn bộ bảng nghiệp vụ** (`public`, trừ `flyway_schema_history` và 2 bảng bookkeeping). | `capturesEveryTable`, `readsTypesFaithfully` |
| **AC-06** | Manifest ghi số bảng, số dòng, số bút toán Sổ cái, đầu chuỗi hash **từng dòng họ** và cờ `chainValid`. | `archiveContentMatchesDatabase` |
| **AC-07** | Lịch sử sao lưu phân trang, mới nhất trước; mỗi bản ghi có trạng thái, kích thước, SHA-256, thời lượng, người yêu cầu. | `listsHistory`, `listsAndDescribesBackups` |
| **AC-08** | Tải tệp trả đúng bytes trên đĩa + header `X-Backup-SHA256`; nếu tệp bị sửa/hỏng ⇒ **400**. | `downloadsArchive`, `detectsCorruptedFile` |
| **AC-09** | Một lần sao lưu đang chạy (`RUNNING`) ⇒ lần thứ hai bị từ chối, không xếp chồng. | `refusesConcurrentCapture` (unit + IT) |
| **AC-10** | Lỗi giữa chừng để lại bản ghi **FAILED** kèm lý do, không im lặng biến mất. | `recordsFailure` |
| **AC-11** | **Phục hồi thử**: giải mã → nạp vào schema tạm → kiểm tra chuỗi hash + số dòng → `PASSED`/`FAILED` kèm danh sách sai lệch. | `rehearsesLatestBackup`, `passesRehearsal`, `reportsStagingMismatches` |
| **AC-12** | Sau khi diễn tập: **không còn schema tạm**, số dòng và **đầu chuỗi hash của Sổ cái không đổi**. | `rehearsalIsReadOnlyOnProduction` |
| **AC-13** | Diễn tập **không xóa/không viết** vào `public`: Sổ cái vẫn append-only, chuỗi vẫn hợp lệ kể cả khi CSDL đã phát sinh bút toán mới sau lần sao lưu. | `rehearsalKeepsChainValidAfterNewEntries`, `matchesLedgerRunningBalance` |
| **AC-14** | Bản sao lưu hỏng trên đĩa ⇒ diễn tập **thất bại** và được ghi `FAILED`, không nạp gì. | `failsOnCorruptedArchive`, `detectsCorruptedArchive` |
| **AC-15** | Chỉ `ROLE_ADMIN`; người dùng khác **403**, ẩn danh **401**. | `BackupAdminControllerIntegrationTest` |
| **AC-16** | Lưu giữ mặc định **90 ngày**; bản hết hạn bị xóa tệp nhưng **giữ bản ghi** (`PURGED`) để đối soát. | `purgesExpiredArchives` |
| **AC-17** | Không có khóa/không có bản sao lưu ⇒ lỗi **rõ nghĩa** (400/404), không 500. | `refusesWithoutPassphrase`, `latestCompletedRequiresHistory`, `refusesWhenNoBackupExists` |
| **AC-18** | Khóa **không bao giờ** được ghi vào log/CSDL/tệp — chỉ lưu **fingerprint SHA-256** của khóa. | `fingerprintsTheKey` |

---

## 2. Thiết Kế Kiến Trúc

### Vị trí module

Đặt trong **`core/backup`** (shared kernel), cùng chỗ với `core/audit` và `core/export`: đây là hạ tầng cấp CSDL, không thuộc nghiệp vụ của `finance`/`event`/`genealogy`. Tính năng chỉ dùng **JDBC thuần** (`JdbcTemplate`), không đọc entity của module nào, nên `ArchitectureTest` không đổi và không phát sinh phụ thuộc vòng.

### Danh Mục File

| Tầng | File | Vai trò |
| :--- | :--- | :--- |
| Migration | `db/migration/V39__add_database_backup_and_recovery_tables.sql` | `database_backup_runs`, `database_recovery_runs` |
| Config | `core/backup/BackupProperties.java` | `app.backup.*` (thư mục, passphrase, retention, cron, zone, giới hạn) |
| Crypto | `core/backup/AesGcmArchiveCipher.java` | AES-256-GCM + header, fingerprint, sha256 |
| Storage | `core/backup/BackupArtifactStore.java` | ghi nguyên tử, chmod 600, đọc/xóa, chặn path traversal |
| Archive | `core/backup/archive/BackupArchive.java` | manifest + tables (record) |
| Archive | `core/backup/archive/BackupArchiveCodec.java` | JSON ⇄ gzip, kiểm tra format/version |
| JDBC | `core/backup/jdbc/DatabaseSnapshotReader.java` | đọc mọi bảng, chuyển giá trị sang JSON an toàn |
| JDBC | `core/backup/jdbc/LedgerChainInspector.java` | đầu chuỗi + liên kết hash theo từng dòng họ |
| JDBC | `core/backup/jdbc/RecoveryStagingLoader.java` | nạp vào `recovery_stage_*`, đối chiếu, luôn dọn schema |
| Entity | `entity/DatabaseBackupRun.java`, `DatabaseRecoveryRun.java` + 3 enum | ánh xạ 2 bảng |
| Repository | `repository/DatabaseBackupRunRepository.java`, `DatabaseRecoveryRunRepository.java` | truy vấn lịch sử |
| Service | `service/BackupService(+Impl)` | tạo, liệt kê, tải, retention, overview |
| Service | `service/DisasterRecoveryService(+Impl)` | diễn tập phục hồi 6 bước |
| REST | `controller/BackupAdminController.java` | 9 endpoint `/api/v1/admin/backups` |
| Scheduler | `scheduler/WeeklyBackupScheduler.java` | `@Scheduled(cron=…)` |
| Util | `util/BackupIdGenerator.java`, `RecoveryIdGenerator.java` | `BKP…` / `RCV…` 17 ký tự |

### Cấu hình

```yaml
app:
  backup:
    directory: ${APP_BACKUP_DIRECTORY:./backups}
    passphrase: ${APP_BACKUP_PASSPHRASE:}          # không có default — thiếu là từ chối chạy
    retention: ${APP_BACKUP_RETENTION:90d}
    max-artifact-bytes: ${APP_BACKUP_MAX_ARTIFACT_BYTES:536870912}
    schedule:
      enabled: ${APP_BACKUP_SCHEDULE_ENABLED:true}
      cron: "${APP_BACKUP_SCHEDULE_CRON:0 0 2 * * MON}"
      zone: ${APP_BACKUP_SCHEDULE_ZONE:Asia/Ho_Chi_Minh}
```

Test suite đặt `app.backup.schedule.enabled=false` và một passphrase riêng để cron không bao giờ tự chạy.

---

## 3. Định Dạng Tệp Sao Lưu

```
offset  size   nội dung
0       4      "FFBK"                       magic
4       1      0x01                         phiên bản định dạng
5       1      0x01                         KDF (SHA-256 lặp 120.000 vòng)
6       4      iterations                   big-endian
10      16     salt                         ngẫu nhiên mỗi tệp
26      12     IV                           ngẫu nhiên mỗi tệp
38      4      plaintext length             big-endian
42      n      AES-256/GCM/NoPadding        ciphertext + 16-byte auth tag
```

* **AAD** = `magic || version || salt || plaintext length` ⇒ sửa header cũng làm hỏng tag.
* Nội dung trước khi mã hóa: `gzip(JSON{manifest, tables})`.
* **Hai digest** được lưu ở `database_backup_runs`:
  * `sha256_digest` — SHA-256 của **tệp đã mã hóa** (đúng bytes tải về);
  * `payload_sha256` — SHA-256 của **JSON chưa nén** (kiểm tra sau khi giải mã).
* Không đặt checksum *bên trong* manifest: digest nằm trong chính tài liệu mà nó bảo vệ thì không thể kiểm tra mà không serialize lại, và JSON number (`3000000.00`) **không** round-trip byte-for-byte — đây là lỗi thật đã gặp khi chạy integration test lần đầu và được sửa bằng cách chuyển digest ra bảng.

### Bảng `database_backup_runs` (rút gọn)

| Cột | Ý nghĩa |
| :--- | :--- |
| `backup_id` | `BKP` + 14 ký tự |
| `trigger_type` | `SCHEDULED` \| `MANUAL` |
| `status` | `RUNNING` \| `COMPLETED` \| `FAILED` \| `PURGED` |
| `archive_format`, `schema_version`, `cipher_algorithm` | `JSON_GZ`, `1`, `AES-256-GCM` |
| `key_fingerprint` | SHA-256 của khóa (không phải khóa) |
| `artifact_path`, `file_name`, `file_size_bytes`, `payload_size_bytes` | vị trí và kích thước |
| `payload_sha256`, `sha256_digest` | digest nội dung và digest tệp |
| `table_count`, `row_count` | phạm vi bản sao lưu |
| `ledger_entry_count`, `ledger_clan_count`, `ledger_heads` (JSONB), `chain_valid` | trạng thái Sổ cái tại thời điểm sao lưu |
| `duration_ms`, `error_message`, `requested_by`, `started_at`, `completed_at` | vận hành |

---

## 4. Luồng Nghiệp Vụ

### 4.1. Cron hằng tuần

```mermaid
sequenceDiagram
    autonumber
    participant Sch as WeeklyBackupScheduler
    participant Svc as BackupServiceImpl
    participant Snap as DatabaseSnapshotReader
    participant Ch as LedgerChainInspector
    participant St as BackupArtifactStore
    participant DB as PostgreSQL

    Sch->>Sch: cron 0 0 2 * * MON (Asia/Ho_Chi_Minh)
    alt chưa cấu hình passphrase
        Sch-->>Sch: bỏ qua + cảnh báo (không tạo tệp chưa mã hóa)
    else đã cấu hình
        Sch->>Svc: capture(SCHEDULED, null, "cron hằng tuần")
        Svc->>DB: INSERT database_backup_runs (RUNNING)
        Svc->>Snap: readAll() — mọi bảng public
        Svc->>Ch: inspect() — đầu chuỗi + broken links từng dòng họ
        Svc->>Svc: JSON → gzip → AES-256-GCM
        Svc->>St: write(.ffbk) — ghi nguyên tử
        Svc->>DB: UPDATE COMPLETED (digest, size, counts, ledger_heads)
        Svc->>Svc: purgeExpired() — xoá tệp quá 90 ngày, giữ bản ghi PURGED
    end
```

### 4.2. Phục hồi thử (diễn tập DR)

```mermaid
sequenceDiagram
    autonumber
    participant C as Admin UI
    participant Ctl as BackupAdminController
    participant Dr as DisasterRecoveryServiceImpl
    participant St as BackupArtifactStore
    participant Ld as RecoveryStagingLoader
    participant DB as PostgreSQL

    C->>Ctl: POST /api/v1/admin/backups/{id}/restore
    Ctl->>Dr: rehearse(id, adminAccount)
    Dr->>DB: INSERT database_recovery_runs (RUNNING)
    Dr->>St: read(.ffbk)
    Dr->>Dr: 1. sha256(tệp) == sha256_digest ?
    Dr->>Dr: 2. AES-256-GCM decrypt (tag)
    Dr->>Dr: 3. gunzip + parse; sha256(body) == payload_sha256 ?
    Dr->>DB: 4. lineage: đầu chuỗi lưu trong manifest còn tồn tại?
    Dr->>Ld: load(recoveryId, archive)
    Ld->>DB: CREATE SCHEMA recovery_stage_xxx
    Ld->>DB: CREATE TABLE ... (LIKE public.x INCLUDING ALL)
    Ld->>DB: INSERT ... json_populate_recordset(NULL::public.x, …)
    Ld->>DB: kiểm tra số dòng + liên kết hash trong schema tạm
    Ld->>DB: DROP SCHEMA recovery_stage_xxx CASCADE
    Dr->>DB: UPDATE PASSED/FAILED + mismatches + thời lượng
    Dr-->>Ctl: RecoveryRunResponse
    Ctl-->>C: 200 (kèm kết luận và danh sách sai lệch)
```

### 4.3. Phân quyền

| Người gọi | Kết quả |
| :--- | :--- |
| `ROLE_ADMIN` | 200 / 201 |
| `ROLE_CLAN_HEAD`, `ROLE_BRANCH_HEAD`, `ROLE_MEMBER` | **403** (bản sao lưu chứa dữ liệu của **mọi** dòng họ) |
| Không token | **401** |

---

## 5. Kiểm Thử & Vận Hành

### 5.1. Ma trận HTTP

| # | Request | Quyền | Kỳ vọng |
| :--- | :--- | :--- | :--- |
| 1 | `GET /admin/backups/overview` | ADMIN | **200** tình trạng + lần chạy kế tiếp |
| 2 | `GET /admin/backups?page=0&size=20` | ADMIN | **200** danh sách phân trang |
| 3 | `POST /admin/backups` | ADMIN | **201** bản ghi `COMPLETED` |
| 4 | `POST /admin/backups` (thiếu passphrase) | ADMIN | **400** `APP_BACKUP_PASSPHRASE` |
| 5 | `GET /admin/backups/{id}` | ADMIN | **200** chi tiết |
| 6 | `GET /admin/backups/{id}` (không tồn tại) | ADMIN | **404** |
| 7 | `GET /admin/backups/{id}/download` | ADMIN | **200** `application/octet-stream` + `X-Backup-SHA256` |
| 8 | `POST /admin/backups/{id}/restore` | ADMIN | **200** `PASSED` / `FAILED` + mismatches |
| 9 | `POST /admin/backups/restore-latest` | ADMIN | **200** điểm sao lưu gần nhất |
| 10 | `GET /admin/backups/{id}/recoveries` | ADMIN | **200** lịch sử diễn tập |
| 11 | `GET /admin/backups/recoveries?limit=5` | ADMIN | **200** |
| 12 | bất kỳ | CLAN_HEAD/MEMBER | **403** |
| 13 | bất kỳ | ẩn danh | **401** |
| 14 | `PUT /admin/backups/{id}` | ADMIN | **405** |

### 5.2. cURL

```bash
BASE=http://localhost:8080/api/v1
ADMIN=$(curl -s -X POST "$BASE/auth/login" -H 'Content-Type: application/json' \
  -d '{"loginIdentifier":"<admin>","password":"<mat-khau>"}' \
  | python -c 'import sys,json;print(json.load(sys.stdin)["data"]["accessToken"])')

curl -s "$BASE/admin/backups/overview" -H "Authorization: Bearer $ADMIN"
curl -s "$BASE/admin/backups?page=0&size=10" -H "Authorization: Bearer $ADMIN"
curl -s -X POST "$BASE/admin/backups" -H "Authorization: Bearer $ADMIN"
curl -s -OJ "$BASE/admin/backups/BKP…/download" -H "Authorization: Bearer $ADMIN"
curl -s -X POST "$BASE/admin/backups/restore-latest" -H "Authorization: Bearer $ADMIN"
```

### 5.3. Kiểm thử tự động

| Lớp test | Tag | Số test | Nội dung |
| :--- | :--- | :---: | :--- |
| `AesGcmArchiveCipherTest` | unit | 12 | round-trip, header, salt/IV ngẫu nhiên, sửa ciphertext/header, sai khóa, tệp cắt cụt, version lạ, fingerprint, payload 4 MB |
| `BackupArchiveCodecTest` | unit | 7 | gzip, manifest ⇄ JSON, version lạ, thiếu section, gzip hỏng, stack đầy đủ |
| `BackupServiceImplTest` | unit | 13 | tạo tệp thật, thiếu khóa, chống chồng lấn, ghi FAILED, giới hạn kích thước, retention, tải + phát hiện hỏng, overview |
| `DisasterRecoveryServiceImplTest` | unit | 9 | 6 bước kiểm tra, tệp hỏng, sai khóa, archive lạ, mismatch số dòng, trạng thái không hợp lệ, 404, diễn tập mới nhất, lịch sử |
| `BackupAdminControllerTest` | unit | 12 | hợp đồng JSON, 201, 400, 404, header tải tệp, restore PASSED/FAILED, restore-latest, lịch sử, 405 |
| `WeeklyBackupSchedulerTest` | unit | 4 | chạy khi có khóa, bỏ qua khi thiếu khóa, nuốt lỗi nghiệp vụ, không làm chết scheduler |
| `DatabaseBackupIntegrationTest` | integration | 5 | PostgreSQL thật: phủ mọi bảng, tệp đúng là ciphertext, manifest khớp chuỗi hash thật, đọc kiểu dữ liệu, chống chồng lấn |
| `DisasterRecoveryIntegrationTest` | integration | 7 | diễn tập thật: nạp đủ bảng/dòng, **Sổ cái không đổi**, schema tạm bị dọn, chuỗi vẫn hợp lệ sau bút toán mới, tệp hỏng → FAILED, 404/400, lịch sử |
| `BackupAdminControllerIntegrationTest` | integration | 5 | qua chuỗi filter thật: ADMIN 200/201, CLAN_HEAD/BRANCH_HEAD/MEMBER **403**, ẩn danh **401**, id lạ **404**, tệp tải về bắt đầu bằng `FFBK` |
| **Tổng** | | **74** (57 unit + 17 integration) | |

> **Trạng thái kiểm chứng:** 57 unit test **xanh** (unit suite tổng **1357 test / 0 failure / 225 class**); 17 integration test **xanh** trong integration suite **260 test / 0 failure** chạy trên PostgreSQL 16 dựng một lần qua launcher CI-01, gồm phép so sánh đầu chuỗi hash thật, kiểm chứng "diễn tập không chạm schema production" và ma trận quyền qua chuỗi filter thật.

### 5.4. Chạy test

```bash
./gradlew.bat test -PciSuite=unit --no-daemon
python -B scripts/test-db.py run --suite integration
```

---

## 6. Vận Hành

### 6.1. Bật tính năng

```bash
# bắt buộc: khóa mã hóa (>= 32 ký tự ngẫu nhiên, KHÔNG commit)
export APP_BACKUP_PASSPHRASE="$(openssl rand -base64 48)"
export APP_BACKUP_DIRECTORY=/var/lib/familyfund/backups
```

### 6.2. Kiểm tra hằng tuần

```sql
SELECT backup_id, trigger_type, status, file_size_bytes, table_count, row_count,
       ledger_entry_count, chain_valid, started_at, completed_at, error_message
FROM database_backup_runs
ORDER BY started_at DESC
LIMIT 10;
```

### 6.3. Quy trình phục hồi thật (cutover)

1. `POST /admin/backups/restore-latest` → phải trả `PASSED` (đã chứng minh tệp nạp được và chuỗi hash toàn vẹn).
2. Tải tệp: `GET /admin/backups/{id}/download` (đối chiếu `X-Backup-SHA256`).
3. Trên môi trường đích: tạo CSDL **rỗng**, chạy Flyway tới đúng `schema_version`, rồi giải mã tệp bằng cùng `APP_BACKUP_PASSPHRASE` và nạp `tables` theo thứ tự khoá ngoại (công cụ nội bộ `scripts/backup-restore.py` — xem hạn chế §7).
4. Trỏ ứng dụng sang CSDL mới, chạy `GET /api/v1/ledger/verify-integrity` (US-61) để xác nhận chuỗi hash trước khi mở lại hệ thống.

### 6.4. Sự cố thường gặp

| Triệu chứng | Nguyên nhân | Xử lý |
| :--- | :--- | :--- |
| `400 Chưa cấu hình khóa mã hóa sao lưu` | thiếu `APP_BACKUP_PASSPHRASE` | đặt biến môi trường rồi khởi động lại |
| `400 Đang có một bản sao lưu chạy chưa xong` | lần trước treo | kiểm tra `status='RUNNING'`, kết thúc thủ công nếu cần |
| `FAILED` + `No space left on device` | hết đĩa | dọn `APP_BACKUP_DIRECTORY`, giảm `retention` |
| Diễn tập `FAILED` với "đầu chuỗi … không còn trong sổ cái" | tệp thuộc CSDL/instance khác | dùng bản sao lưu của đúng instance |
| Diễn tập `FAILED` với "nạp N dòng, manifest ghi M" | lược đồ đã đổi sau khi sao lưu | nâng cấp cần chạy Flyway trước khi nạp lại |

---

## 7. Phạm Vi, Giới hạn & Bước Tiếp Theo

### Trong phạm vi

* Cron hằng tuần + sao lưu thủ công, AES-256-GCM, digest 2 lớp, lịch sử phân trang, tải tệp, retention 90 ngày.
* Phục hồi thử 6 bước trên dữ liệu thật, ghi lịch sử, **không chạm** schema production.
* Ghi nhận đầu chuỗi hash từng dòng họ để đối soát sau này.
* 74 test (57 unit + 17 integration) trên PostgreSQL thật.

### Giới hạn đã biết

| Giới hạn | Lý do / hướng xử lý |
| :--- | :--- |
| **Không có lệnh "restore đè" trong ứng dụng** | Trigger append-only + FK `RESTRICT` khiến việc đó bất khả thi về mặt lược đồ; cutover là bước vận hành (§6.3) |
| Chưa có script `scripts/backup-restore.py` | Phần nạp lại vào CSDL đích là công cụ vận hành, chưa nằm trong phạm vi backend; tệp + manifest đã đủ thông tin để viết |
| Sao lưu chạy **trong tiến trình ứng dụng**, không dùng `pg_dump` | `pg_dump` không có trong image/CI; đọc qua JDBC giữ được tính nhất quán trong một transaction và test được end-to-end |
| Snapshot không phải "point-in-time" của toàn cluster | Đọc tuần tự trong **một** transaction READ COMMITTED; với tải ghi rất cao nên chạy ngoài giờ (mặc định 02:00) |
| Không đẩy tệp lên object storage | Hiện chỉ ghi đĩa cục bộ; `core/storage` (Supabase) có thể bổ sung sau |
| Chưa mã hóa tên tệp / metadata | Tên tệp chứa `backupId` + thời điểm, không chứa dữ liệu nghiệp vụ |

### Bước tiếp theo

1. **Đẩy bản sao lưu ra ngoài máy chủ** (Supabase Storage / S3) — hiện tại mất máy là mất cả bản sao lưu.
2. **Script cutover** (`scripts/backup-restore.py`) + kiểm thử trên CSDL rỗng trong CI.
3. **Cảnh báo khi cron thất bại** qua `notification` (US-39) thay vì chỉ ghi log.
4. **Mã hóa envelope (KMS)**: thay passphrase bằng khóa do KMS quản lý, giữ nguyên định dạng tệp.
5. **So sánh checksum theo từng bảng** trong manifest để báo chính xác bảng nào lệch.