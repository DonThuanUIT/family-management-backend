"""CI-01 disposable PostgreSQL launcher. No third-party Python dependencies."""
import argparse
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
PURPOSE = "isolated-postgres"
IMAGE = "pgvector/pgvector:pg16"
LABEL = "com.familyfund.ci01."
OS_KEYS = {"PATH", "SYSTEMROOT", "WINDIR", "TEMP", "TMP", "TMPDIR", "HOME",
           "USERPROFILE", "JAVA_HOME", "GRADLE_USER_HOME", "LANG", "LC_ALL"}


class SafetyError(RuntimeError):
    pass


def child_environment():
    return {k: v for k, v in os.environ.items() if k.upper() in OS_KEYS}


def command(args, env=None, timeout=120):
    # Captured output can contain Docker Config.Env. Never echo it on failure.
    result = subprocess.run(args, cwd=ROOT, env=env or child_environment(),
                            text=True, capture_output=True, timeout=timeout)
    if result.returncode:
        raise SafetyError("Command failed: " + Path(args[0]).name + " " + args[1])
    return result.stdout.strip()


def validate_local_context(docker):
    endpoint = json.loads(command([docker, "context", "inspect", "--format",
                                   "{{json .Endpoints.docker.Host}}", "default"]))
    if not endpoint.startswith(("npipe://", "unix://")):
        raise SafetyError("A local Docker socket is required")
    command([docker, "--context", "default", "version", "--format", "{{.Server.Version}}"])
    if command([docker, "--context", "default", "info", "--format", "{{.OSType}}"]) != "linux":
        raise SafetyError("Linux containers are required")


def validate_container(container, manifest, password):
    config, host, state = container["Config"], container["HostConfig"], container["State"]
    labels = config.get("Labels") or {}
    if not re.fullmatch(r"pgvector/pgvector(?::pg16)?@sha256:[0-9a-f]{64}", config.get("Image", "")):
        raise SafetyError("Pinned approved PostgreSQL image required")
    if labels.get(LABEL + "purpose") != PURPOSE or labels.get(LABEL + "run") != manifest["runId"]:
        raise SafetyError("Container ownership mismatch")
    if container["Id"] != manifest["containerId"] or container["Image"] != manifest["imageId"]:
        raise SafetyError("Container/image identity mismatch")
    if not re.fullmatch(r"sha256:[0-9a-f]{64}", manifest["imageId"]):
        raise SafetyError("Immutable image identity required")
    if not state.get("Running") or state.get("Health", {}).get("Status") != "healthy":
        raise SafetyError("PostgreSQL is not healthy")
    if host.get("Binds") or host.get("Privileged") or host.get("NetworkMode") == "host":
        raise SafetyError("Unsafe container configuration")
    mounts = container.get("Mounts", [])
    if any(m.get("Type") != "tmpfs" for m in mounts):
        raise SafetyError("Only ephemeral tmpfs mounts are permitted")
    if "/var/lib/postgresql/data" not in (host.get("Tmpfs") or {}):
        raise SafetyError("PostgreSQL data must use tmpfs")
    bindings = container["NetworkSettings"]["Ports"].get("5432/tcp") or []
    if bindings != [{"HostIp": "127.0.0.1", "HostPort": str(manifest["port"])}]:
        raise SafetyError("Endpoint does not match the container binding")
    if manifest["host"] != "127.0.0.1":
        raise SafetyError("Only the verified loopback endpoint is permitted")
    env = dict(entry.split("=", 1) for entry in config.get("Env", []) if "=" in entry)
    expected = {"POSTGRES_DB": manifest["database"], "POSTGRES_USER": manifest["username"],
                "POSTGRES_PASSWORD": password}
    if any(env.get(k) != v for k, v in expected.items()):
        raise SafetyError("Test database identity mismatch")
    if not re.fullmatch(r"fmtest_[a-z0-9_]{8,40}", manifest["database"]) or manifest["username"] != "fmtest":
        raise SafetyError("Dedicated synthetic database identity required")
    if not re.fullmatch(r"[a-z0-9][a-z0-9_-]{7,47}", manifest["runId"]):
        raise SafetyError("Invalid test run identity")


def inspect(docker, container_id):
    if not re.fullmatch(r"[0-9a-f]{64}", container_id):
        raise SafetyError("Invalid container ID")
    return json.loads(command([docker, "--context", "default", "inspect", container_id]))[0]


