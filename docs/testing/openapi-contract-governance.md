# API-01C C0 — Công cụ so sánh contract độc lập

Phạm vi: CI-only, qualification cục bộ, không application/DB startup, generation, workflow, enforcement hoặc publication. Manual OpenAPI hiện tại vẫn là contract chính thức. Không nhận candidate API-01B là approved contract; không suy runtime parity, tenant isolation, financial correctness hoặc consumer compatibility từ kết quả diff.

## Baseline và trạng thái

Checkpoint bổ sung `API01C_C0_MANUAL_ADAPTER_AND_HOSTED_QUALIFICATION_PREPARATION`: owner chấp nhận bounded C0/Python verification trước đó, chưa chấp nhận actual tool qualification. Manual adapter và actual Linux harness được triển khai trong cùng bốn paths; hosted execution vẫn NOT_RUN. Trạng thái local hiện hành và bằng chứng nằm trong `build/api01c-c0/manual-adapter-r1/`, không overwrite sealed evidence C0 trước đó.

C0 được triển khai từ main `96ceef2ac3ff128a5aebac10af26a2933aadcff3`, tree `a7d9c63a11c4da04688f57c2f12da93dbd87422f`, trên branch `feat/api01c-contract-governance-c0`. Owner đã duyệt ngoại lệ B11 chỉ cho C0. C1 hosted reporting, C2 generated comparison, promotion và enforcement cần approval riêng.

Windows archive official `oasdiff_1.42.0_windows_amd64.tar.gz` có SHA-256 `c21ac4963a53db2429740608df996ee97a29db91664b5b5fedccbe06ba8560ac`, khớp discovery R1 và release metadata. Extract đúng regular member `oasdiff.exe`, binary SHA-256 `d05589d78ba81f58fb9a94724a7a4f7db911a39a40edbf1092925a15acc92162`. Không tải latest hoặc cài global dependency.

**Actual binary qualification BLOCKED:** Windows Application Control từ chối chạy executable. Không unblock, đổi policy, chạy qua môi trường khác để né policy hoặc coi source/docs là execution evidence. Flags, version output, validation/changes schemas và semantic detection chỉ được triển khai theo pinned upstream source, chưa qualified trên binary thật. Python protocol tests dùng mô phỏng có nhãn rõ ràng; không chứng minh engine phát hiện breaking changes. Linux và hosted execution NOT_RUN.

## Inputs và trust boundary

`ci/openapi-governance.json` là seed policy C0, không phải policy đã accepted/published trên main. Pins được kiểm tra với constants của helper; không cho waiver, severity override, arbitrary flags hoặc đổi tool version. Release commit: `4f4be2455f22b81560263486f1686ee7b0b0b620`.

`load_baseline_policy(repo, base_revision, candidate_revision, expected_sha256)` chỉ đọc Git objects với full immutable SHA. Policy phải tồn tại tại base, khớp trusted digest và có cùng bytes tại candidate. Missing base policy hoặc candidate policy change đều fail closed; thay policy cần reviewed rollout riêng. Không lấy policy từ head rồi coi là trusted. Future C1 cũng phải chạy helper/pins từ trusted source; candidate không được thay helper để tự đánh giá chính nó.

CLI C0 có `qualify` cho fixtures và `compare` cho immutable Git objects. Trong `qualify`, `--policy-sha256`, `--base-sha256`, `--candidate-sha256` là trust anchors do operator cấp từ nguồn độc lập; tính lại từ file không tin cậy rồi truyền vào không tạo provenance. `compare` yêu cầu `--repo`, full `--base-revision`, full `--candidate-revision`, trusted `--policy-sha256` và chỉ đọc policy/manual objects ở revisions đó; từ chối mọi local/candidate policy override. Baseline hiện chưa có seed policy C0 nên compare mode fail closed. Cả hai mode vẫn qualification-only, chưa là hosted event identity adapter hoặc merge gate. C0 qualification dùng synthetic JSON fixtures; immutable official manual source chỉ được đọc làm baseline/provenance hoặc kiểm tra unsupported-input fail-closed. Không dùng private B output.

