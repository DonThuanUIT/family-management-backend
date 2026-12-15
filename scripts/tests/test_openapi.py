"""Behavioral checks for private candidate handling; no Docker or business services."""
import importlib.util
import functools
import hashlib
import re
import stat
from types import MappingProxyType
import io
import tarfile
import copy
import json
from pathlib import Path
import tempfile
import subprocess
import os
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("api01", Path(__file__).resolve().parents[1] / "openapi.py")
api = importlib.util.module_from_spec(spec)
spec.loader.exec_module(api)


# Tool-behavior fixtures are immutable accepted inputs, not mutable developer source.
REGRESSION_FIXTURE_REVISION = "ab34f6c81c4493e46c4dfd363301708d3fbffc50"
REGRESSION_FIXTURE_TREE = "fe72b70fc337e7e74b063c4bcc33a1fe8a89ff5f"


@functools.lru_cache(maxsize=1)
def historical_fixture_files():
    """Read raw immutable objects; Git checkout/archive newline settings are irrelevant."""
    repo = Path(__file__).resolve().parents[2]
    env = {k: os.environ[k] for k in ("PATH", "SystemRoot", "WINDIR") if k in os.environ}
    command = ["git", "--no-optional-locks", "-C", str(repo)]
    tree = subprocess.check_output(command + ["rev-parse", REGRESSION_FIXTURE_REVISION + "^{tree}"], env=env).decode().strip()
    if tree != REGRESSION_FIXTURE_TREE:
        raise ValueError("Immutable regression fixture tree differs")
    inventory = {}
    for item in subprocess.check_output(command + ["ls-tree", "-rz", REGRESSION_FIXTURE_REVISION], env=env).split(b"\0"):
        if not item:
            continue
        header, name = item.split(b"\t", 1)
        mode, kind, oid = header.decode("ascii").split()
        path = name.decode("utf-8")
        if (not re.fullmatch(r"[A-Za-z0-9_./@-]+", path) or Path(path).is_absolute()
                or ".." in Path(path).parts or path in inventory or kind != "blob"
                or mode not in {"100644", "100755"} or not re.fullmatch(r"[a-f0-9]{40}", oid)):
            raise ValueError("Unsafe immutable fixture inventory")
        inventory[path] = oid
    if not 0 < len(inventory) <= 2048:
        raise ValueError("Immutable fixture inventory size differs")

    def blobs(paths):
        paths = sorted(paths)
        if not paths or any(path not in inventory for path in paths):
            raise ValueError("Unapproved immutable fixture path")
        data = subprocess.check_output(command + ["cat-file", "--batch"],
                                       input="".join(inventory[path] + "\n" for path in paths).encode("ascii"), env=env)
        result = {}; offset = 0
        for path in paths:
            end = data.index(b"\n", offset)
            oid, kind, size = data[offset:end].decode("ascii").split()
            size = int(size); start = end + 1; end = start + size
            if oid != inventory[path] or kind != "blob" or not 0 <= size <= 16 * 1024**2:
                raise ValueError("Immutable fixture object header differs")
            raw = data[start:end]
            identity = hashlib.sha1(b"blob " + str(size).encode() + b"\0" + raw).hexdigest()
            if len(raw) != size or data[end:end+1] != b"\n" or identity != oid:
                raise ValueError("Immutable fixture raw blob differs")
            result[path] = raw; offset = end + 1
        if offset != len(data):
            raise ValueError("Unexpected immutable fixture object output")
        return result

    policy_bytes = blobs({api.CI_INPUTS})[api.CI_INPUTS]
    if hashlib.sha256(policy_bytes).hexdigest() != "ea896185e4f72464fa171cfa2bd77f1454fe90113b1ee01a2c65810b3f01978c":
        raise ValueError("Pinned historical fixture policy differs")
    policy = json.loads(policy_bytes)
    expected = {}
    def expect(path, digest):
        if path in expected and expected[path] != digest:
            raise ValueError("Conflicting immutable fixture identities")
        expected[path] = digest
    for path, digest in policy['inputs']['fixedSourceFiles'].items(): expect(path, digest)
    for path, digest in policy['privateHelperPolicy']['testSupportFiles'].items(): expect(path, digest)
    records = policy['sourceCorrespondence']['files']
    if len(records) != 693:
        raise ValueError("Historical fixture source inventory differs")
    for path, record in records.items():
        if inventory.get(path) != record['gitBlobOid']:
            raise ValueError("Historical fixture source blob identity differs")
        expect(path, record['gitByteSha256'])
    for key in ('boundary', 'metadata', 'manual'):
        record = policy['inputs'][key]; expect(record['path'], record['sha256'])
    for path, identity in api.current_governance_identities(policy).items(): expect(path, identity['sha256'])
    allowed = set(expected) | {api.CI_INPUTS, '.github/workflows/ci.yml', 'scripts/openapi.py', 'scripts/tests/test_openapi.py'}
    result = blobs(allowed)
    for path, digest in expected.items():
        if hashlib.sha256(result[path]).hexdigest() != digest:
            raise ValueError("Historical fixture SHA256 differs")
    if result[api.CI_INPUTS] != policy_bytes:
        raise ValueError("Historical fixture policy changed")
    return MappingProxyType(result)


