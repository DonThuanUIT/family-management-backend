# Backend CI — CI-02/R2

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


API-01A bổ sung tooling generation local riêng: [OpenAPI generation](openapi-generation.md). Dedicated `openApiGenerationTest`/`openApiGenerationSafetyTest` không nằm trong required CI-02 jobs, suite routing hoặc artifact exporter. Manual OpenAPI vẫn là official contract; không đổi workflow/merge gate trong phase này.

CI-01 và CI-02A đã ACCEPTED. CI-02/R3 dùng launcher CI-01 theo AD-05/R3 trong `.github/workflows/ci.yml`; Tại checkpoint chuẩn bị CI-02/R3, GitHub runtime còn NOT_RUN; đây là trạng thái lịch sử, không phải trạng thái CI hiện hành. Không bật Ruleset hoặc merge riêng CI-01 trước khi workflow sử dụng contract mới.

## Toolchain và entry points

Java 25, Gradle Wrapper 9.7.1, Python 3.12 trên workflow (local: Python 3.14), JaCoCo 0.8.14. Không nâng production dependencies. setup-gradle kiểm tra wrapper; cache chỉ đọc với PR/non-main, không cache DB/test outcomes.

```sh
python -m unittest discover -s scripts/tests -v
./gradlew verifyTestInventory --no-daemon
./gradlew test -PciSuite=unit --no-daemon
python scripts/test-db.py run --suite migration
python scripts/test-db.py run --suite smoke
python scripts/test-db.py run --suite integration
./gradlew bootJar --no-daemon
bash ci/validate-openapi.sh
```

Windows dùng gradlew.bat, JAVA_HOME Java 25, Docker Linux local. Validator cần Bash/Docker; Windows đã kiểm tra cú pháp và chạy Docker commands tương đương. Không copy/đọc .env; bootRun giữ behavior development cũ.

## Classification và routing

Primary tags là nguồn routing duy nhất: unit = DB-free/Mockito/MVC/security mock/architecture/safety; integration = Spring/JPA/PostgreSQL thật; migration = history/extensions; smoke = persistence/rollback; external = live services opt-in. Phân loại dựa trên JUnit discovery, source dependencies/configuration và test bodies. Baseline lịch sử CI-02: 211 executable roots, 248 containers, 1309 static leaf descriptors; 178 unit, 29 integration, 1 migration, 1 smoke, 2 external. CI-02 thêm CiTestInventoryTest vào unit. Test cũ chỉ thêm metadata, giữ assertions/fixtures/conditions.

verifyTestInventory discover compiled classpath bằng JUnit Platform, kiểm tra effective ancestor/method tags, root/nested consistency, method identities và actual TagFilter routes. Mỗi method/template/factory cần đúng một primary group; routes đầy đủ, disjoint và không rỗng. Secondary tags hợp lệ: security, tenant-isolation, concurrency. Generated build/reports/ci-inventory/inventory.json là evidence, không phải manifest routing. Dynamic children được tạo lúc chạy: audit factory route, runtime XML ghi invocation counts.

`test` không ciSuite chạy toàn bộ non-external, gồm DB suites nên cần verified CI-01 environment; không đồng nghĩa DB-free. `test -PciSuite=unit` không cần DB. Invalid suite bị từ chối. Hai live Supabase tests giữ opt-in conditions nhưng NOT_RUN trong offline entry points; Gradle không truyền ambient flags/credentials. Chạy live tests cần quy trình/authorization riêng. testSafetyTest và targeted CI-01 commands giữ tương thích; unit đã chạy đủ safety nên workflow không chạy safety lần hai.

## PostgreSQL và isolation

Xem [environment contract](isolated-test-environment.md). Local launcher tạo DB/container/network mới, resolve digest và inspect actual target trước Gradle, cleanup đúng resources của run. run-verified nhận manifest từ verify-service, kiểm tra context/container trước suite; Java guard inspect độc lập trước datasource/Flyway. Không fallback hoặc nới guard.

AD-05/R3 dùng chung launcher local và GitHub. Mỗi migration/smoke/integration invocation có nonce/run ID, random synthetic password 64 hex, DB/container/network riêng; password chỉ trong memory/child environment, không workflow YAML/GitHub output/env dump/manifest/artifact. Workflow gọi `python -B scripts/test-db.py run --suite <group> --image "$CI_POSTGRES_IMAGE"`. CI=true hoặc GITHUB_ACTIONS=true yêu cầu explicit digest thuộc APPROVED_IMAGES; mutable/unapproved refs bị từ chối trước Docker. Allowlist hiện chỉ digest PostgreSQL đã chạy CI-01: pgvector/pgvector@sha256:484e838076e04939d27d3e176e91c86eea96236126023be8d3059761122e579f. Pull/RepoDigests và actual container Config.Image/image ID được đối chiếu selection, rồi guard inspect target độc lập. Local không CI và không --image giữ accepted behavior pull pg16 rồi resolve immutable digest, không đổi default context/endpoint policy.