JSON OpenAPI 3.0.x là input format hiện hỗ trợ. Duplicate members/nonfinite values/invalid shape/external hoặc unresolved `$ref` bị từ chối trước subprocess. Recursive internal refs hợp lệ được giữ nguyên, không tự dereference hoặc sửa semantic values. Pinned tool `validate` vẫn phải kiểm compliance đầy đủ sau preflight; preflight không thay full validator hay required Redocly trong CI hiện hữu.

**Manual adapter hiện hành:** `bundle_manual` đọc toàn bộ regular Git blobs trong approved root `docker/swagger/` ở full immutable revision, đối chiếu blob OID với bytes và lập source manifest. Symlink/submodule, path ngoài root, tên không hỗ trợ, size/file-count vượt policy đều bị từ chối. Config lấy riêng từ trusted main `96ceef2…`, yêu cầu Git-byte SHA-256 `00969920855f7be3cd2ed4f68d751d9365097b625a0b7e562f98c6d829cb5e78`; không lấy candidate config hoặc working-tree config có thể đổi line endings.

Image Redocly/CLI 2.81.0 giữ exact digest từ existing validator. Adapter không sửa hoặc gọi generated-contract mode của shared script vì mode đó cần B run identity/working-tree mounts. Thay vào đó tái sử dụng cùng image, required config và `lint`/`bundle` technology trên isolated immutable inputs. Image phải có sẵn ở local Linux Docker default unix endpoint; `--pull never`, không tự acquire/pull trong execution phase.

Trước bundling, Node guard trong pinned image dùng dependency `yaml` đã thuộc image để parse tài liệu, không thêm parser host/production. Guard kiểm mọi `$ref` trong manifest, chỉ cho fragment và relative file đã có trong approved root; chặn remote URI, absolute/encoded/unknown reference, root traversal và `$dynamicRef`. YAML parser error/warning, duplicate keys hoặc aliases không hỗ trợ bị từ chối, không âm thầm sửa nghĩa. Availability của bundled parser/module path cần được chứng minh trên image thật khi hosted qualification, không được tự install fallback nếu thiếu.

Chuỗi bắt buộc: reference guard → exact version → required YAML lint → JSON bundle không dereference/strip semantic fields → JSON/internal refs preflight → required JSON lint → comparison. Docker containers dùng network none, read-only root/mounts, cap-drop, no-new-privileges, resource limits và owned CID/label cleanup; image/config/source/bundle hashes được giữ riêng. Python preflight không thay required lint. Cleanup/provenance thất bại không được thành compatible.

`compare` vẫn yêu cầu baseline-owned seeded policy; không fallback nếu base chưa có policy. Action `manual` chỉ dùng cho C0 reviewed seed qualification: explicit local policy + independent reviewed digest, immutable base/candidate Git inputs và pinned trusted config. Ví dụ thêm vào CLI qualify options: `manual --policy ci/openapi-governance.json --policy-sha256 <reviewed-digest> --repo . --base-revision <full-sha> --candidate-revision <full-sha> --tool-archive <approved-linux-archive> --platform linux-amd64 --report-dir <fresh-private-output>`. JSON fixture action `qualify` vẫn từ chối YAML trực tiếp.

Các bundle/provenance receipts là private. Derived reports chỉ thêm hash/revision fields phân biệt source YAML, full input manifest, referenced-file manifest, trusted config, validator image/version/guard, validation reports và bundle. Comparison binary identity/result là dimension riêng. Chưa có actual YAML→Redocly→JSON→oasdiff PASS cho tới khi hosted execution diễn ra.

## Fixed subprocess protocol

Archive phải đúng tên và pinned digest; không downloader, shell command passthrough, Git fetch fallback hoặc resolver network. Chỉ extract một executable regular member vào owned temporary directory, không `extractall`. Băm binary trước mỗi invocation. Child environment loại proxy/token/oasdiff config, dùng fresh cwd và explicit config `{}` để tránh ambient ignore/severity/config. Không bật `--open`, custom checks, external refs, auto-upgrade, ignore files hay external service. Đây là defense-in-depth ở input/command level, không phải OS network sandbox đã được chứng minh.

Protocol dự kiến, còn phải qualify thực:

