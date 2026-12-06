# API-01A — OpenAPI generation riêng

Manual `docker/swagger/openapi.yaml` tiếp tục là contract chính thức. Candidate chỉ nằm trong ignored `build/openapi/`, không được upload, commit, mount vào Swagger UI hoặc dùng làm merge gate. API-01B/C cần approval riêng; valid specification không chứng minh parity hoặc tenant/RBAC correctness.

## Chạy local

Java 25, Gradle wrapper 9.7.1, Python standard library, Bash và Docker Linux local qua context `default`. Không đọc `.env`, không chạy `bootRun`, không gọi live services. Windows cần Docker và Git Bash trong PATH của phiên chạy; không thay system PATH.

```sh
python -B -m unittest discover -s scripts/tests -v
./gradlew openApiGenerationSafetyTest --no-daemon --console=plain
python -B scripts/openapi.py generate --repeat 2 --image pgvector/pgvector@sha256:484e838076e04939d27d3e176e91c86eea96236126023be8d3059761122e579f
```

Windows dùng `gradlew.bat`. `scripts/test-db.py generate-openapi --image <approved-digest>` là action cố định, chỉ gọi `openApiGenerationTest`; không có command/task passthrough. Không thêm `openapi` vào public `--suite` CI-02. Mỗi invocation tạo PostgreSQL tmpfs, credential ngẫu nhiên, loopback port, manifest không password và cleanup đúng ownership. Guard CI-01 không thay đổi.

## Isolation

Source set `openapi` tái sử dụng production classes và existing test support/resources. Springdoc API-only 3.2.1 chỉ thuộc configuration con; production/default test configurations không kế thừa nó. Hai generation tasks chỉ discover classes trong source set này, reports tách riêng `openapi`/`openapi-safety`; không thay actual JUnit inventory hoặc tags của application tests.

Baseline đã có Swagger Jakarta annotations 2.2.38 qua Victools; generation resolve thêm Swagger annotations/core/models 3.0.0. Dependency audit và `context-evidence.json/runtimeArtifacts` ghi graph cùng actual class origin, không suy từ coordinate declaration. Không tự thay production graph để giải quyết overlap; kiểm tra lại provenance/linkage khi đổi dependencies hoặc runner.

Full `SpringBootTest` mock web context dùng actual MVC/controllers/DTOs/advice/converters/security filters, sole active profile `isolated-test`. Test property source không dùng config import. Không mở server socket. Scheduler/inbox/Firebase initialization tắt qua existing switches, storage dummy `.invalid`, push logging adapter. Infrastructure spies quan sát các adapter/filter thực; không mock business contracts. Startup checks và event audit phải PASS trước khi ghi candidate. Safety negatives dùng subprocess JVM mới, actual Boot datasource/Flyway definitions và global Spring TestContext guard; canary chặn construction nếu guard regression. Không dùng database thật cho negatives.

Generation property tắt thêm `spring.modulith.moments.enabled` vì Modulith tự đăng ký hourly/daily event publishers. Runtime inventory query actual URL authorization manager bằng synthetic anonymous/authenticated/admin principals; không invoke business handlers. URL classification và method PreAuthorize expression là evidence riêng, không chứng minh tenant authorization hoặc tự tạo security metadata đầy đủ.

## Outputs và provenance

Mỗi `build/openapi/<16-hex-run-id>/` chứa raw `openapi.json`, `openapi.canonical.json`, `generation-result.json`, `inventory.json`, `context-evidence.json`, `provenance.json`, private `launcher.log`, `validation/` và `initial-differences.json`. Root `comparison.json` bị đặt BLOCKED trước mỗi repeat; chỉ PASS khi cả hai independent instances/context executions, source fingerprint, semantic output, actual test receipt, cleanup và full validation đều đạt. Failure không promote candidate cũ.

Canonicalization chỉ sort object keys; giữ nguyên arrays, constraints, nullable/required, security, descriptions và examples. Operation IDs là hash ổn định của HTTP method + actual full path; không phụ thuộc bean registration order. Không đổi riêng header để giả conversion: actual document phải là OpenAPI 3.0.x, info.version 1.0.0, relative server `/`.

Validator adapter `bash ci/validate-openapi.sh --generated <run-id>` chỉ nhận fixed private path với ID 16 hex, từ chối symlink/path traversal. Dùng cùng pinned Redocly CLI/config và required rules như manual mode. Default không argument vẫn validate manual contract. Container network none, read-only, input mount read-only; generated validation không đổi CI merge policy. Validation error không bị biến thành PASS. Warnings ghi riêng.

Initial differences so sánh normalized method/path, operation fields, schema sets/shared schema structure và runtime primary/legacy inventory. Đây là bằng chứng đầu vào API-01B: security annotations không tự mô tả toàn bộ authorization, generic/error/multipart/alias metadata có thể khác manual. Không tự sửa production DTO/controller hoặc contract để che differences.

Comparison compose server URL path với path item trước khi normalize path-variable names. Manual dùng server `/api/v1` và relative paths; generated dùng server `/` và full primary paths. Path/operation server overrides được xét; nhiều server base paths khác nhau bị báo ambiguous thay vì tự chọn một base.

## Rollback và giới hạn

Chỉ review/revert các diff API-01A đã được phép; không reset worktree hoặc xóa tài nguyên khác. Không global Docker prune. Không lưu credentials/raw inspect environment; private reports không thuộc artifact exporter CI-02. Cancellation/hard termination không được coi đã verified từ normal/failure cleanup local. Trạng thái verification thực tế nằm trong Implementation Report ở Local Project Memory, không suy từ tài liệu cách chạy này.