SVC-LOG-01 là source-based platform finding từ [runner source cố định](https://github.com/actions/runner/blob/4812b901a6bfdbca2366376b798a6c1d28c4371f/src/Runner.Worker/Container/DockerCommandManager.cs), không observed remote leak. R3 loại service pre-startup và password khỏi YAML. Docker/Compose/Gradle stdout/stderr đều capture; failed subprocess/timeout/exception diagnostics không được echo. Password và token-shaped output bị từ chối. Không coi mitigation local này là GitHub log-safety VERIFIED trước CP6.

Matrix schema chạy migration và smoke bằng hai disposable invocations riêng; regression có invocation riêng và chạy đủ integration/security/concurrency tests hiện hữu. fail-fast:false giữ evidence cả hai nhóm; smoke vẫn chạy độc lập sau migration failure nếu workflow chưa cancelled. Integration dùng một worker, Spring context cache tối đa2; assertions/fixtures không sửa. Launcher finally cleanup đúng owned container/network, kiểm tra labels/mounts trước xóa và absence sau xóa, không prune. Cleanup success không đổi failed test exit thành success; cleanup error vẫn fail job. Test subprocess dùng process group riêng; timeout/interrupt dừng process tree của invocation. SIGINT/SIGTERM chuyển vào bounded finally cleanup; repeated signals bị bỏ qua trong cleanup. Hard kill/runner termination không thể bảo đảm finally, GitHub cancellation cần runtime evidence CP6.

## Required jobs và gate

Triggers: PR vào main, push main, workflow_dispatch; bỏ develop theo GitHub Flow đã xác nhận. Không global path filters. Quality chạy Python safety/gate, inventory/compile, full unit/safety/coverage và bootJar. Integration chạy schema/regression. Contract chạy full Redocly lint/bundle. Mọi job có timeout.

backend-merge-gate dùng always(), needs quality/integration/contract và chỉ chấp nhận mọi result bằng success; integration matrix cần thành công toàn bộ. Failure/cancelled/skipped/missing/unknown đều FAIL. Không continue-on-error hoặc success thay thế khi workflow bị hủy. Local evaluator tests không chứng minh Ruleset enforcement.

## Coverage, OpenAPI và artifacts

JaCoCo data riêng theo suite; Test task không up-to-date/cache, execution file được Gradle xóa trước run. XML/HTML ở build/reports/jacoco/<suite>/; test XML/HTML ở build/test-results/<suite>/ và build/reports/tests/<suite>/. Finalizer vẫn tạo coverage khi assertions fail, không đổi test result. Không hard threshold, trung bình phần trăm hoặc merge stale execution data.

Redocly CLI 2.81.0 pin digest, readonly/network none; minimal config với struct/no-unresolved-refs bắt buộc. Lint kiểm tra YAML/duplicate keys/OpenAPI schema/internal-nested refs; bundle dereference toàn spec. Không external refs hiện hữu. Optional style warnings được ghi riêng, không suppress structural/reference errors. CI-02A phục hồi schemas từ DTO, không sửa production behavior.

prepare-artifacts --group quality|schema|regression|contract export JUnit XML đã bỏ stdout/stderr/properties và failure messages/stacks; giữ outcomes/counts/failure types. Coverage XML, inventory và OpenAPI diagnostics được allowlist. Raw logs, test HTML, coverage HTML có source, inspect/env/manifest/password/build binaries không upload. Mỗi DB invocation khởi tạo artifact-status BLOCKED; chỉ sau exact credential scan trên fresh XML/test HTML/coverage reports mới ghi PASS và SHA256 source files. Export process không cần giữ password: thiếu/BLOCKED marker hoặc source bytes thay đổi sẽ refuse. Failures có XML an toàn vẫn export failure counts; timeout/error chưa audit xong không export. JWT/GitHub-token/private-key patterns bị từ chối trước export. Không tái sử dụng marker/report của run cũ. Audit không phải DLP proof cho test code tùy ý; fixtures không được dùng dữ liệu thật. Upload chỉ khi audit success, giữ7 ngày; audit/test failure vẫn fail required job. Không production secrets/deploy; permissions contents:read, checkout persist-credentials:false, full action pins, concurrency cancellation.

## Lịch sử rollout CI-02/R3

CI-02A đã ACCEPTED; CI-02A và CI-02 là hai proposed commits riêng sau approval staging/commit. Approval R3 chỉ cho implementation/local verification. Ubuntu launcher compatibility, GitHub log safety, fork PR/cache behavior, cancellation/outcomes và gate end-to-end còn NOT_RUN. Sau authorization publication mới chạy workflow/PR, thu evidence; chưa bật Ruleset. CI-03–06, API-01, tenant suite mới và security hardening ngoài scope. US-26-AC04 giữ PARTIAL.
# API-01B private verification

The private `verify-openapi-contract` launcher action selects only the dedicated
generation source-set fixtures. It is not a `ciSuite`, does not change default
unit/integration/migration/smoke routing, and does not publish CI artifacts.
Keep its actual discovered JUnit results, exit code and own-resource cleanup
receipts under the API-01B worktree's ignored build directory. Failed test results
may have a successful credential audit; the test exit code still determines
execution failure. Native verification đã đối chiếu sáu graph: compileClasspath,
runtimeClasspath, testCompileClasspath, testRuntimeClasspath, openapiCompileClasspath
và openapiRuntimeClasspath; các cặp BootJar lịch sử giữ nguyên identity và disposition.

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

## Lịch sử API-01B CI-first preparation

Các blocker input transport/installed Linux binary ở giai đoạn chuẩn bị đã được giải
quyết bằng tracked policy và pinned acquisition/activation. Accepted current-source
qualification run 47963929760 và post-merge CI 47965738397 chứng minh baseline C1
`f6e0d6429090a833cc3651d00e91c9eca764dbc5`; không chuyển chúng thành execution tại
revision tương lai. Entrypoint durable phải có actual main dispatch receipt riêng.
Chỉ báo cáo sanitized được allowlist được upload; private raw specs/logs/fixtures,
credentials và chi tiết vulnerability không được publication.