1. `oasdiff --version --config <owned-empty-json>` — yêu cầu exact version output.
2. Với từng input: `oasdiff validate --format json --fail-on WARN --allow-external-refs=false <owned-input> --config <owned-empty-json>`.
3. `oasdiff breaking --format json --fail-on WARN --allow-external-refs=false <base> <candidate> --config <owned-empty-json>`.
4. `oasdiff diff --format json --allow-external-refs=false <base> <candidate> --config <owned-empty-json>` — structural diagnostic, không tự làm semantic detector.

Exit 0 + strict empty breaking array mới có thể cho `NON_BREAKING_DECLARED_CONTRACT`; không đồng nghĩa no differences. ERR findings → BREAKING; WARN-only → UNKNOWN. Nonzero bất thường, malformed/unknown schema, exit/result contradiction, diagnostics, timeout và OS denial không được map thành compatible. Semantic validator WARN/ERR chặn comparison. Original child exits được giữ; raw stderr/messages không vào derived report.

Timeout 30s mỗi invocation, input/output cap 8 MiB, archive/executable cap 100 MiB. Output được spool vào temporary files, chỉ đọc bounded bytes sau child exit; cap hiện không phải hard realtime disk quota. Không claim hostile-tool containment hoặc hard-termination cleanup đã verified. Qualified binary phải được coi là trusted executable; OS process-tree containment/cancellation thuộc future platform qualification.

## Reports và lệnh local

Destination phải chưa tồn tại, không symlink parent; chỉ ba derived files: `result.json`, `changes.json`, `summary.md`. Reports có schema-bound codes/counts/hashes, opaque change IDs; không raw specs, paths, rule messages, examples, credentials hay tool logs. C0 chỉ ghi private ignored build; safe report schema không phải authorization để public upload. Failure không overwrite stale reports. Public current-invocation artifact export vẫn thuộc C1 riêng.

Ví dụ sau khi environment cho phép binary và operator có trusted digests:

```powershell
python scripts/contract-governance.py qualify --policy ci/openapi-governance.json --policy-sha256 <trusted-policy-sha256> --base build/api01c-c0/fixtures/base.json --base-sha256 <trusted-base-sha256> --candidate build/api01c-c0/fixtures/candidate.json --candidate-sha256 <trusted-candidate-sha256> --tool-archive build/api01c-c0/tools/oasdiff_1.42.0_windows_amd64.tar.gz --platform windows-amd64 --report-dir build/api01c-c0/reports/fresh-invocation
python -m unittest discover -s scripts/tests -p test_contract_governance.py -v
```

CLI exit: 0 = no breaking detected trong phạm vi declared-document qualification; 1 = comparison/validation/provenance/tool outcome không cho phép kết luận đó; 2 = input/report setup bị từ chối. Không có option bypass hoặc executable waiver. Không rerun binary khi OS policy vẫn chặn.

## Hosted C0 qualification — chuẩn bị, chưa được phép chạy

`scripts/tests/test_contract_governance.py --actual-linux ...` là opt-in runner độc lập với unittest discovery, không mock engine. Nó yêu cầu Ubuntu 24.04 x86_64, nonroot, isolated network namespace khác host, không có outbound route, reviewed source commit/policy digest và exact Linux archive. Flags/help/schema/exit 101/102, direct external-ref refusal, actual additive/breaking/required/type/removal fixtures, provenance/missing-tool negatives, repeat deterministic reports và hai fresh manual comparisons đều bắt buộc. Các case chưa tới do failure được ghi NOT_RUN, không suy ra PASS. Raw CLI/Redocly diagnostics ở private directory; exporter audit chỉ cho ba fixed-schema derived files, bind invocation/source/policy.

Exact proposed workflow và publication prerequisites nằm trong ignored `build/api01c-c0/manual-adapter-r1/`. Workflow tracked path tương lai `.github/workflows/openapi-c0-qualification.yml` chưa được tạo. Trigger đề xuất `push` lên dedicated qualification branch, không phải workflow_dispatch trên nhánh chưa tồn tại ở default branch. Nguồn thực thi là commit C0 đã review/pin riêng; workflow-only commit được review sau để không có self-referential commit-SHA placeholder. Source hashes phải khớp trước khi chạy helper. Acquisition có network chỉ cho pinned release/image; execution trong offline namespace và Redocly network-none, không arbitrary ref resolution.

