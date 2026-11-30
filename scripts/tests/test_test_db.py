import copy
import importlib.util
import json
import os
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

    def test_ambient_secrets_and_service_flags_are_not_inherited(self):
        with patch.dict(os.environ, {"DB_PASSWORD": "synthetic-canary", "SUPABASE_LIVE_TEST": "true",
                                     "SPRING_APPLICATION_JSON": "{}", "JAVA_TOOL_OPTIONS": "unsafe"}):
            child = launcher.child_environment()
        self.assertFalse({"DB_PASSWORD", "SUPABASE_LIVE_TEST", "SPRING_APPLICATION_JSON", "JAVA_TOOL_OPTIONS"} & child.keys())

    def test_missing_docker_never_falls_back_to_shared_database(self):
        with patch.object(launcher.shutil, "which", return_value=None), patch.object(launcher, "run_gradle") as gradle:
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
        result = launcher.subprocess.CompletedProcess([], 0, stdout="unexpected " + self.password, stderr="")
        with patch.object(launcher.subprocess, "run", return_value=result), patch("builtins.print") as output:
            with self.assertRaises(launcher.SafetyError):
                launcher.run_gradle(Path("synthetic.json"), "docker", self.password, "smoke")
            output.assert_not_called()


if __name__ == "__main__":
    unittest.main()
