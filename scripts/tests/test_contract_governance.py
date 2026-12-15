"""DB-free C0 protocol tests. Mocked responses never qualify the real engine."""
import copy
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
import argparse
import platform
import socket
import sys
import re
from unittest.mock import patch

MODULE = Path(__file__).resolve().parents[1] / "contract-governance.py"
spec = importlib.util.spec_from_file_location("governance", MODULE)
g = importlib.util.module_from_spec(spec)
spec.loader.exec_module(g)
POLICY = (MODULE.parents[1] / "ci/openapi-governance.json").read_bytes()


def document():
    return {"openapi": "3.0.3", "info": {"title": "Synthetic only", "version": "1"},
            "paths": {"/items": {"post": {"operationId": "createItem", "requestBody": {"required": True, "content": {"application/json": {"schema": {"type": "object", "properties": {"name": {"type": "string"}}, "required": ["name"]}}}},
                "responses": {"200": {"description": "ok", "content": {"application/json": {"schema": {"type": "object", "properties": {"id": {"type": "string"}}, "required": ["id"]}}}}}}}}}


class ProtocolTests(unittest.TestCase):
    def compare(self, base=None, candidate=None, breaking=(0, b"[]"), diff=(0, b"{}"), validator=None, policy=POLICY):
        base = g.canonical(document()) if base is None else base
        candidate = base if candidate is None else candidate
        calls = []
        def execute(tool, args, work, p):
            calls.append(args)
            if args[0] == "--version": return 0, b"oasdiff version 1.42.0\n"
            if args[0] == "validate": return validator or (0, b"[]")
            return breaking if args[0] == "breaking" else diff
        def extract(archive, platform, work):
            return work / "model-not-a-binary", {"archiveSha256": "a" * 64, "binarySha256": "b" * 64}
        with patch.object(g, "extract_tool", side_effect=extract), patch.object(g, "execute", side_effect=execute):
            result = g.compare(policy, g.digest(policy), base, candidate, g.digest(base), g.digest(candidate), "unused", "windows-amd64")
        return result, calls

    def test_compatible_additive_protocol_and_exact_fixed_flags(self):
        candidate = document(); candidate["paths"]["/additional"] = {"get": {"responses": {"200": {"description": "ok"}}}}
        result, calls = self.compare(candidate=g.canonical(candidate), diff=(0, b'{"paths":{"added":["/additional"]}}'))
        self.assertEqual("NON_BREAKING_DECLARED_CONTRACT", result["outcome"])
        self.assertFalse(result["diffEmpty"])
        self.assertEqual(["--version", "validate", "validate", "breaking", "diff"], [x[0] for x in calls])
        for call in calls[1:]: self.assertIn("--allow-external-refs=false", call)
        self.assertEqual("WARN", calls[3][calls[3].index("--fail-on") + 1])

    def test_breaking_request_response_removed_operation_required_and_type_protocols(self):
        # These exercise routing and report behavior with modeled engine findings.
        # Only actual golden runs can establish the engine's semantic detection.
        candidates = []
        d = document(); del d["paths"]["/items"]; candidates.append(("removed-operation", d))
        d = document(); d["paths"]["/items"]["post"]["requestBody"]["content"]["application/json"]["schema"]["required"].append("extra"); candidates.append(("required-request", d))
        d = document(); d["paths"]["/items"]["post"]["requestBody"]["content"]["application/json"]["schema"]["properties"]["name"]["type"] = "integer"; candidates.append(("request-type", d))
        d = document(); d["paths"]["/items"]["post"]["responses"]["200"]["content"]["application/json"]["schema"]["properties"]["id"]["type"] = "integer"; candidates.append(("response-type", d))
        d = document(); d["paths"]["/items"]["post"]["responses"]["200"]["content"]["application/json"]["schema"]["required"] = []; candidates.append(("response-required-removed", d))
        for case, candidate in candidates:
            with self.subTest(case=case):
                result, _ = self.compare(candidate=g.canonical(candidate), breaking=(1, g.canonical([{"id": case, "level": 3, "path": "/items", "operation": "POST", "text": "PRIVATE MUST NOT EXPORT"}])))
                self.assertEqual("BREAKING", result["outcome"])
                self.assertNotIn(b"PRIVATE", b"".join(g.report_bytes(result).values()))

    def test_warn_is_unknown_not_declared_compatible(self):
        r, _ = self.compare(breaking=(1, b'[{"id":"uncertain","level":2}]'))
        self.assertEqual("UNKNOWN", r["outcome"])

    def test_tool_nonzero_unknown_and_contradictory_results_never_pass(self):
        cases = [(123, b"[]"), (101, b"[]"), (102, b"[]"), (0, b"null"), (0, b""), (0, b"{}"),
                 (0, b'[{"id":"x","level":3}]'), (1, b"[]"), (0, b'[{"id":"x","level":1}]'),
                 (1, b'[{"id":"x","level":4}]'), (1, b'[{"id":"x","level":true}]'),
                 (1, b'[{"id":"x","level":3,"unexpected":1}]'), (0, b'[{"id":"x","id":"y","level":3}]')]
        for case in cases:
            with self.subTest(case=case):
                r, _ = self.compare(breaking=case)
                self.assertNotEqual("NON_BREAKING_DECLARED_CONTRACT", r["outcome"])
                self.assertEqual([], r["changes"])

    def test_invalid_missing_and_external_references_never_launch_tool(self):
        variants = [b"{}", b"not JSON", b'{"openapi":"3.0.3","openapi":"3.0.3"}', b"NaN"]
        for ref in ("https://example.invalid/ref.json", "file:///secret", "other.json#/Item", "#/components/schemas/Missing", "#/bad~2escape"):
            d = document(); d["components"] = {"schemas": {"Item": {"$ref": ref}}}; variants.append(g.canonical(d))
        for value in variants:
            with self.subTest(value=value):
                r, calls = self.compare(candidate=value)
                self.assertEqual("VALIDATION_FAILED", r["outcome"])
                self.assertEqual([], calls)

    def test_internal_escaped_and_recursive_references_preserved(self):
        d = document(); d["components"] = {"schemas": {"a/b~c": {"$ref": "#/components/schemas/a~1b~0c"}}}
        self.assertEqual(d, g.validate_document(g.canonical(d)))

    def test_semantic_validator_findings_and_bad_exits_stop_comparison(self):
        for validator in [(1, b'[{"id":"invalid-type","level":3}]'), (0, b'[{"id":"x","level":2}]'), (102, b"[]"), (0, b"bad")]:
            with self.subTest(validator=validator):
                r, calls = self.compare(validator=validator)
                self.assertNotEqual("NON_BREAKING_DECLARED_CONTRACT", r["outcome"])
                self.assertNotIn("breaking", [x[0] for x in calls])

    def test_info_validator_finding_does_not_become_breaking(self):
        r, _ = self.compare(validator=(0, b'[{"id":"example-only","level":1}]'))
        self.assertEqual("NON_BREAKING_DECLARED_CONTRACT", r["outcome"])

    def test_diff_failures_are_not_no_diff(self):
        for diff in [(1, b"{}"), (0, b"null"), (0, b"[]"), (0, b"bad"), (0, b'{"error":"failure"}'), (0, b'{"paths":true}')]:
            with self.subTest(diff=diff):
                r, _ = self.compare(diff=diff)
                self.assertEqual("UNKNOWN", r["outcome"])

    def test_policy_pin_or_waiver_cannot_be_self_authorized(self):
        for field, value in [("failOn", "ERR"), ("allowExternalRefs", True), ("waivers", ["ignore"]), ("extra", True)]:
            p = json.loads(POLICY); p[field] = value
            with self.subTest(field=field), self.assertRaises(g.Rejected): g.policy_from_bytes(g.canonical(p), g.digest(g.canonical(p)))
        p = json.loads(POLICY); p["tool"]["version"] = "latest"
        with self.assertRaises(g.Rejected): g.policy_from_bytes(g.canonical(p), g.digest(g.canonical(p)))
        with self.assertRaises(g.Rejected): g.policy_from_bytes(POLICY, "0" * 64)

    def test_baseline_owned_git_policy_rejects_candidate_changes(self):
        with patch.object(g, "git_blob", side_effect=[POLICY, POLICY]):
            self.assertEqual("WARN", g.load_baseline_policy("repo", "a" * 40, "b" * 40, g.digest(POLICY))["failOn"])
        with patch.object(g, "git_blob", side_effect=[POLICY, POLICY + b" "]), self.assertRaisesRegex(g.Rejected, "CANDIDATE_POLICY_CHANGE"):
            g.load_baseline_policy("repo", "a" * 40, "b" * 40, g.digest(POLICY))
        for revision in ("main", "HEAD", "https://example.invalid", "-option"):
            with self.subTest(revision=revision), self.assertRaises(g.Rejected): g.git_blob("repo", revision, g.POLICY_PATH)

    def test_missing_baseline_policy_fails_closed_without_fallback(self):
        with patch.object(g.subprocess, "run", return_value=subprocess.CompletedProcess([], 128, b"", b"missing")), self.assertRaises(g.Rejected):
            g.load_baseline_policy("repo", "a" * 40, "b" * 40, g.digest(POLICY))

    def test_immutable_comparison_reads_only_baseline_policy_and_official_objects(self):
        with patch.object(g, "git_blob", side_effect=[POLICY, POLICY, POLICY]) as blob, patch.object(g, "compare_manual", return_value={"modeled": True}) as compare:
            self.assertEqual({"modeled": True}, g.compare_immutable("repo", "a" * 40, "b" * 40, g.digest(POLICY), "archive", "windows-amd64"))
            self.assertEqual([g.POLICY_PATH] * 3, [c.args[2] for c in blob.call_args_list])
            self.assertEqual(("repo", "a" * 40, "b" * 40), compare.call_args.args[2:5])

    def test_cli_rejects_candidate_policy_override_in_immutable_mode(self):
        r = subprocess.run([os.sys.executable, str(MODULE), "compare", "--repo", "repo", "--base-revision", "a" * 40,
                            "--candidate-revision", "b" * 40, "--policy", "candidate-controlled.json", "--policy-sha256", "0" * 64,
                            "--tool-archive", "missing", "--platform", "windows-amd64", "--report-dir", "unused"], capture_output=True, timeout=10)
        self.assertEqual(2, r.returncode)
        self.assertIn(b"no local or candidate policy override", r.stderr)

    def test_input_hash_and_tool_archive_integrity_fail_before_execution(self):
        data = g.canonical(document())
        with patch.object(g, "execute") as execute:
            r = g.compare(POLICY, g.digest(POLICY), data, data, "0" * 64, g.digest(data), "missing", "windows-amd64")
            self.assertEqual("PROVENANCE_FAILED", r["outcome"]); execute.assert_not_called()
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / g.PINS["windows-amd64"][0]; p.write_bytes(b"tampered")
            with patch.object(g, "execute") as execute:
                r = g.compare(POLICY, g.digest(POLICY), data, data, g.digest(data), g.digest(data), p, "windows-amd64")
                self.assertEqual("TOOL_ARCHIVE_IDENTITY_MISMATCH", r["code"]); execute.assert_not_called()

    def test_missing_input_and_tool_do_not_return_pass(self):
        with self.assertRaises(g.Rejected): g.read_file("missing-input-file")
        with tempfile.TemporaryDirectory() as tmp, self.assertRaises(g.Rejected):
            g.extract_tool("missing-tool-file", "windows-amd64", Path(tmp))

    def test_execute_sanitizes_environment_and_uses_explicit_empty_config(self):
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp); tool = work / "model.exe"; tool.write_bytes(b"not executable")
            policy = g.policy_from_bytes(POLICY, g.digest(POLICY)); policy["_binarySha256"] = g.digest(tool.read_bytes())
            # Do not clear/repopulate the real Windows environment: restoring an
            # inherited empty GIT_CONFIG_VALUE can remove it while COUNT survives.
            # A modeled mapping still tests the exact helper environment boundary.
            with patch.object(os, "environ", {**os.environ, "OASDIFF_CONFIG": "evil", "HTTP_PROXY": "evil", "GITHUB_TOKEN": "secret"}), patch.object(g.subprocess, "run", return_value=subprocess.CompletedProcess([], 0)) as run:
                self.assertEqual((0, b""), g.execute(tool, ["--version"], work, policy))
                args, kwargs = run.call_args
                self.assertNotIn("OASDIFF_CONFIG", kwargs["env"]); self.assertNotIn("GITHUB_TOKEN", kwargs["env"]); self.assertNotIn("HTTP_PROXY", kwargs["env"])
                self.assertEqual(work, kwargs["cwd"]); self.assertEqual([str(tool), "-v"], args[0]); self.assertEqual(b"{}\n", (work / "fixed-config.json").read_bytes())

    def test_execution_timeout_os_policy_and_diagnostics_remain_failures(self):
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp); tool = work / "model.exe"; tool.write_bytes(b"not executable")
            policy = g.policy_from_bytes(POLICY, g.digest(POLICY)); policy["_binarySha256"] = g.digest(tool.read_bytes())
            for failure in (OSError("blocked"), subprocess.TimeoutExpired("tool", 30)):
                with self.subTest(failure=type(failure).__name__), patch.object(g.subprocess, "run", side_effect=failure), self.assertRaises(g.Rejected): g.execute(tool, ["--version"], work, policy)
            def diagnostic(*args, **kwargs):
                kwargs["stderr"].write(b"private diagnostic")
                return subprocess.CompletedProcess([], 0)
            with patch.object(g.subprocess, "run", side_effect=diagnostic), self.assertRaisesRegex(g.Rejected, "UNEXPECTED_TOOL_DIAGNOSTIC"):
                g.execute(tool, ["--version"], work, policy)

    def test_report_determinism_private_text_and_fresh_directory(self):
        r, _ = self.compare(breaking=(1, b'[{"id":"rule","level":3,"path":"/sensitive-route","text":"sensitive data"}]'))
        reports = g.report_bytes(r)
        self.assertEqual(reports, g.report_bytes(copy.deepcopy(r)))
        self.assertEqual({"result.json", "changes.json", "summary.md"}, set(reports))
        for data in reports.values(): self.assertNotIn(b"sensitive", data)
        with tempfile.TemporaryDirectory() as tmp:
            dst = Path(tmp) / "reports"; g.write_reports(r, dst)
            self.assertEqual(reports, {p.name: p.read_bytes() for p in dst.iterdir()})
            with self.assertRaises(g.Rejected): g.write_reports(r, dst)
        r["private"] = "not allowed"
        with self.assertRaises(g.Rejected): g.report_bytes(r)

    def test_reordered_engine_findings_derive_same_report(self):
        a = [{"id": "a", "level": 3}, {"id": "b", "level": 2}]
        self.assertEqual(g.classify_breaking(1, g.canonical(a)), g.classify_breaking(1, g.canonical(list(reversed(a)))))

    def test_yaml_and_new_dialect_fail_closed_not_implicitly_converted(self):
        for value in (b"openapi: 3.0.3\npaths: {}\n", g.canonical(dict(document(), openapi="3.1.0"))):
            with self.subTest(value=value), self.assertRaises(g.Rejected): g.validate_document(value)

    def test_cli_missing_input_is_nonzero_and_creates_no_report(self):
        with tempfile.TemporaryDirectory() as tmp:
            dst = Path(tmp) / "reports"
            r = subprocess.run([os.sys.executable, str(MODULE), "qualify", "--policy", str(MODULE.parents[1] / "ci/openapi-governance.json"),
                                "--policy-sha256", g.digest(POLICY), "--base", str(Path(tmp) / "missing"), "--base-sha256", "0" * 64,
                                "--candidate", str(Path(tmp) / "missing"), "--candidate-sha256", "0" * 64,
                                "--tool-archive", "missing", "--platform", "windows-amd64", "--report-dir", str(dst)], capture_output=True, timeout=10)
            self.assertEqual(2, r.returncode)
            self.assertEqual(b"C0_INPUT_OR_REPORT_REJECTED", r.stdout.strip())
            self.assertFalse(dst.exists())

    def test_report_injection_rejected(self):
        result, _ = self.compare()
        for key, value in [("scope", "SECRET"), ("code", "TOKEN_SECRET"), ("childExits", ["SECRET"]), ("tool", {"binarySha256": "SECRET"}), ("diffEmpty", "SECRET")]:
            with self.subTest(key=key):
                altered = copy.deepcopy(result); altered[key] = value
                with self.assertRaises(g.Rejected): g.report_bytes(altered)