Không chạy Linux/Docker/oasdiff hoặc hosted workflow ở checkpoint local này. Module availability, actual CLI/schema semantics, normal/abnormal owned cleanup và network containment đều cần hosted evidence. `--audit-actual` là schema/current-invocation audit, không biến FAIL/NOT_RUN thành PASS; workflow qualification failure vẫn phải fail job. Existing CI/gate/rulesets không đổi.

## C1 handoff

C0 local adapter đã có Python regression nhưng actual execution còn chờ hosted approval/evidence. Sau C0 actual qualification mới trình riêng C1 non-enforcing report rollout, immutable event base/head/trusted policy/helper binding, least permissions/pinned actions, audit và fixed derived export. Giữ workflow lỗi là lỗi; không blanket continue-on-error hay nối required gate ở C0. Không sửa launcher, shared validators, official YAML hoặc B source.

Tenant R2 bounded implementation đã được owner xác nhận tích hợp PR67; closure receipt và private deferred-work preservation được tham chiếu trong ignored C0 evidence. Canonical documentation closure/LPM là outstanding riêng, chưa sửa. Financial-report follow-up vẫn planning-only/NOT_RUN; C0 không nhận ownership hoặc sửa production findings.

## C0-Q01/Q02 — recoverable qualification schema v2

Authorization `API01C_C0_FINAL_EVIDENCE_HARDENING_AND_LOCAL_COMMIT` chỉ harden qualification evidence, không thay policy/comparison semantics/golden bytes. Reports vẫn đúng ba files; current-invocation/source/policy binding và canonical JSON/LF bytes giữ nguyên. `result.json`/`changes.json` dùng schemaVersion 2; v1 receipts giữ làm lịch sử.

Q01 auditor có oracle độc lập cho đúng 33 IDs và chín semantic expectations. Nó kiểm observed outcome, exact child exits và MATCH/MISMATCH/NOT_RUN reason; đối chiếu receipt với case, fixture hashes, tool identity và policy. Non-breaking phải có successful validation/comparison exits; tool error không thể tự nhận compatible. Duplicate/missing/NOT_RUN hoặc contradiction không thể cho aggregate PASS. Flag/version/reference checks còn các side conditions do trusted runner quan sát; MISMATCH không được chuyển PASS chỉ vì exit code bằng 0.

`result.json` có thêm `diagnostic` và `evidence`:

- Diagnostic chỉ fixed stage/reason/case enums; không message/exception text/path. Stage phân biệt ENVIRONMENT, SOURCE, TOOL, SEMANTIC, REFERENCE, MANUAL, FINALIZE; failed case ID và observed outcomes/exits cho biết checkpoint cần xử lý.
- Tool/interpreter identities giữ version và executable/archive/help/schema hashes. Redocly có pinned image digest, observed image Id/version và bundled parser version; missing dimensions giữ NOT_RUN/UNKNOWN.
- Bốn successful manual-pipeline receipts giữ source revision/YAML hash, full source manifest, opaque per-file identities/blob/hash/size, opaque referenced-file relationships, trusted config, image/parser/guard, bundle và required validation hashes/exits. Auditor đối chiếu source với immutable Git objects và trusted config/image. Không chỉ lưu một manualReceiptSha256 thiếu dữ liệu để review.
- Comparison receipts giữ safe schema-bound outcome/code/exits/hashes/opaque changes; deterministic pairs ghi cả hai receipt hashes và EQUAL/DIFFERENT, phải khớp receipts thực. Manual bundle/receipt hashes được reconcile với manual inputs.
- Owned cleanup resources chỉ có opaque ID, inspect/remove exit và fixed outcome. ABSENT_OBSERVED cần inspect trả absent; removal exit 0 chỉ là REMOVAL_ACKNOWLEDGED_ABSENCE_UNKNOWN nếu chưa có inspect sau đó. Không thấy CID/observation → UNKNOWN, không suy absence từ `--rm`. Scope chỉ owned resources. Abnormal cleanup và hostile-process containment luôn NOT_RUN trong protocol này.