def write_historical_fixture(root, paths=None):
    """Binary materialization of allowlisted paths, never through a redirected parent."""
    root = Path(root); fixture = historical_fixture_files()
    paths = list(fixture) if paths is None else list(paths)
    if any(path not in fixture or Path(path).is_absolute() or ".." in Path(path).parts for path in paths):
        raise ValueError("Unapproved fixture destination")
    for path in paths:
        target = root/path
        for part in (target, *target.parents):
            if part == root.parent: break
            if part.is_symlink() or (part.exists() and getattr(part.lstat(), 'st_file_attributes', 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT):
                raise ValueError("Redirected fixture destination")
        target.parent.mkdir(parents=True, exist_ok=True)
        with target.open('xb') as output: output.write(fixture[path])
        if hashlib.sha256(target.read_bytes()).digest() != hashlib.sha256(fixture[path]).digest():
            raise ValueError("Materialized immutable fixture differs")


def document():
    return {"openapi": "3.0.3", "paths": {"/api/v1/items/{id}": {"get": {"operationId": "get_stable", "responses": {"200": {"description": "ok"}}}}},
            "components": {"schemas": {"Item": {"type": "object"}}}}


class PrivateGenerationTests(unittest.TestCase):
    def test_canonicalization_preserves_all_values_and_array_order(self):
        value = {"z": ["second", "first"], "nullable": True, "example": "Ti\u1ebfng Vi\u1ec7t", "a": {"security": []}}
        self.assertEqual(value, json.loads(api.canonical(value)))
        self.assertEqual(api.canonical(value), api.canonical(dict(reversed(list(value.items())))))
        self.assertNotEqual(api.canonical(value), api.canonical(dict(value, z=["first", "second"])))

    def test_duplicate_json_members_fail_instead_of_silent_overwrite(self):
        with self.assertRaises(ValueError): json.loads('{"paths":{},"paths":{}}', object_pairs_hook=api.pairs_unique)

    def test_actual_31_header_is_rejected_without_rewrite(self):
        value = document(); value["openapi"] = "3.1.0"
        with self.assertRaises(ValueError): api.validate(value)
        self.assertEqual("3.1.0", value["openapi"])

    def test_missing_duplicate_operation_ids_and_empty_spec_fail(self):
        for kind in ("missing", "duplicate", "empty"):
            value = document()
            if kind == "missing": del value["paths"]["/api/v1/items/{id}"]["get"]["operationId"]
            if kind == "duplicate": value["paths"]["/api/v1/other"] = value["paths"]["/api/v1/items/{id}"]
            if kind == "empty": value["paths"] = {}
            with self.subTest(kind=kind), self.assertRaises(ValueError): api.validate(value)

    def test_internal_json_pointer_escape_is_resolved(self):
        value = document(); value["components"]["schemas"]["a/b~c"] = {"type": "string"}
        value["components"]["schemas"]["Item"] = {"$ref": "#/components/schemas/a~1b~0c"}
        self.assertEqual(1, api.validate(value)["references"])

    def test_unresolved_and_external_refs_fail(self):
        for ref in ("#/components/schemas/Missing", "https://example.invalid/spec.json#/Item"):
            value = document(); value["components"]["schemas"]["Item"] = {"$ref": ref}
            with self.subTest(ref=ref), self.assertRaises((ValueError, KeyError)): api.validate(value)

    def test_inventory_comparison_reports_missing_routes_and_schema_deltas(self):
        old, new = document(), document()
        new["paths"]["/api/v1/items/{id}"]["get"]["security"] = [{"BearerAuth": []}]
        inventory = {"mappings": [{"method": "GET", "path": "/api/v1/items/{itemId}", "classification": "primary-candidate-private"},
                                   {"method": "POST", "path": "/api/v1/missing", "classification": "primary-candidate-private"}]}
        result = api.differences(old, new, inventory)
        self.assertEqual(["POST /api/v1/missing"], result["runtimeMissingFromGenerated"])
        self.assertIn("security", result["changedOperations"]["GET /api/v1/items/{}"])

    def test_normalized_duplicate_routes_are_not_silently_collapsed(self):
        value = document(); value["paths"]["/api/v1/items/{other}"] = value["paths"]["/api/v1/items/{id}"]
        with self.assertRaises(ValueError): api.operations_by_route(value)

    def test_server_base_and_path_are_composed_before_route_comparison(self):
        manual = {"servers": [{"url": "http://localhost:8080/api/v1"}],
                  "paths": {"/items/{itemId}": {"get": {"responses": {}}}}}
        self.assertEqual({"GET /api/v1/items/{}"}, set(api.operations_by_route(manual)))
        manual["paths"]["/items/{itemId}"]["servers"] = [{"url": "/other"}]
        self.assertEqual({"GET /other/items/{}"}, set(api.operations_by_route(manual)))

    def test_inconsistent_server_paths_are_reported_as_ambiguous(self):
        value = document(); value["servers"] = [{"url": "/v1"}, {"url": "/v2"}]
        with self.assertRaises(ValueError): api.operations_by_route(value)

    def test_failed_repeat_invalidates_previous_comparison(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(api, "ROOT", Path(temp)), patch.object(api, "generation", side_effect=ValueError("synthetic")):
            path = Path(temp)/"build/openapi/comparison.json"; path.parent.mkdir(parents=True)
            path.write_text('{"status":"PASS","runIds":["stale"]}')
            with self.assertRaises(ValueError): api.generate(next(iter(api.launcher.APPROVED_IMAGES)))
            self.assertEqual({"status": "BLOCKED"}, api.load(path))

    def test_shared_run_identity_cannot_claim_independence(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(api, "ROOT", Path(temp)):
            run = (Path(temp)/"same", document(), "hash", {"runId": "same", "containerId": "same"}, "dependencies")
            with patch.object(api, "generation", return_value=run), self.assertRaises(ValueError):
                api.generate(next(iter(api.launcher.APPROVED_IMAGES)))
            self.assertEqual("BLOCKED", api.load(Path(temp)/"build/openapi/comparison.json")["status"])

    def test_semantic_change_fails_determinism(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(api, "ROOT", Path(temp)):
            changed = document(); changed["paths"]["/api/v1/items/{id}"]["get"]["responses"]["200"]["description"] = "changed"
            runs = [(Path(temp)/"one", document(), "hash", {"runId": "one", "containerId": "one"}, "dependencies"),
                    (Path(temp)/"two", changed, "hash", {"runId": "two", "containerId": "two"}, "dependencies")]
            with patch.object(api, "generation", side_effect=runs), self.assertRaises(ValueError): api.generate(next(iter(api.launcher.APPROVED_IMAGES)))


class ContractReviewTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.patch = patch.object(api, "ROOT", self.root)
        self.patch.start(); self.addCleanup(self.patch.stop)
        self.doc = document()
        self.mapping = dict(method="GET", path="/api/v1/items/{id}", controller="com.familyfund.ItemController",
                            handler="public Item get(String)", consumes=[], produces=[], params="[]", headers="[]")
        self.inventory = {"mappings": [self.mapping]}
        source = self.root / "src/test/java/Fixture.java"
        source.parent.mkdir(parents=True); source.write_text("synthetic fixture")
        self.hashes = {"src/test/java/Fixture.java": api.digest(source.read_bytes())}
        self.boundary = {"version": 1, "rows": [dict(rowId="B-fixture", route="GET /api/v1/items/{}", relation="matched",
             decision="HOLD", approval="NOT_APPROVED", sourceHashes=self.hashes, runtimeMappings=[self.mapping])]}
        pointer = "/paths/~1api~1v1~1items~1{id}/get/security"
        value = [{"BearerAuth": []}]
        receipt = {"status": "PASS", "evidenceLevel": "NEW_FIXTURE_OBSERVED", "metadataIds": ["fixture"],
                   "sourceHashes": self.hashes, "dependencyFingerprint": "deps", "pointer": pointer, "observed": value}
        run = "b" * 16
        raw = {
            "runtimeReceipt": api.canonical(dict(runId=run, suite="openapi-contract", provenance="isolated-current-invocation",
                                                  exitCode=0, tests=1, failures=0, errors=0)),
            "junit": b'<testsuite tests="1"><testcase classname="SyntheticContractFixture" name="observed()"/></testsuite>',
            "fixture": api.canonical(dict(runId=run, evidenceLevel="NEW_FIXTURE_OBSERVED", observed=value)),
        }
        original = {"junit": "build/test-results/openapi-contract/TEST-synthetic.xml",
                    "fixture": "build/api01b/fixtures/" + run + "/facts.json"}
        raw["audit"] = api.canonical(dict(status="PASS", runId=run, provenance="isolated-current-invocation",
                                          files={original[k]: api.digest(raw[k]) for k in original}))
        for key, data in raw.items():
            relative = "build/api01b/proof-" + key + (".xml" if key == "junit" else ".json")
            target = self.root / relative; target.parent.mkdir(parents=True, exist_ok=True); target.write_bytes(data)
            receipt[key] = dict(path=relative, sha256=api.digest(data))
            if key in original: receipt[key]["originalPath"] = original[key]
        receipt.update(testClass="SyntheticContractFixture", testMethod="observed()", fixturePointer="/observed")
        path = self.root / "build/api01b/fixture.json"
        path.parent.mkdir(parents=True, exist_ok=True); path.write_bytes(api.canonical(receipt))
        self.entry = dict(id="fixture", pointer=pointer, rowId="B-fixture", handlers=[self.mapping["handler"]],
            operationSha256=api.digest(api.canonical(next(iter(api.operations_by_route(self.doc).values())))),
            approval="EXPLICIT_OWNER_APPROVED", axis="G-R", evidenceLevel="NEW_FIXTURE_OBSERVED", sourceHashes=self.hashes,
            receipt="build/api01b/fixture.json", receiptSha256=api.digest(path.read_bytes()), value=value, action="ADD")
        self.ledger = {"version": 1, "dependencyFingerprint": "deps", "entries": [self.entry]}

    def apply(self):
        return api.apply_metadata(self.doc, self.ledger, self.inventory, self.boundary, "deps", manual_document=getattr(self,"manual",None))

    def test_explicit_receipt_backed_add_preserves_original_and_hold(self):
        result = self.apply()
        self.assertNotIn("security", next(iter(api.operations_by_route(self.doc).values())))
        self.assertEqual(self.entry["value"], next(iter(api.operations_by_route(result).values()))["security"])
        self.assertEqual("INVENTORY_VALIDATED_PUBLICATION_BLOCKED", api.validate_boundary(self.boundary, self.inventory, self.doc)["status"])

    def test_unsupported_unknown_or_ambiguous_pointer_fails(self):
        for pointer in ("/components/schemas/Item", "/paths/~1missing/get/security", "/paths/~1api~1v1~1items~1{id}/get/unknown", "/paths/~9bad/get/security"):
            with self.subTest(pointer=pointer), self.assertRaises((ValueError, KeyError)):
                api.pointer_parent(self.doc, pointer)

    def test_duplicate_ids_or_conflicting_target_fail(self):
        self.ledger["entries"].append(copy.deepcopy(self.entry))
        with self.assertRaises(ValueError): self.apply()
        self.ledger["entries"][1]["id"] = "different"
        with self.assertRaises(ValueError): self.apply()

    def test_unknown_handler_or_stale_operation_fails(self):
        self.entry["handlers"] = ["different handler"]
        with self.assertRaises(ValueError): self.apply()
        self.entry["handlers"] = [self.mapping["handler"]]
        self.entry["operationSha256"] = "changed"
        with self.assertRaises(ValueError): self.apply()

    def test_source_mutation_invalidates_boundary_and_receipt(self):
        (self.root / "src/test/java/Fixture.java").write_text("changed validation")
        with self.assertRaises(ValueError): self.apply()

    def test_incomplete_fixture_or_owner_decision_is_never_applied(self):
        for field, value in (("approval", "NOT_APPROVED"), ("evidenceLevel", "SOURCE_CORROBORATED"), ("axis", "UNKNOWN"), ("sourceHashes", {})):
            with self.subTest(field=field):
                before = self.entry[field]; self.entry[field] = value
                with self.assertRaises(ValueError): self.apply()
                self.entry[field] = before

    def test_receipt_tampering_or_dependency_drift_fails(self):
        path = self.root / self.entry["receipt"]
        path.write_text('{}')
        with self.assertRaises(ValueError): self.apply()
        self.ledger["dependencyFingerprint"] = "other"
        with self.assertRaises(ValueError): self.apply()

    def test_hash_valid_but_wrong_observation_is_rejected(self):
        path = self.root / self.entry["receipt"]
        receipt = api.load(path); receipt["observed"] = []
        path.write_bytes(api.canonical(receipt)); self.entry["receiptSha256"] = api.digest(path.read_bytes())
        with self.assertRaises(ValueError): self.apply()

    def test_add_existing_field_or_replace_missing_field_fails(self):
        self.entry["action"] = "REPLACE"
        with self.assertRaises(ValueError): self.apply()
        self.entry["action"] = "ADD"
        self.entry["pointer"] = self.entry["pointer"].replace("security", "responses")
        path = self.root / self.entry["receipt"]
        receipt = api.load(path); receipt["pointer"] = self.entry["pointer"]
        path.write_bytes(api.canonical(receipt)); self.entry["receiptSha256"] = api.digest(path.read_bytes())
        with self.assertRaises(ValueError): self.apply()

    def test_boundary_new_handler_or_changed_overload_cannot_disappear(self):
        self.inventory["mappings"].append(dict(self.mapping, consumes=["multipart/form-data"]))
        with self.assertRaises(ValueError): self.apply()

    def test_unknown_generated_operation_and_duplicate_partition_fail(self):
        self.doc["paths"]["/api/v1/new"] = copy.deepcopy(self.doc["paths"]["/api/v1/items/{id}"])
        with self.assertRaises(ValueError): self.apply()
        del self.doc["paths"]["/api/v1/new"]
        self.boundary["rows"].append(copy.deepcopy(self.boundary["rows"][0]))
        with self.assertRaises(ValueError): self.apply()

    def test_unapproved_projection_or_fake_framework_exclusion_fails(self):
        row = self.boundary["rows"][0]; row["decision"] = "INCLUDE"
        with self.assertRaises(ValueError): self.apply()
        row.update(decision="HOLD", relation="framework-excluded")
        with self.assertRaises(ValueError): self.apply()

    def test_path_escape_and_credential_reads_are_refused(self):
        for name in ("../secret", ".env", "build/api01b/fixture.json", str(self.root / "src/test/java/Fixture.java")):
            with self.subTest(name=name), self.assertRaises(ValueError): api.checked_local_file(name)

    def test_self_claimed_receipt_without_corrected_runtime_chain_fails(self):
        receipt = api.load(self.root / self.entry["receipt"])
        del receipt["audit"]
        with self.assertRaises((KeyError, ValueError)): api.fixture_receipt_chain(receipt)

    def test_failed_or_skipped_targeted_junit_cannot_authorize_metadata(self):
        receipt = api.load(self.root / self.entry["receipt"])
        for marker in (b'<failure/>', b'<skipped/>'):
            path = self.root / receipt["junit"]["path"]
            path.write_bytes(b'<testsuite tests="1"><testcase classname="SyntheticContractFixture" name="observed()">' + marker + b'</testcase></testsuite>')
            receipt["junit"]["sha256"] = api.digest(path.read_bytes())
            audit = api.load(self.root / receipt["audit"]["path"])
            audit["files"][receipt["junit"]["originalPath"]] = receipt["junit"]["sha256"]
            (self.root / receipt["audit"]["path"]).write_bytes(api.canonical(audit))
            receipt["audit"]["sha256"] = api.digest(api.canonical(audit))
            with self.subTest(marker=marker), self.assertRaises(ValueError): api.fixture_receipt_chain(receipt)

    def test_wrong_invocation_or_unaudited_fixture_is_rejected(self):
        receipt = api.load(self.root / self.entry["receipt"])
        for mutation in ("provenance", "runId", "files"):
            path = self.root / receipt["audit"]["path"]
            audit = api.load(path); original = copy.deepcopy(audit)
            audit[mutation] = {} if mutation == "files" else "wrong"
            path.write_bytes(api.canonical(audit)); receipt["audit"]["sha256"] = api.digest(path.read_bytes())
            with self.subTest(mutation=mutation), self.assertRaises(ValueError): api.fixture_receipt_chain(receipt)
            path.write_bytes(api.canonical(original)); receipt["audit"]["sha256"] = api.digest(path.read_bytes())

    def test_conditional_status_move_requires_manual_and_observed201(self):
        item = self.doc["paths"]["/api/v1/items/{id}"]
        item["post"] = item.pop("get")
        self.mapping["method"] = "POST"; self.boundary["rows"][0]["route"] = "POST /api/v1/items/{}"
        self.entry.update(pointer="/paths/~1api~1v1~1items~1{id}/post/responses", value=201,
            action="MOVE_CREATED_STATUS", approval="API01B_RECON_R1_CONDITIONAL_G_R_STATUS_ONLY",
            operationSha256=api.digest(api.canonical(item["post"])))
        manual = copy.deepcopy(self.doc); manual["paths"]["/api/v1/items/{id}"]["post"]["responses"] = {"201": {"description": "created"}}
        manual_path = self.root / "build/api01b/manual.json"; manual_path.write_bytes(api.canonical(manual))
        self.entry["manualIntent"] = dict(path="build/api01b/manual.json", sha256=api.digest(manual_path.read_bytes()))
        receipt_path = self.root / self.entry["receipt"]; receipt = api.load(receipt_path)
        receipt.update(pointer=self.entry["pointer"], observed=201, fixturePointer="/facts/status")
        fixture_path = self.root / receipt["fixture"]["path"]
        fixture = api.load(fixture_path); fixture["facts"] = dict(status=201, method="POST", path=self.mapping["path"]); fixture_path.write_bytes(api.canonical(fixture))
        receipt["fixture"]["sha256"] = api.digest(fixture_path.read_bytes())
        audit_path = self.root / receipt["audit"]["path"]; audit = api.load(audit_path)
        audit["files"][receipt["fixture"]["originalPath"]] = receipt["fixture"]["sha256"]
        audit_path.write_bytes(api.canonical(audit)); receipt["audit"]["sha256"] = api.digest(audit_path.read_bytes())
        receipt_path.write_bytes(api.canonical(receipt)); self.entry["receiptSha256"] = api.digest(receipt_path.read_bytes())
        self.manual = manual
        proof = patch.object(api, "validate_manual_intent", side_effect=lambda value:value)
        proof.start(); self.addCleanup(proof.stop)
        candidate = self.apply()
        self.assertIn("201", candidate["paths"]["/api/v1/items/{id}"]["post"]["responses"])
        self.assertIn("200", item["post"]["responses"])
        manual["paths"]["/api/v1/items/{id}"]["post"]["responses"] = {"200": {"description": "ok"}}
        manual_path.write_bytes(api.canonical(manual)); self.entry["manualIntent"]["sha256"] = api.digest(manual_path.read_bytes())
        with self.assertRaises(ValueError): self.apply()


class PrivateValidatorArgumentTests(unittest.TestCase):
    def bash(self):
        path = Path("C:/Program Files/Git/bin/bash.exe") if os.name == "nt" else Path(api.shutil.which("bash") or "missing-bash")
        self.assertTrue(path.is_file(), "Bash required to verify validator argument guards")
        return str(path)

    def test_validator_shell_syntax(self):
        result = subprocess.run([self.bash(), "-n", str(api.ROOT / "ci/validate-openapi.sh")], capture_output=True)
        self.assertEqual(0, result.returncode)

    def test_invalid_private_paths_and_modes_fail_before_docker(self):
        for args in (("--candidate", "../../secret"), ("--generated", "UPPERCASE"),
                     ("--command", "bootRun"), ("--candidate", "a"*16, "extra")):
            with self.subTest(args=args):
                result = subprocess.run([self.bash(), str(api.ROOT / "ci/validate-openapi.sh"), *args], capture_output=True)
                self.assertEqual(2, result.returncode)

    def test_unresolved_semantics_never_claim_full_parity_pass(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(api, "ROOT", Path(temp)):
            run = "b" * 16
            out = Path(temp) / "build/openapi" / run; out.mkdir(parents=True)
            partial = dict(threeAxes={"M-R": "UNKNOWN", "G-R": "PARTIAL", "M-G": "UNKNOWN"},
                           pendingMetadata=["unresolved"], consumerProjection="BLOCKED_OWNER_DISPOSITIONS")
            with patch.object(api, "review_run", return_value=partial), self.assertRaises(ValueError): api.parity_gate(run)
            self.assertEqual("BLOCKED", api.load(out / "parity-gate.json")["status"])

    def test_missing_private_run_is_rejected_before_validator_execution(self):
        run = "d" * 16
        self.assertFalse((api.ROOT / "build/openapi" / run).exists(), "Negative test must not reuse a real run")
        for mode in ("--generated", "--candidate", "--consumer"):
            with self.subTest(mode=mode):
                result = subprocess.run([self.bash(), str(api.ROOT / "ci/validate-openapi.sh"), mode, run], capture_output=True)
                self.assertEqual(2, result.returncode)



class R2BoundedPolicyTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        patcher = patch.object(api, "ROOT", self.root); patcher.start(); self.addCleanup(patcher.stop)
        self.run = "a" * 16
        self.mapping = dict(method="GET", path="/api/v1/items/{id}", handler="Synthetic.handler", controller="Synthetic", consumes=[])
        self.observation = dict(self.mapping, missingCredentialsStatus=401, invalidCredentialsStatus=401,
                                requiresBearer=True, metadataValue=[{"BearerAuth": []}],
                                filters=["com.familyfund.core.security.JwtAuthenticationFilter"])
        self.entry = dict(id="SECURITY-JWT-synthetic", pointer="/paths/~1api~1v1~1items~1{id}/get/security",
                          action="ADD_BEARER_REQUIREMENT", scope="AUTHENTICATION_ONLY", scheme="BearerAuth",
                          approval="API01B_CONTRACT_PARITY_R2_AUTH_REQUIREMENT_ONLY", value=[{"BearerAuth": []}])
        self.row = dict(route="GET /api/v1/items/{}", runtimeMappings=[self.mapping])
        self.review = dict(id=self.entry["id"], route=self.row["route"], reviewClassification="NEEDS_RUNTIME_REVERIFICATION",
                           targetChecks=[dict(pointer=self.entry["pointer"])])
        self.receipt = {"fixture": self.record("fixture", {"observations": [self.observation]})}
        self.receipt["authenticationMechanism"] = self.record("mechanism", dict(validAccessTokenStatus=200, unrelatedRoleStatus=403, refreshTokenStatus=403))
        self.audit = dict(runId=self.run, files={v["originalPath"]: v["sha256"] for v in self.receipt.values()})
        self.receipt["audit"] = self.record_json("build/api01b/audit.json", self.audit)
        self.store_review()
        policy = patch.object(api, "candidate_intents", side_effect=lambda:[self.review])
        policy.start(); self.addCleanup(policy.stop)

    def record_json(self, path, value):
        target = self.root / path; target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(api.canonical(value))
        return dict(path=path, sha256=api.digest(target.read_bytes()))

    def record(self, name, facts):
        record = self.record_json("build/api01b/" + name + ".json", dict(runId=self.run, evidenceLevel="NEW_FIXTURE_OBSERVED", facts=facts))
        record["originalPath"] = "build/api01b/fixtures/" + self.run + "/" + name + ".json"
        return record

    def store_review(self):
        self.record_json("build/api01b/windows-verification-r1/candidate-review-current.json", [self.review])

    def apply(self):
        return api.r2_metadata_value(self.entry, self.receipt, self.row, {})

    def test_exact_audited_authentication_dimension_is_allowed(self):
        self.assertEqual([{"BearerAuth": []}], self.apply())

    def test_owner_hold_or_another_route_cannot_be_bypassed(self):
        for key, value in (("reviewClassification", "NEEDS_OWNER_DECISION"), ("route", "GET /api/v1/other")):
            original = self.review[key]; self.review[key] = value; self.store_review()
            with self.subTest(key=key), self.assertRaises(ValueError): self.apply()
            self.review[key] = original

    def test_missing_media_variant_or_wrong_handler_fails(self):
        for key, value in (("handler", "Other.handler"), ("consumes", ["multipart/form-data"]), ("path", "/api/v1/other")):
            original = self.mapping[key]; self.mapping[key] = value
            with self.subTest(key=key), self.assertRaises(ValueError): self.apply()
            self.mapping[key] = original

    def test_failed_probe_never_authorizes_bearer(self):
        for key, value in (("missingCredentialsStatus", 400), ("invalidCredentialsStatus", 200), ("requiresBearer", False), ("filters", [])):
            facts = dict(self.observation); facts[key] = value
            self.receipt["fixture"] = self.record("fixture", {"observations": [facts]})
            with self.subTest(key=key), self.assertRaises(ValueError): self.apply()

    def test_role_or_tenant_metadata_cannot_hide_in_authentication_value(self):
        for key, value in (("value", [{"BearerAuth": ["ADMIN"]}]), ("scope", "FULL_SECURITY_ACCEPTANCE"),
                           ("action", "REPLACE"), ("scheme", "Other")):
            original = self.entry[key]; self.entry[key] = value
            with self.subTest(key=key), self.assertRaises(ValueError): self.apply()
            self.entry[key] = original

    def test_related_fixture_tamper_or_different_invocation_fails(self):
        path = self.root / self.receipt["authenticationMechanism"]["path"]
        value = api.load(path); value["runId"] = "b" * 16; path.write_bytes(api.canonical(value))
        self.receipt["authenticationMechanism"]["sha256"] = api.digest(path.read_bytes())
        with self.assertRaises(ValueError): self.apply()

    def test_two_settlement_media_handlers_are_required_for_status(self):
        self.entry.update(id="STATUS-SETTLEMENT", action="MOVE_CREATED_STATUS", value=201,
                          approval="API01B_CONTRACT_PARITY_R2_CREATED_STATUS_ONLY")
        self.row["route"] = "POST /api/v1/settlements/submit-receipts"
        self.receipt["fixture"] = self.record("fixture", {"observations": [dict(requestMedia="application/json", handler="submitReceiptsJson", status=201)]})
        with self.assertRaises(ValueError): self.apply()
        observations = [dict(requestMedia="application/json", handler="submitReceiptsJson", status=201),
                        dict(requestMedia="multipart/form-data", handler="submitReceiptsMultipart", status=201)]
        self.receipt["fixture"] = self.record("fixture", {"observations": observations})
        self.assertEqual(201, self.apply())

    def test_map_scalar_null_fix_is_exactly_scoped_to_observed_response(self):
        self.entry.update(id="MAP-AVATAR-DELETE", action="REPLACE_OBSERVED_MAP_RESPONSE",
                          approval="API01B_CONTRACT_PARITY_R2_JSON_MAP_VALUES_ONLY")
        self.row["route"] = "DELETE /api/v1/members/{}/avatar"
        self.receipt["fixture"] = self.record("fixture", dict(status=200, contentType="application/json", method="DELETE",
                    path="/api/v1/members/SYNTHETIC/avatar", body={"data": {"avatarUrl": None, "mediaVersion": 0}}))
        operation = {"responses": {"200": {"content": {"*/*": {"schema": {"$ref": "#/components/schemas/ApiResponseMapStringObject"}}}}}}
        envelope = {"type": "object", "properties": {"data": {"type": "object", "additionalProperties": {"type": "object"}}}}
        document = {"components": {"schemas": {"ApiResponseMapStringObject": envelope}}}
        proposed = copy.deepcopy(envelope)
        proposed["properties"]["data"]["additionalProperties"] = {"anyOf": [
            {"type": "string", "nullable": True}, {"type": "number", "nullable": True}, {"type": "boolean", "nullable": True},
            {"type": "object", "nullable": True, "additionalProperties": {}}, {"type": "array", "nullable": True, "items": {}}]}
        self.entry["value"] = {"200": {"content": {"application/json": {"schema": proposed}}}}
        self.assertEqual(self.entry["value"], api.r2_metadata_value(self.entry, self.receipt, self.row, operation, document))
        self.entry["value"]["200"]["content"]["application/json"]["schema"]["properties"]["data"]["additionalProperties"] = {"type": "string"}
        with self.assertRaises(ValueError): api.r2_metadata_value(self.entry, self.receipt, self.row, operation, document)
        self.assertEqual({"type": "object"}, envelope["properties"]["data"]["additionalProperties"])

    def test_export_unknown_format_or_missing_success_cannot_authorize_media(self):
        self.entry.update(id="BINARY_MEDIA_HEADERS-17e719aa94", action="REPLACE_OBSERVED_EXPORT_RESPONSE",
                          approval="API01B_CONTRACT_PARITY_R2_EXPORTED_MEDIA_ONLY")
        self.row.update(route="GET /api/v1/events/{}/transparency/export", runtimeMappings=[dict(path="/api/v1/events/{eventId}/transparency/export")])
        self.receipt["fixture"] = self.record("fixture", {"observations": [dict(path="/api/v1/events/SYNTHETIC/transparency/export", format="png", status=200)]})
        with self.assertRaises(ValueError): api.r2_metadata_value(self.entry, self.receipt, self.row, {"responses": {"200": {}}})

    def test_unknown_r2_policy_fails_closed(self):
        self.entry["approval"] = "API01B_CONTRACT_PARITY_R2_UNBOUNDED"
        with self.assertRaises(ValueError): self.apply()



    def test_r3_financial_export_is_exact_and_rejects_scope_media_handler_or_header_drift(self):
        path = "/api/v1/reports/annual-fund-flow/export"
        self.entry.update(id="BINARY_MEDIA_HEADERS-dc86cd75fb", action="REPLACE_OBSERVED_EXPORT_RESPONSE",
                          scope="EXPORT_REPRESENTATION_ONLY_PUBLICATION_HOLD",
                          approval="API01B_OWNER_DECISIONS_R3_REPORT_EXPORT_ONLY")
        self.row.update(route="GET " + path, runtimeMappings=[dict(method="GET", path=path, handler="Exact.export")])
        operation = {"responses": {"200": {"description": "OK", "content": {"*/*": {"schema": {"type": "array"}}}},
                                  "400": {"description": "untouched"}}}
        observations = [dict(case=path + " filtered " + f, formatValidated=f, status=200, handler="Exact.export",
                             contentType=m, bytes=10, responseHeaders={"Cache-Control": ["no-store"],
                               "Content-Disposition": ['attachment; filename="synthetic.' + f + '"']})
                        for f, m in [("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
                                     ("csv", "text/csv; charset=UTF-8"), ("pdf", "application/pdf")]]
        value = copy.deepcopy(operation["responses"])
        value["200"]["content"] = {m: {"schema": {"type": "string", "format": "binary"}} for m in
            ["application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "text/csv", "application/pdf"]}
        value["200"]["headers"] = {
            "Content-Disposition": {"schema": {"type": "string"}, "description": "Attachment filename depends on report filters and requested format."},
            "Cache-Control": {"schema": {"type": "string", "enum": ["no-store"]}}}
        self.entry["value"] = value
        def apply(obs):
            self.receipt["fixture"] = self.record("fixture", {"observations": obs})
            return api.r2_metadata_value(self.entry, self.receipt, self.row, operation)
        self.assertEqual(value, apply(observations))
        self.assertEqual({"description": "untouched"}, value["400"])
        for key, bad in [("handler", "Other.export"), ("status", 401), ("contentType", "image/png"),
                         ("bytes", 0), ("responseHeaders", {}), ("formatValidated", "png"), ("case", "/other filtered xlsx")]:
            mutated = copy.deepcopy(observations); mutated[0][key] = bad
            with self.subTest(key=key), self.assertRaises(ValueError): apply(mutated)
        with self.assertRaises(ValueError): apply(observations[:2])
        for key, bad in [("id", "SECURITY_TENANT_BOUNDARY-dc86cd75fb"), ("scope", "TENANT_ACCEPTED"), ("action", "REPLACE")]:
            original = self.entry[key]; self.entry[key] = bad
            with self.subTest(key=key), self.assertRaises(ValueError): apply(observations)
            self.entry[key] = original
        self.entry["value"]["200"]["description"] = "Unauthorized extra change"
        with self.assertRaises(ValueError): apply(observations)


class FoundationPreparationTests(unittest.TestCase):
    def form_document(self):
        value = document()
        value["components"]["schemas"]["SubmitReceiptsRequest"] = {"type": "object", "required": ["actualExpenseAmount", "advanceVoucherId"]}
        files = {"file": {"type": "string", "format": "binary"}, "files": {"type": "array", "items": {"type": "string", "format": "binary"}}}
        value["paths"]["/api/v1/settlements/submit-receipts"] = {"post": {"operationId": "settlement", "parameters": [
            {"in": "query", "name": "advanceVoucherId", "required": True}], "requestBody": {"content": {
                "multipart/form-data": {"schema": {"properties": files}}}}, "responses": {"201": {"description": "ok"}}}}
        mappings = {"mappings": [{"method": "POST", "path": "/api/v1/settlements/submit-receipts", "consumes": [media],
            "handler": api.FORM_HANDLERS[media]} for media, name in [
            ("application/json", "submitReceiptsJson"), ("multipart/form-data", "submitReceiptsMultipart")]]}
        return value, mappings

    def test_canonical_projection_removes_global_query_and_preserves_files_and_other_operations(self):
        value, inventory = self.form_document()
        before = copy.deepcopy(value)
        candidate = api.canonical_form_candidate(value, inventory)
        self.assertEqual(before, value)
        self.assertEqual(value["paths"]["/api/v1/items/{id}"], candidate["paths"]["/api/v1/items/{id}"])
        operation = candidate["paths"]["/api/v1/settlements/submit-receipts"]["post"]
        self.assertEqual([], operation["parameters"])
        parts = operation["requestBody"]["content"]["multipart/form-data"]["schema"]
        self.assertEqual(["advanceVoucherId", "actualExpenseAmount"], parts["required"])
        for name in ("file", "files"):
            self.assertEqual(value["paths"]["/api/v1/settlements/submit-receipts"]["post"]["requestBody"]["content"]["multipart/form-data"]["schema"]["properties"][name], parts["properties"][name])
        notes = operation["x-api01b-canonical-construction"]
        self.assertIn("Query-only", notes["runtimeCompatibility"])
        self.assertEqual("NOT_ACCEPTED_PUBLICATION_HOLD", notes["metadataActivation"])
        self.assertNotIn("enum", parts["properties"]["actualExpenseAmount"])

    def test_canonical_projection_rejects_unreviewed_handler_parameter_and_file_changes(self):
        for kind in ("handler", "media", "extra-parameter", "file-alias", "required"):
            value, inventory = self.form_document()
            operation = value["paths"]["/api/v1/settlements/submit-receipts"]["post"]
            if kind == "handler": inventory["mappings"][0]["handler"] = "UnrelatedController.write()"
            elif kind == "media": inventory["mappings"].pop()
            elif kind == "extra-parameter": operation["parameters"].append({"in": "header", "name": "Unreviewed"})
            elif kind == "file-alias": del operation["requestBody"]["content"]["multipart/form-data"]["schema"]["properties"]["file"]
            else: value["components"]["schemas"]["SubmitReceiptsRequest"]["required"].append("unreviewed")
            with self.subTest(kind=kind), self.assertRaises(ValueError): api.canonical_form_candidate(value, inventory)

    def test_ci_prerequisites_open_fail_before_any_process_or_network_action(self):
        with patch.object(api, "checked_local_file", return_value=Path("manifest")), patch.object(api, "load", return_value={"delivery": {"status": "OPEN"}}), patch.object(api.launcher, "capture") as capture:
            with self.assertRaises(ValueError): api.verify_ci("ci/api01b-inputs.json", "unused")
            capture.assert_not_called()
        with self.assertRaises(ValueError): api.verify_ci("ci/unreviewed.json", "unused")

    @unittest.skipUnless(os.name == "nt", "Windows MAX_PATH regression")
    def test_dependency_identity_includes_jar_beyond_max_path(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            deep = root / ("nested-cache-" * 6) / ("artifact-" * 9) / ("identity-" * 9) / "identity.jar"
            native = Path(chr(92) * 2 + "?" + chr(92) + str(deep.absolute()))
            native.parent.mkdir(parents=True)
            native.write_bytes(b"immutable test artifact")
            receipt = root / "build/api01/child-classpath.txt"
            receipt.parent.mkdir(parents=True)
            receipt.write_text(str(deep))
            try:
                with patch.object(api, "ROOT", root):
                    self.assertEqual(api.digest(api.canonical({"identity.jar": api.digest(b"immutable test artifact")})), api.dependency_fingerprint())
            finally:
                native.unlink()
                # Remove only these created empty directories with extended paths; no recursive cleanup.
                directory = deep.parent
                while directory != root:
                    self.assertTrue(directory.is_relative_to(root))
                    Path(chr(92) * 2 + "?" + chr(92) + str(directory.absolute())).rmdir()
                    directory = directory.parent

    def test_refresh_refuses_changed_execution_source_before_reading_or_creating_witnesses(self):
        with patch.object(api, "source_fingerprint", return_value="current"):
            with self.assertRaises(ValueError): api.refresh_metadata("a" * 16, {"sourceFingerprint": "stale"})


class HostedReadinessInputTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(); self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.policy = json.loads(historical_fixture_files()[api.CI_INPUTS])
        files = {api.CI_INPUTS, '.github/workflows/ci.yml', 'scripts/openapi.py', 'scripts/tests/test_openapi.py'}
        files.update(self.policy['inputs']['fixedSourceFiles'])
        files.update(self.policy['rebaselineHistory']['integratedFiles'])
        files.update(self.policy['privateHelperPolicy']['testSupportFiles'])
        files.update(self.policy['sourceCorrespondence']['files'])
        files.update(self.policy['inputs'][k]['path'] for k in ('boundary','metadata','manual'))
        write_historical_fixture(self.root, files)
        patcher=patch.object(api,'ROOT',self.root);patcher.start();self.addCleanup(patcher.stop)
        patcher=patch.object(api.launcher,'ROOT',self.root);patcher.start();self.addCleanup(patcher.stop)

    def save_policy(self):
        self.policy['inputsSha256']=api.digest(api.canonical(self.policy['inputs']))
        (self.root/api.CI_INPUTS).write_bytes(api.canonical(self.policy))

    def test_clean_source_preparation_needs_no_historical_build_files_or_runtime(self):
        self.assertFalse((self.root/'build').exists())
        with patch.object(api.launcher,'capture',side_effect=AssertionError('No process in source preparation')):
            result=api.prepare_ci_inputs(api.CI_INPUTS)
        self.assertEqual('TRACKED_SOURCE_INPUTS_VALIDATED_NOT_RUNTIME_PASS',result['status'])
        self.assertEqual(0,result['historicalRuntimeInputs'])
        self.assertEqual((305,200,176,24),tuple(result[k] for k in ('boundaryRows','candidateIds','metadataIntents','pendingDecisions')))
        self.assertFalse((self.root/'build/api01b/discovery-input').exists())
        self.assertEqual(result,api.prepare_ci_inputs(api.CI_INPUTS))

    def test_manifest_digest_mutation_rejected(self):
        self.policy['inputsSha256']='0'*64
        (self.root/api.CI_INPUTS).write_bytes(api.canonical(self.policy))
        with self.assertRaises(ValueError):api.ci_manifest()

    def test_missing_or_duplicated_candidate_cannot_be_hidden_by_new_content_hash(self):
        original=copy.deepcopy(self.policy)
        for kind in ('lost','duplicate'):
            self.policy=copy.deepcopy(original)
            candidates=self.policy['inputs']['metadata']['candidates']
            if kind=='lost':candidates.pop()
            else:candidates[-1]['id']=candidates[0]['id']
            self.save_policy()
            with self.subTest(kind=kind),self.assertRaises(ValueError):api.ci_manifest()

    def test_boundary_route_tamper_and_lost_anchor_fail(self):
        path=self.root/self.policy['inputs']['boundary']['path'];value=json.loads(path.read_text('utf-8'))
        value['rows'][0]['route']='GET /unreviewed';path.write_bytes(api.canonical(value))
        self.policy['inputs']['boundary']['sha256']=api.digest(path.read_bytes());self.save_policy()
        with self.assertRaises(ValueError):api.ci_manifest()

    def test_source_policy_cannot_read_env_or_unknown_fixed_path(self):
        (self.root/'.env').write_text('SYNTHETIC_PRIVATE_INPUT=never-read')
        self.policy['inputs']['fixedSourceFiles']['.env']='0'*64;self.save_policy()
        with self.assertRaises(ValueError):api.ci_manifest()

    def test_unauthorized_intent_value_fails_even_with_updated_file_hash(self):
        path=self.root/self.policy['inputs']['metadata']['path'];ledger=json.loads(path.read_text('utf-8'))
        ledger['entries'][0]['value']=202;path.write_bytes(api.canonical(ledger))
        self.policy['inputs']['metadata']['sha256']=api.digest(path.read_bytes());self.save_policy()
        with self.assertRaises(ValueError):api.ci_manifest()

    def test_manual_proof_requires_exact_operation_not_just_a201_key(self):
        doc={'paths':{'/api/v1/example':{'post':{'responses':{'201':{'description':'approved intent'}}}}}}
        anchors={'POST /api/v1/example':api.digest(api.canonical(doc['paths']['/api/v1/example']['post']))}
        with patch.object(api,'ci_manifest',return_value={'inputs':{'manual':{'createdOperationAnchors':anchors}}}):
            self.assertEqual(doc,api.validate_manual_intent(doc))
            doc['paths']['/api/v1/example']['post']['responses']['201']['description']='unreviewed'
            with self.assertRaises(ValueError):api.validate_manual_intent(doc)

    def test_bootstrap_rejects_unapproved_host_before_download_or_process(self):
        with patch.dict(os.environ,{'GITHUB_ACTIONS':'false'}),patch.object(api,'download_tool') as download,patch.object(api.launcher,'capture') as capture:
            with self.assertRaises(ValueError):api.ci_bootstrap(api.CI_INPUTS,'0'*64,'0'*64,'0'*64,'0'*40)
            download.assert_not_called();capture.assert_not_called()

    def test_feature_source_change_does_not_rebind_behavior_fixtures_or_qualify_private_source(self):
        records = self.policy['sourceCorrespondence']['files']
        path = next(p for p in records if p.startswith('src/main/java/'))
        historical = historical_fixture_files()[path]
        with tempfile.TemporaryDirectory() as developer:
            root = Path(developer); write_historical_fixture(root)
            target = root/path; target.write_bytes(historical + b'\n// Synthetic legitimate feature change.\n')
            with patch.object(api, 'ROOT', root):
                with self.assertRaises(api.WitnessRefusal):
                    api.prepare_ci_inputs(api.CI_INPUTS)
            self.assertEqual(historical, historical_fixture_files()[path])
            # Current tool implementation still exercises the unchanged accepted fixture.
            result = api.prepare_ci_inputs(api.CI_INPUTS)
            self.assertEqual('TRACKED_SOURCE_INPUTS_VALIDATED_NOT_RUNTIME_PASS', result['status'])
            self.assertEqual(305, result['boundaryRows'])


    def test_raw_fixture_complete_source_fixed_and_helper_inventory_is_independently_pinned(self):
        fixture = historical_fixture_files(); policy = json.loads(fixture[api.CI_INPUTS])
        self.assertEqual(693, len(policy['sourceCorrespondence']['files']))
        for path, record in policy['sourceCorrespondence']['files'].items():
            self.assertEqual(record['gitByteSha256'], hashlib.sha256(fixture[path]).hexdigest())
            self.assertEqual(record['gitBlobOid'], api.git_blob_identity(fixture[path]))
        for inventory in (policy['inputs']['fixedSourceFiles'], policy['privateHelperPolicy']['testSupportFiles']):
            for path, expected in inventory.items(): self.assertEqual(expected, hashlib.sha256(fixture[path]).hexdigest())
        with self.assertRaises(TypeError): fixture[api.CI_INPUTS] = b'unapproved policy'

    def test_fixture_writer_refuses_unapproved_paths_and_redirected_destinations(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            for path in ('../escape', '/escape', '.env'):
                with self.subTest(path=path), self.assertRaises(ValueError): write_historical_fixture(root, [path])
            with patch.object(Path, 'is_symlink', return_value=True):
                with self.assertRaises(ValueError): write_historical_fixture(root, [api.CI_INPUTS])
            self.assertEqual([], list(root.iterdir()))


class HostedToolArchiveTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();self.addCleanup(self.temp.cleanup);self.root=Path(self.temp.name)

    def tar(self,entries):
        import tarfile,io
        p=self.root/'test.tar.gz'
        with tarfile.open(p,'w:gz') as t:
            for name,kind,target in entries:
                info=tarfile.TarInfo(name)
                if kind=='file':data=b'approved executable';info.size=len(data);info.mode=0o755;t.addfile(info,io.BytesIO(data))
                else:info.type=tarfile.SYMTYPE if kind=='symlink' else tarfile.LNKTYPE;info.linkname=target;t.addfile(info)
        return p

    def test_verified_member_bytes_and_mode_are_preserved_without_installer_execution(self):
        p=self.tar([('sdk/bin/tool','file','')]);out=self.root/'out';records=api.safe_tool_archive(p,out,'tar')
        self.assertEqual(api.digest(b'approved executable'),records['sdk/bin/tool'])
        self.assertEqual(b'approved executable',(out/'sdk/bin/tool').read_bytes())
        self.assertFalse((out/'setup.sh').exists())

    def test_tar_traversal_external_link_and_hardlink_rejected(self):
        for n,entry in enumerate([('../escape','file',''),('sdk/link','symlink','../../escape'),('sdk/link','hardlink','sdk/file')]):
            p=self.tar([entry])
            with self.subTest(entry=entry),self.assertRaises(ValueError):api.safe_tool_archive(p,self.root/('out'+str(n)),'tar')
        self.assertFalse((self.root/'escape').exists())

    def test_tar_member_below_link_is_rejected_before_link_creation(self):
        p=self.tar([('sdk/bin','symlink','other'),('sdk/bin/tool','file','')])
        with self.assertRaises(ValueError):api.safe_tool_archive(p,self.root/'out','tar')

    @unittest.skipUnless(os.name=='posix','POSIX symlink creation qualification')
    def test_internal_sdk_alias_is_allowed_but_remains_inside_destination(self):
        p=self.tar([('sdk/tool','file',''),('sdk/alias','symlink','tool')]);out=self.root/'out';api.safe_tool_archive(p,out,'tar')
        self.assertEqual((out/'sdk/tool').resolve(),(out/'sdk/alias').resolve())

    def test_zip_traversal_and_link_are_rejected(self):
        import zipfile
        for kind in ('traversal','link'):
            p=self.root/(kind+'.zip')
            with zipfile.ZipFile(p,'w') as z:
                info=zipfile.ZipInfo('../escape' if kind=='traversal' else 'sdk/link')
                if kind=='link':info.create_system=3;info.external_attr=(0o120777<<16)
                z.writestr(info,b'outside')
            with self.subTest(kind=kind),self.assertRaises(ValueError):api.safe_tool_archive(p,self.root/('out-'+kind),'zip')

    def test_download_digest_mismatch_never_produces_trusted_installation(self):
        from unittest.mock import MagicMock
        response=MagicMock();response.__enter__.return_value=response
        response.geturl.return_value='https://download.oracle.com/java/25/archive/example.tar.gz'
        response.read.side_effect=[b'not the pinned distribution',b'']
        with patch('urllib.request.urlopen',return_value=response):
            with self.assertRaises(ValueError):api.download_tool({'url':response.geturl.return_value,'sha256':'0'*64},self.root/'partial')
        self.assertTrue((self.root/'partial').exists())

    def test_self_reported_executable_hash_does_not_override_trusted_archive(self):
        import zipfile
        root=self.root/'build/api01b/ci-toolchains';root.mkdir(parents=True);archive=root/'jdk.zip'
        with zipfile.ZipFile(archive,'w') as z:z.writestr('sdk/bin/java',b'trusted archive bytes')
        fake=root/'jdk/sdk/bin/java';fake.parent.mkdir(parents=True);fake.write_bytes(b'forged executable')
        tool={'kind':'zip','prefix':'sdk','executable':'bin/java','sha256':api.digest(archive.read_bytes()),'version':'25.0.4.1'}
        identity={'installed':{'jdk':{'home':str(root/'jdk/sdk'),'executable':str(fake),'archiveSha256':tool['sha256'],'executableSha256':api.digest(fake.read_bytes()),'version':tool['version']}}}
        with patch.object(api,'ROOT',self.root),patch.object(api.launcher,'ROOT',self.root),self.assertRaises(ValueError):api.verify_installed_tools(identity,{'toolchains':{'jdk':tool}})


class HostedOrchestrationTests(unittest.TestCase):
    """Exercise phase composition with mocked external boundaries, never runtime acceptance."""
    def exercise(self, failure=None):
        from contextlib import ExitStack
        with tempfile.TemporaryDirectory() as temp, ExitStack() as stack:
            root=Path(temp); executable=root/'build/api01b/ci-toolchains/bin/python'
            executable.parent.mkdir(parents=True);executable.write_bytes(b'synthetic interpreter identity')
            runner={'sourceFingerprint':'reviewed'}
            identity={'runner':runner,'status':'VERIFIED_PINNED_ACQUISITION_AND_INSTALLED_IDENTITIES',
                      'installed':{'python':{'executable':str(executable),'executableSha256':api.digest(executable.read_bytes()),'archiveSha256':'0'*64,'version':'3.14.8'}},
                      'environment':{},'pythonRuntime':{},'javaRuntime':{}}
            pending=['PENDING-'+str(n) for n in range(24)]
            policy={'images':{'postgres':'synthetic-pinned-image'},'inputs':{'metadata':{'path':'ledger.json'}}}
            runs=['a'*16,'b'*16]
            for run in runs:
                out=root/'build/openapi'/run;out.mkdir(parents=True)
                for name in ('contract-candidate.json','form-review-candidate.json'):(out/name).write_bytes(b'{}')
            def read(path):
                name=Path(path).name
                if name=='identity.json':return identity
                if name=='comparison.json':return {'status':'PASS','runIds':runs}
                if name=='ledger.json':return {'pendingCandidateIds':pending}
                if name=='parity-gate.json':return {'status':'BLOCKED','threeAxes':{'M-R':'UNKNOWN','G-R':'PARTIAL_FIXTURE_REVIEW_REQUIRED','M-G':'UNKNOWN'},'consumerProjection':'BLOCKED_OWNER_DISPOSITIONS','pendingMetadata':pending if failure!='pending' else pending[:-1]+['UNREVIEWED']}
                raise AssertionError('Unexpected input '+str(path))
            def docker(command,**kwargs):
                form=command[-1]
                if form=='default':return json.dumps('unix:///var/run/docker.sock')
                if form=='{{json .SecurityOptions}}':return '[]'
                if form=='{{.Architecture}}':return 'amd64'
                if form=='{{json .RepoDigests}}':return json.dumps(['synthetic-pinned-image'])
                if form=='{{.Id}}':return 'sha256:'+'0'*64
                if form=='{{.Os}}':return 'linux'
                return 'synthetic-version'
            stack.enter_context(patch.object(api,'ROOT',root));stack.enter_context(patch.object(api.sys,'executable',str(executable)))
            stack.enter_context(patch.object(api.launcher,'ROOT',root))
            stack.enter_context(patch.object(api,'checked_local_file',side_effect=lambda name,**kwargs:root/name))
            for target,value in [('hosted_preflight',runner),('ci_manifest',policy),('load',None),('prepare_ci_inputs',{}),('jvm_helper_preflight',{}),('contract_fixture',{}),('generate',None),('review_run',None),('source_fingerprint','reviewed')]:
                if target=='load':stack.enter_context(patch.object(api,target,side_effect=read))
                else:stack.enter_context(patch.object(api,target,return_value=value))
            stack.enter_context(patch.object(api,'verify_sdk_installed',side_effect=ValueError('integrity') if failure=='identity' else None))
            stack.enter_context(patch.object(api.shutil,'which',return_value='docker'))
            stack.enter_context(patch.object(api.launcher,'validate_local_context'))
            stack.enter_context(patch.object(api.launcher,'command',side_effect=docker))
            stack.enter_context(patch.object(api,'qualification_stage',side_effect=lambda name,action:action()))
            count_observer=stack.enter_context(patch.object(api,'diagnostic_counts'))
            stack.enter_context(patch.object(api,'diagnostic_state',return_value={'observedIdentities':{},'observedRuntime':{},'archiveEvidence':{}}))
            stack.enter_context(patch.object(api,'store_diagnostic'))
            stack.enter_context(patch.object(api,'witness_note'))
            stack.enter_context(patch.object(api,'verify_current_runtime_audits'))
            stack.enter_context(patch.object(api,'verify_bind_negative_inventory'))
            fixed=stack.enter_context(patch.object(api,'ci_fixed_run',return_value=''))
            form=stack.enter_context(patch.object(api,'ci_form',side_effect=[{'runId':'1','containerId':'one'},{'runId':'2','containerId':'two'}]))
            stack.enter_context(patch.object(api,'refresh_metadata',return_value={'dispositions':[{'disposition':'ELIGIBLE'} for _ in range(175 if failure=='witness' else 176)]}))
            stack.enter_context(patch.object(api,'parity_gate',side_effect=ValueError('expected HOLD')))
            if failure:
                with self.assertRaises(ValueError):api.verify_ci(api.CI_INPUTS,'synthetic-pinned-image','reviewed','policy','workflow','commit')
                self.assertFalse((root/'build/api01b/ci-hosted/safe').exists())
                if failure=='identity':fixed.assert_not_called();form.assert_not_called()
                if failure=='pending':self.assertIn({'freshWitnesses':176},[call.kwargs for call in count_observer.call_args_list])
            else:
                result=api.verify_ci(api.CI_INPUTS,'synthetic-pinned-image','reviewed','policy','workflow','commit')
                self.assertEqual([176,176],result['freshCorrectionCounts'])
                self.assertEqual('HOLD',result['fullCompatibility'])
                self.assertFalse((root/'build/api01b/ci-hosted/safe').exists()) # Upload requires separate strict diagnostic audit.
                self.assertEqual(2,form.call_count)

    def test_composition_emits_only_two_sanitized_summaries_after_all_fixed_phases(self):self.exercise()
    def test_installed_identity_failure_prevents_runtime_and_summaries(self):self.exercise('identity')
    def test_same_pending_count_with_different_owner_decision_is_rejected(self):self.exercise('pending')
    def test_missing_fresh_witness_cannot_be_reported_as_technical_pass(self):self.exercise('witness')


class HostedCorrectionDiagnosticsTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();self.addCleanup(self.temp.cleanup);self.root=Path(self.temp.name).resolve()
        self.binding={'runId':'123456','attempt':'1','sourceCommit':'a'*40,'workflowCommit':'b'*40,'sourceFingerprint':'c'*64,'policyFingerprint':'d'*64,'workflowSha256':'e'*64}
        p=patch.object(api.launcher,'ROOT',self.root);p.start();self.addCleanup(p.stop)
        for name,value in [('ROOT',self.root),('qualification_binding',None)]:
            p=patch.object(api,name,return_value=self.binding) if name=='qualification_binding' else patch.object(api,name,value)
            p.start();self.addCleanup(p.stop)

    def test_failed_stage_retains_nonzero_and_safe_evidence_without_exception_body(self):
        import io,contextlib
        console=io.StringIO()
        def fail():raise ValueError('SYNTHETIC_PRIVATE_BODY_NEVER_EXPORT')
        with contextlib.redirect_stdout(console):
            with self.assertRaises(ValueError):api.qualification_stage('raw-generation',fail)
            hashes=api.audit_qualification_summaries()
        summary=json.loads((self.root/api.SAFE_SUMMARIES[0]).read_text())
        self.assertEqual({'state':'FAIL','reason':'REFUSED'},summary['stages']['raw-generation'])
        self.assertEqual('UNKNOWN',summary['stages']['cleanup-artifact-safety']['state'])
        self.assertEqual('NOT_RUN',summary['stages']['witness-refresh']['state'])
        self.assertNotIn('SYNTHETIC_PRIVATE_BODY',console.getvalue())
        for relative,digest in hashes.items():self.assertEqual(digest,api.digest((self.root/relative).read_bytes()))

    def test_arbitrary_stage_reason_identity_count_and_bool_are_rejected(self):
        original=api.diagnostic_state()
        mutations=[lambda s:s['stages'].update({'UNAPPROVED':{'state':'PASS','reason':'OBSERVED'}}),
                   lambda s:s['stages']['raw-generation'].update(reason='PRIVATE_EXCEPTION'),
                   lambda s:s['observedIdentities'].update(secret='f'*64),
                   lambda s:s['observedRuntime'].update(dockerClient='private response body'),
                   lambda s:s['counts'].update(freshWitnesses=353),lambda s:s['counts'].update(formCases=True)]
        for mutate in mutations:
            state=copy.deepcopy(original);mutate(state)
            with self.subTest(state=mutations.index(mutate)),self.assertRaises(ValueError):api.validate_diagnostic_payload(state)

    def test_old_attempt_and_unknown_summary_fields_cannot_upload(self):
        api.store_diagnostic(api.diagnostic_state());api.audit_qualification_summaries()
        path=self.root/api.SAFE_SUMMARIES[0];value=json.loads(path.read_text());value['unapproved']='synthetic body';path.write_bytes(api.canonical(value))
        with self.assertRaises(ValueError):api.validate_qualification_summaries()
        self.binding['attempt']='2'
        with self.assertRaises(ValueError):api.diagnostic_state()

    def test_hardlinked_report_and_changed_bytes_are_rejected(self):
        path=self.root/'report.json';path.write_bytes(b'{}');alias=self.root/'alias.json';os.link(path,alias)
        with self.assertRaises(ValueError):api.stable_regular_bytes(path)
        alias.unlink()
        with patch.object(Path,'read_bytes',return_value=b'changed'):
            with self.assertRaises(ValueError):api.stable_regular_bytes(path)

    def test_duplicate_json_members_are_refused_even_when_regular_and_small(self):
        path=self.root/'build/api01b/ci-hosted/diagnostic-state.json';path.parent.mkdir(parents=True)
        path.write_bytes(b'{"binding":{},"binding":{}}')
        with self.assertRaises(ValueError):api.diagnostic_state()

    def test_failed_stage_cannot_be_reissued_as_pass(self):
        with self.assertRaises(ValueError):api.qualification_stage('form-one',lambda:(_ for _ in ()).throw(ValueError('synthetic')))
        with self.assertRaises(ValueError):api.qualification_stage('form-one',lambda:None)

    def test_cleanup_requires_successful_empty_queries_for_exact_owned_ids(self):
        run='a'*16;container='b'*64;network='c'*64;data=b'{}';relative='build/api01b/synthetic.json'
        path=self.root/relative;path.parent.mkdir(parents=True);path.write_bytes(data)
        audit={'status':'PASS','runId':run,'provenance':'isolated-current-invocation','files':{relative:api.digest(data)}}
        output='CI01_CONTAINER_REMOVED '+container+'\nCI01_NETWORK_REMOVED '+network+'\n'
        with patch.object(api.shutil,'which',return_value='docker'),patch.object(api.launcher,'validate_local_context'),patch.object(api.launcher,'command',return_value='still-present'):
            with self.assertRaises(ValueError):api.freeze_runtime_audit(audit,output,{'runId':run,'containerId':container})
        with patch.object(api.shutil,'which',return_value='docker'),patch.object(api.launcher,'validate_local_context'),patch.object(api.launcher,'command',return_value='') as command:
            api.freeze_runtime_audit(audit,output,{'runId':run,'containerId':container})
            self.assertEqual(2,command.call_count)
            self.assertIn('id='+container,command.call_args_list[0].args[0]);self.assertIn('id='+network,command.call_args_list[1].args[0])

    def activation_fixture(self):
        root=self.root/'build/api01b/ci-toolchains';root.mkdir(parents=True)
        environment={key:str(root/(key.lower() if key not in {'TEMP','TMP','TMPDIR'} else 'tmp')) for key in ('JAVA_HOME','GRADLE_USER_HOME','TEMP','TMP','TMPDIR','LD_LIBRARY_PATH')}
        for value in environment.values():Path(value).mkdir(exist_ok=True)
        installed={key:{'home':str(root/key)} for key in ('jdk','python')}
        for item in installed.values():(Path(item['home'])/'bin').mkdir(parents=True)
        identity={'status':'VERIFIED_PINNED_ACQUISITION_AND_INSTALLED_IDENTITIES','environment':environment,'installed':installed,'runner':dict(self.binding,ciPolicyFingerprint=self.binding['policyFingerprint'])}
        runner=self.root/'runner';runner.mkdir();files={'RUNNER_TEMP':str(runner),'GITHUB_ENV':str(runner/('set_env_'+'a'*36)),'GITHUB_PATH':str(runner/('add_path_'+'b'*36))}
        for key in ('GITHUB_ENV','GITHUB_PATH'):Path(files[key]).touch()
        return identity,files

    def test_activation_validates_both_targets_and_payloads_before_writing(self):
        identity,files=self.activation_fixture()
        with patch.object(api,'load',return_value=identity),patch.object(api,'checked_local_file'),patch.object(api,'verify_sdk_installed'),patch.object(api,'ci_manifest'),patch.dict(os.environ,files):
            api.activate_ci_environment()
        self.assertEqual(7,len(Path(files['GITHUB_ENV']).read_text().splitlines()))
        self.assertIn('API01B_PYTHON_PROFILE=ACTIVE_PRIVATE_V1',Path(files['GITHUB_ENV']).read_text())
        self.assertEqual(2,len(Path(files['GITHUB_PATH']).read_text().splitlines()))

    def test_activation_rejects_newline_path_escape_and_wrong_source(self):
        identity,files=self.activation_fixture();original=copy.deepcopy(identity)
        for kind in ('newline','outside-path','wrong-source'):
            identity=copy.deepcopy(original);settings=dict(files)
            if kind=='newline':identity['environment']['JAVA_HOME']+='\nINJECTED=synthetic'
            if kind=='outside-path':settings['GITHUB_PATH']=str(self.root/('add_path_'+'c'*36));Path(settings['GITHUB_PATH']).touch()
            if kind=='wrong-source':identity['runner']['sourceCommit']='f'*40
            with patch.object(api,'load',return_value=identity),patch.object(api,'checked_local_file'),patch.object(api,'verify_sdk_installed'),patch.object(api,'ci_manifest'),patch.dict(os.environ,settings):
                with self.subTest(kind=kind),self.assertRaises(ValueError):api.activate_ci_environment()
            self.assertEqual(b'',Path(files['GITHUB_ENV']).read_bytes());self.assertEqual(b'',Path(files['GITHUB_PATH']).read_bytes())

    def test_exact_parity_reasons_required_even_with_same_pending_ids(self):
        pending=['pending-'+str(n) for n in range(24)];policy={'inputs':{'metadata':{'path':'ledger'}}}
        expected={'status':'BLOCKED','threeAxes':{'M-R':'UNKNOWN','G-R':'PARTIAL_FIXTURE_REVIEW_REQUIRED','M-G':'UNKNOWN'},'pendingMetadata':pending,'consumerProjection':'BLOCKED_OWNER_DISPOSITIONS'}
        for kind in ('expected','extra','axis','consumer'):
            gate=copy.deepcopy(expected)
            if kind=='extra':gate['unexpectedFailure']='synthetic'
            if kind=='axis':gate['threeAxes']['G-R']='FAILED_RUNTIME'
            if kind=='consumer':gate['consumerProjection']='OTHER_BLOCK'
            with patch.object(api,'parity_gate',side_effect=ValueError('bounded')),patch.object(api,'load',side_effect=[{'pendingCandidateIds':pending},gate]):
                if kind=='expected':api.verify_expected_parity_block('a'*16,policy)
                else:
                    with self.subTest(kind=kind),self.assertRaises(ValueError):api.verify_expected_parity_block('a'*16,policy)


class HostedTwoCommitTests(unittest.TestCase):
    def test_current_invocation_records_source_tree_and_distinct_actual_commits(self):
        with tempfile.TemporaryDirectory() as temp:
            workflow=Path(temp)/'workflow';workflow.write_bytes(b'owner reviewed synthetic workflow')
            env={'GITHUB_RUN_ID':'1234','GITHUB_RUN_ATTEMPT':'1','GITHUB_SHA':'a'*40,'API01B_SOURCE_COMMIT':'b'*40,'API01B_SOURCE_TREE':'c'*40,'API01B_SOURCE':'d'*64,'API01B_POLICY':'e'*64}
            with patch.dict(os.environ,env),patch.object(api,'ci_source_file',return_value=workflow):
                value=api.qualification_binding();self.assertEqual('c'*40,value['sourceTree']);self.assertNotEqual(value['sourceCommit'],value['workflowCommit'])
                with patch.dict(os.environ,{'API01B_SOURCE_TREE':'not a Git identity'}):
                    with self.assertRaises(ValueError):api.qualification_binding()

    def test_sole_source_parent_and_exact_workflow_addition_required(self):
        from types import SimpleNamespace
        with tempfile.TemporaryDirectory() as temp:
            workflow=Path(temp)/'workflow';workflow.write_bytes(b'reviewed workflow\n')
            source='a'*40;head='b'*40
            for kind in ('valid','merge','wrong-parent','other-path','modified-path','preexisting-workflow','changed-bytes'):
                parents=head+' '+source if kind!='merge' else head+' '+source+' '+'c'*40
                if kind=='wrong-parent':parents=head+' '+'c'*40
                delta='A\t'+api.CI_WORKFLOW
                if kind=='other-path':delta+='\nM\tscripts/openapi.py'
                if kind=='modified-path':delta='M\t'+api.CI_WORKFLOW
                values=[parents,delta,'existing' if kind=='preexisting-workflow' else '']
                response=SimpleNamespace(returncode=0,stdout='changed' if kind=='changed-bytes' else workflow.read_text())
                with patch.object(api.launcher,'command',side_effect=values),patch.object(api.launcher,'capture',return_value=response),patch.object(api,'ci_source_file',return_value=workflow):
                    if kind=='valid':api.verify_workflow_ancestry(source,head)
                    else:
                        with self.subTest(kind=kind),self.assertRaises(ValueError):api.verify_workflow_ancestry(source,head)

    def test_manual_dispatch_rejected_before_git_or_tool_acquisition(self):
        policy={'qualification':{'repository':'owner/repo','ref':'refs/heads/qualification/api01b-ci-foundation-r1'}}
        with patch.object(api,'native_ubuntu',return_value={'ID':'ubuntu','VERSION_ID':'24.04'}),patch.object(api,'ci_manifest',return_value=policy),patch.dict(os.environ,{'GITHUB_EVENT_NAME':'workflow_dispatch'}),patch.object(api.launcher,'command') as command:
            with self.assertRaises(ValueError):api.hosted_preflight('c'*64,'d'*64,None,'a'*40)
            command.assert_not_called()

    def test_explicit_verified_local_line_endings_never_substitute_for_hosted_bytes(self):
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/'input';path.write_bytes(b'text\r\n');expected=api.digest(b'text\n')
            policy={'checkoutPolicy':{'approvedLocalTransforms':{'input':{'workingSha256':api.digest(path.read_bytes()),'gitByteSha256':expected,'transform':'GIT_CLEAN_VERIFIED_CRLF_TO_LF'}}}}
            with patch.object(api,'ci_source_file',return_value=path):
                self.assertEqual(expected,api.ci_input_digest('input',expected,policy,False))
                with self.assertRaises(ValueError):api.ci_input_digest('input',expected,policy,True)
                path.write_bytes(b'other\r\n')
                with self.assertRaises(ValueError):api.ci_input_digest('input',expected,policy,False)


class SDKMetadataFirstTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();self.addCleanup(self.temp.cleanup);self.root=Path(self.temp.name)
    def tar(self,entries):
        import tarfile,io
        archive=self.root/'fixture.tar'
        with tarfile.open(archive,'w') as t:
            for name,kind,target in entries:
                info=tarfile.TarInfo(name)
                if kind=='file':info.size=3;t.addfile(info,io.BytesIO(b'abc'))
                else:
                    info.type={'symlink':tarfile.SYMTYPE,'hardlink':tarfile.LNKTYPE,'directory':tarfile.DIRTYPE,'fifo':tarfile.FIFOTYPE}[kind];info.linkname=target;t.addfile(info)
        return archive
    def test_link_only_implicit_parents_are_materialized_before_any_symlink(self):
        archive=self.tar([('sdk/payload','file',''),('sdk/legal/package/COPYRIGHT','symlink','../../payload')]);plan=api.archive_plan(archive,'tar','sdk')
        self.assertEqual('sdk/payload',plan['entries']['sdk/legal/package/COPYRIGHT']['resolved'])
        destination=self.root/'out';observed=[]
        def no_native_symlink(path,target,*args,**kwargs):
            self.assertTrue(path.parent.is_dir());self.assertEqual(b'abc',(destination/'sdk/payload').read_bytes());observed.append(True);raise OSError('synthetic unavailable OS feature')
        with patch.object(Path,'symlink_to',no_native_symlink):
            with self.assertRaises(api.ArchiveRefusal) as error:api.materialize_archive(archive,destination,plan)
        self.assertEqual('OS_MATERIALIZATION_REFUSED',error.exception.guard);self.assertEqual([True],observed)
    def test_metadata_refusals_never_create_partial_destination(self):
        cases=[([('sdk/file','file',''),('sdk/../escape','file','')],'PATH_REFUSED'),
               ([('sdk/file','file',''),('sdk/file','file','')],'DUPLICATE_MEMBER'),
               ([('sdk/real','file',''),('sdk/alias','symlink','real'),('sdk/alias/child','file','')],'REDIRECTED_ANCESTOR'),
               ([('sdk/alias','symlink','missing')],'LINK_MISSING'),
               ([('sdk/a','symlink','b'),('sdk/b','symlink','a')],'LINK_CYCLE'),
               ([('sdk/a','symlink','../foreign')],'LINK_ESCAPE'),
               ([('sdk/file','file',''),('sdk/alias','hardlink','sdk/file')],'SPECIAL_MEMBER'),
               ([('sdk/pipe','fifo','')],'SPECIAL_MEMBER'),
               ([('sdk/dir','directory',''),('sdk/alias','symlink','dir')],'LINK_TYPE')]
        for index,(entries,code) in enumerate(cases):
            archive=self.tar(entries);destination=self.root/('out'+str(index))
            with self.subTest(code=code),self.assertRaises(api.ArchiveRefusal) as error:api.safe_tool_archive(archive,destination,'tar',installation_prefix='sdk')
            self.assertEqual(code,error.exception.guard);self.assertFalse(destination.exists())
    def test_forward_internal_file_link_chains_are_validated_without_native_execution(self):
        archive=self.tar([('sdk/a','symlink','b'),('sdk/b','symlink','c'),('sdk/c','file','')]);plan=api.archive_plan(archive,'tar','sdk')
        self.assertEqual('sdk/c',plan['entries']['sdk/a']['resolved']);self.assertEqual(3,plan['members'])
    def test_symlink_target_cannot_escape_installation_prefix_within_outer_destination(self):
        archive=self.tar([('sdk/a','symlink','../other/payload'),('other/payload','file','')])
        with self.assertRaises(api.ArchiveRefusal) as error:api.archive_plan(archive,'tar','sdk')
        self.assertIn(error.exception.guard,{'LINK_ESCAPE','PATH_REFUSED'})
    def test_declared_expansion_and_member_limits_are_enforced_before_payload_reads(self):
        import tarfile,itertools
        from unittest.mock import MagicMock
        item=tarfile.TarInfo('oversized');item.size=2*1024**3+1;context=MagicMock();context.__enter__.return_value=context;context.__iter__.side_effect=lambda:iter([item])
        with patch('tarfile.open',return_value=context),self.assertRaises(api.ArchiveRefusal) as error:api.archive_plan(self.root/'unused','tar')
        self.assertEqual('EXPANSION_LIMIT',error.exception.guard)
        item.size=0;context.__iter__.side_effect=lambda:itertools.repeat(item,100001)
        with patch('tarfile.open',return_value=context),self.assertRaises(api.ArchiveRefusal) as error:api.archive_plan(self.root/'unused','tar')
        self.assertEqual('MEMBER_LIMIT',error.exception.guard)
    def test_duplicate_root_directory_and_non_directory_root_are_refused(self):
        for entries in [[('.','directory',''),('./','directory','')],[('.','file','')]]:
            with self.assertRaises(api.ArchiveRefusal):api.archive_plan(self.tar(entries),'tar')


class SDKSafeDiagnosticTests(unittest.TestCase):
    setUp=HostedCorrectionDiagnosticsTests.setUp
    def test_failed_archive_rule_is_recoverable_without_raw_member_names(self):
        import contextlib,io
        console=io.StringIO()
        tool={'sha256':api.SDK_DIGESTS['jdk'],'kind':'tar','prefix':'sdk'}
        error=api.ArchiveRefusal('LINK_MISSING','symlink','sdk/private-member',12,3456)
        with contextlib.redirect_stdout(console),patch.object(api,'archive_plan',side_effect=error):
            with self.assertRaises(api.ArchiveRefusal):api.qualification_stage('archive-verification',lambda:api.materialize_approved_sdk('jdk',Path('unused'),self.root/'out',tool))
            api.audit_qualification_summaries()
        value=json.loads((self.root/api.SAFE_SUMMARIES[1]).read_text());record=value['archiveEvidence']['jdk']
        self.assertEqual('LINK_MISSING',record['guard']);self.assertEqual('validation',record['phase']);self.assertEqual(12,record['members']);self.assertEqual(api.digest(b'sdk/private-member'),record['memberIdentity']);self.assertNotIn('private-member',json.dumps(value)+console.getvalue())
    def test_archive_report_rejects_unapproved_names_digests_guards_and_counts(self):
        state=api.diagnostic_state();record={'tool':'jdk','archiveSha256':api.SDK_DIGESTS['jdk'],'phase':'validation','state':'FAIL','guard':'LINK_MISSING','memberType':'symlink','memberIdentity':'a'*64,'members':12,'expandedBytes':100}
        state['archiveEvidence']['jdk']=record;api.validate_diagnostic_payload(state)
        for key,value in [('memberPath','private/name'),('archiveSha256','0'*64),('guard','UNREVIEWED'),('memberIdentity','raw/path'),('members',100001),('expandedBytes',2*1024**3+1)]:
            other=copy.deepcopy(state);other['archiveEvidence']['jdk'][key]=value
            with self.subTest(key=key),self.assertRaises(ValueError):api.validate_diagnostic_payload(other)
    def test_arbitrary_loader_paths_remain_excluded_from_child_environment(self):
        for value in ('/unreviewed','/one:/two','relative','synthetic\nINJECT=value'):
            with patch.dict(os.environ,{'LD_LIBRARY_PATH':value,api.launcher.PYTHON_PROFILE_KEY:api.launcher.PYTHON_ACTIVE}),self.assertRaises(api.launcher.SafetyError):api.launcher.child_environment()


    def test_both_launcher_paths_share_one_environment_profile_decision(self):
        with patch.dict(os.environ,{'PATH':'standard-path','LD_LIBRARY_PATH':'/opt/hostedtoolcache/Python/3.12.16/x64/lib'},clear=True), patch.object(api.launcher.sys,'executable','/synthetic-standard/python'), patch.object(api.launcher.sys,'prefix','/synthetic-standard'), patch.object(api.launcher.sys,'exec_prefix','/synthetic-standard'):
            self.assertEqual({'PATH':'standard-path'},api.ci_child_environment())
            self.assertEqual(api.launcher.child_environment(),api.ci_child_environment())


class FormBoundedParentTests(unittest.TestCase):
    setUp=HostedCorrectionDiagnosticsTests.setUp
    def fixture(self,root,kind):
        policy={'formCases':json.loads((Path(__file__).resolve().parents[2]/api.CI_INPUTS).read_text(encoding='utf-8'))['formCases']}
        run='a'*16;container='b'*64;runtime=root/'build/api01b/diagnostic-verification-r4/form/runtime'/run;runtime.mkdir(parents=True)
        receipt={'runId':run,'suite':'openapi-settlement-wire','containerId':container,'tests':1,'failures':0,'errors':0,'skipped':0,'exitCode':0,'provenance':'isolated-current-invocation','artifactCredentialCheck':'PASS'}
        if kind=='skipped':receipt['skipped']=1
        audit={'status':'PASS','runId':run,'provenance':'isolated-current-invocation','files':{}}
        def proof(name,value):
            p=runtime/name;p.write_bytes(api.canonical(value));audit['files'][p.relative_to(root).as_posix()]=api.digest(p.read_bytes())
        observations=[{'case':name,'status':status} for name,status in policy['formCases'].items()]
        if kind=='missing-case':observations.pop()
        if kind=='duplicate-case':observations[-1]=dict(observations[0])
        proof('wire-matrix.json',{'observations':observations})
        for filename,phase in [('phase-context-started.json','CONTEXT_STARTED'),('phase-test-entered.json','TEST_METHOD_ENTERED'),('phase-http-executed.json','HTTP_RESPONSE_OBSERVED')]:proof(filename,{'phase':phase})
        startup={'address':'127.0.0.1','scheduledTasks':0,'databaseGuard':'VERIFIED','storage':'SYNTHETIC_INVALID_ENDPOINT_NO_FILES','push':'LOG_ONLY','backupLifecycle':'NOT_EXECUTED'}
        if kind=='startup':startup['address']='0.0.0.0'
        proof('startup-safety.json',startup)
        for index,case in enumerate(policy['formCases']):proof('state-'+case+'.json',{'assertions':'FAIL' if kind=='state' and index==0 else 'PASS'})
        proof('listener-cleanup.json',{'listenerAbsent':True,'contextInactive':kind!='framework','datasourceClosed':True,'pid':12345})
        if kind=='hash':audit['files'][next(iter(audit['files']))]='0'*64
        if kind=='audit':audit['status']='BLOCKED'
        reports=root/'build/reports/ci-runs';reports.mkdir(parents=True)
        runtime_receipt=dict(receipt)
        if kind=='receipt-mismatch':runtime_receipt['exitCode']=1
        (reports/('run-'+run+'-openapi-settlement-wire.json')).write_bytes(api.canonical(runtime_receipt))
        (reports/'openapi-settlement-wire-artifact-status.json').write_bytes(api.canonical(audit))
        output='CI02_RESULT '+json.dumps(receipt)+'\nCI01_CONTAINER_REMOVED '+container+'\nCI01_NETWORK_REMOVED '+'c'*64+'\n'
        if kind=='missing-receipt':output=''
        if kind=='duplicate-receipt':output+='CI02_RESULT '+json.dumps(receipt)+'\n'
        if kind=='invalid-receipt':output='CI02_RESULT {invalid json}\n'
        return policy,output
    def exercise(self,kind,expected=None):
        root=self.root/kind;root.mkdir();policy,output=self.fixture(root,kind)
        def fixed(*args,**kwargs):api.form_observe('form-one',processExit=0,gradleExit=0,timeout='NONE');return output
        with patch.object(api,'ROOT',root),patch.object(api.launcher,'ROOT',root),patch.object(api,'ci_fixed_run',side_effect=fixed),patch.object(api,'owned_jvm_absence',return_value='UNKNOWN' if kind=='pid-unknown' else 'FAIL' if kind=='pid-present' else 'PASS'),patch.object(api,'freeze_runtime_audit',side_effect=api.FormRefusal('CONTAINER_ABSENCE') if kind=='container' else None):
            if expected:
                with self.assertRaises(api.FormRefusal) as error:api.ci_form('pinned','form-one',policy)
                self.assertEqual(expected,error.exception.guard)
                record=api.diagnostic_state()['formEvidence']['form-one'];self.assertEqual('FAIL',record['state'])
                if kind=='pid-unknown':self.assertEqual('UNKNOWN',record['jvmAbsence'])
            else:
                result=api.ci_form('pinned','form-one',policy);self.assertEqual(25,result['cases']);self.assertEqual('PASS',api.diagnostic_state()['formEvidence']['form-one']['state'])
    def test_complete_synthetic_chain_requires_every_original_form_proof(self):self.exercise('valid')
    def test_representative_form_refusals_have_exact_safe_guard_codes(self):
        for kind,guard in [('missing-receipt','RECEIPT_COUNT'),('duplicate-receipt','RECEIPT_COUNT'),('invalid-receipt','RECEIPT_INVALID'),('receipt-mismatch','RECEIPT_CORRESPONDENCE'),('skipped','RECEIPT_TEST_COUNTS'),('audit','ARTIFACT_AUDIT'),('hash','ARTIFACT_HASH'),('missing-case','CASE_INVENTORY'),('duplicate-case','CASE_INVENTORY'),('startup','STARTUP_ISOLATION'),('state','STATE_ASSERTION'),('framework','FRAMEWORK_CLEANUP'),('pid-unknown','JVM_ABSENCE'),('pid-present','JVM_ABSENCE'),('container','CONTAINER_ABSENCE')]:
            with self.subTest(kind=kind):self.exercise(kind,guard)
    def test_child_failure_is_preserved_and_two_safe_reports_recover_without_private_output(self):
        import subprocess,contextlib,io
        child=api.launcher.new_form_evidence();child.update(state='FAIL',function='run_gradle',guard='CHILD_NONZERO',gradleExit=1,runId='a'*16,tests=1,failures=1,errors=0,skipped=0,assertionIds=['JUNIT_ASSERTION_FAILURE'],containerAbsence='PASS',networkAbsence='PASS')
        result=subprocess.CompletedProcess([],2,'unrestricted-private-body-canary\nCI03_FORM_DIAGNOSTIC '+json.dumps(child)+'\n','')
        with patch.object(api.launcher,'capture',return_value=result),contextlib.redirect_stdout(io.StringIO()):
            with self.assertRaises(api.FormRefusal) as error:api.ci_fixed_run(['fixed-child'],'form-one')
            self.assertEqual('CHILD_NONZERO',error.exception.guard);api.audit_qualification_summaries()
        summary=json.loads((self.root/api.SAFE_SUMMARIES[0]).read_text());record=summary['formEvidence']['form-one']
        self.assertEqual(2,record['processExit']);self.assertEqual(1,record['gradleExit']);self.assertEqual('UNKNOWN',record['frameworkCleanup']);self.assertNotIn('private-body',json.dumps(summary))
    def test_timeout_and_invalid_child_diagnostic_cannot_become_success(self):
        import subprocess
        with patch.object(api.launcher,'capture',side_effect=subprocess.TimeoutExpired(['synthetic-private-command'],1)):
            with self.assertRaises(api.FormRefusal) as error:api.ci_fixed_run(['fixed'],'form-one')
            self.assertEqual('CHILD_TIMEOUT',error.exception.guard)
        child=api.launcher.new_form_evidence();child['rawResponse']='never-export'
        with patch.object(api.launcher,'capture',return_value=subprocess.CompletedProcess([],2,'CI03_FORM_DIAGNOSTIC '+json.dumps(child)+'\n','')):
            with self.assertRaises(api.FormRefusal) as error:api.ci_fixed_run(['fixed'],'form-two')
            self.assertEqual('CHILD_DIAGNOSTIC_INVALID',error.exception.guard)
        self.assertNotIn('rawResponse',json.dumps(api.diagnostic_state()))


class PendingInventoryParityTests(unittest.TestCase):
    def test_reordered_exact24_is_accepted_but_no_other_disposition_is_waived(self):
        approved=['PENDING-'+str(n) for n in range(24)];policy={'inputs':{'metadata':{'path':'ledger'}}}
        base={'status':'BLOCKED','pendingMetadata':list(reversed(approved)),'threeAxes':{'M-R':'UNKNOWN','G-R':'PARTIAL_FIXTURE_REVIEW_REQUIRED','M-G':'UNKNOWN'},'consumerProjection':'BLOCKED_OWNER_DISPOSITIONS'}
        for kind in ('valid','missing','extra','duplicate','foreign','invalid','axes','consumer','reason','pass'):
            gate=copy.deepcopy(base)
            if kind=='missing':gate['pendingMetadata'].pop()
            if kind=='extra':gate['pendingMetadata'].append('OTHER')
            if kind=='duplicate':gate['pendingMetadata'][-1]=gate['pendingMetadata'][0]
            if kind=='foreign':gate['pendingMetadata'][-1]='FOREIGN'
            if kind=='invalid':gate['pendingMetadata'][-1]=None
            if kind=='axes':gate['threeAxes']['G-R']='FAILED_RUNTIME'
            if kind=='consumer':gate['consumerProjection']='OTHER'
            if kind=='reason':gate['unapprovedReason']='not-accepted'
            if kind=='pass':gate['status']='PASS'
            with patch.object(api,'load',side_effect=[{'pendingCandidateIds':approved},gate]),patch.object(api,'parity_gate',side_effect=ValueError('expected HOLD')):
                if kind=='valid':api.verify_expected_parity_block('a'*16,policy)
                else:
                    with self.subTest(kind=kind),self.assertRaises(ValueError):api.verify_expected_parity_block('a'*16,policy)


class R4IntegrationHistoryTests(unittest.TestCase):
    def test_source_candidate_keeps_integration_ancestry_and_exact_c0_blobs(self):
        # Same mandatory failures as R4 (parents/tree/delta/current bytes/ancestry),
        # now with reviewed real anchors and the explicit accepted C1 transition.
        fixture = GovernanceIdentityRecoveryTests()
        self.addCleanup(fixture.doCleanups)
        fixture.setUp()
        fixture.verify_history()
        for kind in ("integration-parents", "baseline-tree", "baseline-parents", "delta", "candidate-bytes", "ancestry"):
            with self.subTest(kind=kind), self.assertRaises(ValueError):
                fixture.verify_history(kind)


class HelperEvidenceSafetyTests(unittest.TestCase):
    setUp=HostedCorrectionDiagnosticsTests.setUp
    def valid(self):
        return {'schema':1,'invocation':self.binding['runId']+'-'+self.binding['attempt'],'executableSha256':api.launcher.HELPER_EXE_SHA,'librarySha256':api.launcher.HELPER_LIB_SHA,'version':'3.14.8','comparisons':{key:{'state':'PASS','reason':'VERIFIED','exit':0} for key in ('A_APPROVED','B_FILTERED','C_CORRECTED')},'failureReasons':[],'gradleExit':0,'timeout':'NONE'}
    def test_helper_receipt_is_exact_current_invocation_and_identity_bound(self):
        value=self.valid();api.validate_helper_evidence(value)
        import copy
        for key,bad in [('schema',True),('invocation','999-1'),('executableSha256','0'*64),('librarySha256','0'*64),('version','system-python'),('rawEnvironment','private-canary'),('failureReasons',['private-canary']),('gradleExit',True),('timeout','private-canary')]:
            item=copy.deepcopy(value);item[key]=bad
            with self.subTest(key=key),self.assertRaises(ValueError):api.validate_helper_evidence(item)
        for change in [{'state':'PASS','reason':'VERIFIED','exit':1},{'state':'UNKNOWN','reason':'VERIFIED','exit':None},{'state':'FAIL','reason':'private-canary','exit':1},{'state':'FAIL','reason':'HELPER_TIMEOUT','exit':True}]:
            item=copy.deepcopy(value);item['comparisons']['C_CORRECTED']=change
            with self.subTest(change=change),self.assertRaises(ValueError):api.validate_helper_evidence(item)
    def test_early_helper_receipt_failure_and_timeout_are_preserved_without_native_claim(self):
        from types import SimpleNamespace
        for kind in ('valid','wrong-invocation','child-failure','timeout'):
            root=self.root/kind;root.mkdir();sdk=root/'build/api01b/ci-toolchains/python';sdk.mkdir(parents=True)
            proof=root/'build/api01b/ci-hosted';proof.mkdir(parents=True)
            receipt=self.valid();receipt['comparisons']['B_FILTERED']={'state':'FAIL','reason':'PYTHON_NATIVE_LOADER','exit':127}
            if kind=='wrong-invocation':receipt['invocation']='999-1'
            if kind in ('valid','wrong-invocation'):
                (proof/'jvm-helper-preflight.json').write_bytes(api.canonical({k:v for k,v in receipt.items() if k not in {'failureReasons','gradleExit','timeout'}}))
            if kind=='child-failure':
                junit=root/'build/test-results/testSafetyTest';junit.mkdir(parents=True);(junit/'TEST-helper.xml').write_text('<testsuite tests="1" failures="1" errors="0" skipped="0"><testcase><failure>java.lang.IllegalStateException: CI05_POLICY DATASOURCE_FACTORY EXIT -1</failure></testcase></testsuite>')
            effect=subprocess.TimeoutExpired(['private-canary'],1) if kind=='timeout' else None
            result=SimpleNamespace(returncode=1 if kind=='child-failure' else 0,stdout='',stderr='')
            with patch.object(api,'ROOT',root),patch.object(api.launcher,'ROOT',root),patch.dict(os.environ,{},clear=False),patch.object(api.launcher,'helper_configuration',return_value={}),patch.object(api,'ci_child_environment',return_value={}),patch.object(api.launcher,'capture',return_value=result,side_effect=effect):
                if kind=='valid':self.assertEqual(0,api.jvm_helper_preflight({'installed':{'python':{'home':str(sdk)}}})['gradleExit'])
                else:
                    with self.assertRaises((ValueError,subprocess.TimeoutExpired)):api.jvm_helper_preflight({'installed':{'python':{'home':str(sdk)}}})
                if kind!='wrong-invocation':
                    saved=api.diagnostic_state()['helperEvidence'];self.assertNotIn('private-canary',json.dumps(saved))
                    if kind=='child-failure':self.assertEqual(['DATASOURCE_FACTORY'],saved['failureReasons']);self.assertEqual(1,saved['gradleExit'])
                    if kind=='timeout':self.assertEqual(['HELPER_TIMEOUT'],saved['failureReasons']);self.assertEqual('TIMEOUT',saved['timeout'])

    def test_failure_artifact_preserves_safe_helper_comparison_and_policy_refusal(self):
        value=self.valid();value['comparisons']['B_FILTERED']={'state':'FAIL','reason':'PYTHON_NATIVE_LOADER','exit':127}
        state=api.diagnostic_state();state['helperEvidence']=value;api.store_diagnostic(state)
        with self.assertRaises(ValueError):api.qualification_stage('form-one',lambda:(_ for _ in ()).throw(ValueError('private-canary')))
        api.audit_qualification_summaries();summary=json.loads((self.root/api.SAFE_SUMMARIES[0]).read_text())
        self.assertEqual(6,summary['schema']);self.assertEqual(value,summary['helperEvidence']);self.assertNotIn('private-canary',json.dumps(summary))



class ExactSourceCorrespondenceTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();self.addCleanup(self.temp.cleanup);self.root=Path(self.temp.name)
        patcher=patch.object(api,'ROOT',self.root);patcher.start();self.addCleanup(patcher.stop)
        self.path='src/main/java/Synthetic.java';file=self.root/self.path;file.parent.mkdir(parents=True)
        self.native=b'class Synthetic {\n}\n';self.windows=self.native.replace(b'\n',b'\r\n');file.write_bytes(self.native)
        self.record={'gitBlobOid':api.git_blob_identity(self.native),'gitByteSha256':api.digest(self.native),'workingSha256':api.digest(self.windows),'workingRepresentation':'LF_TO_CRLF','historical':{api.digest(self.windows):{'relation':'EXACT_CRLF'}}}
    def test_approved_native_and_exact_windows_bytes_have_distinct_actual_hashes(self):
        records={self.path:self.record};historical=api.digest(self.windows)
        self.assertEqual(api.digest(self.native),api.checked_source_identity(self.path,historical,records,strict=True))
        (self.root/self.path).write_bytes(self.windows)
        self.assertEqual(historical,api.checked_source_identity(self.path,historical,records,strict=False))
        with self.assertRaises(api.WitnessRefusal) as error:api.checked_source_identity(self.path,historical,records,strict=True)
        self.assertEqual('SOURCE_TRANSFORM',error.exception.guard)
    def test_mutation_wrong_blob_and_unapproved_newline_variants_are_refused(self):
        for data in (self.native+b'// private-canary',self.native.replace(b'\n',b'\r'),self.windows.replace(b'\r\n',b'\n',1)):
            (self.root/self.path).write_bytes(data)
            with self.subTest(data=data),self.assertRaises(api.WitnessRefusal):api.checked_source_identity(self.path,api.digest(self.windows),{self.path:self.record},strict=False)
        (self.root/self.path).write_bytes(self.native);wrong=dict(self.record,gitBlobOid='0'*40)
        with self.assertRaises(api.WitnessRefusal):api.checked_source_identity(self.path,api.digest(self.windows),{self.path:wrong},strict=True)
    def test_substantive_historical_hash_is_never_normalized_into_current_proof(self):
        historical=api.digest(b'class Different {\r\n}\r\n');self.record['historical'][historical]={'relation':'SUBSTANTIVE_CURRENT_CHANGE'}
        with self.assertRaises(api.WitnessRefusal) as error:api.checked_source_identity(self.path,historical,{self.path:self.record},strict=True)
        self.assertEqual('HISTORICAL_SOURCE_CHANGED',error.exception.guard)
        self.assertEqual(api.digest(self.native),api.checked_source_identity(self.path,records={self.path:self.record},strict=True))
    def test_stale_fixture_source_dependency_and_missing_snapshot_have_exact_guards(self):
        snapshot={'runId':'a'*16,'sourceFingerprint':'old','dependencyFingerprint':'old-deps'}
        with patch.object(api,'source_fingerprint',return_value='current'),patch.object(api,'dependency_fingerprint',return_value='current-deps'):
            with self.assertRaises(api.WitnessRefusal) as error:api.refresh_metadata('b'*16,snapshot)
            self.assertEqual('FIXTURE_SOURCE',error.exception.guard)
            snapshot['sourceFingerprint']='current'
            with self.assertRaises(api.WitnessRefusal) as error:api.refresh_metadata('b'*16,snapshot)
            self.assertEqual('DEPENDENCY_IDENTITY',error.exception.guard)
            snapshot['dependencyFingerprint']='current-deps'
            with self.assertRaises(api.WitnessRefusal) as error:api.refresh_metadata('b'*16,snapshot)
            self.assertEqual('SNAPSHOT_MISSING',error.exception.guard)
    def test_full_305_row_boundary_uses_exact_reviewed_native_source_projection(self):
        fixture=historical_fixture_files();policy=json.loads(fixture[api.CI_INPUTS]);records=policy['sourceCorrespondence']['files']
        for path,record in records.items():
            raw=fixture[path]
            self.assertEqual(record['gitByteSha256'],api.digest(raw));self.assertEqual(record['gitBlobOid'],api.git_blob_identity(raw))
            dest=self.root/path;dest.parent.mkdir(parents=True,exist_ok=True);dest.write_bytes(raw)
        target=self.root/api.CI_INPUTS;target.parent.mkdir(parents=True,exist_ok=True);target.write_bytes(api.canonical(policy))
        boundary=json.loads(fixture[policy['inputs']['boundary']['path']]);inventory={'mappings':[m for row in boundary['rows'] for m in row['runtimeMappings']]};document={'paths':{}}
        for row in boundary['rows']:
            if row['relation'] in {'matched','generated-only'}:
                method,path=row['route'].split(' ',1);document['paths'].setdefault(path,{})[method.lower()]={}
        with patch.dict(os.environ,{'GITHUB_ACTIONS':'true'}):
            result=api.validate_boundary(boundary,inventory,document)
            self.assertEqual(305,result['rows']);self.assertEqual(305,len(result['held']))
            for path,record in records.items():
                for expected,historical in record['historical'].items():
                    if historical['relation']=='SUBSTANTIVE_CURRENT_CHANGE':
                        with self.assertRaises(api.WitnessRefusal):api.checked_source_identity(path,expected,records,strict=True)
                    else:api.checked_source_identity(path,expected,records,strict=True)


class WitnessDiagnosticSafetyTests(unittest.TestCase):
    setUp=HostedCorrectionDiagnosticsTests.setUp
    def test_precise_failure_preserves_partial_and_verified_counts_without_private_data(self):
        def failure():
            api.witness_note(runId='a'*16,fixtureRunId='b'*16,reviewed=2,eligible=1,partialFiles=1,held=1,heldReasons={'FIXTURE_AUDIT':1},entryHashes=[api.digest(b'approved-entry-id')])
            raise api.WitnessRefusal('FIXTURE_AUDIT')
        with self.assertRaises(api.WitnessRefusal):api.qualification_stage('witness-refresh',lambda:api.with_witness_slot('candidate-one',failure))
        api.audit_qualification_summaries();summary=json.loads((self.root/api.SAFE_SUMMARIES[0]).read_text())
        record=summary['witnessEvidence']['candidate-one'];self.assertEqual(6,summary['schema']);self.assertEqual('FIXTURE_AUDIT',record['guard']);self.assertEqual(1,record['partialFiles']);self.assertEqual(0,record['chainsVerified']);self.assertEqual(0,summary['counts']['freshWitnesses']);self.assertNotIn('approved-entry-id',json.dumps(summary))
    def test_unknown_guard_unbounded_counts_and_false_success_are_rejected(self):
        for key,value in [('guard','private-canary'),('reviewed',177),('state','PASS'),('sourceHash','private-path'),('entryHashes',['raw-private-id'])]:
            record=api.new_witness_evidence();record[key]=value
            with self.subTest(key=key),self.assertRaises(ValueError):api.validate_witness_evidence(record,'candidate-one')
        record=api.new_witness_evidence();record.update(reviewed=1,eligible=1,partialFiles=1,chainsVerified=1)
        with self.assertRaises(ValueError):api.validate_witness_evidence(record,'candidate-one')
    def test_historical_intent_link_preserves_all_immutable_fields(self):
        import copy
        historical={'id':'synthetic','sourceHashes':{'src/main/Synthetic.java':'a'*64},'pointer':'/paths/~1x/get/security','value':[{'BearerAuth':[]}],'handlers':['Synthetic.handler'],'scope':'AUTHENTICATION_ONLY','approval':'OWNER','action':'ADD'}
        path=self.root/'src/openapi/resources/openapi-contract-metadata.json';path.parent.mkdir(parents=True);path.write_bytes(api.canonical({'entries':[historical]}))
        current=copy.deepcopy(historical);current['sourceHashes']={'src/main/Synthetic.java':'b'*64};receipt={'historicalIntent':api.historical_intent_link(historical)}
        api.validate_historical_intent_link(current,receipt)
        for key,value in [('value',[]),('handlers',['Other.handler']),('scope','OTHER'),('pointer','/paths/~1other/get/security')]:
            bad=copy.deepcopy(current);bad[key]=value
            with self.subTest(key=key),self.assertRaises(api.WitnessRefusal):api.validate_historical_intent_link(bad,receipt)



class WitnessFixtureGuardTests(unittest.TestCase):
    setUp=ContractReviewTests.setUp
    def test_malformed_target_junit_has_fixed_guard(self):
        receipt=api.load(self.root/self.entry['receipt']);path=self.root/receipt['junit']['path'];path.write_bytes(b'<malformed private-canary')
        receipt['junit']['sha256']=api.digest(path.read_bytes());audit_path=self.root/receipt['audit']['path'];audit=api.load(audit_path);audit['files'][receipt['junit']['originalPath']]=receipt['junit']['sha256'];audit_path.write_bytes(api.canonical(audit));receipt['audit']['sha256']=api.digest(audit_path.read_bytes())
        with self.assertRaises(api.WitnessRefusal) as error:api.fixture_receipt_chain(receipt)
        self.assertEqual('JUNIT_IDENTITY',error.exception.guard);self.assertNotIn('private-canary',str(error.exception))
    def test_wrong_fixture_invocation_and_changed_audit_have_distinct_guards(self):
        receipt=api.load(self.root/self.entry['receipt']);path=self.root/receipt['fixture']['path'];data=api.load(path);data['runId']='c'*16;path.write_bytes(api.canonical(data));receipt['fixture']['sha256']=api.digest(path.read_bytes());audit_path=self.root/receipt['audit']['path'];audit=api.load(audit_path);audit['files'][receipt['fixture']['originalPath']]=receipt['fixture']['sha256'];audit_path.write_bytes(api.canonical(audit));receipt['audit']['sha256']=api.digest(audit_path.read_bytes())
        with self.assertRaises(api.WitnessRefusal) as error:api.fixture_receipt_chain(receipt)
        self.assertEqual('FIXTURE_INVOCATION',error.exception.guard)
        receipt['audit']['sha256']='0'*64
        with self.assertRaises(api.WitnessRefusal) as error:api.fixture_receipt_chain(receipt)
        self.assertEqual('FIXTURE_AUDIT',error.exception.guard)




class GovernanceIdentityRecoveryTests(unittest.TestCase):
    def setUp(self):
        self.source = Path(__file__).resolve().parents[2]
        self.policy = json.loads(historical_fixture_files()[api.CI_INPUTS])
        self.original = api.ROOT
        self.old = api.GOVERNANCE_C0_BASELINE["commit"]
        self.accepted = api.GOVERNANCE_C1_TRANSITION["acceptedRevision"]
        self.candidate = "d" * 40
        self.objects = {}
        for revision in (self.old, self.accepted):
            for path in api.GOVERNANCE_C0_FILES:
                self.objects[revision,path] = subprocess.check_output(["git","-C",str(self.source),"show",revision+":"+path], env={k:os.environ[k] for k in ("PATH","SystemRoot","WINDIR") if k in os.environ})

    def verify_history(self, bad=None):
        from types import SimpleNamespace
        history=self.policy["rebaselineHistory"];baseline=self.policy["baseline"]
        def command(args):
            if args[2] == "rev-list":
                if args[-1]==history["integrationCommit"]:
                    return "wrong" if bad=="integration-parents" else " ".join([history["integrationCommit"],history["historicalSource"],baseline["commit"]])
                if args[-1]==baseline["commit"]:
                    return "wrong" if bad=="baseline-parents" else " ".join([baseline["commit"],history["previousBaseline"]["commit"],history["integratedHead"]])
                return "wrong" if bad=="accepted-parents" else self.accepted+" "+self.old
            if args[2] == "rev-parse":
                if args[-1]==baseline["commit"]+"^{tree}": return "wrong" if bad=="baseline-tree" else baseline["tree"]
                return "wrong" if bad=="accepted-tree" else api.GOVERNANCE_C1_TRANSITION["acceptedTree"]
            if args[2]=="diff": return "unexpected" if bad=="delta" else "\n".join(history["integratedFiles"])
            raise AssertionError("Unexpected Git command")
        def blob(revision,path):
            data=self.objects[(self.accepted if revision==self.candidate else revision),path]
            if bad=="candidate-bytes" and revision==self.candidate: return data+b"unauthorized"
            if bad=="historical-bytes" and revision==self.old:return data+b"changed historical"
            if bad=="accepted-bytes" and revision==self.accepted:return data+b"changed accepted"
            return data
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary); write_historical_fixture(root, api.GOVERNANCE_C0_FILES)
            with patch.object(api, "ROOT", root), patch.object(api.launcher,"capture",return_value=SimpleNamespace(returncode=int(bad=="ancestry"))), patch.object(api.launcher,"command",side_effect=command), patch.object(api,"governance_git_blob",side_effect=blob):
                api.verify_integration_history(self.candidate,self.policy)

    def test_exact_historical_and_accepted_current_five_file_correspondence(self):
        current=api.current_governance_identities(self.policy)
        self.assertEqual(5,len(current));self.assertEqual(2,len(self.policy["currentGovernanceIdentity"]["files"]))
        for path,old in api.GOVERNANCE_C0_FILES.items():
            data=self.objects[self.old,path]
            self.assertEqual(old["sha256"],api.digest(data));self.assertEqual(old["blob"],api.git_blob_identity(data))
            data=self.objects[self.accepted,path]
            self.assertEqual(current[path]["sha256"],api.digest(data));self.assertEqual(current[path]["blob"],api.git_blob_identity(data))
        self.verify_history()

    def test_missing_extra_wrong_stale_or_self_approved_transition_fails_closed(self):
        variants=[]
        value=copy.deepcopy(self.policy);value.pop("currentGovernanceIdentity");variants.append(value)
        for key,val in (("schemaVersion",True),("acceptedRevision","e"*40),("acceptedTree","0"*40),("historicalRevision","0"*40),("mode","ALLOW_CURRENT"),("unexpected",True)):
            value=copy.deepcopy(self.policy);value["currentGovernanceIdentity"][key]=val;variants.append(value)
        for path in api.GOVERNANCE_C1_TRANSITION["files"]:
            for key in ("oldBlob","oldSha256","newBlob","newSha256"):
                value=copy.deepcopy(self.policy);value["currentGovernanceIdentity"]["files"][path][key]="0"*(40 if "Blob" in key else 64);variants.append(value)
        value=copy.deepcopy(self.policy);value["currentGovernanceIdentity"]["files"].pop(next(iter(api.GOVERNANCE_C1_TRANSITION["files"])));variants.append(value)
        value=copy.deepcopy(self.policy);value["currentGovernanceIdentity"]["files"]["scripts/contract-governance.py"]={};variants.append(value)
        for value in variants:
            with self.subTest(record=value.get("currentGovernanceIdentity")),self.assertRaises(ValueError):api.current_governance_identities(value)

    def test_historical_anchor_mutation_is_never_replaced_by_current_hash(self):
        for path in api.GOVERNANCE_C0_FILES:
            policy=copy.deepcopy(self.policy);policy["rebaselineHistory"]["integratedFiles"][path]="0"*64
            with self.subTest(path=path),self.assertRaises(ValueError):api.current_governance_identities(policy)
        for field in ("baseline","rebaselineHistory"):
            policy=copy.deepcopy(self.policy);policy[field]["unexpected"]="waiver"
            with self.assertRaises(ValueError):api.current_governance_identities(policy)

    def test_wrong_checkout_docs_tests_helper_policy_and_workflow_are_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            root=Path(temporary)
            current=api.current_governance_identities(self.policy)
            for path in current:
                target=root/path;target.parent.mkdir(parents=True,exist_ok=True);target.write_bytes(self.objects[self.accepted,path])
            with patch.object(api,"ROOT",root):
                api.verify_governance_checkout(self.policy)
                for path in current:
                    target=root/path;original=target.read_bytes()
                    for data in (original+b"unauthorized",original.replace(b"\n",b"\r\n")):
                        target.write_bytes(data)
                        with self.subTest(path=path),self.assertRaises(ValueError):api.verify_governance_checkout(self.policy)
                    target.write_bytes(original)
                target=root/next(iter(current));target.unlink()
                with self.assertRaises(ValueError):api.verify_governance_checkout(self.policy)

    def test_redirected_identity_paths_are_rejected(self):
        # Reparse-point refusal is checked without requiring elevated symlink creation.
        path=api.ci_source_file(next(iter(api.GOVERNANCE_C0_FILES)))
        with patch.object(Path,"is_symlink",side_effect=lambda:True):
            with self.assertRaises(ValueError):api.ci_source_file(path.relative_to(api.ROOT).as_posix())

    def test_invalid_ancestry_tree_delta_and_immutable_historical_bytes_are_rejected(self):
        for kind in ("integration-parents","baseline-tree","baseline-parents","delta","candidate-bytes","historical-bytes","accepted-bytes","accepted-parents","accepted-tree","ancestry"):
            with self.subTest(kind=kind),self.assertRaises(ValueError):self.verify_history(kind)

    def test_current_prepare_inputs_and_full_source_inventories_preserved(self):
        # Existing HostedReadinessInputTests and ExactSourceCorrespondenceTests exercise
        # prepare_ci_inputs + all 693 source records; this asserts their invariant inputs.
        policy=self.policy;boundary=json.loads(historical_fixture_files()[policy["inputs"]["boundary"]["path"]])
        ledger=json.loads(historical_fixture_files()[policy["inputs"]["metadata"]["path"]])
        self.assertEqual((305,{"HOLD"}),(len(boundary["rows"]),{r["decision"] for r in boundary["rows"]}))
        self.assertEqual((176,24),(len(ledger["entries"]),len(ledger["pendingCandidateIds"])))
        self.assertEqual(693,len(policy["sourceCorrespondence"]["files"]))
        self.assertEqual(10771,sum(len(r["sourceHashes"]) for r in boundary["rows"]+ledger["entries"]))
        self.assertEqual("refs/heads/qualification/api01b-c1-identity-recovery-r1",policy["qualification"]["ref"])


class DurableDispatchTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(); self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name)/'workflow'; self.path.write_bytes(b'controlled reviewed workflow\n')
        self.commit = 'a'*40
        self.env = {'API01B_EXECUTION_MODE': api.DURABLE_MODE, 'GITHUB_ACTIONS': 'true',
                    'RUNNER_ENVIRONMENT': 'github-hosted', 'GITHUB_REPOSITORY': api.DURABLE_POLICY['repository'],
                    'GITHUB_EVENT_NAME': 'workflow_dispatch', 'GITHUB_REF': 'refs/heads/main',
                    'GITHUB_SHA': self.commit, 'GITHUB_WORKFLOW_SHA': self.commit,
                    'GITHUB_WORKFLOW_REF': api.DURABLE_POLICY['repository']+'/'+api.DURABLE_WORKFLOW+'@refs/heads/main',
                    'API01B_WORKFLOW_SHA': api.digest(self.path.read_bytes())}
        self.policy = {'durableQualification': copy.deepcopy(api.DURABLE_POLICY)}

    def verify(self, env=None, policy=None, bad=None):
        from types import SimpleNamespace
        values = dict(self.env); values.update(env or {})
        def command(args):
            if args[-1] == '--is-shallow-repository': return 'true' if bad == 'shallow' else 'false'
            return 'wrong' if bad == 'baseline-tree' else api.DURABLE_POLICY['baseline']['tree']
        def capture(args, **kwargs):
            if args[2] == 'show':
                return SimpleNamespace(returncode=0, stdout='changed' if bad == 'workflow-blob' else self.path.read_text())
            return SimpleNamespace(returncode=int(bad == 'ancestry'))
        with patch.dict(os.environ, values, clear=True), patch.object(api,'ci_source_file',return_value=self.path), \
             patch.object(api,'ci_child_environment',return_value={}), patch.object(api.launcher,'command',side_effect=command), \
             patch.object(api.launcher,'capture',side_effect=capture):
            self.assertEqual(api.DURABLE_WORKFLOW, api.qualification_workflow_path())
            api.verify_durable_workflow(self.commit, self.commit, self.policy if policy is None else policy)

    def test_main_dispatch_has_real_same_commit_workflow_source_identity(self):
        self.verify()  # No fictitious child or self-referential embedded commit hash.

    def test_wrong_event_ref_repository_workflow_revision_or_unsafe_digest_is_refused(self):
        for key, value in [('GITHUB_EVENT_NAME','push'),('GITHUB_EVENT_NAME','pull_request_target'),
                           ('GITHUB_REF','refs/heads/feature'),('GITHUB_REPOSITORY','other/repo'),
                           ('GITHUB_SHA','b'*40),('GITHUB_WORKFLOW_SHA','b'*40),
                           ('GITHUB_WORKFLOW_REF','other/workflow@refs/heads/main'),
                           ('API01B_WORKFLOW_SHA','0'*64),('API01B_WORKFLOW_SHA','bad\nvalue'),
                           ('API01B_WORKFLOW_SHA','f'*64)]:
            with self.subTest(key=key,value=value), self.assertRaises(ValueError): self.verify({key:value})

    def test_invalid_history_workflow_bytes_and_unauthorized_policy_fail_closed(self):
        for kind in ('shallow','baseline-tree','ancestry','workflow-blob'):
            with self.subTest(kind=kind), self.assertRaises(ValueError): self.verify(bad=kind)
        policy=copy.deepcopy(self.policy);policy['durableQualification']['ref']='refs/heads/feature'
        with self.assertRaises(ValueError):self.verify(policy=policy)

    def test_unknown_mode_cannot_fall_back_to_historical_mode(self):
        with patch.dict(os.environ, {'API01B_EXECUTION_MODE':'arbitrary'}):
            with self.assertRaises(ValueError):api.qualification_workflow_path()

    def test_stale_expected_source_policy_or_tree_refused_before_execution(self):
        env=dict(self.env, API01B_SOURCE_COMMIT=self.commit, API01B_SOURCE_TREE='b'*40,
                 API01B_SOURCE='c'*64, API01B_POLICY='d'*64, ImageOS='ubuntu24', ImageVersion='reviewed')
        policy={'qualification':{},'durableQualification':api.DURABLE_POLICY}
        for dimension in ('source','policy','tree'):
            def command(args):return self.commit if args[-1]=='HEAD' else 'e'*40
            sf='e'*64 if dimension=='source' else 'c'*64
            pf='e'*64 if dimension=='policy' else 'd'*64
            with patch.dict(os.environ,env,clear=True),patch.object(api,'native_ubuntu',return_value={'ID':'ubuntu','VERSION_ID':'24.04'}), \
                 patch.object(api,'ci_manifest',return_value=policy),patch.object(api,'verify_source_correspondence_checkout'), \
                 patch.object(api,'source_fingerprint',return_value=sf),patch.object(api,'ci_policy_fingerprint',return_value=pf), \
                 patch.object(api.launcher,'command',side_effect=command),patch.object(api,'verify_durable_workflow') as durable:
                with self.subTest(dimension=dimension),self.assertRaises(ValueError):
                    api.hosted_preflight('c'*64,'d'*64,None,self.commit)
                durable.assert_not_called()


if __name__ == "__main__": unittest.main()