class ManualAdapterTests(unittest.TestCase):
    def snapshot(self):
        data = g.canonical(document())
        blob = g.hashlib.sha1(b"blob " + str(len(data)).encode() + b"\0" + data).hexdigest()
        files = [{"path": "docker/swagger/openapi.yaml", "blob": blob, "sha256": g.digest(data), "bytes": len(data)}]
        return {"revision": "a" * 40, "files": files, "manifestSha256": g.digest(g.canonical(files))}, {"docker/swagger/openapi.yaml": data}

    def run_bundle(self, fail=None):
        snapshot, contents = self.snapshot()
        config = b"trusted-config"
        calls = []
        def container(work, command, node=False):
            calls.append(command)
            if node:
                guard = {"schemaVersion": 1, "files": [{"path": f["path"], "sha256": f["sha256"]} for f in snapshot["files"]], "references": [], "parserVersion": g.PARSER["version"], "parserArchiveSha256": g.PARSER["sha256"], "parserManifestSha256": g.PARSER["manifestSha256"]}
                if fail == "guard-hash": guard["files"][0]["sha256"] = "0" * 64
                if fail == "guard-outside": guard["references"] = [{"from": "docker/swagger/openapi.yaml", "target": "ci/redocly.yaml", "sha256": "0" * 64}]
                (work / "out/reference-guard.json").write_bytes(g.canonical(guard))
                return subprocess.CompletedProcess([], 1 if fail == "guard-exit" else 0, b"", b"")
            if command == ["--version"]:
                return subprocess.CompletedProcess([], 0, b"0.0.0" if fail == "version" else b"2.81.0\n", b"")
            if command[0] == "bundle":
                (work / "out/manual.json").write_bytes(b"invalid" if fail == "bad-json" else contents["docker/swagger/openapi.yaml"])
                if fail == "source-mutated": (work / "input/docker/swagger/openapi.yaml").write_bytes(b"tampered")
                return subprocess.CompletedProcess([], 1 if fail == "bundle" else 0, b"", b"")
            return subprocess.CompletedProcess([], 1 if fail == "lint" else 0, b"[]", b"")
        with patch.object(g, "materialize_parser", return_value={"version":g.PARSER["version"],"archiveSha256":g.PARSER["sha256"],"manifestSha256":g.PARSER["manifestSha256"],"files":[]}), patch.object(g, "manual_snapshot", return_value=(snapshot, contents)), patch.object(g, "git_blob", return_value=config), patch.dict(g.MANUAL_ADAPTER, {"configSha256": g.digest(config)}), patch.object(g, "verify_redocly_image", return_value={"image": g.MANUAL_ADAPTER["image"], "imageId": "sha256:" + "1" * 64, "platform": "linux-amd64"}), patch.object(g, "redocly_container", side_effect=container):
            result = g.bundle_manual("repo", "a" * 40)
        return result, calls

    def test_bundle_preserves_identities_and_requires_both_full_validations(self):
        (data, provenance), calls = self.run_bundle()
        self.assertEqual(g.canonical(document()), data)
        self.assertEqual(g.digest(data), provenance["bundleSha256"])
        self.assertEqual("NOT_EXECUTED_BY_ADAPTER", provenance["comparison"])
        self.assertEqual(["/guard/guard.cjs", "--version", "lint", "bundle", "lint"], [c[0] for c in calls])
        for call in calls[2:]: self.assertIn("/config/redocly.yaml", call)
        self.assertNotIn("--dereferenced", calls[3])

    def test_failed_guard_validation_bundle_and_provenance_are_closed(self):
        for failure in ("guard-exit", "guard-hash", "guard-outside", "version", "lint", "bundle", "bad-json", "source-mutated"):
            with self.subTest(failure=failure), self.assertRaises(g.Rejected): self.run_bundle(failure)

    def test_untrusted_config_hash_fails_before_runtime(self):
        with patch.object(g, "manual_snapshot", return_value=self.snapshot()), patch.object(g, "git_blob", return_value=b"candidate-config"), patch.object(g, "verify_redocly_image") as runtime, self.assertRaisesRegex(g.Rejected, "CONFIG_IDENTITY"):
            g.bundle_manual("repo", "a" * 40)
        runtime.assert_not_called()

    def test_snapshot_rejects_links_outside_roots_bad_blobs_and_empty_inventory(self):
        _, contents = self.snapshot(); data = next(iter(contents.values()))
        for record in (b"120000 blob " + b"a" * 40 + b"\tdocker/swagger/openapi.yaml\0", b"100644 blob " + b"a" * 40 + b"\tdocker/swagger/../secret.yaml\0", b"100644 blob " + b"a" * 40 + b"\tdocker/swagger/openapi.yaml\0", b""):
            with self.subTest(record=record), patch.object(g.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, record, b"")), patch.object(g, "git_blob", return_value=data), self.assertRaises(g.Rejected):
                g.manual_snapshot("repo", "a" * 40)

    def test_actual_immutable_manual_snapshot_read_only(self):
        root = MODULE.parents[1]
        snapshot, contents = g.manual_snapshot(root, "96ceef2ac3ff128a5aebac10af26a2933aadcff3")
        self.assertEqual(["docker/swagger/openapi.yaml"], list(contents))
        self.assertEqual("843f6410c0ab14e185e17b1b1b08149fb0efdd99830262741913633cd94cdc15", g.digest(contents["docker/swagger/openapi.yaml"]))
        self.assertEqual(g.digest(g.canonical(snapshot["files"])), snapshot["manifestSha256"])

    def test_redocly_image_requires_local_linux_exact_digest(self):
        context = subprocess.CompletedProcess([], 0, b'[{"Endpoints":{"docker":{"Host":"unix:///var/run/docker.sock"}}}]', b"")
        image = {"Os": "linux", "Architecture": "amd64", "RepoDigests": [g.MANUAL_ADAPTER["image"]], "Id": "sha256:" + "a" * 64}
        with patch.object(g, "docker_call", side_effect=[context, subprocess.CompletedProcess([], 0, g.canonical([image]), b"")]):
            self.assertEqual("linux-amd64", g.verify_redocly_image()["platform"])
        for changed in ({**image, "Os": "windows"}, {**image, "RepoDigests": []}):
            with patch.object(g, "docker_call", side_effect=[context, subprocess.CompletedProcess([], 0, g.canonical([changed]), b"")]), self.assertRaises(g.Rejected): g.verify_redocly_image()
        remote = subprocess.CompletedProcess([], 0, b'[{"Endpoints":{"docker":{"Host":"tcp://remote:2375"}}}]', b"")
        with patch.object(g, "docker_call", return_value=remote), self.assertRaises(g.Rejected): g.verify_redocly_image()

    def test_container_is_offline_readonly_and_never_pulls(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(g, "owned_container_user", return_value="1001:1001"), patch.object(g, "docker_call", return_value=subprocess.CompletedProcess([], 0, b"", b"")) as call:
            g.redocly_container(Path(tmp), ["--version"])
            args = call.call_args.args[0]
            self.assertEqual("none", args[args.index("--network") + 1]); self.assertEqual("never", args[args.index("--pull") + 1])
            self.assertIn("--read-only", args); self.assertIn("no-new-privileges", args)
            self.assertEqual(4, sum(x.endswith(",readonly") for x in args)); self.assertEqual("1001:1001", args[args.index("--user")+1])

    def test_timeout_cleanup_only_owns_recorded_cid_and_label(self):
        calls = []; cid = "c" * 64; run_id = None
        def docker(args, timeout=120):
            nonlocal run_id
            calls.append(args)
            if args[0] == "run":
                run_id = args[args.index("--label") + 1].split("=")[1]
                Path(args[args.index("--cidfile") + 1]).write_text(cid)
                raise g.Rejected("TOOL_FAILED", "MANUAL_DOCKER_UNAVAILABLE")
            if args[:2] == ["container", "inspect"]:
                return subprocess.CompletedProcess([], 0, g.canonical([{"Id": cid, "Config": {"Labels": {"api01c.c0.run": run_id}}}]), b"")
            return subprocess.CompletedProcess([], 0, b"", b"")
        with tempfile.TemporaryDirectory() as tmp, patch.object(g, "owned_container_user", return_value="1001:1001"), patch.object(g, "docker_call", side_effect=docker), self.assertRaises(g.Rejected): g.redocly_container(Path(tmp), ["--version"])
        self.assertEqual(["container", "rm", "--force", cid], calls[-1])
        self.assertFalse(any("prune" in c or "ps" in c for c in calls))

    def test_required_validation_does_not_accept_unknown_or_error_output(self):
        for rc, body in [(1, b"[]"), (0, b'[{"severity":"error"}]'), (0, b'{}'), (0, b'null'), (0, b'not JSON')]:
            with self.subTest(body=body), self.assertRaises(g.Rejected): g.validation_passed(subprocess.CompletedProcess([], rc, body, b""))

    def test_manual_comparison_keeps_separate_provenance_without_paths_in_reports(self):
        data = g.canonical(document())
        provenance = {"source": {"revision": "a" * 40, "manifestSha256": "1" * 64}, "sourceYamlSha256": "2" * 64,
                      "referencedFiles": [], "config": {"revision": g.MANUAL_ADAPTER["trustedConfigRevision"], "sha256": g.MANUAL_ADAPTER["configSha256"]},
                      "validatorBundler": {"image": g.MANUAL_ADAPTER["image"], "version": "2.81.0", "guardSha256": "3" * 64, "parserArchiveSha256": g.PARSER["sha256"], "parserManifestSha256": g.PARSER["manifestSha256"]},
                      "bundleSha256": g.digest(data), "validation": {"yamlReportSha256": "4" * 64, "jsonReportSha256": "5" * 64}}
        modeled, _ = ProtocolTests().compare()
        private_provenance = []
        with patch.object(g, "bundle_manual", return_value=(data, provenance)) as bundle, patch.object(g, "compare", return_value=modeled):
            receipt = g.compare_manual(POLICY, g.digest(POLICY), "repo", "a" * 40, "b" * 40, "archive", "linux-amd64", provenance_sink=private_provenance)
        self.assertEqual([provenance, provenance], private_provenance)
        self.assertEqual([("repo", "a" * 40, None), ("repo", "b" * 40, None)], [c.args for c in bundle.call_args_list])
        self.assertEqual(2, len(receipt["manualInputs"]))
        self.assertNotIn(b"docker/swagger", b"".join(g.report_bytes(receipt).values()))
        receipt["manualInputs"][0]["configSha256"] = "0" * 64
        with self.assertRaises(g.Rejected): g.report_bytes(receipt)

    def test_actual_runner_wrong_platform_never_executes_a_binary_and_records_not_run(self):
        with tempfile.TemporaryDirectory() as tmp:
            args = argparse.Namespace(output=str(Path(tmp) / "actual"), source_revision="a" * 40, policy_sha256=g.digest(POLICY), invocation="123-1")
            with patch.object(sys, "platform", "win32"), patch.object(g, "extract_tool") as tool:
                self.assertEqual(1, actual_linux_qualification(args))
                tool.assert_not_called()
            hashes = audit_actual_reports(args.output, "123-1", "a" * 40, g.digest(POLICY))
            self.assertEqual({"result.json", "changes.json", "summary.md"}, set(hashes))
            result = g.strict_json((Path(args.output) / "derived/result.json").read_bytes())
            self.assertGreater(result["notRun"], 0)
            with self.assertRaises(ValueError): audit_actual_reports(args.output, "999-1", "a" * 40, g.digest(POLICY))
            (Path(args.output) / "derived/raw-spec.json").write_text('{}')
            with self.assertRaises(ValueError): audit_actual_reports(args.output, "123-1", "a" * 40, g.digest(POLICY))


def golden_documents():
    """Real engine inputs, not modeled expected tool outputs."""
    base = document()
    base["paths"]["/items"]["post"]["requestBody"]["content"]["application/json"]["schema"]["properties"]["extra"] = {"type": "string"}
    values = []
    d = copy.deepcopy(base); d["paths"]["/additional"] = {"get": {"operationId": "additional", "responses": {"200": {"description": "ok"}}}}; values.append(("ADDITIVE_OPERATION", d, "NON_BREAKING_DECLARED_CONTRACT"))
    d = copy.deepcopy(base); d["paths"]["/items"]["post"]["responses"]["200"]["content"]["application/json"]["schema"]["properties"]["optional"] = {"type": "string"}; values.append(("ADDITIVE_RESPONSE_PROPERTY", d, "NON_BREAKING_DECLARED_CONTRACT"))
    d = copy.deepcopy(base); d["paths"] = {}; values.append(("REMOVED_OPERATION", d, "BREAKING"))
    d = copy.deepcopy(base); d["paths"]["/items"]["post"]["requestBody"]["content"]["application/json"]["schema"]["properties"]["name"]["type"] = "integer"; values.append(("REQUEST_TYPE", d, "BREAKING"))
    d = copy.deepcopy(base); d["paths"]["/items"]["post"]["responses"]["200"]["content"]["application/json"]["schema"]["properties"]["id"]["type"] = "integer"; values.append(("RESPONSE_TYPE", d, "BREAKING"))
    d = copy.deepcopy(base); d["paths"]["/items"]["post"]["requestBody"]["content"]["application/json"]["schema"]["required"].append("extra"); values.append(("REQUEST_REQUIRED_ADDED", d, "BREAKING"))
    d = copy.deepcopy(base); d["paths"]["/items"]["post"]["responses"]["200"]["content"]["application/json"]["schema"]["required"] = []; values.append(("RESPONSE_REQUIRED_REMOVED", d, "BREAKING"))
    values += [("INVALID_SPEC", {}, "VALIDATION_FAILED"), ("UNRESOLVED_REF", {**base, "components": {"schemas": {"Missing": {"$ref": "#/components/schemas/Absent"}}}}, "VALIDATION_FAILED")]
    return g.canonical(base), [(name, g.canonical(d), expected) for name, d, expected in values]


STAGES = {"NONE", "ENVIRONMENT", "SOURCE", "TOOL", "SEMANTIC", "REFERENCE", "MANUAL", "FINALIZE"}
REASONS = {"NONE", "CASE_EXPECTATION_MISMATCH", "INVALID_RESULT_OR_ENVIRONMENT", "OS_OPERATION_FAILED", "COMMAND_TIMEOUT", "COMMAND_FAILED", "UNEXPECTED_FAILURE"} | g.SAFE_CODES
CLEANUP_STATES = {"UNKNOWN", "PRESENT_OBSERVED", "ABSENT_OBSERVED", "REMOVAL_ACKNOWLEDGED_ABSENCE_UNKNOWN"}
NATIVE101_DISPOSITION = {"case": "INVALID_FLAG_EXIT_101", "status": "NOT_QUALIFIED",
                         "reason": "NO_REPRODUCIBLE_CLI_PATH_ESTABLISHED", "authorization": "OWNER_APPROVED_R3"}


LIMITS = {"abnormalCleanup": "NOT_RUN", "hostileProcessContainment": "NOT_RUN", "cleanupScope": "OWNED_RESOURCES_ONLY"}


def empty_evidence():
    return {"tool": {"version": "NOT_RUN", "versionOutputSha256": "NOT_RUN"},
            "redocly": {"imageSha256": g.MANUAL_ADAPTER["image"].split("sha256:")[1], "imageId": "NOT_RUN", "version": "NOT_RUN", "parserVersion": "NOT_RUN", "nodeVersion": "NOT_RUN", "nodeBinarySha256": "NOT_RUN", "inputReadable": False, "outputWritable": False},
            "manual": [], "comparisons": [], "permissions": {}, "parserIdentity": {}, "native101Disposition": dict(NATIVE101_DISPOSITION), "nativeDiagnostics": [], "stageDiagnostics": [], "determinism": [], "cleanup": {"status": "NOT_RUN", "resources": []}, "limitations": dict(LIMITS)}


def safe_manual_evidence(p):
    """Opaque file IDs preserve source/ref identity without exporting paths."""
    image = p["validatorBundler"]
    return {"sourceRevision": p["source"]["revision"], "sourceYamlSha256": p["sourceYamlSha256"],
            "sourceManifestSha256": p["source"]["manifestSha256"],
            "files": [{"id": g.digest(f["path"].encode()), "sha256": f["sha256"], "blob": f["blob"], "bytes": f["bytes"]} for f in p["source"]["files"]],
            "references": [{"from": g.digest(f["from"].encode()), "target": g.digest(f["target"].encode()), "sha256": f["sha256"]} for f in p["referencedFiles"]],
            "configRevision": p["config"]["revision"], "configSha256": p["config"]["sha256"],
            "imageSha256": image["image"].split("sha256:")[1], "imageId": image["imageId"].removeprefix("sha256:"),
            "validatorVersion": image["version"], "parserVersion": image["parserVersion"], "guardSha256": image["guardSha256"], "parserArchiveSha256": image["parserArchiveSha256"], "parserManifestSha256": image["parserManifestSha256"],
            "bundleSha256": p["bundleSha256"], "validation": dict(p["validation"])}


def expected_case_observation(name, observed, exits):
    """Independent audit oracle, not the runner's claimed passed flag."""
    semantics = {n: expected for n, _, expected in golden_documents()[1]}
    if name in semantics:
        expected = semantics[name]
        expected_exits = [] if expected == "VALIDATION_FAILED" else [0, 0, 0, int(expected == "BREAKING"), 0]
        return observed == expected and exits == expected_exits
    if name in {"VERSION", "FLAGS_BREAKING", "FLAGS_VALIDATE", "FLAGS_DIFF", "OUTPUT_SCHEMA", "REFERENCE_ROOT_ALLOWED_LOCAL"}:
        return observed == "CHECK" and exits == [0]
    if name.startswith("REFERENCE_"):
        return observed == "CHECK" and exits == [1]
    fixed = {"INVALID_FLAG_EXIT_101": ("CHECK", [101]), "INVALID_SPEC_EXIT_102": ("CHECK", [102]),
             "DIRECT_EXTERNAL_REF_REJECTION": ("CHECK", [123]), "UNSUPPORTED_TOOL_EXIT_FAILS_CLOSED": ("TOOL_FAILED", [100]),
             "PROVENANCE_FAILURE": ("PROVENANCE_FAILED", []), "MISSING_TOOL": ("PROVENANCE_FAILED", []), "TOOL_ARCHIVE_INTEGRITY": ("PROVENANCE_FAILED", [])}
    if name in fixed:
        return (observed, exits) == fixed[name]
    if name == "DIRECT_UNRESOLVED_REF":
        return observed == "CHECK" and exits in ([1], [102])
    if name == "OFFICIAL_MANUAL_YAML_JSON_OASDIFF":
        return observed == "NON_BREAKING_DECLARED_CONTRACT" and exits == []
    return observed == "CHECK" and exits == []


NATIVE_PROBES = {"ROOT_VERSION_STANDALONE": ("VERSION", [0]), "ROOT_VERSION_CONFIG": ("VERSION_CONFIG", [100]),
                 "ROOT_LONG_VERSION_CONFIG": ("VERSION_CONFIG", [100]), "VALID_COMPARISON": ("BREAKING", [0]),
                 "PARSER_UNKNOWN_OPTION": ("PARSER_OPTION", [100]), "PARSER_INVALID_ENUM": ("PARSER_ENUM", [100]), "VALID_DIFF_COMPARISON": ("DIFF", [0]),
                 "MISSING_COMPARISON_OPERAND": ("MISSING_OPERAND", [100]), "NODE_STARTUP": ("NODE_STARTUP", [0])}
REFERENCE_REASONS = {"REFERENCE_ROOT_ALLOWED_LOCAL": "GUARD_OK", "REFERENCE_ROOT_ESCAPE_REJECTED": "GUARD_REF_OUTSIDE_ROOT",
                     "REFERENCE_REMOTE_REJECTED": "GUARD_REF_EXTERNAL", "REFERENCE_ABSOLUTE_REJECTED": "GUARD_REF_EXTERNAL",
                     "REFERENCE_ENCODED_REJECTED": "GUARD_REF_EXTERNAL"}


def native_probe_pass(diagnostic):
    g.validate_process_diagnostic(diagnostic)
    if diagnostic["observedExit"] not in diagnostic["expectedExits"]: return False
    category = diagnostic["category"]
    if category == "VERSION_CONFIG":
        return diagnostic["stdoutClass"] == "EMPTY" and diagnostic["stderrClass"] == "OTHER"
    if category == "VERSION":
        return diagnostic["stdoutClass"] == "VERSION" and diagnostic["stderrClass"] == "EMPTY"
    if category == "NODE_STARTUP":
        return diagnostic["stdoutClass"] == "NODE_VERSION" and diagnostic["stderrClass"] == "EMPTY"
    if category in {"BREAKING", "DIFF"}:
        return diagnostic["stdoutClass"] == "JSON" and diagnostic["stderrClass"] == "EMPTY"
    if category == "PARSER_OPTION": return diagnostic["stderrClass"] == "INVALID_OPTION"
    if category == "PARSER_ENUM": return diagnostic["stderrClass"] == "INVALID_ENUM"
    return category == "MISSING_OPERAND" and diagnostic["stderrClass"] == "OTHER"


def qualification_case(name, passed, observed="CHECK", exits=()):
    g.require(name in expected_actual_cases() and observed in g.OUTCOMES | {"CHECK", "REJECTED", "NOT_RUN"})
    exits = list(exits)
    # The producer cannot claim a pass that the independent exit/semantic oracle rejects.
    positive = bool(passed) and observed != "NOT_RUN" and expected_case_observation(name, observed, exits)
    return {"id": name, "passed": positive, "observed": observed, "childExits": exits,
            "reason": "NOT_RUN" if observed == "NOT_RUN" else "MATCH" if positive else "MISMATCH"}


def semantic_receipt(receipt):
    # Raw process-output digests are per-invocation diagnostics, not semantics.
    # Full receipts remain retained/audited; only determinism excludes that field.
    return {k: v for k, v in receipt.items() if k != "executionDiagnostics"}


def semantic_determinism(left, right, expected):
    return (left["outcome"] == right["outcome"] == expected and left["code"] == right["code"] == "DECLARED_DOCUMENTS_ONLY"
            and g.report_bytes(semantic_receipt(left)) == g.report_bytes(semantic_receipt(right)))


def validate_recoverable_evidence(evidence, ids, cases, aggregate):
    g.require(isinstance(evidence, dict) and set(evidence) == set(empty_evidence()))
    g.require(evidence["limitations"] == LIMITS)
    g.require(evidence["native101Disposition"] == NATIVE101_DISPOSITION)
    parser_expected = {"version":g.PARSER["version"],"archiveSha256":g.PARSER["sha256"],"manifestSha256":g.PARSER["manifestSha256"]}
    if evidence["parserIdentity"]: g.require(evidence["parserIdentity"] == parser_expected)
    if aggregate == "PASS": g.require(evidence["parserIdentity"] == parser_expected)
    if evidence["permissions"]: g.validate_permissions(evidence["permissions"])
    if aggregate == "PASS": g.validate_permissions(evidence["permissions"])
    for key in ("nativeDiagnostics", "stageDiagnostics"):
        rows = evidence[key]
        g.require(isinstance(rows, list) and len(rows) <= (9 if key == "nativeDiagnostics" else 64))
        g.require(len({r["id"] for r in rows}) == len(rows))
        for row in rows:
            g.require(set(row) == {"id", "diagnostic"})
            g.validate_process_diagnostic(row["diagnostic"])
            if key == "nativeDiagnostics":
                g.require(row["id"] in NATIVE_PROBES)
                category, exits = NATIVE_PROBES[row["id"]]
                g.require(row["diagnostic"]["category"] == category and row["diagnostic"]["expectedExits"] == exits)
            else:
                g.require(row["id"] in REFERENCE_REASONS.keys() | {"MANUAL_1", "MANUAL_2"})
                g.require(row["diagnostic"]["category"] == "REFERENCE_GUARD")
                if row["id"] in cases and cases[row["id"]]["passed"]:
                    g.require(row["diagnostic"]["reason"] == REFERENCE_REASONS[row["id"]])
    for name in REFERENCE_REASONS:
        if cases[name]["passed"]:
            matches = [r for r in evidence["stageDiagnostics"] if r["id"] == name]
            g.require(len(matches) == 1 and matches[0]["diagnostic"]["observedExit"] == cases[name]["childExits"][0])
    t = evidence["tool"]
    g.require(set(t) == {"version", "versionOutputSha256"} and t["version"] in {"NOT_RUN", "UNKNOWN", "1.42.0"})
    g.require(t["versionOutputSha256"] == "NOT_RUN" or bool(g.HEX.fullmatch(t["versionOutputSha256"])))
    if cases["VERSION"]["passed"]: g.require(t["version"] == "1.42.0" and t["versionOutputSha256"] != "NOT_RUN")
    image = evidence["redocly"]
    g.require(set(image) == {"imageSha256", "imageId", "version", "parserVersion", "nodeVersion", "nodeBinarySha256", "inputReadable", "outputWritable"})
    g.require(image["imageSha256"] == g.MANUAL_ADAPTER["image"].split("sha256:")[1])
    g.require(image["imageId"] in {"NOT_RUN", "UNKNOWN"} or bool(g.HEX.fullmatch(image["imageId"])))
    g.require(image["version"] in {"2.81.0", "UNKNOWN", "NOT_RUN"})
    g.require(isinstance(image["parserVersion"], str) and (image["parserVersion"] in {"UNKNOWN", "NOT_RUN"} or bool(re.fullmatch(r"\d+\.\d+\.\d+", image["parserVersion"]))))
    g.require(image["nodeVersion"] in {"NOT_RUN", "UNKNOWN"} or bool(re.fullmatch(r"24\.\d+\.\d+", image["nodeVersion"])))
    g.require(image["nodeBinarySha256"] in {"NOT_RUN", "UNKNOWN"} or bool(g.HEX.fullmatch(image["nodeBinarySha256"])))
    g.require(type(image["inputReadable"]) is bool and type(image["outputWritable"]) is bool)
    if aggregate == "PASS":
        g.require(image["nodeVersion"] not in {"NOT_RUN", "UNKNOWN"} and bool(g.HEX.fullmatch(image["nodeBinarySha256"])) and image["inputReadable"] and image["outputWritable"])
    manual = evidence["manual"]
    g.require(isinstance(manual, list) and len(manual) <= 4)
    for item in manual:
        expected_keys = {"sourceRevision", "sourceYamlSha256", "sourceManifestSha256", "files", "references", "configRevision", "configSha256", "imageSha256", "imageId", "validatorVersion", "parserVersion", "guardSha256", "parserArchiveSha256", "parserManifestSha256", "bundleSha256", "validation"}
        g.require(isinstance(item, dict) and set(item) == expected_keys)
        for key in {"sourceYamlSha256", "sourceManifestSha256", "configSha256", "imageSha256", "imageId", "guardSha256", "bundleSha256"}:
            g.require(isinstance(item[key], str) and bool(g.HEX.fullmatch(item[key])))
        g.require(item["sourceRevision"] == item["configRevision"] == g.MANUAL_ADAPTER["trustedConfigRevision"])
        snapshot, contents = g.manual_snapshot(MODULE.parents[1], item["sourceRevision"])
        g.require(item["sourceManifestSha256"] == snapshot["manifestSha256"] and item["sourceYamlSha256"] == g.digest(contents["docker/swagger/openapi.yaml"]))
        g.require(item["files"] == [{"id": g.digest(f["path"].encode()), "sha256": f["sha256"], "blob": f["blob"], "bytes": f["bytes"]} for f in snapshot["files"]])
        g.require(item["configSha256"] == g.MANUAL_ADAPTER["configSha256"] and item["guardSha256"] == g.digest(g.MANUAL_REFERENCE_GUARD.encode()) and item["parserArchiveSha256"] == g.PARSER["sha256"] and item["parserManifestSha256"] == g.PARSER["manifestSha256"])
        g.require(item["imageSha256"] == image["imageSha256"] and item["imageId"] == image["imageId"])
        g.require(item["validatorVersion"] == image["version"] == "2.81.0" and item["parserVersion"] == image["parserVersion"] == g.PARSER["version"])
        g.require(isinstance(item["files"], list) and 0 < len(item["files"]) <= 64 and len({f["id"] for f in item["files"]}) == len(item["files"]))
        file_map = {}
        for f in item["files"]:
            g.require(set(f) == {"id", "sha256", "blob", "bytes"} and type(f["bytes"]) is int and 0 <= f["bytes"] <= 8388608)
            g.require(all(isinstance(f[k], str) and bool(g.HEX.fullmatch(f[k])) for k in ("id", "sha256")))
            g.require(isinstance(f["blob"], str) and bool(re.fullmatch(r"[a-f0-9]{40}", f["blob"])))
            file_map[f["id"]] = f["sha256"]
        g.require(file_map.get(g.digest(b"docker/swagger/openapi.yaml")) == item["sourceYamlSha256"])
        g.require(isinstance(item["references"], list) and len(item["references"]) <= 10000)
        for ref in item["references"]:
            g.require(set(ref) == {"from", "target", "sha256"} and ref["from"] in file_map and file_map.get(ref["target"]) == ref["sha256"])
        v = item["validation"]
        g.require(set(v) == {"yamlExit", "yamlReportSha256", "jsonExit", "jsonReportSha256"})
        g.require(type(v["yamlExit"]) is int and type(v["jsonExit"]) is int and v["yamlExit"] == v["jsonExit"] == 0)
        g.require(all(isinstance(v[k], str) and bool(g.HEX.fullmatch(v[k])) for k in ("yamlReportSha256", "jsonReportSha256")))
    comparisons = evidence["comparisons"]
    comparison_ids = {n for n, _, _ in golden_documents()[1]} | {"REPEAT_BREAKING", "MANUAL_1", "MANUAL_2"}
    g.require(isinstance(comparisons, list) and len(comparisons) <= 12 and len({r["id"] for r in comparisons}) == len(comparisons))
    by_id = {}
    for row in comparisons:
        g.require(set(row) == {"id", "receipt"} and row["id"] in comparison_ids)
        r = row["receipt"]; g.report_bytes(r)
        g.require(r["policySha256"] == ids["policySha256"])
        if r["tool"]:
            g.require(r["tool"]["archiveSha256"] == ids.get("archiveSha256") and r["tool"]["binarySha256"] == ids.get("binarySha256"))
        if row["id"] in cases:
            c = cases[row["id"]]; g.require(r["outcome"] == c["observed"] and r["childExits"] == c["childExits"])
        base, golden = golden_documents()
        golden_by_id = {name: candidate for name, candidate, _ in golden}
        if row["id"] in golden_by_id:
            g.require(r["baseSha256"] == g.digest(base) and r["candidateSha256"] == g.digest(golden_by_id[row["id"]]))
        if r["outcome"] in {"NON_BREAKING_DECLARED_CONTRACT", "BREAKING"}:
            g.require(r["code"] == "DECLARED_DOCUMENTS_ONLY" and r["tool"])
            g.require((r["outcome"] == "BREAKING") == any(c["severity"] == "ERR" for c in r["changes"]))
        by_id[row["id"]] = r
    determinism = evidence["determinism"]
    g.require(isinstance(determinism, list) and len(determinism) <= 2 and len({d["id"] for d in determinism}) == len(determinism))
    for d in determinism:
        g.require(set(d) == {"id", "leftSha256", "rightSha256", "outcome"} and d["id"] in {"DETERMINISTIC_BREAKING_REPORT", "DETERMINISTIC_MANUAL_REPORT"})
        g.require(all(isinstance(d[k], str) and bool(g.HEX.fullmatch(d[k])) for k in ("leftSha256", "rightSha256")))
        g.require(d["outcome"] in {"EQUAL", "DIFFERENT"} and (d["outcome"] == "EQUAL") == (d["leftSha256"] == d["rightSha256"]))
        left, right = ("REQUEST_TYPE", "REPEAT_BREAKING") if d["id"] == "DETERMINISTIC_BREAKING_REPORT" else ("MANUAL_1", "MANUAL_2")
        g.require(left in by_id and right in by_id and d["leftSha256"] == g.digest(g.canonical(semantic_receipt(by_id[left]))) and d["rightSha256"] == g.digest(g.canonical(semantic_receipt(by_id[right]))))
        if cases[d["id"]]["passed"]:
            g.require(d["outcome"] == "EQUAL" and semantic_determinism(by_id[left], by_id[right], "BREAKING" if d["id"] == "DETERMINISTIC_BREAKING_REPORT" else "NON_BREAKING_DECLARED_CONTRACT"))
    clean = evidence["cleanup"]
    g.require(isinstance(clean, dict) and set(clean) == {"status", "resources"} and clean["status"] in {"NOT_RUN", "UNKNOWN", "ABSENT_OBSERVED"})
    g.require(isinstance(clean["resources"], list) and len(clean["resources"]) <= 256)
    for resource in clean["resources"]:
        g.require(set(resource) == {"id", "outcome", "inspectExit", "removeExit"} and bool(g.HEX.fullmatch(resource["id"])) and resource["outcome"] in CLEANUP_STATES)
        g.require(all(resource[k] is None or type(resource[k]) is int for k in ("inspectExit", "removeExit")))
        if resource["outcome"] == "ABSENT_OBSERVED": g.require(resource["inspectExit"] is not None and resource["inspectExit"] != 0)
        if resource["outcome"] == "PRESENT_OBSERVED": g.require(resource["inspectExit"] == 0)
        if resource["outcome"] == "REMOVAL_ACKNOWLEDGED_ABSENCE_UNKNOWN": g.require(resource["removeExit"] == 0 and resource["inspectExit"] == 0)
    g.require(len({r["id"] for r in clean["resources"]}) == len(clean["resources"]))
    if clean["status"] == "NOT_RUN": g.require(clean["resources"] == [])
    if clean["status"] == "ABSENT_OBSERVED": g.require(bool(clean["resources"]) and all(r["outcome"] == "ABSENT_OBSERVED" for r in clean["resources"]))
    if aggregate == "PASS":
        g.require(clean["status"] != "NOT_RUN" and bool(clean["resources"]))
        native = {r["id"]: r["diagnostic"] for r in evidence["nativeDiagnostics"]}
        g.require(set(native) == set(NATIVE_PROBES))
        g.require(all(native_probe_pass(d) for d in native.values()))
        g.require(len(manual) == 4 and set(by_id) == comparison_ids and len(determinism) == 2)
        g.require(all(item["bundleSha256"] == manual[0]["bundleSha256"] for item in manual))
        g.require(by_id["MANUAL_1"]["outcome"] == by_id["MANUAL_2"]["outcome"] == "NON_BREAKING_DECLARED_CONTRACT")
        for i, key in enumerate(("MANUAL_1", "MANUAL_2")):
            r = by_id[key]
            g.require(r["baseSha256"] == manual[2*i]["bundleSha256"] and r["candidateSha256"] == manual[2*i+1]["bundleSha256"])
        g.require(ids["manualReceiptSha256"] == g.digest(g.canonical(by_id["MANUAL_1"])))


def actual_linux_qualification(args):
    """Opt-in only; never selected by unittest discovery or Windows tests."""
    if not re.fullmatch(r"[a-f0-9]{40}", args.source_revision) or not g.HEX.fullmatch(args.policy_sha256) or not re.fullmatch(r"\d+-\d+", args.invocation):
        raise ValueError("invalid externally pinned qualification identity")
    result = {"schemaVersion": 2, "scope": "C0_ACTUAL_LINUX_QUALIFICATION", "invocation": args.invocation,
              "outcome": "FAIL", "cases": [], "identities": {"sourceRevision": args.source_revision, "policySha256": args.policy_sha256},
              "diagnostic": {"stage": "NONE", "reason": "NONE", "case": "NONE"}, "evidence": empty_evidence()}
    out = Path(args.output).resolve()
    if out.exists():
        raise ValueError("fresh qualification output required")
    private = out / "private"; private.mkdir(parents=True)
    def case(name, passed, observed="CHECK", exits=()):
        result["cases"].append(qualification_case(name, passed, observed, exits))
    stage = "ENVIRONMENT"
    base_docker_call = g.docker_call
    cleanup = {}
    def observed_docker(command, timeout=120):
        actual = base_docker_call(command, timeout)
        index = len(list(private.glob("redocly-*.json")))
        (private / ("redocly-" + str(index) + ".json")).write_bytes(g.canonical({"command": command, "exit": actual.returncode,
            "stdout": actual.stdout.decode("utf-8", errors="replace"), "stderr": actual.stderr.decode("utf-8", errors="replace")}))
        cid = None
        if command[0] == "run" and "--cidfile" in command:
            cidfile = Path(command[command.index("--cidfile") + 1])
            if cidfile.is_file(): cid = cidfile.read_text().strip()
            if not cid or not re.fullmatch(r"[a-f0-9]{64}", cid):
                opaque = g.digest(command[command.index("--label") + 1].encode())
                cleanup[opaque] = {"id": opaque, "outcome": "UNKNOWN", "inspectExit": None, "removeExit": None}
        elif command[:2] in (["container", "inspect"], ["container", "rm"]):
            cid = command[-1]
        if cid and re.fullmatch(r"[a-f0-9]{64}", cid):
            opaque = g.digest(cid.encode()); row = cleanup.setdefault(opaque, {"id": opaque, "outcome": "UNKNOWN", "inspectExit": None, "removeExit": None})
            if command[:2] == ["container", "inspect"]:
                row["inspectExit"] = actual.returncode
                row["outcome"] = "PRESENT_OBSERVED" if actual.returncode == 0 else "ABSENT_OBSERVED" if b"No such container" in actual.stderr else "UNKNOWN"
            elif command[:2] == ["container", "rm"]:
                row["removeExit"] = actual.returncode
                row["outcome"] = "REMOVAL_ACKNOWLEDGED_ABSENCE_UNKNOWN" if actual.returncode == 0 else "UNKNOWN"
        return actual
    g.docker_call = observed_docker
    try:
        if sys.platform != "linux" or platform.machine() not in {"x86_64", "AMD64"} or os.geteuid() == 0:
            raise ValueError("Ubuntu x86_64 nonroot execution required")
        release = Path("/etc/os-release").read_text()
        if 'ID=ubuntu' not in release or 'VERSION_ID="24.04"' not in release:
            raise ValueError("Ubuntu24.04 required")
        current_netns = os.readlink("/proc/self/ns/net")
        if not re.fullmatch(r"net:\[\d+\]", args.host_netns) or current_netns == args.host_netns:
            raise ValueError("separate offline network namespace required")
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
            try:
                sock.connect(("192.0.2.1", 9))
                raise ValueError("outbound route unexpectedly available")
            except OSError:
                pass
        case("OFFLINE_NETNS", True)
        stage = "SOURCE"
        repo = Path(args.repo).resolve()
        head = subprocess.check_output(["git", "-C", str(repo), "rev-parse", "HEAD"]).decode().strip()
        if head != args.source_revision or not re.fullmatch(r"[a-f0-9]{40}", head):
            raise ValueError("reviewed immutable source required")
        for git_args in (["diff", "--exit-code"], ["diff", "--cached", "--exit-code"]):
            subprocess.run(["git", "-C", str(repo), *git_args], check=True, stdout=subprocess.DEVNULL)
        policy = (repo / "ci/openapi-governance.json").read_bytes()
        p = g.policy_from_bytes(policy, args.policy_sha256)
        case("REVIEWED_SOURCE_POLICY", True)
        result["identities"].update(sourceRevision=head, policySha256=g.digest(policy), pythonVersion=platform.python_version(), pythonBinarySha256=g.digest(Path(sys.executable).read_bytes()))
        stage = "TOOL"
        with tempfile.TemporaryDirectory(prefix="c0-actual-linux-") as tmp:
            work = Path(tmp); tool, identity = g.extract_tool(args.archive, "linux-amd64", work)
            result["identities"].update(identity)
            def raw(command, standalone=False):
                if g.digest(tool.read_bytes()) != identity["binarySha256"]:
                    raise ValueError("tool bytes changed")
                cfg = work / "fixed-config.json"; cfg.write_bytes(b"{}\n")
                env = {"HOME": str(work), "TMPDIR": str(work), "LANG": "C", "TZ": "UTC"}
                r = subprocess.run([str(tool), *command] + ([] if standalone else ["--config", str(cfg)]), cwd=work, env=env, capture_output=True, timeout=30)
                if len(r.stdout) + len(r.stderr) > 8388608:
                    raise ValueError("tool output limit")
                return r
            base_bytes, _ = golden_documents()
            operands = [work / "probe-base.json", work / "probe-candidate.json"]
            for path in operands: path.write_bytes(base_bytes)
            semantic_command = ["breaking", "--format", "json", "--fail-on", "WARN", "--allow-external-refs=false", *map(str, operands)]
            diff_command = ["diff", "--format", "json", "--allow-external-refs=false", *map(str, operands)]
            probe_commands = [("ROOT_VERSION_STANDALONE", ["-v"], True), ("ROOT_VERSION_CONFIG", ["-v"], False),
                              ("ROOT_LONG_VERSION_CONFIG", ["--version"], False), ("VALID_COMPARISON", semantic_command, False),
                              ("PARSER_UNKNOWN_OPTION", [*semantic_command, "--api01c-unsupported-flag"], False),
                              ("VALID_DIFF_COMPARISON", diff_command, False), ("PARSER_INVALID_ENUM", [*diff_command, "--exclude-elements", "xxx"], False),
                              ("MISSING_COMPARISON_OPERAND", semantic_command[:-1], False)]
            native_results = {}
            for probe_id, command, standalone in probe_commands:
                native = raw(command, standalone); native_results[probe_id] = native
                category, expected = NATIVE_PROBES[probe_id]
                result["evidence"]["nativeDiagnostics"].append({"id": probe_id, "diagnostic": g.process_diagnostic(category, expected, native.returncode, native.stdout, native.stderr)})
            version = native_results["ROOT_VERSION_STANDALONE"]
            result["evidence"]["tool"] = {"version": "1.42.0" if version.returncode == 0 and bool(g.re.fullmatch(rb"oasdiff version 1\.42\.0\s*", version.stdout)) else "UNKNOWN", "versionOutputSha256": g.digest(version.stdout)}
            case("VERSION", version.returncode == 0 and not version.stderr.strip() and bool(g.re.fullmatch(rb"oasdiff version 1\.42\.0\s*", version.stdout)), exits=[version.returncode])
            for subcommand, required_flags in [("breaking", [b"--fail-on", b"--allow-external-refs", b"--format"]), ("validate", [b"--fail-on", b"--allow-external-refs", b"--format"]), ("diff", [b"--allow-external-refs", b"--format"])]:
                help_result = raw([subcommand, "--help"])
                (private / (subcommand + "-help.txt")).write_bytes(help_result.stdout + help_result.stderr)
                case("FLAGS_" + subcommand.upper(), help_result.returncode == 0 and all(flag in help_result.stdout for flag in required_flags), exits=[help_result.returncode])
                result["identities"][subcommand + "HelpSha256"] = g.digest(help_result.stdout)
            schema = raw(["schema"])
            case("OUTPUT_SCHEMA", schema.returncode == 0 and isinstance(g.strict_json(schema.stdout), dict), exits=[schema.returncode])
            result["identities"]["schemaSha256"] = g.digest(schema.stdout)
            (private / "tool-schema.json").write_bytes(schema.stdout)
            bad_flag = native_results["PARSER_UNKNOWN_OPTION"]
            # Owner-approved R3 disposition is explicit in evidence. The historical
            # native101 case is not a fabricated PASS or an active native requirement.
            try:
                g.classify_breaking(bad_flag.returncode, bad_flag.stdout)
                case("UNSUPPORTED_TOOL_EXIT_FAILS_CLOSED", False, exits=[bad_flag.returncode])
            except g.Rejected as rejected:
                case("UNSUPPORTED_TOOL_EXIT_FAILS_CLOSED", rejected.outcome == "TOOL_FAILED", rejected.outcome, [bad_flag.returncode])
            invalid = work / "invalid.json"; invalid.write_bytes(b'{broken')
            bad_spec = raw(["validate", "--format", "json", "--allow-external-refs=false", str(invalid)])
            case("INVALID_SPEC_EXIT_102", bad_spec.returncode == 102, exits=[bad_spec.returncode])
            unresolved = document(); unresolved["components"] = {"schemas": {"Broken": {"$ref": "#/components/schemas/Absent"}}}
            invalid.write_bytes(g.canonical(unresolved))
            unresolved_result = raw(["validate", "--format", "json", "--allow-external-refs=false", str(invalid)])
            rejected_ref = unresolved_result.returncode == 102
            if unresolved_result.returncode == 1:
                rejected_ref = any(f["level"] == 3 for f in g.parse_findings(unresolved_result.stdout, g.FINDING_KEYS))
            case("DIRECT_UNRESOLVED_REF", rejected_ref, exits=[unresolved_result.returncode])
            external = document(); external["components"] = {"schemas": {"External": {"$ref": "http://192.0.2.1:9/blocked.json"}}}
            invalid.write_bytes(g.canonical(external))
            external_result = raw(["validate", "--format", "json", "--allow-external-refs=false", str(invalid)])
            diagnostic = (external_result.stdout + external_result.stderr).lower()
            case("DIRECT_EXTERNAL_REF_REJECTION", external_result.returncode == 123 and b"external" in diagnostic and (b"disallow" in diagnostic or b"not allowed" in diagnostic), exits=[external_result.returncode])
            (private / "external-rejection.txt").write_bytes(diagnostic)
        base, goldens = golden_documents()
        stage = "SEMANTIC"
        receipts = {}
        for name, candidate, expected in goldens:
            receipt = g.compare(policy, args.policy_sha256, base, candidate, g.digest(base), g.digest(candidate), args.archive, "linux-amd64")
            receipts[name] = receipt
            result["evidence"]["comparisons"].append({"id": name, "receipt": receipt})
            (private / (name + ".json")).write_bytes(g.canonical(receipt))
            case(name, receipt["outcome"] == expected, receipt["outcome"], receipt["childExits"])
        repeat = g.compare(policy, args.policy_sha256, base, goldens[3][1], g.digest(base), g.digest(goldens[3][1]), args.archive, "linux-amd64")
        result["evidence"]["comparisons"].append({"id": "REPEAT_BREAKING", "receipt": repeat})
        left, right = g.digest(g.canonical(semantic_receipt(receipts[goldens[3][0]]))), g.digest(g.canonical(semantic_receipt(repeat)))
        result["evidence"]["determinism"].append({"id": "DETERMINISTIC_BREAKING_REPORT", "leftSha256": left, "rightSha256": right, "outcome": "EQUAL" if left == right else "DIFFERENT"})
        case("DETERMINISTIC_BREAKING_REPORT", semantic_determinism(receipts[goldens[3][0]], repeat, "BREAKING"))
        bad_hash = g.compare(policy, args.policy_sha256, base, base, "0" * 64, g.digest(base), args.archive, "linux-amd64")
        case("PROVENANCE_FAILURE", bad_hash["outcome"] == "PROVENANCE_FAILED" and bad_hash["code"] == "SPEC_HASH_MISMATCH", bad_hash["outcome"])
        missing = g.compare(policy, args.policy_sha256, base, base, g.digest(base), g.digest(base), work / "missing-tool", "linux-amd64")
        case("MISSING_TOOL", missing["outcome"] == "PROVENANCE_FAILED" and missing["code"] == "INPUT_MISSING_OR_LINK", missing["outcome"])
        with tempfile.TemporaryDirectory(prefix="c0-integrity-") as corrupt:
            tampered = Path(corrupt) / g.PINS["linux-amd64"][0]; tampered.write_bytes(b"not approved archive")
            mismatch = g.compare(policy, args.policy_sha256, base, base, g.digest(base), g.digest(base), tampered, "linux-amd64")
            case("TOOL_ARCHIVE_INTEGRITY", mismatch["outcome"] == "PROVENANCE_FAILED" and mismatch["code"] == "TOOL_ARCHIVE_IDENTITY_MISMATCH", mismatch["outcome"])
        stage = "REFERENCE"
        image = g.verify_redocly_image()
        result["evidence"]["redocly"]["imageId"] = image["imageId"].removeprefix("sha256:")
        for label, ref, should_pass in [("REFERENCE_ROOT_ALLOWED_LOCAL", "parts/item.yaml", True),
                ("REFERENCE_ROOT_ESCAPE_REJECTED", "../outside.yaml", False),
                ("REFERENCE_REMOTE_REJECTED", "https://192.0.2.1:9/ref", False),
                ("REFERENCE_ABSOLUTE_REJECTED", "/config/redocly.yaml", False),
                ("REFERENCE_ENCODED_REJECTED", "%2e%2e/outside.yaml", False)]:
            with tempfile.TemporaryDirectory(prefix="c0-ref-") as temp:
                work = Path(temp)
                for name in ("input/docker/swagger/parts", "guard", "config", "out"): (work / name).mkdir(parents=True)
                root_doc = document(); root_doc["components"] = {"schemas": {"Item": {"$ref": ref}}}
                files = {"docker/swagger/openapi.yaml": g.canonical(root_doc), "docker/swagger/parts/item.yaml": b'{"type":"string"}\n'}
                for name, data in files.items(): (work / "input" / name).write_bytes(data)
                parser = g.materialize_parser(args.parser_archive, work / "parser")
                result["evidence"]["parserIdentity"] = {k:parser[k] for k in ("version","archiveSha256","manifestSha256")}
                (work / "guard/parser.json").write_bytes(g.canonical(parser))
                (work / "guard/guard.cjs").write_bytes(g.MANUAL_REFERENCE_GUARD.encode())
                (work / "guard/inputs.json").write_bytes(g.canonical({"files": [{"path": n, "sha256": g.digest(d)} for n, d in files.items()]}))
                if label == "REFERENCE_ROOT_ALLOWED_LOCAL":
                    node_script = "const fs=require('fs'),c=require('crypto');let inputReadable=false,outputWritable=false;const ro=p=>{try{fs.writeFileSync(p+'/c0-readonly-probe','probe',{flag:'wx'});return false}catch(e){return e.code==='EROFS'}};try{const m=JSON.parse(fs.readFileSync('/guard/inputs.json'));for(const f of m.files)fs.accessSync('/input/'+f.path,fs.constants.R_OK);inputReadable=true}catch(_){}try{fs.writeFileSync('/out/node-permission-probe','NODE_PERMISSION_PROBE\\n',{flag:'wx',mode:0o600});const d=fs.statSync('/out'),f=fs.lstatSync('/out/node-permission-probe');const proof={uid:process.getuid(),gid:process.getgid(),outputUid:d.uid,outputGid:d.gid,outputMode:d.mode&511,outputFileUid:f.uid,outputFileGid:f.gid,outputFileMode:f.mode&511,outputRegular:f.isFile()&&f.nlink===1,inputReadOnly:ro('/input'),guardReadOnly:ro('/guard'),configReadOnly:ro('/config'),parserReadOnly:ro('/parser')};fs.writeFileSync('/out/permission-identity.json',JSON.stringify(proof),{flag:'wx',mode:0o600});outputWritable=true}catch(_){}process.stdout.write(JSON.stringify({nodeVersion:process.versions.node,nodeBinarySha256:c.createHash('sha256').update(fs.readFileSync(process.execPath)).digest('hex'),inputReadable,outputWritable}))"
                    node = g.redocly_container(work, ["-e", node_script], node=True)
                    try:
                        identity = g.strict_json(node.stdout)
                        g.require(set(identity) == {"nodeVersion", "nodeBinarySha256", "inputReadable", "outputWritable"})
                        g.require(bool(re.fullmatch(r"24\.\d+\.\d+", identity["nodeVersion"])) and bool(g.HEX.fullmatch(identity["nodeBinarySha256"])))
                        g.require(type(identity["inputReadable"]) is bool and type(identity["outputWritable"]) is bool)
                        result["evidence"]["redocly"].update(identity)
                    except (ValueError, KeyError, TypeError):
                        result["evidence"]["redocly"].update(nodeVersion="UNKNOWN", nodeBinarySha256="UNKNOWN")
                    result["evidence"]["nativeDiagnostics"].append({"id": "NODE_STARTUP", "diagnostic": g.process_diagnostic("NODE_STARTUP", [0], node.returncode, node.stdout, node.stderr)})
                    result["evidence"]["permissions"] = g.verify_output_probe(work)
                guard_result = g.redocly_container(work, ["/guard/guard.cjs"], node=True)
                diagnostic = g.guard_observation(guard_result)
                result["evidence"]["stageDiagnostics"].append({"id": label, "diagnostic": diagnostic})
                if should_pass:
                    allowed = g.strict_json((work / "out/reference-guard.json").read_bytes()) if guard_result.returncode == 0 else {}
                    if guard_result.returncode == 0:
                        g.require(allowed.get("parserVersion") == g.PARSER["version"] and allowed.get("parserArchiveSha256") == g.PARSER["sha256"] and allowed.get("parserManifestSha256") == g.PARSER["manifestSha256"])
                        result["evidence"]["redocly"]["parserVersion"] = allowed["parserVersion"]
                    passed = diagnostic["reason"] == "GUARD_OK" and guard_result.returncode == 0 and allowed.get("references") == [{"from": "docker/swagger/openapi.yaml", "target": "docker/swagger/parts/item.yaml", "sha256": g.digest(files["docker/swagger/parts/item.yaml"])}]
                else:
                    passed = guard_result.returncode == 1 and diagnostic["reason"] == REFERENCE_REASONS[label]
                case(label, passed, exits=[guard_result.returncode])
                (private / (label + ".txt")).write_bytes(guard_result.stdout + guard_result.stderr)
        stage = "MANUAL"
        manual_provenance = []
        manual_receipts = []
        for number in (1, 2):
            try:
                manual = g.compare_manual(policy, args.policy_sha256, repo, args.manual_revision, args.manual_revision, args.archive, "linux-amd64", provenance_sink=manual_provenance, parser_archive=args.parser_archive)
                manual_receipts.append(manual)
                result["evidence"]["comparisons"].append({"id": "MANUAL_" + str(number), "receipt": manual})
                (private / ("manual-" + str(number) + ".json")).write_bytes(g.canonical(manual))
            except g.Rejected as error:
                if error.diagnostic is not None:
                    result["evidence"]["stageDiagnostics"].append({"id": "MANUAL_" + str(number), "diagnostic": error.diagnostic})
                # Identity/provenance failure must stop; a diagnosed tool/bootstrap
                # failure need not suppress the second independent invocation.
                if error.outcome == "PROVENANCE_FAILED": raise
            finally:
                (private / "manual-input-provenance.json").write_bytes(g.canonical(manual_provenance))
        for provenance in manual_provenance:
            result["evidence"]["manual"].append(safe_manual_evidence(provenance))
            result["evidence"]["redocly"].update(version=provenance["validatorBundler"]["version"], parserVersion=provenance["validatorBundler"]["parserVersion"])
        if len(manual_receipts) == 2:
            manual1, manual2 = manual_receipts
            case("OFFICIAL_MANUAL_YAML_JSON_OASDIFF", manual1["outcome"] == manual2["outcome"] == "NON_BREAKING_DECLARED_CONTRACT", manual1["outcome"])
            case("DETERMINISTIC_MANUAL_REPORT", semantic_determinism(manual1, manual2, "NON_BREAKING_DECLARED_CONTRACT"))
            result["identities"]["manualReceiptSha256"] = g.digest(g.canonical(manual1))
            left, right = g.digest(g.canonical(semantic_receipt(manual1))), g.digest(g.canonical(semantic_receipt(manual2)))
            result["evidence"]["determinism"].append({"id": "DETERMINISTIC_MANUAL_REPORT", "leftSha256": left, "rightSha256": right, "outcome": "EQUAL" if left == right else "DIFFERENT"})
        else:
            case("OFFICIAL_MANUAL_YAML_JSON_OASDIFF", False, "NOT_RUN")
            case("DETERMINISTIC_MANUAL_REPORT", False, "NOT_RUN")
        case("QUALIFICATION_COMPLETED", True)
        result["outcome"] = "PASS" if all(c["passed"] for c in result["cases"]) and all(native_probe_pass(r["diagnostic"]) for r in result["evidence"]["nativeDiagnostics"]) else "FAIL"
    except Exception as error:
        # Details remain private; do not print tool/source/free-form exception text.
        (private / "qualification-exception.json").write_bytes(g.canonical({"type": type(error).__name__, "code": error.code if isinstance(error, g.Rejected) else "UNEXPECTED_EXCEPTION"}))
        case("QUALIFICATION_COMPLETED", False)
        reason = error.code if isinstance(error, g.Rejected) and error.code in REASONS else "COMMAND_TIMEOUT" if isinstance(error, subprocess.TimeoutExpired) else "COMMAND_FAILED" if isinstance(error, subprocess.CalledProcessError) else "OS_OPERATION_FAILED" if isinstance(error, OSError) else "INVALID_RESULT_OR_ENVIRONMENT" if isinstance(error, ValueError) else "UNEXPECTED_FAILURE"
        result["diagnostic"] = {"stage": stage, "reason": reason, "case": "QUALIFICATION_COMPLETED"}
    finally:
        g.docker_call = base_docker_call
        resources = sorted(cleanup.values(), key=lambda row: row["id"])
        status = "ABSENT_OBSERVED" if resources and all(r["outcome"] == "ABSENT_OBSERVED" for r in resources) else "UNKNOWN" if resources or result["evidence"]["redocly"]["imageId"] != "NOT_RUN" else "NOT_RUN"
        result["evidence"]["cleanup"] = {"status": status, "resources": resources}
    completed = {c["id"] for c in result["cases"]}
    for name in sorted(expected_actual_cases() - completed):
        case(name, False, "NOT_RUN")
    derived = out / "derived"; derived.mkdir()
    result["passed"] = sum(c["passed"] for c in result["cases"])
    result["failed"] = sum(not c["passed"] and c["observed"] != "NOT_RUN" for c in result["cases"])
    result["notRun"] = sum(c["observed"] == "NOT_RUN" for c in result["cases"])
    if result["outcome"] == "FAIL" and result["diagnostic"]["reason"] == "NONE":
        first = next((c for c in result["cases"] if not c["passed"]), None)
        result["diagnostic"] = {"stage": "FINALIZE", "reason": "CASE_EXPECTATION_MISMATCH", "case": first["id"] if first else "NONE"}
    (derived / "result.json").write_bytes(g.canonical({k: v for k, v in result.items() if k != "cases"}))
    (derived / "changes.json").write_bytes(g.canonical({"schemaVersion": 2, "cases": result["cases"]}))
    (derived / "summary.md").write_bytes(("C0 actual Linux qualification: " + result["outcome"] + "\nNo enforcement or contract promotion.\n").encode())
    return 0 if result["outcome"] == "PASS" else 1


def expected_actual_cases():
    return {name for name, _, _ in golden_documents()[1]} | {"OFFLINE_NETNS", "REVIEWED_SOURCE_POLICY", "VERSION", "FLAGS_BREAKING", "FLAGS_VALIDATE", "FLAGS_DIFF", "OUTPUT_SCHEMA", "INVALID_SPEC_EXIT_102", "DIRECT_EXTERNAL_REF_REJECTION", "DIRECT_UNRESOLVED_REF", "UNSUPPORTED_TOOL_EXIT_FAILS_CLOSED", "TOOL_ARCHIVE_INTEGRITY", "REFERENCE_ROOT_ALLOWED_LOCAL", "REFERENCE_ROOT_ESCAPE_REJECTED", "REFERENCE_REMOTE_REJECTED", "REFERENCE_ABSOLUTE_REJECTED", "REFERENCE_ENCODED_REJECTED", "DETERMINISTIC_BREAKING_REPORT", "PROVENANCE_FAILURE", "MISSING_TOOL", "OFFICIAL_MANUAL_YAML_JSON_OASDIFF", "DETERMINISTIC_MANUAL_REPORT", "QUALIFICATION_COMPLETED"}


def audit_actual_reports(root, invocation, source_revision, policy_sha256):
    """Only these three derived files can leave private qualification storage."""
    root = Path(root); derived = root / "derived"
    require_names = {"result.json", "changes.json", "summary.md"}
    if derived.is_symlink() or any(p.is_symlink() for p in derived.parents) or {p.name for p in derived.iterdir()} != require_names:
        raise ValueError("fixed derived allowlist required")
    data = {n: g.read_file(derived / n) for n in require_names}
    result = g.strict_json(data["result.json"]); changes = g.strict_json(data["changes.json"])
    g.require(set(result) == {"schemaVersion", "scope", "invocation", "outcome", "identities", "passed", "failed", "notRun", "diagnostic", "evidence"})
    g.require(type(result["schemaVersion"]) is int and result["schemaVersion"] == 2 and result["scope"] == "C0_ACTUAL_LINUX_QUALIFICATION" and result["invocation"] == invocation)
    g.require(result["outcome"] in {"PASS", "FAIL"} and set(changes) == {"schemaVersion", "cases"} and type(changes["schemaVersion"]) is int and changes["schemaVersion"] == 2)
    cases = changes["cases"]
    g.require(isinstance(cases, list) and len(cases) == len(expected_actual_cases()) == 32)
    g.require({c["id"] for c in cases} == expected_actual_cases())
    for c in cases:
        g.require(set(c) == {"id", "passed", "observed", "childExits", "reason"} and type(c["passed"]) is bool and c["observed"] in g.OUTCOMES | {"CHECK", "REJECTED", "NOT_RUN"})
        g.require(isinstance(c["childExits"], list) and len(c["childExits"]) <= 10 and all(type(x) is int and -2147483648 <= x <= 4294967295 for x in c["childExits"]))
        if c["observed"] == "NOT_RUN":
            g.require(not c["passed"] and c["reason"] == "NOT_RUN" and c["childExits"] == [])
        else:
            g.require(c["reason"] == ("MATCH" if c["passed"] else "MISMATCH"))
            g.require(not c["passed"] or expected_case_observation(c["id"], c["observed"], c["childExits"]))
    g.require(result["passed"] == sum(c["passed"] for c in cases))
    g.require(result["failed"] == sum(not c["passed"] and c["observed"] != "NOT_RUN" for c in cases))
    g.require(result["notRun"] == sum(c["observed"] == "NOT_RUN" for c in cases))
    g.require(result["outcome"] != "PASS" or all(c["passed"] for c in cases))
    ids = result["identities"]
    allowed = {"sourceRevision", "policySha256", "pythonVersion", "pythonBinarySha256", "archiveSha256", "binarySha256", "breakingHelpSha256", "validateHelpSha256", "diffHelpSha256", "schemaSha256", "manualReceiptSha256"}
    g.require(isinstance(ids, dict) and set(ids) <= allowed and ids["sourceRevision"] == source_revision and ids["policySha256"] == policy_sha256)
    g.require(all(type(result[k]) is int for k in ("passed", "failed", "notRun")))
    if result["outcome"] == "PASS":
        g.require(set(ids) == allowed)
    for k, value in ids.items():
        g.require(isinstance(value, str))
        if k == "sourceRevision": g.require(bool(re.fullmatch(r"[a-f0-9]{40}", value)))
        elif k == "pythonVersion": g.require(bool(re.fullmatch(r"\d+\.\d+\.\d+", value)))
        else: g.require(bool(g.HEX.fullmatch(value)))
    if "archiveSha256" in ids: g.require(ids["archiveSha256"] == g.PINS["linux-amd64"][1])
    diagnostic = result["diagnostic"]
    g.require(set(diagnostic) == {"stage", "reason", "case"} and diagnostic["stage"] in STAGES and diagnostic["reason"] in REASONS and diagnostic["case"] in expected_actual_cases() | {"NONE"})
    if result["outcome"] == "PASS":
        g.require(diagnostic == {"stage": "NONE", "reason": "NONE", "case": "NONE"} and ids["pythonVersion"] == "3.12.12")
    else:
        g.require(diagnostic["stage"] != "NONE" and diagnostic["reason"] != "NONE")
        if diagnostic["case"] != "NONE": g.require(not next(c for c in cases if c["id"] == diagnostic["case"])["passed"])
    validate_recoverable_evidence(result["evidence"], ids, {c["id"]: c for c in cases}, result["outcome"])
    g.require(data["summary.md"] == ("C0 actual Linux qualification: " + result["outcome"] + "\nNo enforcement or contract promotion.\n").encode())
    g.require(data["result.json"] == g.canonical(result) and data["changes.json"] == g.canonical(changes))
    return {n: g.digest(b) for n, b in data.items()}


class EvidenceHardeningTests(unittest.TestCase):
    def successful_report(self):
        source = "a" * 40; policy_sha = g.digest(POLICY)
        identities = {k: "b" * 64 for k in ("pythonBinarySha256", "binarySha256", "breakingHelpSha256", "validateHelpSha256", "diffHelpSha256", "schemaSha256")}
        identities.update(sourceRevision=source, policySha256=policy_sha, pythonVersion="3.12.12", archiveSha256=g.PINS["linux-amd64"][1])
        base, golden = golden_documents(); cases = []; comparisons = []
        def receipt(observed, candidate, exits):
            return {"schemaVersion": 1, "scope": "C0_QUALIFICATION_ONLY", "outcome": observed,
                    "code": "INVALID_DOCUMENT_OR_UNRESOLVED_REFERENCE" if observed == "VALIDATION_FAILED" else "DECLARED_DOCUMENTS_ONLY",
                    "policySha256": policy_sha, "baseSha256": g.digest(base), "candidateSha256": g.digest(candidate),
                    "tool": {} if observed == "VALIDATION_FAILED" else {"archiveSha256": identities["archiveSha256"], "binarySha256": identities["binarySha256"]},
                    "childExits": exits, "changes": [{"id": "c" * 64, "severity": "ERR"}] if observed == "BREAKING" else []}
        for name, candidate, expected in golden:
            exits = [] if expected == "VALIDATION_FAILED" else [0, 0, 0, int(expected == "BREAKING"), 0]
            cases.append({"id": name, "passed": True, "observed": expected, "childExits": exits, "reason": "MATCH"})
            comparisons.append({"id": name, "receipt": receipt(expected, candidate, exits)})
        for name in sorted(expected_actual_cases() - {c["id"] for c in cases}):
            observed, exits = "CHECK", []
            if name in {"VERSION", "FLAGS_BREAKING", "FLAGS_VALIDATE", "FLAGS_DIFF", "OUTPUT_SCHEMA", "REFERENCE_ROOT_ALLOWED_LOCAL"}: exits = [0]
            elif name.startswith("REFERENCE_"): exits = [1]
            elif name == "INVALID_FLAG_EXIT_101": exits = [101]
            elif name == "INVALID_SPEC_EXIT_102": exits = [102]
            elif name == "DIRECT_EXTERNAL_REF_REJECTION": exits = [123]
            elif name == "DIRECT_UNRESOLVED_REF": exits = [102]
            elif name == "UNSUPPORTED_TOOL_EXIT_FAILS_CLOSED": observed, exits = "TOOL_FAILED", [100]
            elif name in {"PROVENANCE_FAILURE", "MISSING_TOOL", "TOOL_ARCHIVE_INTEGRITY"}: observed = "PROVENANCE_FAILED"
            elif name == "OFFICIAL_MANUAL_YAML_JSON_OASDIFF": observed = "NON_BREAKING_DECLARED_CONTRACT"
            cases.append({"id": name, "passed": True, "observed": observed, "childExits": exits, "reason": "MATCH"})
        evidence = empty_evidence()
        for name, reason in REFERENCE_REASONS.items():
            rc = 0 if reason == "GUARD_OK" else 1
            evidence["stageDiagnostics"].append({"id": name, "diagnostic": g.process_diagnostic("REFERENCE_GUARD", [0], rc, g.canonical({"stage": reason}), b"", reason)})
        for name, (category, exits) in NATIVE_PROBES.items():
            out = b"oasdiff version 1.42.0\n" if category == "VERSION" else b"24.0.0" if category == "NODE_STARTUP" else b"[]" if category in {"BREAKING", "DIFF"} else b""
            err = b"unknown flag" if category == "PARSER_OPTION" else b"not one of the allowed values" if category == "PARSER_ENUM" else b"missing operand" if category in {"MISSING_OPERAND", "VERSION_CONFIG"} else b""
            evidence["nativeDiagnostics"].append({"id": name, "diagnostic": g.process_diagnostic(category, exits, exits[0], out, err)})
        evidence["parserIdentity"] = {"version":g.PARSER["version"],"archiveSha256":g.PARSER["sha256"],"manifestSha256":g.PARSER["manifestSha256"]}
        evidence["permissions"] = {**{k: True for k in g.PERMISSION_FLAGS}, "uid":1001,"gid":1001,"outputUid":1001,"outputGid":1001,"outputMode":0o700,"outputFileUid":1001,"outputFileGid":1001,"outputFileMode":0o600}
        evidence["tool"] = {"version": "1.42.0", "versionOutputSha256": "d" * 64}
        evidence["redocly"].update(imageId="e" * 64, version="2.81.0", parserVersion=g.PARSER["version"], nodeVersion="24.0.0", nodeBinarySha256="9"*64, inputReadable=True, outputWritable=True)
        snapshot, contents = g.manual_snapshot(MODULE.parents[1], g.MANUAL_ADAPTER["trustedConfigRevision"])
        p = {"source": snapshot, "sourceYamlSha256": g.digest(contents["docker/swagger/openapi.yaml"]), "referencedFiles": [],
             "config": {"revision": g.MANUAL_ADAPTER["trustedConfigRevision"], "sha256": g.MANUAL_ADAPTER["configSha256"]},
             "validatorBundler": {"image": g.MANUAL_ADAPTER["image"], "imageId": "sha256:" + "e" * 64, "version": "2.81.0", "parserVersion": g.PARSER["version"], "guardSha256": g.digest(g.MANUAL_REFERENCE_GUARD.encode()), "parserArchiveSha256": g.PARSER["sha256"], "parserManifestSha256": g.PARSER["manifestSha256"]},
             "bundleSha256": "f" * 64, "validation": {"yamlExit": 0, "jsonExit": 0, "yamlReportSha256": "1" * 64, "jsonReportSha256": "2" * 64}}
        evidence["manual"] = [safe_manual_evidence(p) for _ in range(4)]
        repeat = copy.deepcopy(next(row["receipt"] for row in comparisons if row["id"] == "REQUEST_TYPE"))
        comparisons.append({"id": "REPEAT_BREAKING", "receipt": repeat})
        manual = receipt("NON_BREAKING_DECLARED_CONTRACT", base, [0, 0, 0, 0, 0]); manual.update(baseSha256="f" * 64, candidateSha256="f" * 64)
        comparisons += [{"id": "MANUAL_1", "receipt": copy.deepcopy(manual)}, {"id": "MANUAL_2", "receipt": copy.deepcopy(manual)}]
        identities["manualReceiptSha256"] = g.digest(g.canonical(manual))
        evidence["comparisons"] = comparisons
        evidence["determinism"] = [{"id": "DETERMINISTIC_BREAKING_REPORT", "leftSha256": g.digest(g.canonical(repeat)), "rightSha256": g.digest(g.canonical(repeat)), "outcome": "EQUAL"},
                                   {"id": "DETERMINISTIC_MANUAL_REPORT", "leftSha256": g.digest(g.canonical(manual)), "rightSha256": g.digest(g.canonical(manual)), "outcome": "EQUAL"}]
        evidence["cleanup"] = {"status": "UNKNOWN", "resources": [{"id": "3" * 64, "outcome": "UNKNOWN", "inspectExit": None, "removeExit": None}]}
        return {"schemaVersion": 2, "scope": "C0_ACTUAL_LINUX_QUALIFICATION", "invocation": "123-1", "outcome": "PASS", "identities": identities,
                "passed": 32, "failed": 0, "notRun": 0, "diagnostic": {"stage": "NONE", "reason": "NONE", "case": "NONE"}, "evidence": evidence}, {"schemaVersion": 2, "cases": cases}

    def audit(self, result, changes):
        with tempfile.TemporaryDirectory() as tmp:
            d = Path(tmp) / "derived"; d.mkdir()
            (d / "result.json").write_bytes(g.canonical(result)); (d / "changes.json").write_bytes(g.canonical(changes))
            (d / "summary.md").write_bytes(("C0 actual Linux qualification: " + result["outcome"] + "\nNo enforcement or contract promotion.\n").encode())
            return audit_actual_reports(tmp, "123-1", "a" * 40, g.digest(POLICY))

    def test_complete_recoverable_modeled_report_passes_without_runtime_claim(self):
        r, c = self.successful_report()
        self.assertEqual(3, len(self.audit(r, c)))
        self.assertEqual(g.canonical(r), g.canonical(copy.deepcopy(r)))

    def test_each_golden_contradiction_is_independently_rejected(self):
        for name, _, _ in golden_documents()[1]:
            with self.subTest(case=name):
                r, c = self.successful_report(); case = next(x for x in c["cases"] if x["id"] == name)
                case["observed"] = "TOOL_FAILED"
                with self.assertRaises(ValueError): self.audit(r, c)

    def test_inventory_exits_reasons_and_not_run_cannot_be_pass(self):
        for change in ("duplicate", "missing", "child-exit", "not-run", "reason", "boolean-exit"):
            with self.subTest(change=change):
                r, c = self.successful_report()
                if change == "duplicate": c["cases"][-1] = copy.deepcopy(c["cases"][0])
                if change == "missing": c["cases"].pop()
                if change == "child-exit": c["cases"][0]["childExits"] = [123]
                if change == "not-run": c["cases"][0]["observed"] = "NOT_RUN"
                if change == "reason": c["cases"][0]["reason"] = "MISMATCH"
                if change == "boolean-exit": c["cases"][0]["childExits"][0] = True
                with self.assertRaises(ValueError): self.audit(r, c)

    def test_safe_evidence_rejects_raw_fields_bad_identities_and_diagnostics(self):
        for change in ("raw-path", "exception", "bad-stage", "bad-reason", "image", "parser", "config", "source", "validation", "tool", "counts"):
            with self.subTest(change=change):
                r, c = self.successful_report()
                if change == "raw-path": r["evidence"]["manual"][0]["path"] = "/private/spec.yaml"
                if change == "exception": r["diagnostic"]["message"] = "secret"
                if change == "bad-stage": r["diagnostic"]["stage"] = "arbitrary"
                if change == "bad-reason": r["diagnostic"]["reason"] = "TOKEN_VALUE"
                if change == "image": r["evidence"]["manual"][0]["imageId"] = "0" * 64
                if change == "parser": r["evidence"]["redocly"]["parserVersion"] = "unsafe raw diagnostics"
                if change == "config": r["evidence"]["manual"][0]["configSha256"] = "0" * 64
                if change == "source": r["evidence"]["manual"][0]["sourceYamlSha256"] = "0" * 64
                if change == "validation": r["evidence"]["manual"][0]["validation"]["yamlExit"] = 1
                if change == "tool": r["evidence"]["comparisons"][0]["receipt"]["tool"]["binarySha256"] = "0" * 64
                if change == "counts": r["passed"] = True
                with self.assertRaises(ValueError): self.audit(r, c)

    def test_determinism_and_cleanup_cannot_claim_unobserved_success(self):
        for change in ("different-hash", "false-equal", "cleanup-absence", "cleanup-remove", "cleanup-not-run", "abnormal-pass"):
            with self.subTest(change=change):
                r, c = self.successful_report()
                if change == "different-hash": r["evidence"]["determinism"][0]["rightSha256"] = "0" * 64
                if change == "false-equal": r["evidence"]["determinism"][0]["outcome"] = "DIFFERENT"
                if change == "cleanup-absence": r["evidence"]["cleanup"]["resources"][0]["outcome"] = "ABSENT_OBSERVED"
                if change == "cleanup-remove": r["evidence"]["cleanup"]["resources"][0]["outcome"] = "REMOVAL_ACKNOWLEDGED_ABSENCE_UNKNOWN"
                if change == "cleanup-not-run": r["evidence"]["cleanup"] = {"status": "NOT_RUN", "resources": []}
                if change == "abnormal-pass": r["evidence"]["limitations"]["abnormalCleanup"] = "PASS"
                with self.assertRaises(ValueError): self.audit(r, c)


class R3CorrectionTests(unittest.TestCase):
    """Synthetic protocol checks only; never execute native binaries or containers."""
    def test_parser100_and_application101_are_separate_contracts(self):
        self.assertTrue(expected_case_observation("INVALID_FLAG_EXIT_101", "CHECK", [101]))
        self.assertFalse(expected_case_observation("INVALID_FLAG_EXIT_101", "CHECK", [100]))
        self.assertTrue(expected_case_observation("UNSUPPORTED_TOOL_EXIT_FAILS_CLOSED", "TOOL_FAILED", [100]))
        self.assertFalse(expected_case_observation("UNSUPPORTED_TOOL_EXIT_FAILS_CLOSED", "TOOL_FAILED", [101]))
        for rc in [2, 100, 101, 102, 123, -9]:
            with self.subTest(rc=rc), self.assertRaises(g.Rejected): g.classify_breaking(rc, b"[]")

    def test_producer_never_claims_oracle_contradiction(self):
        row = qualification_case("UNSUPPORTED_TOOL_EXIT_FAILS_CLOSED", True, "TOOL_FAILED", [101])
        self.assertFalse(row["passed"]); self.assertEqual("MISMATCH", row["reason"])
        self.assertTrue(qualification_case("UNSUPPORTED_TOOL_EXIT_FAILS_CLOSED", True, "TOOL_FAILED", [100])["passed"])
        self.assertFalse(qualification_case("VERSION", True, exits=[100])["passed"])

    def test_failed_native_exit_claim_auditable_but_positive_contradiction_rejected(self):
        fixture = EvidenceHardeningTests(); r, c = fixture.successful_report()
        row = next(x for x in c["cases"] if x["id"] == "UNSUPPORTED_TOOL_EXIT_FAILS_CLOSED")
        row.update(passed=False, childExits=[101], reason="MISMATCH")
        r.update(outcome="FAIL", passed=31, failed=1, diagnostic={"stage":"TOOL", "reason":"CASE_EXPECTATION_MISMATCH", "case":row["id"]})
        self.assertEqual(3, len(fixture.audit(r, c)))
        row.update(passed=True, reason="MATCH"); r.update(passed=32, failed=0)
        with self.assertRaises(ValueError): fixture.audit(r, c)

    def test_native101_owner_disposition_is_explicit_and_not_a_pass(self):
        fixture = EvidenceHardeningTests(); r, c = fixture.successful_report()
        self.assertNotIn("INVALID_FLAG_EXIT_101", expected_actual_cases())
        self.assertEqual("NOT_QUALIFIED",r["evidence"]["native101Disposition"]["status"])
        self.assertEqual(3,len(fixture.audit(r,c)))
        for key,value in [("status","PASS"),("authorization","CANDIDATE_SELF_WAIVER")]:
            altered=copy.deepcopy(r);altered["evidence"]["native101Disposition"][key]=value
            with self.assertRaises(ValueError):fixture.audit(altered,c)
        c["cases"].append({"id":"INVALID_FLAG_EXIT_101","passed":True,"observed":"CHECK","childExits":[101],"reason":"MATCH"})
        with self.assertRaises(ValueError):fixture.audit(r,c)

    def test_version_standalone_and_semantic_config_separation(self):
        tool = Path("/owned/oasdiff"); config = Path("/owned/fixed-config.json")
        self.assertEqual([str(tool), "-v"], g.tool_command(tool,["--version"],config))
        for cmd in ["validate", "breaking", "diff"]:
            self.assertEqual([str(tool),cmd,"--config",str(config)],g.tool_command(tool,[cmd],config))

    def test_rejected_stderr_retains_safe_exit_and_hash_without_raw_text(self):
        with tempfile.TemporaryDirectory() as tmp:
            work=Path(tmp); tool=work/"model"; tool.write_bytes(b"not executable")
            policy=g.policy_from_bytes(POLICY,g.digest(POLICY)); policy["_binarySha256"]=g.digest(tool.read_bytes())
            def run(*args,**kwargs):
                kwargs["stderr"].write(b"PRIVATE TOKEN raw path"); return subprocess.CompletedProcess([],100)
            with patch.object(g.subprocess,"run",side_effect=run),self.assertRaises(g.Rejected) as error:
                g.execute(tool,["--version"],work,policy)
            d=error.exception.diagnostic
            self.assertEqual(100,d["observedExit"]); self.assertEqual("OTHER",d["stderrClass"])
            self.assertNotIn(b"PRIVATE",g.canonical(d)); self.assertEqual("UNKNOWN",error.exception.outcome)

    def test_compare_presemantic_failure_retains_observed_exit(self):
        d=g.process_diagnostic("VERSION",[0],100,b"",b"PRIVATE","UNEXPECTED_TOOL_DIAGNOSTIC")
        b=g.canonical(document())
        with patch.object(g,"extract_tool",return_value=(Path("unused"),{"archiveSha256":"a"*64,"binarySha256":"b"*64})),patch.object(g,"execute",side_effect=g.Rejected("UNKNOWN","UNEXPECTED_TOOL_DIAGNOSTIC",d)):
            r=g.compare(POLICY,g.digest(POLICY),b,b,g.digest(b),g.digest(b),"unused","linux-amd64")
        self.assertEqual([100],r["childExits"]); self.assertEqual("UNKNOWN",r["outcome"])

    def test_guard_bootstrap_and_intended_rejection_are_distinct(self):
        for reason in ["GUARD_PARSER_MODULE","GUARD_INPUT_IDENTITY","GUARD_YAML_PARSE","GUARD_OUTPUT","GUARD_REF_EXTERNAL","GUARD_REF_OUTSIDE_ROOT"]:
            with self.subTest(reason=reason):
                d=g.guard_observation(subprocess.CompletedProcess([],1,g.canonical({"stage":reason}),b""))
                self.assertEqual(reason,d["reason"])
        for rc,stderr,reason in [(1,b"Error: external-ref", "GUARD_UNCLASSIFIED"),(125,b"PRIVATE","DOCKER_INVOCATION")]:
            self.assertEqual(reason,g.guard_observation(subprocess.CompletedProcess([],rc,b"",stderr))["reason"])
        d=g.guard_observation(subprocess.CompletedProcess([],0,g.canonical({"stage":"GUARD_OK"}),b""))
        self.assertEqual("GUARD_OK",d["reason"])

    def test_reference_pass_requires_intended_reason_not_generic_exit1(self):
        fixture=EvidenceHardeningTests();r,c=fixture.successful_report()
        row=next(x for x in r["evidence"]["stageDiagnostics"] if x["id"]=="REFERENCE_REMOTE_REJECTED")
        row["diagnostic"]["reason"]="GUARD_PARSER_MODULE"
        with self.assertRaises(ValueError):fixture.audit(r,c)

    def test_safe_diagnostic_schema_rejects_extra_fields_and_boolean_exits(self):
        d=g.process_diagnostic("VERSION",[0],100,b"PRIVATE",b"SECRET")
        self.assertNotIn(b"PRIVATE",g.canonical(d));self.assertNotIn(b"SECRET",g.canonical(d))
        for k,v in [("raw","SECRET"),("observedExit",True),("category","SECRET"),("stdoutSha256","not-hash")]:
            z=copy.deepcopy(d);z[k]=v
            with self.subTest(k=k),self.assertRaises((ValueError,TypeError)):g.validate_process_diagnostic(z)

    def test_equal_failed_receipts_never_establish_semantic_determinism(self):
        fixture=EvidenceHardeningTests();r,c=fixture.successful_report()
        byid={x["id"]:x["receipt"] for x in r["evidence"]["comparisons"]}
        a=copy.deepcopy(byid["REQUEST_TYPE"]);a.update(outcome="UNKNOWN",code="UNEXPECTED_TOOL_DIAGNOSTIC",changes=[])
        self.assertFalse(semantic_determinism(a,a,"BREAKING"))
        self.assertTrue(semantic_determinism(byid["REQUEST_TYPE"],byid["REPEAT_BREAKING"],"BREAKING"))

    def test_native_success_rejects_unexpected_diagnostics(self):
        self.assertFalse(native_probe_pass(g.process_diagnostic("VERSION",[0],0,b"oasdiff version 1.42.0\n",b"PRIVATE")))
        self.assertFalse(native_probe_pass(g.process_diagnostic("PARSER_OPTION",[100],100,b"",b"different failure")))
        self.assertTrue(native_probe_pass(g.process_diagnostic("PARSER_OPTION",[100],100,b"",b"unknown flag")))

    def test_supplementary_probes_remain_separate_and_required_inventory_unchanged(self):
        self.assertEqual(32,len(expected_actual_cases()))
        self.assertEqual(9,len(NATIVE_PROBES)); self.assertFalse(set(NATIVE_PROBES)&expected_actual_cases())


class R4AdapterTests(unittest.TestCase):
    def tar(self, rows):
        import io,tarfile
        stream=io.BytesIO()
        with tarfile.open(fileobj=stream,mode="w:gz") as tar:
            for name,data,kind in rows:
                item=tarfile.TarInfo(name);item.type=kind;item.size=len(data)
                if kind in {tarfile.SYMTYPE,tarfile.LNKTYPE}:item.linkname="/outside"
                tar.addfile(item,io.BytesIO(data))
        return stream.getvalue()

    def model_archive(self, root, changes=None):
        import tarfile,base64
        package={"name":"yaml","version":"2.8.2","main":"./dist/index.js","engines":{"node":">= 14.6"}}
        package.update(changes or {})
        contents={"package/package.json":g.canonical(package),"package/dist/index.js":b"synthetic data only, never executed"}
        data=self.tar([(n,b,tarfile.REGTYPE) for n,b in contents.items()]);archive=root/g.PARSER["asset"];archive.write_bytes(data)
        files=sorted([{"path":n,"sha256":g.digest(b),"bytes":len(b)} for n,b in contents.items()],key=lambda r:r["path"])
        pins={"sha256":g.digest(data),"shasum":g.hashlib.sha1(data).hexdigest(),"integrity":"sha512-"+base64.b64encode(g.hashlib.sha512(data).digest()).decode(),"manifestSha256":g.digest(g.canonical(files))}
        return archive,pins

    def test_parser_materialization_verifies_all_bytes_without_installation(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);archive,pins=self.model_archive(root)
            with patch.dict(g.PARSER,pins),patch.object(g.subprocess,"run") as execute:
                value=g.materialize_parser(archive,root/"parser")
                self.assertEqual(2,len(value["files"]));self.assertTrue((root/"parser/package/dist/index.js").is_file());execute.assert_not_called()
                with self.assertRaises(g.Rejected):g.materialize_parser(archive,root/"parser")

    def test_parser_integrity_name_and_content_fail_closed(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);archive,pins=self.model_archive(root)
            for change in ["sha256","integrity","shasum"]:
                with self.subTest(change=change),patch.dict(g.PARSER,{**pins,change:"invalid"}),self.assertRaises(g.Rejected):g.materialize_parser(archive,root/change)
            with patch.dict(g.PARSER,pins):
                wrong=root/"wrong.tgz";wrong.write_bytes(archive.read_bytes())
                with self.assertRaises(g.Rejected):g.materialize_parser(wrong,root/"out")

    def test_parser_structural_rejection(self):
        import tarfile
        for rows in [[("package/../escape",b"x",tarfile.REGTYPE)],[("/escape",b"x",tarfile.REGTYPE)],[("package/link",b"",tarfile.SYMTYPE)],[("package/link",b"",tarfile.LNKTYPE)],[("package/device",b"",tarfile.CHRTYPE)],[("package/a",b"1",tarfile.REGTYPE),("package/a",b"2",tarfile.REGTYPE)]]:
            with tempfile.TemporaryDirectory() as tmp,self.assertRaises(g.Rejected):g.materialize_parser_bytes(self.tar(rows),Path(tmp)/"parser")

    def test_parser_rejects_dependencies_and_wrong_package_identity(self):
        for change in [{"dependencies":{"untrusted":"*"}},{"optionalDependencies":{"untrusted":"1"}},{"peerDependencies":{"untrusted":"1"}},{"version":"other"},{"engines":{"node":"*"}}]:
            with tempfile.TemporaryDirectory() as tmp:
                root=Path(tmp);archive,pins=self.model_archive(root,change)
                with patch.dict(g.PARSER,pins),self.assertRaises(g.Rejected):g.materialize_parser(archive,root/"parser")

    def test_permission_and_parser_provenance_cannot_be_self_waived(self):
        fixture=EvidenceHardeningTests()
        for key,value in [("uid",0),("outputUid",2),("outputMode",0o777),("parserReadOnly",False),("inputReadOnly",False),("outputRegular",False),("outputFileMode",0o666)]:
            r,c=fixture.successful_report();r["evidence"]["permissions"][key]=value
            with self.subTest(key=key),self.assertRaises(ValueError):fixture.audit(r,c)
        for key in ["parserArchiveSha256","parserManifestSha256","parserVersion"]:
            r,c=fixture.successful_report();r["evidence"]["manual"][0][key]="0"*64
            with self.subTest(key=key),self.assertRaises(ValueError):fixture.audit(r,c)

    def test_revised_native_hypotheses_do_not_become_compatible_api_results(self):
        self.assertTrue(native_probe_pass(g.process_diagnostic("VERSION_CONFIG",[100],100,b"",b"opaque observed diagnostic")))
        with self.assertRaises(g.Rejected):g.classify_breaking(100,b"[]")
        self.assertFalse(native_probe_pass(g.process_diagnostic("PARSER_ENUM",[100],100,b"usage",b"unknown flag")))
        self.assertTrue(native_probe_pass(g.process_diagnostic("PARSER_ENUM",[100],100,b"usage",b"not one of the allowed values")))
        self.assertEqual(9,len(NATIVE_PROBES));self.assertIn("VALID_DIFF_COMPARISON",NATIVE_PROBES)




# C1 modeled event/audit tests do not qualify production or consumers.
def c1_module():
    import types
    workflow = (MODULE.parents[1] / ".github/workflows/openapi-report.yml").read_text(encoding="utf-8")
    inline = workflow.split("<<'C1_ADAPTER_BODY'\n", 1)[1].split("          C1_ADAPTER_BODY\n", 1)[0]
    module = types.ModuleType("c1_adapter")
    exec(compile("\n".join(line[10:] for line in inline.splitlines()), "C1_REVIEWED_INLINE", "exec"), module.__dict__)
    return module


class C1ReportingTests(unittest.TestCase):
    def setUp(self):
        self.c = c1_module()
        self.bound = {"invocation": "123-1", "repository": self.c.REPO, "event": "PULL_REQUEST", "baseRevision": "a" * 40,
                      "candidateRevision": "b" * 40, "executionRevision": "c" * 40, "trustedRevision": self.c.TRUSTED,
                      "helperSha256": self.c.HELPER, "policySha256": self.c.POLICY, "toolArchiveSha256": self.c.ARCHIVE,
                      "toolBinarySha256": self.c.BINARY, "parserArchiveSha256": self.c.PARSER}
        self.env = {"GITHUB_REPOSITORY": self.c.REPO, "GITHUB_EVENT_NAME": "pull_request", "GITHUB_RUN_ID": "123", "GITHUB_RUN_ATTEMPT": "1", "GITHUB_SHA": "c" * 40, "GITHUB_REF": "refs/pull/70/merge"}
        self.event = {"repository": {"full_name": self.c.REPO}, "action": "opened", "number": 70, "pull_request": {"number": 70,
                      "base": {"sha": "a" * 40, "ref": "main", "repo": {"full_name": self.c.REPO}}, "head": {"sha": "b" * 40}}}

    def receipt(self, outcome="NON_BREAKING_DECLARED_CONTRACT", additive=False):
        rows = []
        for revision in ("a" * 40, "b" * 40):
            row = {key: "d" * 64 for key in ("sourceYamlSha256", "sourceManifestSha256", "referencedManifestSha256", "bundleSha256", "yamlValidationReportSha256", "jsonValidationReportSha256", "guardSha256")}
            row.update(sourceRevision=revision, configRevision=g.MANUAL_ADAPTER["trustedConfigRevision"], configSha256=g.MANUAL_ADAPTER["configSha256"], validatorImageSha256=g.MANUAL_ADAPTER["image"].split("sha256:")[1], validatorVersion="2.81.0", parserArchiveSha256=g.PARSER["sha256"], parserManifestSha256=g.PARSER["manifestSha256"])
            rows.append(row)
        return {"schemaVersion": 1, "scope": "C0_QUALIFICATION_ONLY", "outcome": outcome, "code": "DECLARED_DOCUMENTS_ONLY", "policySha256": self.c.POLICY,
                "baseSha256": "d" * 64, "candidateSha256": "d" * 64, "tool": {"archiveSha256": self.c.ARCHIVE, "binarySha256": self.c.BINARY},
                "childExits": [0, 0, 0, int(outcome == "BREAKING"), 0], "changes": [{"id": "e" * 64, "severity": "ERR"}] if outcome == "BREAKING" else [], "diffEmpty": not additive and outcome != "BREAKING", "manualInputs": rows}

    def git(self, repo, *args):
        return ("c" * 40 + " " + "a" * 40 + " " + "b" * 40).encode() if args[0] == "rev-list" else b""

    def test_c1_pr_event_and_merge_parent_binding(self):
        with patch.object(self.c, "git", side_effect=self.git):
            self.assertEqual(self.bound, self.c.identity(self.event, self.env, "."))
        with patch.object(self.c, "git", return_value=b"wrong parents"):
            with self.assertRaises(self.c.Refused): self.c.identity(self.event, self.env, ".")

    def test_c1_invalid_event_sha_repository_ref_and_missing_history(self):
        variants = []
        for key, value in (("GITHUB_REPOSITORY", "attacker/repo"), ("GITHUB_EVENT_NAME", "pull_request_target"), ("GITHUB_EVENT_NAME", "push"), ("GITHUB_SHA", "main"), ("GITHUB_REF", "refs/heads/main"), ("GITHUB_RUN_ID", "1;echo private")):
            env = dict(self.env); env[key] = value; variants.append((self.event, env))
        for key, value in (("action", "closed"), ("number", True), ("repository", {"full_name": "other/repo"})):
            event = copy.deepcopy(self.event); event[key] = value; variants.append((event, self.env))
        for target in ("base", "head"):
            event = copy.deepcopy(self.event); event["pull_request"][target]["sha"] = "main"; variants.append((event, self.env))
        with patch.object(self.c, "git", side_effect=self.git):
            for event, env in variants:
                with self.subTest(event=event, env=env), self.assertRaises(self.c.Refused): self.c.identity(event, env, ".")
        with patch.object(self.c, "git", side_effect=self.c.Refused("HISTORY_UNAVAILABLE")):
            with self.assertRaises(self.c.Refused): self.c.identity(self.event, self.env, ".")

    def test_c1_qualification_push_requires_workflow_only_child(self):
        source, execution = "b" * 40, "c" * 40
        env = dict(self.env, GITHUB_EVENT_NAME="push", GITHUB_REF="refs/heads/qualification/api01c-c1-reporting-r1", C1_QUALIFICATION_SOURCE=source)
        event = {"repository": {"full_name": self.c.REPO}, "ref": env["GITHUB_REF"], "after": execution, "deleted": False}
        def git(repo, *args):
            if args[0] == "rev-list": return ((execution + " " + source) if args[-1] == execution else (source + " " + self.c.TRUSTED)).encode()
            if args[0] == "diff": return b".github/workflows/openapi-c1-qualification.yml\n"
            return b""
        with patch.object(self.c, "git", side_effect=git): self.assertEqual("QUALIFICATION_PUSH", self.c.identity(event, env, ".")["event"])
        with patch.object(self.c, "git", return_value=b"unexpected"):
            with self.assertRaises(self.c.Refused): self.c.identity(event, env, ".")

    def test_c1_trusted_helper_ignores_candidate_executable(self):
        source = subprocess.check_output(["git", "-C", str(MODULE.parents[1]), "show", self.c.TRUSTED + ":scripts/contract-governance.py"])
        policy = subprocess.check_output(["git", "-C", str(MODULE.parents[1]), "show", self.c.TRUSTED + ":ci/openapi-governance.json"])
        self.assertEqual(self.c.HELPER, g.digest(source))
        calls = []
        def blob(repo, revision, path):
            calls.append(revision); return source if path.endswith(".py") else policy
        with tempfile.TemporaryDirectory() as temporary, patch.object(self.c, "blob", side_effect=blob):
            self.assertEqual(g.OUTCOMES, self.c.load_helper(".", Path(temporary)).OUTCOMES)
        self.assertEqual({self.c.TRUSTED}, set(calls))
        with tempfile.TemporaryDirectory() as temporary, patch.object(self.c, "blob", return_value=b"raise RuntimeError('candidate')"):
            with self.assertRaises(self.c.Refused): self.c.load_helper(".", Path(temporary))

    def test_c1_unchanged_additive_breaking_canonical_reports_and_exits(self):
        for receipt in (self.receipt(), self.receipt(additive=True), self.receipt("BREAKING")):
            reports = self.c.render(g, self.bound, receipt)
            self.assertEqual(int(receipt["outcome"] == "BREAKING"), self.c.strict(reports["result.json"])["exit"])
            with tempfile.TemporaryDirectory() as temporary:
                path = Path(temporary) / "fresh"; self.c.write_fresh(path, reports)
                self.assertEqual(reports, self.c.audit(g, path, self.bound, reports))

    def test_c1_forged_success_tool_policy_exit_and_provenance_refused(self):
        for key, value in (("childExits", [0, 0, 0, 1, 0]), ("tool", {}), ("policySha256", "f" * 64), ("changes", [{"id": "f" * 64, "severity": "ERR"}]), ("manualInputs", []), ("code", "TOOL_TIMEOUT"), ("diffEmpty", "yes")):
            receipt = self.receipt(); receipt[key] = value
            with self.subTest(key=key), self.assertRaises((self.c.Refused, g.Rejected)): self.c.render(g, self.bound, receipt)
        receipt = self.receipt(); receipt["manualInputs"][0]["sourceRevision"] = "f" * 40
        with self.assertRaises(self.c.Refused): self.c.render(g, self.bound, receipt)

    def test_c1_safe_tool_policy_validation_failure_reports_are_not_compatible(self):
        for code in ("ACQUISITION_FAILED", "TOOL_TIMEOUT", "TOOL_EXECUTION_BLOCKED_OR_MISSING", "POLICY_HASH_MISMATCH", "BASELINE_OBJECT_UNAVAILABLE", "CANDIDATE_POLICY_CHANGE_REQUIRES_SEPARATE_ROLLOUT", "INVALID_DOCUMENT_OR_UNRESOLVED_REFERENCE", "EXTERNAL_REFERENCE_REJECTED"):
            reports = self.c.render(g, self.bound, failure=code); result = self.c.strict(reports["result.json"])
            self.assertEqual(("UNKNOWN", 1, None), (result["outcome"], result["exit"], result["comparison"]))
            with tempfile.TemporaryDirectory() as temporary:
                path = Path(temporary) / "fresh"; self.c.write_fresh(path, reports); self.c.audit(g, path, self.bound)
        with self.assertRaises(self.c.Refused): self.c.render(g, self.bound, failure="authorization: Bearer PRIVATE")

    def test_c1_compare_immutable_only_no_seed_fallback(self):
        with patch.object(g, "compare_immutable") as compare, patch.object(g, "compare_manual") as manual:
            self.assertEqual("ACQUISITION_FAILED", self.c.execute_comparison(g, ".", self.bound, "missing", "missing", "failure")[1]); compare.assert_not_called(); manual.assert_not_called()
        with tempfile.TemporaryDirectory() as temporary:
            archive, parser = Path(temporary) / "archive", Path(temporary) / "parser"; archive.write_bytes(b"archive"); parser.write_bytes(b"parser")
            with patch.object(self.c, "digest", side_effect=[self.c.ARCHIVE, self.c.PARSER]), patch.object(g, "compare_immutable", side_effect=g.Rejected("PROVENANCE_FAILED", "CANDIDATE_POLICY_CHANGE_REQUIRES_SEPARATE_ROLLOUT")) as compare, patch.object(g, "compare_manual") as manual:
                self.assertEqual("CANDIDATE_POLICY_CHANGE_REQUIRES_SEPARATE_ROLLOUT", self.c.execute_comparison(g, ".", self.bound, archive, parser, "success")[1]); manual.assert_not_called()
                self.assertEqual(self.bound["baseRevision"], compare.call_args.args[1])

    def test_c1_stale_unknown_fields_malformed_duplicates_and_noncanonical_refused(self):
        reports = self.c.render(g, self.bound, self.receipt()); variants = []
        for key, value in (("outcome", "PASS"), ("code", "RAW PRIVATE"), ("exit", False), ("schemaVersion", True), ("private", "secret")):
            result = self.c.strict(reports["result.json"]); result[key] = value; variants.append(dict(reports, **{"result.json": self.c.canonical(result)}))
        variants += [dict(reports, **{"result.json": b'{"x":1,"x":2}'}), dict(reports, **{"changes.json": b"NaN"}), dict(reports, **{"result.json": reports["result.json"] + b" "}), dict(reports, **{"summary.md": b"raw private text"}), self.c.render(g, dict(self.bound, invocation="123-2"), self.receipt())]
        for modified in variants:
            with tempfile.TemporaryDirectory() as temporary:
                path = Path(temporary) / "fresh"; self.c.write_fresh(path, modified)
                with self.assertRaises((self.c.Refused, g.Rejected, ValueError)): self.c.audit(g, path, self.bound)

    def test_c1_freshness_missing_extra_size_hardlink_symlink_and_redirected_parent(self):
        reports = self.c.render(g, self.bound, self.receipt())
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary); path = root / "fresh"; self.c.write_fresh(path, reports)
            with self.assertRaises(self.c.Refused): self.c.write_fresh(path, reports)
            (path / "extra").write_bytes(b"private")
            with self.assertRaises(self.c.Refused): self.c.audit(g, path, self.bound)
            (path / "extra").unlink(); (path / "summary.md").unlink()
            with self.assertRaises(self.c.Refused): self.c.audit(g, path, self.bound)
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary); path = root / "fresh"; self.c.write_fresh(path, reports); os.link(path / "result.json", root / "hardlink")
            with self.assertRaises(self.c.Refused): self.c.audit(g, path, self.bound)
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / "fresh"; self.c.write_fresh(path, reports); (path / "result.json").write_bytes(b"x" * 4194305)
            with self.assertRaises(self.c.Refused): self.c.audit(g, path, self.bound)
        if os.name == "posix":
            with tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary); (root / "real").mkdir(); (root / "redirected").symlink_to(root / "real", target_is_directory=True)
                with self.assertRaises(self.c.Refused): self.c.write_fresh(root / "redirected/new", reports)
                path = root / "fresh"; self.c.write_fresh(path, reports); (path / "summary.md").unlink(); (path / "summary.md").symlink_to(path / "result.json")
                with self.assertRaises(self.c.Refused): self.c.audit(g, path, self.bound)

    def test_c1_changed_bytes_during_audit_refused(self):
        reports = self.c.render(g, self.bound, self.receipt())
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / "fresh"; self.c.write_fresh(path, reports); original = self.c.render
            def mutate(*args, **kwargs):
                result = original(*args, **kwargs); (path / "summary.md").write_bytes(b"changed"); return result
            with patch.object(self.c, "render", side_effect=mutate):
                with self.assertRaises(self.c.Refused): self.c.audit(g, path, self.bound)

    def test_c1_workflow_is_separate_pinned_readonly_not_blanket_success(self):
        repo = MODULE.parents[1]; workflow = (repo / ".github/workflows/openapi-report.yml").read_text(); normal = (repo / ".github/workflows/ci.yml").read_text()
        self.assertNotIn("manual-contract-report", normal)
        for value in ("continue-on-error", "pull_request_target:", "secrets.", "backend-merge-gate:"): self.assertNotIn(value, workflow)
        for value in ("persist-credentials: false", "fetch-depth: 0", "contents: read", "unshare --net", "3.12.12"): self.assertIn(value, workflow)
        self.assertEqual(3, len(re.findall(r"uses: [^@]+@[a-f0-9]{40}", workflow)))


if __name__ == "__main__":
    if "--actual-linux" in sys.argv:
        parser = argparse.ArgumentParser()
        parser.add_argument("--actual-linux", action="store_true", required=True)
        for name in ("archive", "repo", "source-revision", "manual-revision", "policy-sha256", "host-netns", "output", "invocation", "parser-archive"):
            parser.add_argument("--" + name, required=True)
        raise SystemExit(actual_linux_qualification(parser.parse_args()))
    elif "--audit-actual" in sys.argv:
        parser = argparse.ArgumentParser()
        for name in ("audit-actual", "invocation", "source-revision", "policy-sha256"):
            parser.add_argument("--" + name, required=True)
        args = parser.parse_args()
        audit_actual_reports(args.audit_actual, args.invocation, args.source_revision, args.policy_sha256)
    else:
        unittest.main()