Schema acceptance không là cryptographic attestation của runtime; nó dựa trên reviewed immutable runner và thực thi tool thật trong future hosted run. Technical 33-case PASS không tự nghiệm thu các cleanup dimensions vẫn UNKNOWN hoặc limits NOT_RUN. Strict public audit từ chối unsafe fields, mismatched identities, contradictory observations/receipts và invalid diagnostic codes trước export. Không dựa vào private ephemeral logs để review những chiều identity/outcome đã nêu. Actual Linux/tool/manual qualification vẫn NOT_RUN cho tới khi được phép chạy.

## R3 — owner-approved native101 disposition và inventory correspondence

Authorization `API01C_C0_R3_FINALIZATION_PUBLICATION_AND_HOSTED_EXECUTION_APPROVED` thay đổi riêng native application-level101 acceptance criterion. Historical R1/R2 inventory33 và disposition gốc được giữ trong sealed receipts; không chuyển historical `INVALID_FLAG_EXIT_101` thành PASS.

Active R3 có **32 required cases**: giữ nguyên32 IDs còn lại; `INVALID_FLAG_EXIT_101` chuyển sang explicit evidence disposition **NOT_QUALIFIED / NO_REPRODUCIBLE_CLI_PATH_ESTABLISHED**, không phải native success. Auditor bắt buộc kiểm đúng disposition này; candidate không được tự đổi thành PASS hoặc waiver khác. Pinned source phân biệt parser/general error100 và application invalid-flags101; chưa thiết lập public CLI path tái lập101.

Native invalid-option và invalid-enum probes dùng valid comparison operands, chỉ thay một argument, expected100 theo pinned upstream tests. Required `UNSUPPORTED_TOOL_EXIT_FAILS_CLOSED` đối chiếu parser-option100; classifier regression vẫn bắt buộc từ chối101 và mọi unexpected exit khác, không cho kết luận compatible. Đây là correspondence/rationale được owner duyệt, không thay semantic golden outcomes hay validation requirements.

Tám supplementary probes tách khỏi32 required cases: ROOT_VERSION_STANDALONE, ROOT_VERSION_CONFIG, ROOT_LONG_VERSION_CONFIG, VALID_COMPARISON, PARSER_UNKNOWN_OPTION, PARSER_INVALID_ENUM, MISSING_COMPARISON_OPERAND, NODE_STARTUP. Tất cả vẫn cần observations hợp lệ để qualification aggregate PASS; supplemental probes không thay golden/reference/manual cases. Standalone version dùng pinned-upstream `-v`; config/version combinations giữ dạng explicit native probes. Reference/parser bootstrap failure vẫn là failed qualification dimension. Actual R3 results cần hosted evidence, không suy ra từ local synthetic tests.

## R4 — independent reference parser và owned output

Authorization R4 giữ32 required cases và native101 NOT_QUALIFIED. Các đoạn R1–R3 phía trên là checkpoint lịch sử. Preflight parser hiện dùng official `yaml@2.8.2`, Node requirement `>=14.6`, không runtime/optional/peer dependencies. Tarball cố định `https://registry.npmjs.org/yaml/-/yaml-2.8.2.tgz`; SHA-256 `bf99551503fa80b353bab949227e18bd05f28b4f3117b593614f478e37c443b2`, registry SHA-1 `5694f25eca0ce9c3e7a9d9e00ce0ddabbd9e35c5` và SHA-512 integrity được lock trong policy. Canonical233-file content manifest SHA-256 `a2388a2284bc4ea52c010f068c7a01a384717783b27518d21a8584294a275a63`.

Acquire trước offline execution; helper kiểm identity rồi materialize regular files vào fresh owned directory, reject traversal/link/device/duplicate/oversized archive entries. Không npm install, scripts hoặc dependency resolution. Parser mount read-only tại `/parser`, load explicit public package entry `/parser/package/dist/index.js`; guard kiểm từng file hash trước khi require. Parser chỉ làm reference preflight với strict unique keys, alias restrictions, input identity và reference containment; không thay Redocly image hoặc full YAML lint → JSON bundle → JSON lint. Parser archive/content hashes được bind vào manual provenance và strict auditor. Manual/compare CLI cần thêm `--parser-archive <verified-yaml-2.8.2.tgz>`.

