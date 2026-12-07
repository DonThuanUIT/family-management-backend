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
# API-01B — private contract review on the pinned baseline

The API-01B worktree is `ci-worktrees/backend-api01b`, branch
`feat/api01b-contract-parity`, baseline `a7acf47c017e7f5cb95b073993619f2cfdf00dd6`.
Its build output, run logs and discovery copies stay under its own ignored `build/`.
The original discovery input and API-01A publication worktree remain read-only.

Run `openApiAnnotationCompatibilityTest` with the approved JDK to compile and load
common annotation usage with both Swagger artifact orders. These generation-only
tests do not enter ordinary test discovery or the production BootJar.

`python -X utf8 -B scripts/test-db.py verify-openapi-contract --image <approved digest>`
dispatches only `openApiContractParityTest` through the existing disposable database
guard. It does not accept arbitrary tasks or commands. Fixtures retain the full
Spring context, real filters, binding, validation and mapper. Direct exporter and
serialization observations do not prove HTTP endpoint behavior, database monetary
roundtrip or actual Dart decoding.

After fresh two-run generation, run
`python -X utf8 -B scripts/openapi.py review --run-id <16 hex digits>`.
The reviewer checks the complete runtime declarations against explicit boundary
rows, preserving literal paths, handlers and media overloads. Unknown, removed or
changed mappings fail closed. Source hashes bind the boundary to current code.
The raw generated document is retained as an independent comparator; validated
metadata writes only a private `contract-candidate.json`.

The metadata resource has an explicit applied-entry list and a separate list of
pending discovery candidate IDs. A pending candidate is never applied. Supported
operation-field additions/replacements require exact operation, handler, source,
test, dependency and fixture receipt identities, observed values, and resolved
owner intent. Unsupported schema implication or targets fail rather than falling
back to an inferred value. JSON Schema equivalence is not implemented by this
reviewer. M–R, G–R and M–G remain separate, with unresolved comparisons UNKNOWN.

All initial boundary decisions are HOLD. This includes the five absent manual
operations, backup/admin routes, legacy documentation and webhook publication.
No partial consumer projection is emitted. `ci/validate-openapi.sh --consumer <run>`
records the private review and exits nonzero while projection decisions remain
open. Default official-manual validation and `--generated` retain their original
behavior. Neither a candidate nor a successful structural check promotes YAML.

The reconciled active worktree is `backend-api01b-corrected-r1`, branch
`integration/api01b-corrected-main-r1`, based on corrected main
`9676da6de41e87684660388a5a1b6cefc1800f9f`. The original API-01B checkout is a
preserved recovery/reference, and its historical results retain their old identities.

Private `--candidate <run>` mode revalidates discovery/source/runtime provenance,
then validates `contract-candidate.json` in a separate `candidate-validation/`
directory. It never emits an approved consumer projection. Metadata observations
must link to a successful targeted JUnit case, immutable audited fixture bytes and
the corrected launcher's `isolated-current-invocation` receipt. Self-claimed PASS
JSON without that chain is insufficient.

The conditional R1 status-only action may move an observed POST creation response
from 200 to 201 only when that exact operation already has manual201 intent,
current source bindings and audited full-context runtime proof. It preserves the
remaining response schema/media and leaves other semantic verdicts unresolved.
This private G-R correction grants no publication or boundary disposition.
`python -X utf8 -B scripts/openapi.py verify-parity --run-id <run>` writes a
separate semantic gate and exits nonzero while any required axis, pending metadata
or owner projection decision remains unresolved. Successful report generation or
candidate linting must not be presented as full contract-parity acceptance.

Linux execution, actual Dart decoding, external live tests, upstream baseline
integration and official contract publication require their separate gates.
Windows results cannot establish these outcomes. Keep failed-run logs and JUnit
receipts before rerunning; never rewrite an earlier failure as a pass.

### API-01B R2 private verification boundary

`API01B_CONTRACT_PARITY_R2` uses the existing fixed contract launcher and per-run credential audit.
The private candidate ledger now has 172 applied target-specific records and 28 deferred candidates.
Raw generation remains independent. All 200 original candidate IDs, 305 publication HOLD rows,
and 557 historical warning dispositions must remain traceable; these counts do not grant acceptance.
Bearer records prove authentication requirements only. Role, tenant and publication policy are separate.
R2 synthetic two-clan fixtures observed client-selected clan context on invitation/export routes;
production fixes require separate scope. JSON/multipart requiredness has an OAS3 single-operation
representation decision still open. Linux, actual Dart and external-consumer acceptance remain open.
Evidence and immutable receipts are isolated under `build/api01b/contract-parity-r2/`.
Final BootJar verification must preserve the historical accepted pair and review any new pair separately.

## API-01B CI foundation candidate

The foundation milestone is separate from final consumer compatibility, security acceptance and official YAML promotion. All 305 publication dispositions remain HOLD. Actual Dart diagnostics and broader platform/consumer claims remain NOT_RUN/OPEN follow-ups.

`canonical_form_candidate` constructs a private review artifact for the exact settlement JSON and multipart handler signatures. Canonical named text parts are described alongside observed query-only multipart compatibility. Existing `file`/`files` aliases remain; duplicate conflicts and storage behavior are not approved guarantees. This projection is not an accepted metadata override.

Historical metadata retains all 176 records plus declarative `witnessIntent` selectors. `contract_fixture` freezes current launcher-audited runtime/JUnit/fixture bytes. `refresh_metadata` derives per-generation witnesses under ignored build outputs; unsupported targets move to HOLD. Review validates original intent, source/dependency binding and exact audit/JUnit chain. Historical receipts never become current PASS evidence.

`python -B scripts/openapi.py verify-ci --inputs ci/api01b-inputs.json --image pgvector/pgvector@sha256:484e838076e04939d27d3e176e91c86eea96236126023be8d3059761122e579f` is a prerequisite boundary, not an operational hosted pipeline yet. It intentionally refuses runtime until exact durable input delivery and installed Linux binary identities are approved. The transport adapter and end-to-end hosted orchestration remain BLOCKED, not implemented or verified. No private raw evidence transport is authorized.
