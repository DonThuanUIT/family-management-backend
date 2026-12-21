import copy
import hashlib
import importlib.util
import json
import io
import os
import tempfile
import subprocess
import sys
import threading
from contextlib import redirect_stdout, redirect_stderr
from pathlib import Path
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("test_db", Path(__file__).parents[1] / "test-db.py")
launcher = importlib.util.module_from_spec(spec)
spec.loader.exec_module(launcher)


class DisposablePolicyTest(unittest.TestCase):
    def setUp(self):
        self.password = "a" * 64  # Synthetic fixture only.
        self.manifest = dict(version=1, runId="a" * 16, containerId="b" * 64,
                             imageId="sha256:" + "c" * 64, host="127.0.0.1", port=55432,
                             database="fmtest_" + "a" * 16, username="fmtest")
        self.container = {
            "Id": self.manifest["containerId"], "Image": self.manifest["imageId"],
            "Config": {"Image": "pgvector/pgvector@sha256:" + "d" * 64,
                       "Labels": {launcher.LABEL + "purpose": launcher.PURPOSE,
                                  launcher.LABEL + "run": self.manifest["runId"]},
                       "Env": ["POSTGRES_DB=" + self.manifest["database"], "POSTGRES_USER=fmtest",
                               "POSTGRES_PASSWORD=" + self.password]},
            "State": {"Running": True, "Health": {"Status": "healthy"}},
            "HostConfig": {"Tmpfs": {"/var/lib/postgresql/data": ""}, "Binds": None},
            "Mounts": [{"Type": "tmpfs", "Destination": "/var/lib/postgresql/data"}],
            "NetworkSettings": {"Ports": {"5432/tcp": [{"HostIp": "127.0.0.1", "HostPort": "55432"}]}}
        }

    def test_verified_ephemeral_container_is_accepted(self):
        launcher.validate_container(self.container, self.manifest, self.password)

    def test_forged_manifest_is_not_sufficient(self):
        for key, value in [("containerId", "e" * 64), ("imageId", "sha256:" + "e" * 64),
                           ("runId", "f" * 16), ("host", "database.example.invalid"),
                           ("port", 5432), ("database", "shared"), ("username", "postgres")]:
            with self.subTest(key=key):
                manifest = dict(self.manifest, **{key: value})
                with self.assertRaises(launcher.SafetyError):
                    launcher.validate_container(self.container, manifest, self.password)

    def test_unsafe_container_is_rejected(self):
        variants = [
            ("HostConfig", "Binds", ["team-data:/var/lib/postgresql/data"]),
            ("HostConfig", "Privileged", True), ("HostConfig", "NetworkMode", "host"),
            ("HostConfig", "Tmpfs", {}), ("Config", "Image", "postgres:latest"),
            ("State", "Running", False), ("State", "Health", {"Status": "unhealthy"})]
        for section, key, value in variants:
            with self.subTest(key=key):
                container = copy.deepcopy(self.container)
                container[section][key] = value
                with self.assertRaises(launcher.SafetyError):
                    launcher.validate_container(container, self.manifest, self.password)

    def test_non_loopback_bind_and_persistent_volume_are_rejected(self):
        container = copy.deepcopy(self.container)
        container["NetworkSettings"]["Ports"]["5432/tcp"][0]["HostIp"] = "0.0.0.0"
        with self.assertRaises(launcher.SafetyError):
            launcher.validate_container(container, self.manifest, self.password)
        container = copy.deepcopy(self.container)
        container["Mounts"] = [{"Type": "volume", "Name": "team-database"}]
        with self.assertRaises(launcher.SafetyError):
            launcher.validate_container(container, self.manifest, self.password)

    def test_cleanup_does_not_touch_another_run(self):
        with patch.object(launcher, "inspect", return_value=self.container), patch.object(launcher, "command") as command:
            with self.assertRaises(launcher.SafetyError):
                launcher.cleanup("docker", self.manifest["containerId"], "other-run")
            command.assert_not_called()

    def test_cleanup_rejects_persistent_mount(self):
        self.container["Mounts"] = [{"Type": "volume", "Name": "team-database"}]
        with patch.object(launcher, "inspect", return_value=self.container), patch.object(launcher, "command") as command:
            with self.assertRaises(launcher.SafetyError):
                launcher.cleanup("docker", self.manifest["containerId"], self.manifest["runId"])
            command.assert_not_called()

    def test_cleanup_targets_only_verified_container_id(self):
        with patch.object(launcher, "inspect", return_value=self.container), patch.object(launcher, "command", side_effect=["", ""]) as command:
            launcher.cleanup("docker", self.manifest["containerId"], self.manifest["runId"])
            self.assertEqual(command.call_args_list[0].args[0],
                             ["docker", "--context", "default", "rm", "--force", self.manifest["containerId"]])
            self.assertEqual(command.call_count, 2)

    def test_cleanup_failure_is_not_reported_as_success(self):
        with patch.object(launcher, "inspect", return_value=self.container), patch.object(launcher, "command", side_effect=["", "still-present"]):
            with self.assertRaises(launcher.SafetyError):
                launcher.cleanup("docker", self.manifest["containerId"], self.manifest["runId"])

    @unittest.skipUnless(os.name == "nt", "Windows Compose plugin discovery")
    def test_compose_can_locate_system_plugin(self):
        with patch.dict(os.environ, {"PROGRAMFILES": r"C:\Program Files"}):
            self.assertEqual(launcher.child_environment()["PROGRAMFILES"], r"C:\Program Files")

    def test_ambient_secrets_and_service_flags_are_not_inherited(self):
        with patch.dict(os.environ, {"DB_PASSWORD": "synthetic-canary", "SUPABASE_LIVE_TEST": "true",
                                     "SPRING_APPLICATION_JSON": "{}", "JAVA_TOOL_OPTIONS": "unsafe"}):
            child = launcher.child_environment()
        self.assertFalse({"DB_PASSWORD", "SUPABASE_LIVE_TEST", "SPRING_APPLICATION_JSON", "JAVA_TOOL_OPTIONS"} & child.keys())

    def test_missing_docker_never_falls_back_to_shared_database(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(launcher, "ROOT", Path(temp)), patch.object(launcher.shutil, "which", return_value=None), patch.object(launcher, "run_gradle") as gradle:
            with self.assertRaises(launcher.SafetyError):
                launcher.run_local("smoke")
            gradle.assert_not_called()

    def test_remote_docker_context_is_rejected(self):
        with patch.object(launcher, "command", return_value=json.dumps("tcp://example.invalid:2376")) as command:
            with self.assertRaises(launcher.SafetyError):
                launcher.validate_local_context("docker")
            self.assertEqual(command.call_count, 1)

    def test_windows_container_engine_is_rejected(self):
        with patch.object(launcher, "command", side_effect=[json.dumps("npipe:////./pipe/docker_engine"), "29.8.1", "windows"]):
            with self.assertRaises(launcher.SafetyError):
                launcher.validate_local_context("docker")

    def test_credential_in_gradle_output_is_withheld(self):
        for code in [0, 9]:
            result = launcher.subprocess.CompletedProcess([], code, stdout="unexpected " + self.password, stderr="")
            with self.subTest(exitCode=code), patch.object(launcher, "capture", return_value=result), patch("builtins.print") as output:
                with self.assertRaises(launcher.SafetyError):
                    launcher.run_gradle(Path("synthetic.json"), "docker", self.password, "smoke")
                output.assert_not_called()

    def test_invalid_database_suite_never_starts_gradle(self):
        with patch.object(launcher, "capture") as process:
            with self.assertRaises(launcher.SafetyError):
                launcher.run_gradle(Path("synthetic.json"), "docker", self.password, "external")
            process.assert_not_called()

    def test_service_run_rejects_forged_target_before_gradle(self):
        self.container["Config"]["Labels"][launcher.LABEL + "run"] = "other-run"
        with tempfile.TemporaryDirectory() as temp:
            manifest = Path(temp) / "manifest.json"
            manifest.write_text(json.dumps(self.manifest), encoding="utf-8")
            with patch.object(launcher, "ROOT", Path(temp)), patch.object(launcher, "validate_local_context"), patch.object(launcher, "inspect", return_value=self.container), patch.object(launcher, "run_gradle") as gradle:
                with self.assertRaises(launcher.SafetyError):
                    launcher.run_verified(manifest, "docker", self.password, "integration")
                gradle.assert_not_called()

    def test_success_without_fresh_results_is_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            manifest = root / "manifest.json"
            manifest.write_text(json.dumps(self.manifest), encoding="utf-8")
            with patch.object(launcher, "ROOT", root), patch.object(launcher, "validate_local_context"), patch.object(launcher, "inspect", return_value=self.container), patch.object(launcher, "run_gradle", return_value=0), patch("builtins.print"):
                with self.assertRaises(launcher.SafetyError):
                    launcher.run_verified(manifest, "docker", self.password, "smoke")

    def test_artifact_export_preserves_failure_but_removes_private_output(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            reports = root / "build/test-results/unit"
            reports.mkdir(parents=True)
            (reports / "TEST-fixture.xml").write_text('<testsuite tests="1" failures="1"><testcase name="case"><failure type="AssertionError" message="private">private stack</failure></testcase><system-out>private output</system-out></testsuite>', encoding="utf-8")
            with patch.object(launcher, "ROOT", root), patch("builtins.print"):
                launcher.prepare_artifacts("quality")
            content = (root / "build/ci-artifacts/quality/tests/unit/TEST-fixture.xml").read_text()
            self.assertNotIn("private", content)
            self.assertIn('failures="1"', content)
            self.assertIn('type="AssertionError"', content)

    def test_artifact_export_refuses_password_and_token(self):
        for secret in [self.password, "eyJhbGciOiJIUzI1NiJ9.payload.signature"]:
            with self.subTest(kind="synthetic-canary"), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                report = root / "build/reports/ci-inventory/inventory.json"
                report.parent.mkdir(parents=True)
                report.write_text(secret, encoding="utf-8")
                with patch.object(launcher, "ROOT", root), patch.dict(os.environ, FM_TEST_PASSWORD=self.password):
                    with self.assertRaises(launcher.SafetyError):
                        launcher.prepare_artifacts("quality")
                self.assertFalse((root / "build/ci-artifacts").exists())

    def test_ci_requires_explicit_approved_digest_before_docker(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(launcher,"ROOT",Path(temp)), patch.dict(os.environ, CI="true"), patch.object(launcher.shutil, "which") as docker:
            for image in [None, launcher.IMAGE, "postgres:16", "pgvector/pgvector@sha256:" + "0" * 64]:
                with self.subTest(image=image), self.assertRaises(launcher.SafetyError):
                    launcher.run_local("smoke", image)
            docker.assert_not_called()
            image = next(iter(launcher.APPROVED_IMAGES))
            self.assertEqual(image, launcher.select_image(image))

    def test_github_actions_also_requires_digest_without_ci_flag(self):
        with patch.dict(os.environ, CI="false", GITHUB_ACTIONS="true"):
            with self.assertRaises(launcher.SafetyError):
                launcher.select_image()

    def test_accepted_local_default_image_policy_is_preserved(self):
        with patch.dict(os.environ, CI="false", GITHUB_ACTIONS="false"):
            self.assertEqual(launcher.IMAGE, launcher.select_image())

    def test_actual_image_reference_and_id_must_match_selection(self):
        selected = next(iter(launcher.APPROVED_IMAGES))
        with tempfile.TemporaryDirectory() as temp, patch.object(launcher, "inspect", return_value=self.container), patch.object(launcher, "command", return_value="sha256:" + "e" * 64):
            with self.assertRaises(launcher.SafetyError):
                launcher.emit_manifest("docker", self.manifest["containerId"], self.manifest["runId"], self.password, Path(temp)/"run.json", expected_image=selected)
            self.container["Config"]["Image"] = selected
            with self.assertRaises(launcher.SafetyError):
                launcher.emit_manifest("docker", self.manifest["containerId"], self.manifest["runId"], self.password, Path(temp)/"run.json", expected_image=selected)

    def test_docker_failure_and_timeout_output_are_never_echoed(self):
        for outcome in [subprocess.CompletedProcess([], 9, self.password, self.password),
                        subprocess.TimeoutExpired([self.password], 1, output=self.password)]:
            output = io.StringIO()
            with self.subTest(kind=type(outcome).__name__), patch.object(launcher, "capture", side_effect=outcome if isinstance(outcome, Exception) else None, return_value=outcome), redirect_stdout(output), redirect_stderr(output):
                with self.assertRaises((launcher.SafetyError, subprocess.TimeoutExpired)):
                    launcher.command(["docker", "inspect"])
            self.assertNotIn(self.password, output.getvalue())

    def test_entrypoint_withholds_all_exception_diagnostics(self):
        for error in [launcher.SafetyError(self.password), RuntimeError(self.password),
                      subprocess.TimeoutExpired([self.password], 1, output=self.password),
                      subprocess.CalledProcessError(9, [self.password], output=self.password)]:
            output = io.StringIO()
            with self.subTest(kind=type(error).__name__), patch.object(sys, "argv", ["test-db.py", "run", "--suite", "smoke"]), patch.object(launcher, "run_local", side_effect=error), redirect_stdout(output), redirect_stderr(output):
                self.assertEqual(2, launcher.main())
            self.assertNotIn(self.password, output.getvalue())
            self.assertNotIn("Traceback", output.getvalue())

    def test_subprocess_timeout_stops_its_process_tree_without_printing(self):
        # Real child process, no Docker or external network.
        output = io.StringIO()
        with redirect_stdout(output), redirect_stderr(output), self.assertRaises(subprocess.TimeoutExpired):
            launcher.capture([sys.executable, "-c", "import time; print('synthetic-timeout-canary',flush=True); time.sleep(30)"], env=launcher.child_environment(), timeout=0.2)
        self.assertEqual("", output.getvalue())

    def test_reports_with_credentials_block_separate_artifact_process(self):
        for relative in ["build/test-results/smoke/TEST-fixture.xml", "build/reports/tests/smoke/index.html", "build/reports/jacoco/smoke/coverage.xml"]:
            with self.subTest(path=relative), tempfile.TemporaryDirectory() as temp:
                root = Path(temp); manifest=root/"run.json"
                manifest.write_text(json.dumps(self.manifest), encoding="utf8")
                def gradle(*args):
                    target=root/relative;target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_bytes(self.password.encode("utf-16-le" if "jacoco" in relative else "utf8"))
                    return 1
                with patch.object(launcher,"ROOT",root), patch.object(launcher,"validate_local_context"), patch.object(launcher,"inspect",return_value=self.container), patch.object(launcher,"run_gradle",side_effect=gradle), patch("builtins.print"):
                    with self.assertRaises(launcher.SafetyError):
                        launcher.run_verified(manifest,"docker",self.password,"smoke")
                    self.assertEqual("BLOCKED",json.loads((root/"build/reports/ci-runs/smoke-artifact-status.json").read_text())["status"])
                    with self.assertRaises((launcher.SafetyError,FileNotFoundError)):
                        launcher.prepare_artifacts("schema")

    def test_failed_test_result_is_audited_but_exit_is_preserved(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp).resolve();manifest=root/"run.json";manifest.write_text(json.dumps(self.manifest),encoding="utf8")
            def gradle(*args):
                path=root/"build/test-results/integration/TEST-fixture.xml";path.parent.mkdir(parents=True)
                path.write_text('<testsuite tests="1" failures="1"><testcase name="fixture"><failure type="AssertionError">synthetic failure</failure></testcase></testsuite>',encoding="utf8")
                return 7
            with patch.object(launcher,"ROOT",root), patch.object(launcher,"validate_local_context"), patch.object(launcher,"inspect",return_value=self.container), patch.object(launcher,"run_gradle",side_effect=gradle), patch("builtins.print"):
                self.assertEqual(7,launcher.run_verified(manifest,"docker",self.password,"integration"))
                launcher.prepare_artifacts("regression")
                report=root/"build/test-results/integration/TEST-fixture.xml"
                report.write_text('tampered '+self.password,encoding="utf8")
                # Move only this fixture's export inside its verified temporary directory.
                source=(root/"build/ci-artifacts/regression").resolve();target=(root/"previous-export").resolve()
                self.assertTrue(source.is_relative_to(root.resolve()) and target.is_relative_to(root.resolve()))
                source.rename(target)
                with self.assertRaises(launcher.SafetyError):
                    launcher.prepare_artifacts("regression")

    def test_signal_handler_returns_failure_without_exception_text(self):
        def interrupt(*args):
            launcher.signal.raise_signal(launcher.signal.SIGTERM)
        output=io.StringIO()
        with patch.object(sys,"argv",["test-db.py","run","--suite","smoke"]), patch.object(launcher,"run_local",side_effect=interrupt), redirect_stdout(output),redirect_stderr(output):
            self.assertEqual(128+launcher.signal.SIGTERM,launcher.main())
        self.assertNotIn("Traceback",output.getvalue())

    @unittest.skipIf(os.name == "nt", "POSIX process-group signal semantics")
    def test_posix_signal_during_capture_reaps_owned_child(self):
        children=[];original=launcher.subprocess.Popen
        def spawn(*args,**kwargs):
            child=original(*args,**kwargs);children.append(child);return child
        timer=threading.Timer(.2,lambda:os.kill(os.getpid(),launcher.signal.SIGTERM))
        try:
            with launcher.termination_signals(), patch.object(launcher.subprocess,"Popen",side_effect=spawn):
                timer.start()
                with self.assertRaises(launcher.RunInterrupted):
                    launcher.capture([sys.executable,"-c","import time; time.sleep(30)"],env=launcher.child_environment(),timeout=10)
            self.assertEqual(1,len(children))
            self.assertIsNotNone(children[0].returncode)
            with self.assertRaises(ProcessLookupError):
                os.kill(children[0].pid,0)
        finally:
            timer.cancel();timer.join()


class ArtifactIdentityTests(unittest.TestCase):
    XML = b'<testsuite tests="1" failures="0" errors="0"><testcase name="fixture"/></testsuite>'

    def setUp(self):
        fixture = DisposablePolicyTest()
        fixture.setUp()
        self.password, self.manifest, self.container = fixture.password, fixture.manifest, fixture.container
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name).resolve()
        self.manifest_path = self.root / "manifest.json"
        self.manifest_path.write_text(json.dumps(self.manifest), encoding="utf-8")
        for mock in [patch.object(launcher, "ROOT", self.root),
                     patch.object(launcher, "validate_local_context"),
                     patch.object(launcher, "inspect", return_value=self.container), patch("builtins.print"),
                     patch.object(launcher.time, "time", return_value=2000000000.0)]:
            mock.start()
            self.addCleanup(mock.stop)

    def write(self, relative, data, timestamp=1):
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
        os.utime(path, (timestamp, timestamp))
        return path

    def result(self, data=None, timestamp=1, suite="smoke"):
        return self.write("build/test-results/" + suite + "/TEST-fixture.xml",
                          self.XML if data is None else data, timestamp)

    def run_child(self, child, suite="smoke"):
        with patch.object(launcher, "run_gradle", side_effect=child):
            return launcher.run_verified(self.manifest_path, "docker", self.password, suite)

    def status(self, suite="smoke"):
        return json.loads((self.root / "build/reports/ci-runs" / (suite + "-artifact-status.json")).read_text())

    def test_all_report_encodings_and_timestamp_boundaries_are_audited(self):
        for relative in ["build/test-results/smoke/TEST-fixture.xml",
                         "build/reports/tests/smoke/index.html", "build/reports/jacoco/smoke/coverage.xml"]:
            for encoding in ["utf-8", "utf-16-le", "utf-16-be"]:
                for timestamp in [1999999900, 2000000000, 2000000100]:
                    with self.subTest(path=relative, encoding=encoding, timestamp=timestamp):
                        def child(*args):
                            self.write(relative, self.password.encode(encoding), timestamp)
                            return 1
                        with self.assertRaises(launcher.SafetyError):
                            self.run_child(child)
                        self.assertEqual("BLOCKED", self.status()["status"])
                        (self.root / relative).unlink()

    def test_private_output_encodings_and_patterns_are_audited_with_old_mtime(self):
        for content in [self.password.encode(enc) for enc in ["utf-8", "utf-16-le", "utf-16-be"]] + [b"ghp_" + b"x" * 24]:
            with self.subTest(contentBytes=len(content)):
                relative = "build/openapi/" + self.manifest["runId"] + "/openapi.json"
                def child(*args):
                    self.result(suite="openapi")
                    self.write(relative, content)
                    return 0
                with self.assertRaises(launcher.SafetyError):
                    self.run_child(child, "openapi")
                self.assertEqual("BLOCKED", self.status("openapi")["status"])
                (self.root / relative).unlink()
                (self.root / relative).parent.rmdir()

    def test_credential_in_path_is_audited(self):
        def child(*args):
            self.result()
            self.write("build/reports/tests/smoke/" + self.password, b"safe")
            return 0
        with self.assertRaises(launcher.SafetyError):
            self.run_child(child)
        self.assertEqual("BLOCKED", self.status()["status"])

    def test_clean_current_result_with_old_mtime_has_exact_receipt(self):
        def child(*args):
            self.result()
            return 0
        self.assertEqual(0, self.run_child(child))
        import hashlib
        self.assertEqual(hashlib.sha256(self.XML).hexdigest(),
                         self.status()["files"]["build/test-results/smoke/TEST-fixture.xml"])

    def test_unchanged_stale_even_with_future_mtime_cannot_authorize_success(self):
        self.result(timestamp=2100000000)
        with self.assertRaises(launcher.SafetyError):
            self.run_child(lambda *args: 0)
        self.assertEqual("BLOCKED", self.status()["status"])

    def test_identical_and_changed_rewrites_have_current_materialization(self):
        for data in [self.XML, self.XML.replace(b'fixture', b'changed')]:
            with self.subTest(identical=data == self.XML):
                self.result(timestamp=2100000000)
                def child(*args):
                    self.result(data)
                    return 0
                self.assertEqual(0, self.run_child(child))
                self.assertEqual(data, (self.root / "build/test-results/smoke/TEST-fixture.xml").read_bytes())

    def test_stale_coverage_is_quarantined_and_not_exported(self):
        stale = self.write("build/reports/jacoco/integration/coverage.xml", b"<old/>", 2100000000)
        def child(*args):
            self.result(suite="integration")
            return 0
        self.assertEqual(0, self.run_child(child, "integration"))
        self.assertFalse(stale.exists())
        launcher.prepare_artifacts("regression")
        self.assertFalse((self.root / "build/ci-artifacts/regression/coverage").exists())

    def test_stale_credential_is_scanned_before_quarantine(self):
        self.write("build/reports/tests/smoke/old.html", self.password.encode("utf-16-be"))
        with patch.object(launcher, "run_gradle") as child:
            with self.assertRaises(launcher.SafetyError):
                launcher.run_verified(self.manifest_path, "docker", self.password, "smoke")
            child.assert_not_called()

    def test_missing_malformed_and_zero_results_fail_closed(self):
        for data in [None, b"<broken", b'<testsuite tests="0"/>']:
            with self.subTest(data=data):
                def child(*args):
                    if data is not None:
                        self.result(data)
                    return 0
                with self.assertRaises(launcher.SafetyError):
                    self.run_child(child)
                self.assertEqual("BLOCKED", self.status()["status"])

    def test_failed_incomplete_child_preserves_exit_without_receipt(self):
        for data in [None, b"<broken", b'<testsuite tests="0"/>']:
            with self.subTest(data=data):
                def child(*args):
                    if data is not None:
                        self.result(data)
                    return 7
                self.assertEqual(7, self.run_child(child))
                self.assertEqual("BLOCKED", self.status()["status"])

    def test_child_exception_leaves_blocked_marker(self):
        def child(*args):
            self.result()
            raise RuntimeError("synthetic incomplete child")
        with self.assertRaises(RuntimeError):
            self.run_child(child)
        self.assertEqual("BLOCKED", self.status()["status"])

    def test_changed_removed_or_added_export_is_rejected(self):
        for alteration in ["changed", "removed", "added"]:
            with self.subTest(alteration=alteration):
                def child(*args):
                    self.result(suite="integration")
                    return 0
                self.assertEqual(0, self.run_child(child, "integration"))
                path = self.root / "build/test-results/integration/TEST-fixture.xml"
                if alteration == "changed":
                    path.write_bytes(self.XML + b" ")
                elif alteration == "removed":
                    path.unlink()
                else:
                    self.write("build/test-results/integration/TEST-added.xml", self.XML)
                with self.assertRaises(launcher.SafetyError):
                    launcher.prepare_artifacts("regression")

    def test_out_of_scope_files_never_receive_receipt(self):
        relative = "build/unrelated/private.txt"
        self.write(relative, self.password.encode())
        def child(*args):
            self.result()
            return 0
        self.assertEqual(0, self.run_child(child))
        self.assertNotIn(relative, self.status()["files"])

    def test_preexisting_private_run_directory_is_not_reused(self):
        self.write("build/openapi/" + self.manifest["runId"] + "/old.json", b"{}")
        with patch.object(launcher, "run_gradle") as child:
            with self.assertRaises(launcher.SafetyError):
                launcher.run_verified(self.manifest_path, "docker", self.password, "openapi")
            child.assert_not_called()

    def test_hardlinked_stale_report_is_not_current_materialization(self):
        stale = self.result()
        alias = self.root / "old-alias.xml"
        os.link(stale, alias)
        def child(*args):
            destination = self.root / "build/test-results/smoke/TEST-fixture.xml"
            destination.parent.mkdir(parents=True, exist_ok=True)
            if destination.exists():
                destination.unlink()
            os.link(alias, destination)
            return 0
        with self.assertRaises(launcher.SafetyError):
            self.run_child(child)
        self.assertEqual("BLOCKED", self.status()["status"])

    def test_restored_stale_file_with_touched_timestamp_is_rejected(self):
        self.result()
        def child(*args):
            archived = next((self.root / "build/reports/ci-runs").glob("previous-*/0/TEST-fixture.xml"))
            destination = self.root / "build/test-results/smoke/TEST-fixture.xml"
            destination.parent.mkdir(parents=True)
            archived.rename(destination)
            os.utime(destination, (2100000000, 2100000000))
            return 0
        with self.assertRaises(launcher.SafetyError):
            self.run_child(child)
        self.assertEqual("BLOCKED", self.status()["status"])

    def test_concurrent_suite_owner_prevents_child_execution(self):
        self.write("build/reports/ci-runs/smoke.lock", b"another-invocation")
        with patch.object(launcher, "run_gradle") as child:
            with self.assertRaises(launcher.SafetyError):
                launcher.run_verified(self.manifest_path, "docker", self.password, "smoke")
            child.assert_not_called()
        self.assertEqual(b"another-invocation", (self.root / "build/reports/ci-runs/smoke.lock").read_bytes())

    def test_report_change_during_audit_is_rejected(self):
        original = Path.read_bytes
        def changing_read(path):
            data = original(path)
            if path.name == "TEST-fixture.xml":
                path.write_bytes(data + b" ")
            return data
        def child(*args):
            self.result()
            return 0
        with patch.object(Path, "read_bytes", changing_read), self.assertRaises(launcher.SafetyError):
            self.run_child(child)
        self.assertEqual("BLOCKED", self.status()["status"])

    def test_unreadable_report_fails_closed(self):
        def child(*args):
            self.result()
            return 0
        with patch.object(Path, "read_bytes", side_effect=PermissionError("synthetic unreadable report")):
            with self.assertRaises(PermissionError):
                self.run_child(child)
        self.assertEqual("BLOCKED", self.status()["status"])

    def test_changed_html_or_coverage_invalidates_receipt(self):
        for relative in ["build/reports/tests/integration/index.html", "build/reports/jacoco/integration/coverage.xml"]:
            with self.subTest(path=relative):
                def child(*args):
                    self.result(suite="integration")
                    self.write(relative, b"<safe/>")
                    return 0
                self.assertEqual(0, self.run_child(child, "integration"))
                (self.root / relative).write_bytes(b"changed")
                with self.assertRaises(launcher.SafetyError):
                    launcher.prepare_artifacts("regression")


    def test_contract_fixture_credentials_are_audited_even_with_old_mtime(self):
        relative = "build/api01b/fixtures/" + self.manifest["runId"] + "/facts.json"
        def child(*args):
            self.result(suite="openapi-contract")
            self.write(relative, self.password.encode("utf-16-be"), timestamp=1)
            return 0
        with self.assertRaises(launcher.SafetyError):
            self.run_child(child, "openapi-contract")
        self.assertEqual("BLOCKED", self.status("openapi-contract")["status"])

    def test_contract_fixture_token_pattern_is_audited_with_old_mtime(self):
        def child(*args):
            self.result(suite="openapi-contract")
            self.write("build/api01b/fixtures/" + self.manifest["runId"] + "/facts.json", b"ghp_" + b"x" * 24, timestamp=1)
            return 0
        with self.assertRaises(launcher.SafetyError):
            self.run_child(child, "openapi-contract")
        self.assertEqual("BLOCKED", self.status("openapi-contract")["status"])

    def test_contract_private_and_fixture_directories_are_not_reused(self):
        for relative in ["build/openapi/", "build/api01b/fixtures/"]:
            with self.subTest(root=relative):
                old = self.write(relative + self.manifest["runId"] + "/old.json", b"{}")
                with patch.object(launcher, "run_gradle") as child:
                    with self.assertRaises(launcher.SafetyError):
                        launcher.run_verified(self.manifest_path, "docker", self.password, "openapi-contract")
                    child.assert_not_called()
                self.assertEqual("BLOCKED", self.status("openapi-contract")["status"])
                old.unlink()
                old.parent.rmdir()

    def test_clean_contract_receipt_covers_both_private_output_roots(self):
        private = "build/openapi/" + self.manifest["runId"] + "/openapi.json"
        fixture = "build/api01b/fixtures/" + self.manifest["runId"] + "/facts.json"
        def child(*args):
            self.result(suite="openapi-contract")
            self.write(private, b"{}", timestamp=1)
            self.write(fixture, b"{}", timestamp=1)
            return 0
        self.assertEqual(0, self.run_child(child, "openapi-contract"))
        receipt = self.status("openapi-contract")
        self.assertEqual("isolated-current-invocation", receipt["provenance"])
        self.assertIn(private, receipt["files"])
        self.assertIn(fixture, receipt["files"])


    def test_wire_credential_and_token_patterns_fail_closed_in_own_root(self):
        suite="openapi-settlement-wire";relative="build/api01b/diagnostic-verification-r4/form/runtime/"+self.manifest["runId"]+"/case.json"
        for payload in [self.password.encode("utf-16-be"), b"ghp_"+b"x"*24]:
            def child(*args):
                self.result(suite=suite);self.write(relative,payload,timestamp=1);return 0
            with self.assertRaises(launcher.SafetyError):self.run_child(child,suite)
            self.assertEqual("BLOCKED",self.status(suite)["status"])
            (self.root/relative).unlink();(self.root/relative).parent.rmdir()

    def test_wire_current_provenance_and_failed_child_audit(self):
        suite="openapi-settlement-wire";relative="build/api01b/diagnostic-verification-r4/form/runtime/"+self.manifest["runId"]+"/case.json"
        def child(*args):
            self.result(suite=suite);self.write(relative,b"{}",timestamp=1);return 7
        self.assertEqual(7,self.run_child(child,suite));receipt=self.status(suite)
        self.assertEqual("PASS",receipt["status"]);self.assertEqual("isolated-current-invocation",receipt["provenance"])
        self.assertIn(relative,receipt["files"])
        # Audit PASS does not mean fixture success; child failure is retained separately.
        (self.root/relative).write_bytes(b"changed")
        self.assertNotEqual(receipt["files"][relative],launcher.hashlib.sha256((self.root/relative).read_bytes()).hexdigest())

    def test_wire_stale_own_root_rejected_before_child(self):
        suite="openapi-settlement-wire";relative="build/api01b/diagnostic-verification-r4/form/runtime/"+self.manifest["runId"]+"/old.json"
        self.write(relative,b"{}")
        with patch.object(launcher,"run_gradle") as child:
            with self.assertRaises(launcher.SafetyError):launcher.run_verified(self.manifest_path,"docker",self.password,suite)
            child.assert_not_called()


class OpenApiLauncherTests(unittest.TestCase):
    def test_contract_verification_is_fixed_private_action(self):
        image = next(iter(launcher.APPROVED_IMAGES))
        with patch.object(sys, "argv", ["test-db.py", "verify-openapi-contract", "--image", image]), patch.object(launcher, "run_local", return_value=7) as run:
            self.assertEqual(7, launcher.main())
            run.assert_called_once_with("openapi-contract", image)
        with patch.object(launcher, "capture", return_value=subprocess.CompletedProcess([], 0, "", "")) as call, patch("builtins.print"):
            launcher.run_gradle(Path("run.json"), "docker", "a"*64, "openapi-contract")
            self.assertIn("openApiContractParityTest", call.call_args.args[0])
            self.assertNotIn("test", call.call_args.args[0])


    def test_contract_action_rejects_arbitrary_task_and_public_suite(self):
        for args in (["verify-openapi-contract", "--task", "bootRun"], ["run", "--suite", "openapi-contract"]):
            with self.subTest(args=args), patch.object(sys, "argv", ["test-db.py", *args]), redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                launcher.main()


    def test_private_candidate_is_credential_audited_before_password_disposal(self):
        fixture = DisposablePolicyTest()
        fixture.setUp()
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp); manifest=root/"run.json"; manifest.write_text(json.dumps(fixture.manifest),encoding="utf8")
            def gradle(*args):
                path=root/"build/openapi"/fixture.manifest["runId"]/"openapi.json"
                path.parent.mkdir(parents=True)
                path.write_text(json.dumps({"example":fixture.password}),encoding="utf8")
                return 0
            with patch.object(launcher,"ROOT",root), patch.object(launcher,"validate_local_context"), patch.object(launcher,"inspect",return_value=fixture.container), patch.object(launcher,"run_gradle",side_effect=gradle), patch("builtins.print"):
                with self.assertRaises(launcher.SafetyError): launcher.run_verified(manifest,"docker",fixture.password,"openapi")
                self.assertEqual("BLOCKED",json.loads((root/"build/reports/ci-runs/openapi-artifact-status.json").read_text())["status"])

    def test_fixed_action_dispatches_only_generation_target(self):
        with patch.object(sys, "argv", ["test-db.py", "generate-openapi", "--image", next(iter(launcher.APPROVED_IMAGES))]), patch.object(launcher, "run_local", return_value=7) as run:
            self.assertEqual(7, launcher.main())
            run.assert_called_once_with("openapi", next(iter(launcher.APPROVED_IMAGES)))

    def test_fixed_action_rejects_command_or_task_passthrough(self):
        for args in (["--command", "anything"], ["--suite", "integration"], ["--task", "bootRun"]):
            with self.subTest(args=args), patch.object(sys, "argv", ["test-db.py", "generate-openapi", *args]), redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                launcher.main()

    def test_generation_dispatch_has_no_default_test_or_bootrun(self):
        with patch.object(launcher, "capture", return_value=subprocess.CompletedProcess([], 0, "ok", "")) as call, patch("builtins.print"):
            self.assertEqual(0, launcher.run_gradle(Path("run.json"), "docker", "a"*64, "openapi"))
            args = call.call_args.args[0]
            self.assertIn("openApiGenerationTest", args)
            self.assertNotIn("test", args)
            self.assertNotIn("bootRun", args)
            self.assertFalse(any(x.startswith("-PciSuite") for x in args))

    def test_generation_is_not_a_public_ci_suite(self):
        with patch.object(sys, "argv", ["test-db.py", "run", "--suite", "openapi"]), redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
            launcher.main()


class SettlementWireLauncherTests(unittest.TestCase):
    def test_fixed_wire_action_and_offline_task_only(self):
        image=next(iter(launcher.APPROVED_IMAGES))
        with patch.object(sys,"argv",["test-db.py","verify-openapi-settlement-wire","--image",image]), patch.object(launcher,"run_local",return_value=7) as run:
            self.assertEqual(7,launcher.main());run.assert_called_once_with("openapi-settlement-wire",image)
        with patch.object(launcher,"capture",return_value=subprocess.CompletedProcess([],0,"","")) as call, patch("builtins.print"):
            launcher.run_gradle(Path("run.json"),"docker","a"*64,"openapi-settlement-wire")
            args=call.call_args.args[0]
            self.assertIn("openApiSettlementWireTest",args);self.assertIn("--offline",args)
            for forbidden in ["bootRun","test","openApiContractParityTest"]:self.assertNotIn(forbidden,args)

    def test_wire_rejects_all_arbitrary_targets_and_public_suite(self):
        for args in [["verify-openapi-settlement-wire","--image",next(iter(launcher.APPROVED_IMAGES)),flag,"anything"] for flag in ["--task","--command","--tests","--suite"]]+[["run","--suite","openapi-settlement-wire"],["verify-openapi-settlement-wire"]]:
            with self.subTest(args=args),patch.object(sys,"argv",["test-db.py",*args]),redirect_stderr(io.StringIO()),self.assertRaises(SystemExit):launcher.main()

    def test_wire_local_image_missing_never_downloads(self):
        calls=[]
        def command(args,**kwargs):
            calls.append(args)
            if "image" in args and "inspect" in args:raise launcher.SafetyError("Synthetic local image unavailable")
            return ""
        with patch.object(launcher.shutil,"which",return_value="docker"),patch.object(launcher,"validate_local_context"),patch.object(launcher,"command",side_effect=command),patch.object(launcher,"block_artifacts"):
            with self.assertRaises(launcher.SafetyError):launcher.run_local("openapi-settlement-wire",next(iter(launcher.APPROVED_IMAGES)))
        self.assertFalse(any("pull" in c for c in calls))

    def test_wire_evidence_uses_new_root_and_same_credential_kernel(self):
        suite="openapi-settlement-wire";run="a"*16
        roots=launcher.report_directories(suite,run)
        self.assertEqual(launcher.ROOT/"build/api01b/diagnostic-verification-r4/form/runtime"/run,roots[-1])
        self.assertFalse(any("build/openapi" in str(r).replace(chr(92),"/") for r in roots))


class FormDiagnosticProtocolTests(unittest.TestCase):
    def test_timeout_failure_survives_successful_cleanup_without_private_exception(self):
        trace=launcher.new_form_evidence()
        with patch.object(launcher,'FORM_TRACE',trace):
            with self.assertRaises(subprocess.TimeoutExpired):launcher.form_call('run_gradle','CHILD_EXECUTION',lambda:(_ for _ in ()).throw(subprocess.TimeoutExpired(['private-command-canary'],1)))
            launcher.form_call('run_local','CONTAINER_CLEANUP',lambda:None);launcher.form_note(containerAbsence='PASS')
            with self.assertRaises(launcher.SafetyError):launcher.form_call('run_local','NETWORK_CLEANUP',lambda:(_ for _ in ()).throw(launcher.SafetyError('private-detail-canary')))
        self.assertEqual('CHILD_TIMEOUT',trace['guard']);self.assertEqual('FAIL',trace['state']);self.assertEqual('PASS',trace['containerAbsence']);self.assertEqual('FAIL',trace['networkAbsence']);self.assertNotIn('canary',json.dumps(trace));launcher.validate_form_evidence(trace)
    def test_junit_failure_classification_exports_only_fixed_ids_and_counts(self):
        import xml.etree.ElementTree as ET
        suite=ET.fromstring('<testsuite tests="1" failures="1" errors="0" skipped="0"><testcase><failure message="Failed to load ApplicationContext private-response-canary">private body</failure></testcase></testsuite>')
        trace=launcher.new_form_evidence()
        with patch.object(launcher,'FORM_TRACE',trace):launcher.form_junit_observations([suite])
        self.assertEqual(1,trace['tests']);self.assertEqual(1,trace['failures']);self.assertEqual(['JUNIT_CONTEXT_FAILURE'],trace['assertionIds']);self.assertNotIn('private',json.dumps(trace))
    def test_launcher_failure_emits_one_safe_record_and_keeps_failure_nonzero(self):
        def fail(*args):launcher.form_note(function='run_verified',guard='REPORT_AUDIT',state='FAIL',artifactAudit='FAIL');raise launcher.SafetyError('private-canary')
        stdout=io.StringIO()
        with patch.object(launcher,'_run_local',side_effect=fail),redirect_stdout(stdout):
            with self.assertRaises(launcher.SafetyError):launcher.run_local('openapi-settlement-wire','pinned')
        lines=[line for line in stdout.getvalue().splitlines() if line.startswith('CI03_FORM_DIAGNOSTIC ')]
        self.assertEqual(1,len(lines));value=json.loads(lines[0][len('CI03_FORM_DIAGNOSTIC '):]);self.assertEqual('REPORT_AUDIT',value['guard']);self.assertEqual('FAIL',value['artifactAudit']);self.assertNotIn('private-canary',stdout.getvalue());self.assertIsNone(launcher.FORM_TRACE)
    def test_reported_java_fixture_locations_are_bounded_source_lines_only(self):
        import xml.etree.ElementTree as ET
        suite=ET.fromstring('<testsuite tests="1" failures="1" errors="0" skipped="0"><testcase><failure>at com.familyfund.openapi.OpenApiSettlementWireTest.verifyState(OpenApiContractParityTest.java:1055) private-body-canary</failure></testcase></testsuite>')
        trace=launcher.new_form_evidence()
        with patch.object(launcher,'FORM_TRACE',trace):launcher.form_junit_observations([suite])
        self.assertEqual([1055],trace['javaFixtureLines']);self.assertNotIn('private-body',json.dumps(trace))
    def test_offline_cache_refusal_has_a_fixed_category_without_dependency_names(self):
        trace=launcher.new_form_evidence();output=io.StringIO()
        result=subprocess.CompletedProcess([],1,stdout='No cached version of private-dependency-canary available for offline mode',stderr='')
        with patch.object(launcher,'FORM_TRACE',trace),patch.object(launcher,'capture',return_value=result),redirect_stdout(output):
            self.assertEqual(1,launcher.run_gradle(Path('manifest'),'docker','synthetic-password','openapi-settlement-wire'))
        self.assertEqual('CHILD_NONZERO',trace['guard']);self.assertIn('GRADLE_OFFLINE_CACHE_MISS',trace['assertionIds']);self.assertNotIn('private-dependency',json.dumps(trace))
    def test_strict_schema_cannot_relabel_missing_receipt_or_unknown_cleanup_as_success(self):
        import copy
        original=launcher.new_form_evidence()
        for key,value in [('privatePath','unreviewed'),('processExit',True),('tests',100001),('assertionIds',['raw message']),('state','PASS')]:
            record=copy.deepcopy(original);record[key]=value
            with self.subTest(key=key),self.assertRaises(launcher.SafetyError):launcher.validate_form_evidence(record)


class NestedContextDiagnosticTests(unittest.TestCase):
    def test_nested_chain_classifies_deepest_available_without_messages_or_paths(self):
        text='java.lang.IllegalStateException: Failed to load ApplicationContext private-canary\nCaused by: org.springframework.beans.factory.BeanCreationException: private-url-canary\nCaused by: org.springframework.beans.factory.UnsatisfiedDependencyException: private-path-canary\nCaused by: org.postgresql.util.PSQLException: private-db-canary'
        value=launcher.nested_exception_observations(text)
        self.assertEqual(4,value['depth']);self.assertEqual('DATABASE_CONNECTIVITY',value['deepestCategory']);self.assertFalse(value['truncated'])
        self.assertNotIn('canary',json.dumps(value));self.assertNotIn('PSQLException',json.dumps(value));launcher.validate_nested_evidence(value)
        self.assertEqual(value,launcher.nested_exception_observations(text.replace('private-db-canary','different-private-body')))
    def test_each_requested_category_and_fixed_source_guard_is_bounded(self):
        cases=[('BeanDefinitionStoreException','TEST_CONFIGURATION'),('BeanCreationException','BEAN_CREATION'),('UnsatisfiedDependencyException','DEPENDENCY_INJECTION'),('MockitoInitializationException','MOCKITO_INITIALIZATION'),('PSQLException','DATABASE_CONNECTIVITY'),('FlywayMigrateException','MIGRATION'),('WebServerException','TOMCAT_STARTUP'),('BindException','LOOPBACK_BIND'),('AccessDeniedException','FILESYSTEM'),('UnsatisfiedLinkError','NATIVE_JVM'),('PrivateUnknownException','UNKNOWN_STARTUP')]
        for cls,expected in cases:
            with self.subTest(cls=cls):self.assertEqual(expected,launcher.nested_exception_observations('synthetic.'+cls+': private-canary')['deepestCategory'])
        for phrase,guard,expected in launcher.NESTED_SOURCE_GUARDS:
            value=launcher.nested_exception_observations('java.lang.IllegalStateException: '+phrase)
            self.assertEqual(guard,value['chain'][0]['guard']);self.assertEqual(expected,value['deepestCategory'])
    def test_deepest_unknown_is_not_replaced_by_outer_known_category(self):
        value=launcher.nested_exception_observations('org.springframework.beans.factory.BeanCreationException: outer\nCaused by: private.UnclassifiedException: canary')
        self.assertEqual('UNKNOWN_STARTUP',value['deepestCategory']);self.assertEqual('BEAN_CREATION',value['chain'][0]['category'])
    def test_chain_depth_byte_bounds_and_hash_are_strict(self):
        value=launcher.nested_exception_observations('\nCaused by: java.lang.IllegalStateException: x'*30)
        self.assertEqual(16,value['depth']);self.assertTrue(value['truncated'])
        self.assertTrue(launcher.nested_exception_observations('x'*262145)['truncated'])
        import copy
        for key,bad in [('depth',True),('truncated',1),('privateMessage','canary'),('chainSha256','a'*64),('deepestCategory','INVENTED')]:
            item=copy.deepcopy(value);item[key]=bad
            with self.subTest(key=key),self.assertRaises(launcher.SafetyError):launcher.validate_nested_evidence(item)
    def test_audited_junit_records_nested_category_and_preserves_failure(self):
        import xml.etree.ElementTree as ET
        suite=ET.fromstring('<testsuite tests="1" failures="1" errors="0" skipped="0"><testcase><failure message="Failed to load ApplicationContext">java.lang.IllegalStateException: context\nCaused by: java.lang.IllegalStateException: CI-01: verified disposable database required; use scripts/test-db.py</failure></testcase></testsuite>')
        trace=launcher.new_form_evidence()
        with patch.object(launcher,'FORM_TRACE',trace):launcher.form_junit_observations([suite])
        self.assertEqual('ISOLATED_DATABASE_POLICY',trace['nestedCause']['deepestCategory']);self.assertEqual(1,trace['failures']);self.assertEqual('UNKNOWN',trace['contextStarted'])
    def test_lifecycle_requires_exact_audited_phase_receipts_and_never_guesses(self):
        trace=launcher.new_form_evidence();run='a'*16;prefix='build/api01b/diagnostic-verification-r4/form/runtime/'+run+'/'
        with patch.object(launcher,'FORM_TRACE',trace):
            launcher.form_report_observations({prefix+'phase-context-started.json':b'{"phase":"WRONG"}'},run)
            self.assertEqual('UNKNOWN',trace['contextStarted'])
            launcher.form_report_observations({prefix+'phase-context-started.json':b'{"phase":"CONTEXT_STARTED"}',prefix+'phase-test-entered.json':b'{"phase":"TEST_METHOD_ENTERED"}',prefix+'phase-http-executed.json':b'{"phase":"HTTP_RESPONSE_OBSERVED"}'},run)
        self.assertTrue(all(trace[k]=='OBSERVED' for k in ('contextStarted','testMethodEntered','httpFixtureExecuted')))


class PrivateHelperConfigurationTests(unittest.TestCase):
    def fixture(self,root):
        sdk=root/'build/api01b/ci-toolchains/python';(sdk/'bin').mkdir(parents=True);(sdk/'lib').mkdir()
        exe=sdk/'bin/python3.14';lib=sdk/'lib/libpython3.14.so.1.0';exe.write_bytes(b'synthetic-executable');lib.write_bytes(b'synthetic-library')
        values={'FM_TEST_HELPER_MODE':'PINNED_PRIVATE_V1','FM_TEST_HELPER_ROOT':str(sdk),'FM_TEST_HELPER_EXECUTABLE':str(exe),'FM_TEST_HELPER_LIBRARY':str(lib),'FM_TEST_HELPER_INVOCATION':'123-1'}
        return values,exe,lib
    def test_helper_metadata_requires_exact_containment_and_both_pins(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp).resolve();values,exe,lib=self.fixture(root);eh=hashlib.sha256(exe.read_bytes()).hexdigest();lh=hashlib.sha256(lib.read_bytes()).hexdigest()
            self.assertEqual(values,launcher.helper_configuration(values,root,eh,lh));self.assertEqual({},launcher.helper_configuration({},root))
            for key in values:
                bad=dict(values);bad.pop(key)
                with self.subTest(key=key),self.assertRaises(launcher.HelperRefusal):launcher.helper_configuration(bad,root,eh,lh)
            for first,second,reason in [('0'*64,lh,'HELPER_EXECUTABLE_IDENTITY'),(eh,'0'*64,'HELPER_LIBRARY_IDENTITY')]:
                with self.assertRaises(launcher.HelperRefusal) as error:launcher.helper_configuration(values,root,first,second)
                self.assertEqual(reason,error.exception.reason)
            for key in ('FM_TEST_HELPER_ROOT','FM_TEST_HELPER_EXECUTABLE','FM_TEST_HELPER_LIBRARY','FM_TEST_HELPER_INVOCATION'):
                bad=dict(values);bad[key]='private-canary:arbitrary'
                with self.subTest(key=key),self.assertRaises(launcher.HelperRefusal):launcher.helper_configuration(bad,root,eh,lh)
    @unittest.skipUnless(os.name=='posix','POSIX symlink metadata refusal')
    def test_redirected_executable_and_ancestor_are_refused(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);values,exe,lib=self.fixture(root);saved=exe.with_name('saved');exe.rename(saved);exe.symlink_to(saved)
            with self.assertRaises(launcher.HelperRefusal) as error:launcher.helper_configuration(values,root,'a'*64,'b'*64)
            self.assertEqual('HELPER_REDIRECTED',error.exception.reason)
            exe.unlink();saved.rename(exe);directory=exe.parent;real=directory.with_name('real');directory.rename(real);directory.symlink_to(real,target_is_directory=True)
            with self.assertRaises(launcher.HelperRefusal) as error:launcher.helper_configuration(values,root,'a'*64,'b'*64)
            self.assertEqual('HELPER_REDIRECTED',error.exception.reason)
    def test_all_java_policy_identifiers_survive_without_unrestricted_text(self):
        import xml.etree.ElementTree as ET
        for reason in launcher.POLICY_REASONS:
            trace=launcher.new_form_evidence();suite=ET.fromstring('<testsuite tests="1" failures="1" errors="0" skipped="0"><testcase><failure>java.lang.IllegalStateException: CI05_POLICY '+reason+' EXIT 127 private-canary</failure></testcase></testsuite>')
            with patch.object(launcher,'FORM_TRACE',trace):launcher.form_junit_observations([suite])
            self.assertEqual([reason],trace['policyReasons']);self.assertEqual(127,trace['policyExit']);self.assertNotIn('canary',json.dumps(trace));launcher.validate_form_evidence(trace)
        bad=launcher.new_form_evidence();bad['policyReasons']=['private-canary']
        with self.assertRaises(launcher.SafetyError):launcher.validate_form_evidence(bad)
    def test_child_forwarding_is_metadata_only_and_keeps_loader_guard(self):
        values={'FM_TEST_HELPER_MODE':'invalid-private-canary'}
        with patch.dict(os.environ,values,clear=True),self.assertRaises(launcher.HelperRefusal):launcher.child_environment()
        with patch.dict(os.environ,{'LD_PRELOAD':'private-canary','DB_PASSWORD':'private-canary'},clear=True), PythonEnvironmentProfileTests().standard_identity():
            self.assertEqual({},launcher.child_environment())




class PythonEnvironmentProfileTests(unittest.TestCase):
    """Synthetic profile boundaries are separate from actual interpreter-startup checks."""
    def standard_identity(self):
        from contextlib import ExitStack
        stack=ExitStack()
        for name in ('executable','prefix','exec_prefix'):
            stack.enter_context(patch.object(launcher.sys,name,'/synthetic-standard-python/'+name))
        return stack

    def test_standard_drops_setup_python_loader_and_all_unreviewed_loader_values(self):
        for value in ('/opt/hostedtoolcache/Python/3.12.16/x64/lib','/unreviewed','/one:/two','relative','synthetic\nINJECT=value',''):
            with self.subTest(value=value),self.standard_identity(),patch.dict(os.environ,{'PATH':'standard-path','LD_LIBRARY_PATH':value,'LD_PRELOAD':'private-canary','DB_PASSWORD':'private-canary'},clear=True):
                env=launcher.child_environment()
                self.assertEqual({'PATH':'standard-path'},env)

    def test_actual_standard_child_python_starts_without_ambient_loader(self):
        if launcher.interpreter_uses_private_root(launcher.private_python_root()):
            self.skipTest('Actual standard startup belongs to permanent CI; this process is private qualification')
        with patch.dict(os.environ,{'LD_LIBRARY_PATH':'/opt/hostedtoolcache/Python/3.12.16/x64/lib','DB_PASSWORD':'private-canary'}):
            env=launcher.child_environment()
        result=launcher.capture([sys.executable,'-I','-c','import os,json,platform;print(json.dumps({"version":platform.python_version(),"loader":os.getenv("LD_LIBRARY_PATH"),"secret":os.getenv("DB_PASSWORD")}))'],env=env,timeout=20)
        self.assertEqual(0,result.returncode)
        observed=json.loads(result.stdout);self.assertEqual(None,observed['loader']);self.assertEqual(None,observed['secret'])

    def test_bootstrap_is_explicit_before_activation_not_an_already_private_interpreter(self):
        source=Path(launcher.__file__).resolve().parents[1];q=json.loads((source/'ci/api01b-inputs.json').read_text('utf-8'))['qualification']
        env={launcher.PYTHON_PROFILE_KEY:launcher.PYTHON_BOOTSTRAP,'LD_LIBRARY_PATH':'/opt/hostedtoolcache/Python/3.12.16/x64/lib','GITHUB_ACTIONS':'true','RUNNER_ENVIRONMENT':'github-hosted','GITHUB_EVENT_NAME':'push','GITHUB_REPOSITORY':q['repository'],'GITHUB_REF':q['ref'],'GITHUB_SHA':'a'*40,'API01B_SOURCE_COMMIT':'b'*40,'API01B_SOURCE_TREE':'c'*40,'API01B_SOURCE':'d'*64,'API01B_POLICY':'e'*64}
        with self.standard_identity(),patch.dict(os.environ,env,clear=True):
            child=launcher.child_environment();self.assertEqual(launcher.PYTHON_BOOTSTRAP,child[launcher.PYTHON_PROFILE_KEY]);self.assertNotIn('LD_LIBRARY_PATH',child)
            for key,value in [('GITHUB_EVENT_NAME','pull_request'),('API01B_SOURCE','bad'),('GITHUB_REF','refs/heads/main'),('FM_TEST_HELPER_MODE','PINNED_PRIVATE_V1')]:
                with self.subTest(key=key),patch.dict(os.environ,{key:value}),self.assertRaises(launcher.HelperRefusal):launcher.child_environment()

    def fixture(self,root):
        return PrivateHelperConfigurationTests.fixture(self,root)

    def private_model(self,root,values,exe,lib):
        from contextlib import ExitStack
        stack=ExitStack();stack.enter_context(patch.object(launcher,'__file__',str(root/'scripts/test-db.py')))
        stack.enter_context(patch.object(launcher,'HELPER_EXE_SHA',hashlib.sha256(exe.read_bytes()).hexdigest()))
        stack.enter_context(patch.object(launcher,'HELPER_LIB_SHA',hashlib.sha256(lib.read_bytes()).hexdigest()))
        stack.enter_context(patch.object(launcher.sys,'executable',str(exe)))
        for name in ('prefix','exec_prefix'):stack.enter_context(patch.object(launcher.sys,name,values['FM_TEST_HELPER_ROOT']))
        stack.enter_context(patch.object(launcher,'private_python_runtime_identity'))
        stack.enter_context(patch.dict(os.environ,{**values,launcher.PYTHON_PROFILE_KEY:launcher.PYTHON_ACTIVE,'LD_LIBRARY_PATH':str(lib.parent)},clear=True))
        return stack

    def test_private_active_and_helper_propagate_only_reviewed_library_and_metadata(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp).resolve();values,exe,lib=self.fixture(root)
            with self.private_model(root,values,exe,lib):
                child=launcher.child_environment();self.assertEqual(str(lib.parent),child['LD_LIBRARY_PATH']);self.assertEqual(launcher.PYTHON_ACTIVE,child[launcher.PYTHON_PROFILE_KEY])
                for key,value in values.items():self.assertEqual(value,child[key])
                os.environ.pop(launcher.PYTHON_PROFILE_KEY)
                self.assertEqual(launcher.PYTHON_ACTIVE,launcher.child_environment()[launcher.PYTHON_PROFILE_KEY]) # Complete Java helper metadata is explicit helper identity evidence.

    def test_private_missing_partial_mixed_and_downgraded_configuration_is_refused(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp).resolve();values,exe,lib=self.fixture(root)
            with self.private_model(root,values,exe,lib):
                original=dict(os.environ)
                for key in values:
                    bad=dict(original);bad.pop(key)
                    with self.subTest(missing=key),patch.dict(os.environ,bad,clear=True),self.assertRaises(launcher.HelperRefusal):launcher.child_environment()
                for marker in ('STANDARD','',launcher.PYTHON_BOOTSTRAP):
                    with patch.dict(os.environ,{launcher.PYTHON_PROFILE_KEY:marker}),self.assertRaises(launcher.HelperRefusal):launcher.child_environment()
                with patch.dict(os.environ,{'GITHUB_RUN_ID':'999','GITHUB_RUN_ATTEMPT':'1'}),self.assertRaises(launcher.HelperRefusal):launcher.child_environment()
                for key in (*launcher.HELPER_KEYS,launcher.PYTHON_PROFILE_KEY):os.environ.pop(key,None)
                with self.assertRaises(launcher.HelperRefusal):launcher.child_environment() # Interpreter remains private, even if every marker is deleted.

    def test_private_loader_search_lists_identity_changes_and_mutation_are_refused(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp).resolve();values,exe,lib=self.fixture(root)
            with self.private_model(root,values,exe,lib):
                for value in ('',str(lib.parent)+os.pathsep+'/unreviewed','/unreviewed',str(lib.parent)+'\nINJECT=canary'):
                    with self.subTest(value=value),patch.dict(os.environ,{'LD_LIBRARY_PATH':value}),self.assertRaises(launcher.HelperRefusal):launcher.child_environment()
                for key,value in [('FM_TEST_HELPER_EXECUTABLE',str(exe)+'-other'),('FM_TEST_HELPER_LIBRARY',str(lib)+'-other')]:
                    with patch.dict(os.environ,{key:value}),self.assertRaises(launcher.HelperRefusal):launcher.child_environment()
                original=lib.read_bytes();lib.write_bytes(original+b'changed')
                with self.assertRaises(launcher.HelperRefusal) as error:launcher.child_environment()
                self.assertEqual('HELPER_LIBRARY_IDENTITY',error.exception.reason);lib.write_bytes(original)
                exe.write_bytes(exe.read_bytes()+b'changed')
                with self.assertRaises(launcher.HelperRefusal) as error:launcher.child_environment()
                self.assertEqual('HELPER_EXECUTABLE_IDENTITY',error.exception.reason)


    def test_synthetic_private_runtime_proof_rejects_wrong_interpreter_prefix_version_and_maps(self):
        from contextlib import ExitStack
        from types import SimpleNamespace
        import platform
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp).resolve();values,exe,lib=self.fixture(root)
            with ExitStack() as stack:
                stack.enter_context(patch.object(launcher,'os',SimpleNamespace(name='posix')))
                for name,value in [('system','Linux'),('machine','x86_64'),('python_implementation','CPython'),('python_version','3.14.8')]:stack.enter_context(patch.object(platform,name,return_value=value))
                stack.enter_context(patch.object(launcher.sys,'executable',str(exe)))
                stack.enter_context(patch.object(launcher.sys,'prefix',str(exe.parent.parent)))
                stack.enter_context(patch.object(launcher.sys,'exec_prefix',str(exe.parent.parent)))
                # The simulated Linux mapping is independent of the host's temp path.
                values['FM_TEST_HELPER_LIBRARY'] = str(Path('/synthetic/lib/libpython3.14.so.1.0'))
                maps=stack.enter_context(patch.object(Path,'read_text',return_value='mapped '+values['FM_TEST_HELPER_LIBRARY']))
                launcher.private_python_runtime_identity(values)
                for name in ('executable','prefix','exec_prefix'):
                    with self.subTest(identity=name),patch.object(launcher.sys,name,'/synthetic-wrong-runtime'),self.assertRaises(launcher.HelperRefusal):launcher.private_python_runtime_identity(values)
                for name,value in [('system','Windows'),('machine','aarch64'),('python_implementation','Other'),('python_version','3.12.16')]:
                    with self.subTest(identity=name),patch.object(platform,name,return_value=value),self.assertRaises(launcher.HelperRefusal):launcher.private_python_runtime_identity(values)
                maps.return_value='mapped /synthetic-other/libpython3.14.so.1.0'
                with self.assertRaises(launcher.HelperRefusal):launcher.private_python_runtime_identity(values)

    def test_actual_private_interpreter_cannot_downgrade_or_start_without_identity(self):
        if not launcher.interpreter_uses_private_root(launcher.private_python_root()):
            self.skipTest('Requires actual approved native private interpreter; synthetic guards covered separately')
        current=dict(os.environ)
        for key in (*launcher.HELPER_KEYS,launcher.PYTHON_PROFILE_KEY):current.pop(key,None)
        with patch.dict(os.environ,current,clear=True),self.assertRaises(launcher.HelperRefusal):launcher.child_environment()
        env=launcher.child_environment()
        result=launcher.capture([sys.executable,'-I','-c','import platform;print(platform.python_version())'],env=env,timeout=20)
        self.assertEqual(0,result.returncode);self.assertEqual('3.14.8',result.stdout.strip())


if __name__ == "__main__":
    unittest.main()
