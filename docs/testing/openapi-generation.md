# API-01A — OpenAPI generation riêng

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

The historical R1 reconciled worktree was `backend-api01b-corrected-r1`, branch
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

## API-01B CI foundation — giới hạn giữ nguyên

The foundation milestone is separate from final consumer compatibility, security acceptance and official YAML promotion. All 305 publication dispositions remain HOLD. Actual Dart diagnostics and broader platform/consumer claims remain NOT_RUN/OPEN follow-ups.

`canonical_form_candidate` constructs a private review artifact for the exact settlement JSON and multipart handler signatures. Canonical named text parts are described alongside observed query-only multipart compatibility. Existing `file`/`files` aliases remain; duplicate conflicts and storage behavior are not approved guarantees. This projection is not an accepted metadata override.

Historical metadata retains all 176 records plus declarative `witnessIntent` selectors. `contract_fixture` freezes current launcher-audited runtime/JUnit/fixture bytes. `refresh_metadata` derives per-generation witnesses under ignored build outputs; unsupported targets move to HOLD. Review validates original intent, source/dependency binding and exact audit/JUnit chain. Historical receipts never become current PASS evidence.

Ở checkpoint chuẩn bị lịch sử, `verify-ci` bị BLOCKED bởi input transport và Linux binary identity. Các prerequisite này đã được qualified trên native runner; invocation hiện hành phải qua durable dispatch bên dưới với expected identities được duyệt độc lập. Không tự gọi CLI thiếu envelope hoặc chuyển receipt lịch sử thành current proof.

## Qualification on-demand trên main

1. Xác định exact eligible main commit/tree từ GitHub và đối chiếu PR/checks đã duyệt.
   Đọc full Git history. Từ một checkout sạch, độc lập và tin cậy của revision này,
   đối chiếu raw Git blobs/attributes; kiểm tra current policy, 693 source correspondence
   records, immutable C0/C1 provenance và pinned tools/images. Không tái sinh expected
   inventory từ working bytes bất kỳ. Nếu source thay đổi, phải review chính xác delta
   và explicit policy/correspondence update trước khi qualification, hoặc ghi NOT_QUALIFIED.
2. Reviewer chạy các hàm read-only `source_fingerprint()` và `ci_policy_fingerprint()`
   trong `scripts/openapi.py` trên exact native Git-byte checkout (LF/approved attributes),
   ghi riêng expected source/policy SHA256. Review SHA256 của raw Git blob
   `.github/workflows/api01b-qualification.yml`, cùng source commit/tree. Các giá trị
   này phải được duyệt ngoài qualification job; không lấy digest do cùng untrusted job
   tự tính rồi coi là trust anchor. Python regression fixtures không cập nhật các anchors này.
3. Sau workflow đã có trên default branch và normal CI xanh, operator được duyệt gọi:

   ```sh
   gh workflow run api01b-qualification.yml --ref main \
     -f source_commit="$REVIEWED_MAIN_SHA" -f source_tree="$REVIEWED_TREE" \
     -f source_fingerprint="$REVIEWED_SOURCE_SHA256" \
     -f policy_fingerprint="$REVIEWED_POLICY_SHA256" \
     -f workflow_sha256="$REVIEWED_WORKFLOW_SHA256"
   ```

   Workflow/source là cùng actual immutable `GITHUB_SHA`; `GITHUB_WORKFLOW_SHA`,
   workflow ref, checkout blob, reviewed workflow digest và actual tree phải khớp.
   Không fictitious workflow-only child và không self-referential commit hash trong YAML.
   Không dùng untrusted candidate qua pull_request_target, arbitrary ref hay fallback.
4. Trước activation, dùng standard system Python không private loader hoặc BOOTSTRAP_V1
   marker; durable admission kiểm tra exact event/ref/source trước acquisition.
   Activation hiện hữu chỉ bật ACTIVE_PRIVATE_V1 sau verified pinned SDK/runtime.
   Guard bootstrap của historical push mode và guard helper/loader không thay đổi.
5. Mỗi invocation dùng fresh runner workspace, job-private caches/builds/temp và DB/run IDs.
   Cần Docker rootful local Unix socket, native Ubuntu24.04 x86_64, pinned JDK25.0.4.1,
   CPython3.14.8, Gradle9.7.1 và approved image digests trong policy. Không thay bằng
   Windows Docker Desktop/WSL2, shared database hay cached runtime evidence.
6. Yêu cầu đủ 19 checkpoint; hai FORM invocation độc lập (50 HTTP và50 state assertions),
   352 fresh verified witness chains, private/FORM validation, determinism và own-resource
   cleanup. Expected parity BLOCKED với đúng24pending/305HOLD là checkpoint technical
   đã kiểm chứng refusal, không là full API compatibility acceptance.

Safe output chỉ gồm `build/api01b/ci-hosted/safe/summary.json` và `identities.json`,
artifact `api01b-qualification-summary-<run_id>-<attempt>`, giữ7ngày. Audit schema,
source/workflow/run identities, exact hashes và credential patterns trước upload;
raw specs/logs/runtime receipts/fixture payload không upload. Private diagnostic
failure không được biến thành PASS. Hard kill, runner termination, abnormal cleanup
và hostile-process containment vẫn ngoài guarantee đã qualified.

Source/policy stale: dừng qualification, giữ evidence; review delta và authorized
eligible-revision policy riêng. Witness stale: không reuse hoặc đổi nhãn witness cũ;
chỉ pipeline fresh fixture/refresh mới được tạo witness cho source hiện tại. Ordinary
feature PR không cần qualification/witness refresh tự động. Native dependency và
BootJar comparisons đã được nghiệm thu giữ nguyên exact historical source identities;
không chạy lại chỉ vì một merge SHA khác nhưng cùng tree. Mọi thay đổi có ảnh hưởng
cần quyết định freshness riêng. Consumer/security/financial acceptance vẫn độc lập.