Pinned OCI image config mặc định root; với cap-drop ALL, root không có DAC override để ghi output directory mode755 thuộc runner khác UID. R4 chạy container bằng exact UID/GID của nonroot host runner, kiểm owned output owner/group và mode700. Input/guard/config/parser mounts vẫn read-only, rootfs read-only, network none, các resource/capability/cleanup guards giữ nguyên. Node probe ghi file mode600 và host đối chiếu regular-file bytes/link count; structured proof gồm actual UID/GID, ownership/modes và các readonly-mount checks. Không privileged/chmod777 hoặc writable input mounts.

R4 có chín supplementary probes: thêm VALID_DIFF_COMPARISON làm baseline cho PARSER_INVALID_ENUM; chỉ bổ sung `--exclude-elements xxx` vào valid diff command theo pinned upstream example. Có stdout usage vẫn có thể là valid parser-error evidence; enum reason phải đúng, unknown-option không được coi enum PASS. Root `-v` là operational version path. R3 đã quan sát cả version+config combinations exit100; R4 ghi expected100/empty stdout/bounded OTHER diagnostic cho exploratory combinations. Điều này không tạo compatible API result: semantic commands vẫn giữ trusted explicit config, unexpected exits/diagnostics vẫn fail closed. Không đổi golden fixture bytes, severity hoặc waiver policy. Actual R4 acceptance đòi hỏi hosted evidence riêng.


## C0 accepted baseline và C1 manual report-only

C0 R4 đã được owner nghiệm thu theo bounded revised criteria, source
`82cf6f96732e2d539bc5ba0a7212c785e4d85f91`, qualification run `47840715841`.
PR #68 được merge bằng two-parent commit
`01a0a19bbc853a0a4ec4ced310d889fbe31ed460` (tree
`7a408024cf99cd0837c177c2b02723e89880b332`); post-merge CI
`47857335043` successful. Các checkpoint lịch sử phía trên vẫn là evidence tại
thời điểm thực hiện, không được suy diễn thành kết quả mới.
Native application exit101 giữ **NOT_QUALIFIED**. Abnormal cleanup và hostile-process
containment giữ **NOT_RUN**. Hosted Python counts của qualification R4 vẫn UNKNOWN;
normal repository CI counts là evidence riêng.

C1 chỉ so sánh official manual `docker/swagger/openapi.yaml` cùng approved
`docker/swagger/` reference root tại immutable revisions. Không dùng generated
candidate, không promote YAML, không tuyên bố runtime parity, consumer compatibility,
tenant isolation, financial correctness hay application security.

### Event và trust boundary

Permanent `.github/workflows/openapi-report.yml` chỉ nhận normal `pull_request`
(opened, synchronize, reopened, ready_for_review) targeting main, repository
`DonThuanUIT/family-management-backend`. Adapter kiểm numeric PR identity,
full base/head/execution SHA, `refs/pull/<number>/merge`, exact two merge parents,
Git object availability và approved C0 ancestry. Fork identity không được thay
base repository; fork operation thực tế chưa được hosted qualification riêng.
Không dùng mutable refs làm comparison input; checkout full history để lấy Git objects.
Push-main và workflow_dispatch không được permanent workflow hỗ trợ.

Qualification riêng chỉ nhận push vào
`qualification/api01c-c1-reporting-r1`: workflow-only child phải có đúng source
commit làm parent, source phải có approved main làm parent; delta child đúng một
`.github/workflows/openapi-c1-qualification.yml`. Actual unchanged comparison là
approved main versus source commit, không giả làm pull_request. Temporary workflow
không thuộc source PR. Synthetic negatives được ghi riêng với actual comparison.