def cleanup(docker, container_id, run_id):
    container = inspect(docker, container_id)
    labels = container["Config"].get("Labels") or {}
    if labels.get(LABEL + "purpose") != PURPOSE or labels.get(LABEL + "run") != run_id:
        raise SafetyError("Cleanup refused: resource belongs to another run")
    if any(m.get("Type") != "tmpfs" for m in container.get("Mounts", [])):
        raise SafetyError("Cleanup refused: unexpected persistent mounts")
    command([docker, "--context", "default", "rm", "--force", container_id])
    if command([docker, "--context", "default", "ps", "--all", "--filter", "id=" + container_id,
                "--format", "{{.ID}}"]):
        raise SafetyError("Container cleanup could not be confirmed")
    print("CI01_CONTAINER_REMOVED " + container_id, flush=True)


def emit_manifest(docker, container_id, run_id, password, destination):
    container = inspect(docker, container_id)
    bindings = container["NetworkSettings"]["Ports"].get("5432/tcp") or []
    if len(bindings) != 1:
        raise SafetyError("Exactly one loopback binding is required")
    config_env = dict(x.split("=", 1) for x in container["Config"]["Env"] if "=" in x)
    manifest = {"version": 1, "runId": run_id, "containerId": container_id,
                "imageId": container["Image"], "host": "127.0.0.1",
                "port": int(bindings[0]["HostPort"]), "database": config_env.get("POSTGRES_DB"),
                "username": config_env.get("POSTGRES_USER")}
    validate_container(container, manifest, password)
    destination.write_text(json.dumps(manifest), encoding="utf-8")
    return manifest


