# CI-01 — PostgreSQL test cô lập

## Vận hành hiện hành — CI thường và qualification riêng

CI PR/main trong `.github/workflows/ci.yml` tiếp tục chạy năm job hiện hữu. CI thường
kiểm tra hành vi tooling với fixture Git bất biến đã được nghiệm thu; thay đổi source
ứng dụng hợp lệ không đòi tự động refresh witness lịch sử. CI xanh không có nghĩa
private contract đã được qualified. Các kiểm tra current-source vẫn giữ đầy đủ ở
qualification riêng; source/policy/witness stale phải bị từ chối.

Workflow on-demand `.github/workflows/api01b-qualification.yml` chỉ nhận
`workflow_dispatch` trên main, Ubuntu 24.04 native. Nó tái sử dụng pipeline SDK/helper,
hai FORM invocation, fixture/witness mới, determinism và safe-artifact hiện hữu;
không chạy 19 checkpoint trên mỗi PR. Xem [cách duyệt và dispatch](openapi-generation.md#qualification-on-demand-trên-main).
Việc thêm workflow không tự chứng minh execution thành công; cần receipt của lần
dispatch thật trên đúng immutable revision. Historical temporary mode vẫn giữ
source/sole-parent workflow semantics và receipt gốc.

Hiện có 176 reviewed intents, 24 quyết định pending và 305 publication HOLD.
FORM metadata chưa kích hoạt; official manual Swagger không đổi. Actual Dart/broader
consumer verification chưa chạy; C1 chỉ report-only, native101 NOT_QUALIFIED.
Tenant, financial, storage, Admin Backup, VietQR và các giới hạn abnormal cleanup/
hostile containment giữ nguyên. Không promotion YAML, C2 hoặc đổi required checks.


API-01A thêm fixed action `generate-openapi` để chạy duy nhất `openApiGenerationTest` trên cùng disposable lifecycle, image allowlist và safety guard. Không generic command passthrough, không đổi public DB suite choices. Xem [generation-only contract](openapi-generation.md); đây không phải production Springdoc enablement hoặc API parity acceptance.

Chỉ áp dụng test infrastructure. Không đổi production datasource, Flyway, tenant/security hoặc nghiệp vụ. CI-02/R2 bổ sung routing và workflow theo [backend CI](backend-ci.md); runtime GitHub chưa xác minh. CI-03–06 ngoài phạm vi.

## Entry points và điều kiện

- Gradle wrapper 9.7.1, Java 25; Python 3 standard library, Docker CLI + Compose v2 và Linux PostgreSQL container.
- `testSafetyTest` và DB-free `test --tests ...` không cần Docker. Tất cả Gradle `Test` task bỏ environment tùy ý/.env; `bootRun` giữ behavior cũ.
- Spring TestContext tự nạp guard từ test-classpath `META-INF/spring.factories`. Có datasource/Flyway nhưng thiếu environment được xác minh thì context fail trước singleton creation.
- DB tests được hỗ trợ: một Boot/Hikari datasource chuẩn, Flyway auto-configuration chuẩn. Custom datasource/Flyway, JNDI, Hikari overrides, driver connection properties, alternate Flyway URL/credentials và config imports bị từ chối.
- Chỉ PostgreSQL Flyway customizer mặc định của Spring Boot 4.1.1 được nhận diện bằng bean name, factory/method và implementation type chính xác. Source dependency xác nhận nó chỉ map transactionalLock; các customizer tùy ý vẫn bị chặn trước construction.
- Không bảo vệ tùy ý code dùng DriverManager/socket/process trực tiếp hoặc tự tạo Spring context ngoài TestContext. Hai Supabase live tests hiện hữu là external opt-in, không thuộc offline execution; Gradle không truyền flag/credential để bật chúng. Không coi chúng là PASS.
- Không phải sandbox chống tác giả test cố tình vượt policy. Không sửa/tắt guard để hợp thức hóa failure.

## Local commands

Từ backend repo/worktree:

```text
python -B -m unittest discover -s scripts/tests -p "test_*.py"
./gradlew testSafetyTest --no-daemon
./gradlew test --tests '*JwtAuthenticationFilterTest' --tests '*MemberServiceImplTest' --no-daemon
python -B scripts/test-db.py run --suite smoke
python -B scripts/test-db.py run --suite migration
```

Windows dùng `gradlew.bat`; thiết lập JAVA_HOME Java 25. Có thể dùng cache hiện hữu qua GRADLE_USER_HOME. Không cần copy .env. Không chạy `gradlew test` với ý định fallback sang database nhóm.

Launcher chỉ dùng Docker `default` context với local unix/npipe endpoint; không nhận DOCKER_HOST/COMPOSE_* từ shell. Không đổi Docker config. Nếu local daemon ở context khác, cần đánh giá scope thay vì tự chuyển daemon. Thiếu Docker/Compose/engine thì exit 2, không có fallback.

Launcher kiểm tra OSType=linux. Recovery local Windows xác minh CLI 29.8.1, Compose v5.5.1; context đang chọn desktop-linux nhưng default cùng Engine Linux 29.8.1. Endpoint lần lượt là npipe:////./pipe/dockerDesktopLinuxEngine và npipe:////./pipe/docker_engine; không cần đổi context mặc định. Trong Agent sandbox, PATH đã có Docker nhưng executable không truy cập được; chạy verification ngoài sandbox theo authorization hiện hành, không sửa system PATH/quyền admin.

Image nguồn là `pgvector/pgvector:pg16` hiện có của dự án. Launcher pull rồi resolve RepoDigest, dùng digest bất biến cho Compose; container image ID được ghi vào manifest. Không tạo named/persistent volume; data ở tmpfs. Port PostgreSQL được cấp động và chỉ publish 127.0.0.1. Environment Compose truyền tường minh với env-file rỗng, không auto-load .env.

Mỗi local run có nonce/project riêng, kiểm tra không reuse project/network có sẵn. Cleanup kiểm tra container ID/labels/mounts; network ID/labels/no consumers. Không prune, không down -v, không xóa volume của nhóm. Lỗi cleanup là failure, không được tuyên bố resource đã dọn khi chưa xác minh.

Sau rm, launcher kiểm tra lại resource ID không còn tồn tại rồi mới ghi CI01_CONTAINER_REMOVED/CI01_NETWORK_REMOVED. CI01_VERIFIED/CI01_RESULT và build/ci01/run-<runId>.json chỉ lưu metadata công khai, test counts, exit code và thời gian; không chứa password. Gradle stdout/stderr được capture, kiểm tra exact synthetic password trước khi in; fresh JUnit XML cũng được kiểm tra credential. Nếu phát hiện, fail và không publish artifact đó. Không bảo đảm cleanup khi process bị OS kill; phải kiểm tra resource ownership trước recovery thủ công.

## Environment contract dùng lại cho CI-02

Profile duy nhất: `isolated-test` (Gradle thiết lập).

- `FM_TEST_MANIFEST`: đường dẫn JSON metadata không chứa password.
- `FM_TEST_PASSWORD`: 64 ký tự hex tổng hợp dành riêng môi trường test; không lấy từ production secrets.
- `FM_TEST_DOCKER`: executable Docker do launcher xác định; không truyền tùy ý service credentials.
- JSON version=1 gồm runId, containerId đầy đủ, imageId sha256, host=127.0.0.1, port, database, username=fmtest. Database khớp `fmtest_[a-z0-9_]{8,40}`, runId khớp `[a-z0-9][a-z0-9_-]{7,47}`. Tên này chỉ là bổ sung; không phải bằng chứng isolation.

CI-02/R3 theo AD-05/R3 dùng launcher CI-01 trong workflow steps, không service pre-startup. Mỗi invocation có image digest pgvector/pg16 đã duyệt, label `com.familyfund.ci01.purpose=isolated-postgres`, label `com.familyfund.ci01.run=<runId>`, tmpfs, health check, dynamic loopback port và random synthetic credentials riêng. CI path bắt buộc `run --suite <suite> --image <approved-digest>`; không nhận mutable/unapproved images. Local default không --image giữ accepted policy pull pg16 rồi resolve digest. Actual image reference/ID phải khớp selection trước manifest; safety predicates/Java guard giữ nguyên.

Launcher sau health check tạo manifest không password, truyền contract trực tiếp cho child Gradle, không GitHub output/environment dump. `verify-service`/`run-verified` giữ như adapter legacy để tương thích, không dùng trong workflow R3. Không upload manifest/environment/inspect JSON.

Guard Java kiểm tra cấu hình Spring hiệu lực rồi gọi helper `check` để inspect container độc lập, không chỉ tin manifest do process khai báo. Helper kiểm tra socket local, ID/image digest reference, labels, running/health, tmpfs/no persistent mounts, port bindings và POSTGRES_DB/USER/PASSWORD. Không mở JDBC trong bước kiểm tra này. Sai/mất container hoặc override cấu hình phải fail closed.

Integration suite trong CI-02 dùng đúng contract này; không viết lại safety layer. GitHub launcher compatibility/log safety/cleanup chưa được xác nhận tới khi workflow thực chạy. Python/Docker/Compose cần có trên runner.

## Migration và fixtures

Mỗi launcher invocation tạo PostgreSQL mới. Profile test bật validation, tắt baseline/out-of-order, giữ clean disabled. Migrations V1–V38 không sửa. Boot thực hiện migrate; DatabaseMigrationTest kiểm tra history, validate và ba extensions uuid-ossp/pgcrypto/unaccent, không repair/clean. Migration thất bại phải báo lỗi riêng, không tự sửa lịch sử.

Smoke test kiểm tra database/user/version 16, ghi synthetic probe và đọc từ transaction mới; transaction cố ý thất bại phải rollback. Không phải tenant/security/concurrency verification. Các scheduler và external side effects bị tắt theo test properties; test chuyên biệt có thể bật adapter/worker kiểm soát, không dùng dịch vụ thật.

Migration suite còn kiểm tra bảng probe đã commit ở smoke run trước không tồn tại trong database mới. Hai successful runs với container/database/port khác nhau và tmpfs riêng xác minh run isolation. Image đã chạy local là pgvector/pgvector@sha256:484e838076e04939d27d3e176e91c86eea96236126023be8d3059761122e579f, PostgreSQL 16.16. Launcher vẫn pull tag pg16 rồi pin digest tại mỗi run, không tuyên bố mọi run tương lai dùng cùng digest.

## Evidence và giới hạn

Negative tests dùng fake connection canary, không thử unsafe database thật. Báo số datasource/Flyway constructions và JDBC attempts; expected 0. Python policy unit tests không thay runtime lifecycle proof. CI-01 đã ACCEPTED sau local Docker recovery, gồm migration/smoke/independent runs và cleanup. Inventory/coverage/workflow thuộc CI-02; không suy ra tenant isolation hoặc GitHub runtime từ CI-01.

Không upload .env, Docker inspect JSON (có Config.Env), credentials, token, PII hoặc dump. Helper capture và che lỗi subprocess; metadata/report chỉ lưu thông tin tổng hợp cần kiểm chứng. VERIFIED và ACCEPTED là hai gate riêng.

## CI-02/R2 delta — lịch sử

Launcher `run --suite integration` và `run-verified --suite migration|smoke|integration --manifest <path>` dùng primary JUnit tags; không thay safety predicate/Java guard. `run-verified` không sở hữu teardown của Actions service; job runner chịu lifecycle đó. Local `run` vẫn tạo và cleanup đúng container/network của invocation. Schema job chạy migration trước smoke trên cùng DB mới; integration job có DB riêng.

Fresh run evidence chuyển sang `build/reports/ci-runs/run-<runId>-<suite>.json`, test XML sang `build/test-results/<suite>/`. Helper kiểm tra exact synthetic password trong captured Gradle output/fresh XML; success nhưng không có fresh tests bị từ chối. `prepare-artifacts` chỉ export reports đã loại raw output và credential-audit; không publish raw manifests/inspect JSON. Chi tiết tại [backend CI](backend-ci.md).

## CI-02/R3 hiện hành

Migration, smoke và integration mỗi nhóm là một `run` riêng với DB/container/network/nonce/password độc lập. `run-verified` vẫn là internal execution path của launcher; wrapper `run` sở hữu finally cleanup. Subprocess capture không echo Docker/Compose/Gradle errors hoặc Python exception details; timeout/signal dừng đúng process tree rồi cleanup đúng owned resources, kiểm tra absence. SIGINT/SIGTERM local có cơ chế cleanup có giới hạn; OS hard kill/runner termination hoặc GitHub cancellation chưa được chứng minh.

Artifact status khởi đầu BLOCKED. Chỉ sau credential scan fresh JUnit XML/test HTML/coverage reports, marker mới PASS kèm SHA256 source files; artifact process riêng refuse thiếu/BLOCKED marker hoặc file thay đổi. Không lưu password để truyền giữa steps. Test failure an toàn vẫn giữ exit/counts failure, cleanup success không đổi thành PASS. Giữ reports/coverage riêng từng suite, không ghi đè giữa migration và smoke. Xem [backend CI](backend-ci.md) về SVC-LOG-01 mitigation và giới hạn CP6.
# API-01B concurrent execution

Run API-01B serially within its own `backend-api01b` worktree. Its project build
directory is independent from API-01A. Keep the launcher's random run/database
identities, loopback dynamic ports, tmpfs PostgreSQL data, labeled Compose project
and guarded ID-based cleanup. Never use global Docker prune, process-name kills,
network cleanup or shared fixed database identities. Existing backup/recovery
regressions allocate unique temporary directories rather than a shared fixture
folder. Gradle uses its existing cache locking; do not remove cache locks or change
another conversation's project files. If a mutable resource is not isolated,
serialize the affected operation or report the blocker.

### Lịch sử API-01B R2 private verification boundary

`API01B_CONTRACT_PARITY_R2` uses the existing fixed contract launcher and per-run credential audit.
At historical R2, the private candidate ledger had 172 applied target-specific records and 28 deferred candidates.
Raw generation remains independent. All 200 original candidate IDs, 305 publication HOLD rows,
and 557 historical warning dispositions must remain traceable; these counts do not grant acceptance.
Bearer records prove authentication requirements only. Role, tenant and publication policy are separate.
R2 synthetic two-clan fixtures observed client-selected clan context on invitation/export routes;
production fixes require separate scope. JSON/multipart requiredness has an OAS3 single-operation
representation decision still open. Linux, actual Dart and external-consumer acceptance remain open.
Evidence and immutable receipts are isolated under `build/api01b/contract-parity-r2/`.
Final BootJar verification must preserve the historical accepted pair and review any new pair separately.

## API-01B final fixture boundaries

The final wire fixture keeps the fixed loopback/ephemeral-port launcher policy. Sixteen independent DB-free negative bind cases vary exactly one effective/factory/connector condition. All 25 original HTTP cases have exact expected status/handler/envelope checks. Positive cases verify settlement PK, exact decimal persistence, notes/URL, advance state and notification reference; rejected cases require all public-table rows unchanged. Other public-table snapshots are compared in memory; exported summaries contain only counts/hashes. Sequence state and external storage are outside that guarantee.

Full context/Hikari/listener closure is checked after Spring DirtiesContext, using held references without loading or prematurely closing the context. Test-JVM exit requires outer launcher evidence. All resources, Gradle user cache, build outputs and temp directories must belong to this isolated worktree/run. An unavailable Docker socket is a prerequisite failure; never substitute a development database or change launcher guards.