Trusted C0 helper được lấy bằng Git blob tại
`01a0a19bbc853a0a4ec4ced310d889fbe31ed460`, SHA-256
`71b8065c45ab15b4e02f84e40e4a2a779e6a48827df5172b49a8b1ac7af582d3`,
không execute candidate helper hoặc checkout bytes bị đổi line endings.
Policy trust anchor là approved baseline-owned SHA-256
`e9d1a23e6cc8e49dcef8a36d61410f9265890e7d540583b2e1a1824eb85a4795`.
`compare_immutable` kiểm base policy và exact candidate correspondence trước
bundle. Missing/modified baseline fails closed; candidate policy changes trả
`CANDIDATE_POLICY_CHANGE_REQUIRES_SEPARATE_ROLLOUT`. Không reviewed-seed/manual
fallback, không digest candidate policy để tự cấp quyền waiver.

Workflow definition/inline C1 adapter trên pull_request vẫn chịu candidate control.
Readonly contents permission, pinned actions, persist-credentials false, no secrets
và không pull_request_target giới hạn quyền của job; C1 **không phải trusted
required enforcement boundary**. C2 cần approval riêng, trusted orchestration,
accepted contract baseline, qualification failure policy và review required checks.
Không sửa hoặc thêm dependency vào existing backend-merge-gate trong C1.

### Runtime và report safety

Pins giữ C0: Python 3.12.12 / Ubuntu 24.04 x86_64; oasdiff 1.42.0 official
linux-amd64 archive SHA-256
`38e86350eac8a1cb6e0dfe2e87b0fee04ebb44f552e2db693ce7284cbaed9462`,
extracted binary SHA-256
`72c03c2a10423f9f897d4eb68b60e21752da0bf92e3c211f4f54e2834e5cbe0c`;
Redocly CLI 2.81.0 image và yaml 2.8.2 archive/content manifest giữ exact policy.
Acquisition chỉ official pinned artifacts trước offline execution. Comparator chạy
network namespace riêng; Redocly giữ default local Docker guards, exact nonroot
UID/GID, network none, readonly mounts/rootfs, capability/resource limits và normal
owned cleanup. Không cài dependencies, không application/DB/live-consumer startup.

C1 có export schema riêng: result identity binds current run-attempt, base/candidate/
execution/trusted revisions, helper/policy/archive/binary/parser hashes. Comparison
receipt giữ C0 strict fields, manual source/bundle hashes và actual child exits.
C1 auditor đối chiếu exact fields/enums/types, outcome/exit, policy/tool identities,
manual revision/bundle correspondence, canonical JSON và fixed summary. Success
phải có full successful child exits; BREAKING phải giữ breaking exit và ERR finding.
Missing/acquisition/policy/validation failures dùng fixed safe code + UNKNOWN,
không tạo compatible result. Raw tool text, schema/example/path và exception text
không được export. Provenance/audit failure chỉ fixed console code, không upload
fallback.

Fresh owned directories chỉ chứa đúng `result.json`, `changes.json`, `summary.md`.
Auditor reject symlink/reparse parent, hardlink, nonregular/oversized/extra/missing
files, duplicate JSON keys, stale identity, noncanonical bytes và sensitive patterns.
Audited bytes được snapshot sang fresh export directory, re-read và re-audit bằng
same event identity cùng exact hashes trước pinned upload-artifact. ZIP cần độc lập
reconcile đúng ba names/bytes/hashes; retention 7 ngày. Không publish private logs,
raw contracts hoặc runtime artifacts.

Breaking/tool failure làm comparison step failure, safe audited upload vẫn có thể
chạy với always(); original failed step giữ workflow failure. Không blanket
continue-on-error và không kết nối repository required checks. Tool/provenance/
validation/audit failure không thể được diễn giải thành no-breaking-change.

### Verification và giới hạn

Local DB-free tests gồm unchanged/additive/breaking protocol, policy/history/event/
helper substitution negatives, report schema/freshness/link/size/tamper refusal,
breaking report recovery và gate isolation. Đây là synthetic protocol tests;
accepted C0 real golden semantics không được thay bằng mocks. POSIX-only guards
được exercise trên hosted Ubuntu; Windows không chứng minh Linux execution.
One bounded hosted qualification phải chạy actual immutable official manual compare,
strict export audit và independent downloaded ZIP correspondence. Sau success mới
mở source-only PR và theo dõi normal five-job CI cùng reporting riêng. Không tự
rerun/correct hosted failures, không merge và không truy cập API01B.
C1 source acceptance, serialized main integration và C2 vẫn cần owner decision riêng.