def run_gradle(manifest_path, docker, password, suite):
    env = child_environment()
    env.update(FM_TEST_MANIFEST=str(manifest_path), FM_TEST_PASSWORD=password, FM_TEST_DOCKER=docker)
    wrapper = str(ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew"))
    names = {"smoke": "com.familyfund.testsupport.IsolatedDatabaseSmokeTest",
             "migration": "com.familyfund.DatabaseMigrationTest"}
    result = subprocess.run([wrapper, "test", "--tests", names[suite], "--no-daemon",
                             "--console=plain"], cwd=ROOT, env=env, timeout=900,
                            capture_output=True, encoding="utf-8", errors="replace")
    output = result.stdout + result.stderr
    if password in output:
        raise SafetyError("Synthetic database credential detected in Gradle output; output withheld")
    print(output, end="", flush=True)
    return result.returncode


def run_local(suite):
    docker = shutil.which("docker")
    if not docker:
        raise SafetyError("Docker CLI unavailable; no database fallback is allowed")
    docker = str(Path(docker).resolve())
    validate_local_context(docker)
    command([docker, "--context", "default", "compose", "version"])
    command([docker, "--context", "default", "pull", IMAGE], timeout=300)
    digests = json.loads(command([docker, "--context", "default", "image", "inspect", IMAGE,
                                 "--format", "{{json .RepoDigests}}"]))
    pinned = next((d for d in digests if re.fullmatch(r"pgvector/pgvector@sha256:[0-9a-f]{64}", d)), None)
    if not pinned:
        raise SafetyError("Verified repository digest unavailable")
    run_id = secrets.token_hex(8)
    project = "fmtest-" + run_id
    if command([docker, "--context", "default", "ps", "--all", "--filter",
                "label=com.docker.compose.project=" + project, "--format", "{{.ID}}"]):
        raise SafetyError("Refusing to reuse an existing test project")
    if command([docker, "--context", "default", "network", "ls", "--filter",
                "label=com.docker.compose.project=" + project, "--format", "{{.ID}}"]):
        raise SafetyError("Refusing to reuse an existing test network")
    password = secrets.token_hex(32)
    container_id = None
    with tempfile.TemporaryDirectory(prefix="fm-ci01-") as temporary:
        temp = Path(temporary)
        # Compose must never auto-load the repository's .env.
        envfile = temp / "compose.env"
        envfile.write_text("", encoding="utf-8")
        env = child_environment()
        env.update(FM_TEST_IMAGE=pinned, FM_TEST_DATABASE="fmtest_" + run_id,
                   FM_TEST_USER="fmtest", FM_TEST_PASSWORD=password, FM_TEST_RUN=run_id)
        compose = [docker, "--context", "default", "compose", "--env-file", str(envfile),
                   "--project-directory", str(temp), "-f", str(ROOT / "compose.test.yml"), "-p", project]
        try:
            command(compose + ["up", "-d", "--wait", "--wait-timeout", "90"], env=env)
            container_id = command(compose + ["ps", "-q", "postgres"], env=env)
            manifest_path = temp / "run.json"
            manifest = emit_manifest(docker, container_id, run_id, password, manifest_path)
            print("CI01_VERIFIED " + json.dumps(manifest, sort_keys=True), flush=True)
            started = time.time()
            code = run_gradle(manifest_path, docker, password, suite)
            results = [ET.parse(p).getroot() for p in (ROOT / "build/test-results/test").glob("*.xml")
                       if p.stat().st_mtime >= started]
            for report in (ROOT / "build/test-results/test").glob("*.xml"):
                if report.stat().st_mtime >= started and password in report.read_text(encoding="utf-8"):
                    raise SafetyError("Synthetic database credential detected in a test report; do not publish artifacts")
            summary = dict(manifest, suite=suite, exitCode=code, elapsedSeconds=round(time.time() - started, 3),
                           tests=sum(int(x.get("tests", "0")) for x in results),
                           failures=sum(int(x.get("failures", "0")) for x in results),
                           errors=sum(int(x.get("errors", "0")) for x in results),
                           artifactCredentialCheck="PASS")
            evidence = ROOT / "build/ci01" / ("run-" + run_id + ".json")
            evidence.parent.mkdir(parents=True, exist_ok=True)
            evidence.write_text(json.dumps(summary, sort_keys=True), encoding="utf-8")
            print("CI01_RESULT " + json.dumps(summary, sort_keys=True), flush=True)
            return code
        finally:
            # Also recover a container created by an unsuccessful health wait.
            if not container_id:
                container_id = command(compose + ["ps", "--all", "-q", "postgres"], env=env)
            if container_id:
                cleanup(docker, container_id, run_id)
            # Remove only this run's unoccupied Compose network after checking its labels.
            network_name = project + "_default"
            result = subprocess.run([docker, "--context", "default", "network", "inspect", network_name],
                                    env=child_environment(), text=True, capture_output=True, timeout=30)
            if result.returncode == 0:
                network = json.loads(result.stdout)[0]
                labels = network.get("Labels") or {}
                if (labels.get("com.docker.compose.project") != project
                        or labels.get(LABEL + "purpose") != PURPOSE
                        or labels.get(LABEL + "run") != run_id or network.get("Containers")):
                    raise SafetyError("Network cleanup refused")
                command([docker, "--context", "default", "network", "rm", network["Id"]])
                if command([docker, "--context", "default", "network", "ls", "--filter",
                            "id=" + network["Id"], "--format", "{{.ID}}"]):
                    raise SafetyError("Network cleanup could not be confirmed")
                print("CI01_NETWORK_REMOVED " + network["Id"], flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    subs = parser.add_subparsers(dest="action", required=True)
    run = subs.add_parser("run")
    run.add_argument("--suite", choices=["smoke", "migration"], required=True)
    verify = subs.add_parser("verify-service", help="CI-02: verify a labeled disposable Actions service")
    verify.add_argument("--container-id", required=True)
    verify.add_argument("--run-id", required=True)
    verify.add_argument("--manifest", type=Path, required=True)
    check = subs.add_parser("check", help="Revalidate an existing manifest without connecting to PostgreSQL")
    check.add_argument("--manifest", type=Path, required=True)
    args = parser.parse_args()
    try:
        if args.action == "run":
            return run_local(args.suite)
        docker = os.environ.get("FM_TEST_DOCKER") or shutil.which("docker")
        if not docker:
            raise SafetyError("Docker CLI unavailable")
        validate_local_context(docker)
        password = os.environ.get("FM_TEST_PASSWORD", "")
        if not re.fullmatch(r"[0-9a-f]{64}", password):
            raise SafetyError("Synthetic per-run password required")
        if args.action == "check":
            manifest = json.loads(args.manifest.read_text(encoding="utf-8"))
            validate_container(inspect(docker, manifest["containerId"]), manifest, password)
        else:
            emit_manifest(docker, args.container_id, args.run_id, password, args.manifest)
        print("Disposable service verified; manifest contains no password")
        return 0
    except SafetyError as error:
        print("CI-01 failed closed: " + str(error), file=sys.stderr)
        return 2
    except (OSError, subprocess.TimeoutExpired, ValueError, KeyError, StopIteration):
        print("CI-01 failed closed: invalid/unavailable disposable test environment", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
