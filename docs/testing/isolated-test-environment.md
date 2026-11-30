# CI-01 — PostgreSQL test cô lập

Chỉ áp dụng test infrastructure. Không đổi production datasource, Flyway, tenant/security hoặc nghiệp vụ. CI-02–06 chưa triển khai.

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

CI-02 tạo service với image digest của pgvector/pg16 đã xác minh, label `com.familyfund.ci01.purpose=isolated-postgres`, label `com.familyfund.ci01.run=<runId>`, tmpfs `/var/lib/postgresql/data`, health check và port publish trên loopback. Không dùng service binding 0.0.0.0 vì guard sẽ từ chối. Các giá trị run/database có thể chứa GitHub run ID/attempt; credential chỉ là dữ liệu tổng hợp.

Sau health check, gọi `python scripts/test-db.py verify-service --container-id <job-service-id> --run-id <runId> --manifest <temporary-path>`. Bước sau export FM_TEST_MANIFEST/FM_TEST_PASSWORD/FM_TEST_DOCKER cho Gradle. Không upload manifest cùng environment dumps/inspect JSON.

Guard Java kiểm tra cấu hình Spring hiệu lực rồi gọi helper `check` để inspect container độc lập, không chỉ tin manifest do process khai báo. Helper kiểm tra socket local, ID/image digest reference, labels, running/health, tmpfs/no persistent mounts, port bindings và POSTGRES_DB/USER/PASSWORD. Không mở JDBC trong bước kiểm tra này. Sai/mất container hoặc override cấu hình phải fail closed.

Integration suite trong CI-02 phải dùng đúng contract này; không cần viết lại safety layer. Khả năng chạy service CI chưa được xác nhận cho tới khi workflow thực chạy. Python/Docker phải có trên runner.

## Migration và fixtures

Mỗi launcher invocation tạo PostgreSQL mới. Profile test bật validation, tắt baseline/out-of-order, giữ clean disabled. Migrations V1–V38 không sửa. Boot thực hiện migrate; DatabaseMigrationTest kiểm tra history, validate và ba extensions uuid-ossp/pgcrypto/unaccent, không repair/clean. Migration thất bại phải báo lỗi riêng, không tự sửa lịch sử.

Smoke test kiểm tra database/user/version 16, ghi synthetic probe và đọc từ transaction mới; transaction cố ý thất bại phải rollback. Không phải tenant/security/concurrency verification. Các scheduler và external side effects bị tắt theo test properties; test chuyên biệt có thể bật adapter/worker kiểm soát, không dùng dịch vụ thật.

Migration suite còn kiểm tra bảng probe đã commit ở smoke run trước không tồn tại trong database mới. Hai successful runs với container/database/port khác nhau và tmpfs riêng xác minh run isolation. Image đã chạy local là pgvector/pgvector@sha256:484e838076e04939d27d3e176e91c86eea96236126023be8d3059761122e579f, PostgreSQL 16.16. Launcher vẫn pull tag pg16 rồi pin digest tại mỗi run, không tuyên bố mọi run tương lai dùng cùng digest.

## Evidence và giới hạn

Negative tests dùng fake connection canary, không thử unsafe database thật. Báo số datasource/Flyway constructions và JDBC attempts; expected 0. Python policy unit tests không thay runtime lifecycle proof. Docker/migration/smoke chưa chạy đạt thì CI-01 giữ PARTIAL. Test inventory/phân loại đầy đủ, coverage và workflows thuộc CI-02.

Không upload .env, Docker inspect JSON (có Config.Env), credentials, token, PII hoặc dump. Helper capture và che lỗi subprocess; metadata/report chỉ lưu thông tin tổng hợp cần kiểm chứng. VERIFIED và ACCEPTED là hai gate riêng.
