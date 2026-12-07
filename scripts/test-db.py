"""CI-01 disposable PostgreSQL launcher. No third-party Python dependencies."""
import argparse
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import signal
import stat
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
PURPOSE = "isolated-postgres"
IMAGE = "pgvector/pgvector:pg16"
APPROVED_IMAGES = frozenset({"pgvector/pgvector@sha256:484e838076e04939d27d3e176e91c86eea96236126023be8d3059761122e579f"})
RUN_PASSWORDS = set()
SENSITIVE = re.compile(rb"(?:eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+|"
                       rb"gh[pousr]_[A-Za-z0-9]{20,}|-----BEGIN [A-Z ]*PRIVATE KEY-----)")
LABEL = "com.familyfund.ci01."
OS_KEYS = {"PATH", "SYSTEMROOT", "WINDIR", "TEMP", "TMP", "TMPDIR", "HOME",
           "USERPROFILE", "JAVA_HOME", "GRADLE_USER_HOME", "LANG", "LC_ALL"}


class SafetyError(RuntimeError):
    pass


class RunInterrupted(BaseException):
    def __init__(self, number):
        self.number = number


@contextmanager
def termination_signals():
    previous = {}
    def interrupt(number, frame):
        # Give bounded finally cleanup a chance; repeated termination cannot interrupt it.
        for item in previous:
            signal.signal(item, signal.SIG_IGN)
        raise RunInterrupted(number)
    try:
        for number in (signal.SIGINT, signal.SIGTERM):
            previous[number] = signal.signal(number, interrupt)
        yield
    finally:
        for number, handler in previous.items():
            signal.signal(number, handler)


def capture(args, *, env, timeout, cwd=None):
    """Capture everything; stop only this invocation's process tree on error/interrupt."""
    options = {"start_new_session": True} if os.name != "nt" else {
        "creationflags": subprocess.CREATE_NEW_PROCESS_GROUP}
    process = subprocess.Popen(args, cwd=cwd or ROOT, env=env, stdout=subprocess.PIPE,
                               stderr=subprocess.PIPE, encoding="utf-8", errors="replace", **options)
    try:
        stdout, stderr = process.communicate(timeout=timeout)
        return subprocess.CompletedProcess(args, process.returncode, stdout, stderr)
    except BaseException:
        if os.name == "nt":
            # PID comes exclusively from Popen above, never input or process-name enumeration.
            try:
                subprocess.run([str(Path(os.environ.get("SYSTEMROOT", "C:/Windows")) / "System32/taskkill.exe"),
                                "/PID", str(process.pid), "/T", "/F"], capture_output=True,
                               env=child_environment(), timeout=15)
            except (OSError, subprocess.TimeoutExpired):
                process.kill()
        else:
            try:
                os.killpg(process.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
        process.communicate(timeout=15)
        raise


def safe_print(value):
    text = str(value)
    if any(password in text for password in RUN_PASSWORDS) or SENSITIVE.search(text.encode("utf-8")):
        raise SafetyError("Credential output refused")
    print(text, flush=True)


def select_image(requested=None):
    ci = any(os.environ.get(key, "").lower() == "true" for key in ("CI", "GITHUB_ACTIONS"))
    if requested is None:
        if ci:
            raise SafetyError("CI requires an explicitly approved immutable image")
        return IMAGE
    if requested not in APPROVED_IMAGES:
        raise SafetyError("Unapproved or mutable image refused")
    return requested


def child_environment():
    env = {k: v for k, v in os.environ.items() if k.upper() in OS_KEYS}
    loader = os.environ.get("LD_LIBRARY_PATH")
    if loader:
        # R2 CPython distribution has an absolute hosted-toolcache RUNPATH. Forward
        # only this verified private SDK library, never an arbitrary loader search list.
        source_root = Path(__file__).resolve().parents[1]
        expected = source_root / "build/api01b/ci-toolchains/python/lib"
        library = expected / "libpython3.14.so.1.0"
        if loader != str(expected) or any(c in loader for c in ("\r", "\n", os.pathsep)):
            raise SafetyError("Unapproved private SDK loader path")
        for part in (library, expected, *expected.parents):
            if part == source_root.parent:
                break
            if not part.exists() or part.is_symlink() or getattr(part.lstat(), "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT:
                raise SafetyError("Redirected private SDK loader")
        if not library.is_file() or library.stat().st_nlink != 1:
            raise SafetyError("Invalid private SDK library")
        identity = hashlib.sha256()
        with library.open("rb") as handle:
            while data := handle.read(1024 * 1024):
                identity.update(data)
        if identity.hexdigest() != "ce19367f84f6a9f096c0ccd2047aba8197101e5637e065471235aed8df7cbb3c":
            raise SafetyError("Private SDK library identity differs")
        env["LD_LIBRARY_PATH"] = loader
    return env


def command(args, env=None, timeout=120):
    # Captured output can contain Docker Config.Env. Never echo it on failure.
    result = capture(args, env=env or child_environment(), timeout=timeout)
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
    safe_print("CI01_CONTAINER_REMOVED " + container_id)


def emit_manifest(docker, container_id, run_id, password, destination, expected_image=None):
    container = inspect(docker, container_id)
    if expected_image is not None:
        if container["Config"].get("Image") != expected_image:
            raise SafetyError("Launched image reference does not match selected digest")
        expected_id = command([docker, "--context", "default", "image", "inspect", expected_image,
                               "--format", "{{.Id}}"])
        if container["Image"] != expected_id:
            raise SafetyError("Launched image ID does not match selected digest")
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
    if suite not in {"smoke", "migration", "integration", "openapi", "openapi-contract", "openapi-settlement-wire"}:
        raise SafetyError("Unsupported database suite")
    tasks = {"openapi": ["openApiGenerationTest"], "openapi-contract": ["openApiContractParityTest"], "openapi-settlement-wire": ["openApiSettlementWireTest"]}.get(suite, ["test", "-PciSuite=" + suite])
    result = capture([wrapper, *tasks, *(["--offline"] if suite == "openapi-settlement-wire" else []), "--no-daemon", "--console=plain"],
                     env=env, timeout=1800 if suite == "integration" else 900)
    output = result.stdout + result.stderr
    if password in output:
        raise SafetyError("Synthetic database credential detected in Gradle output; output withheld")
    safe_print(output)
    return result.returncode


def block_artifacts(suite):
    if suite not in {"migration", "smoke", "integration", "openapi", "openapi-contract", "openapi-settlement-wire"}:
        raise SafetyError("Unsupported database suite")
    path = ROOT / "build/reports/ci-runs" / (suite + "-artifact-status.json")
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps({"status": "BLOCKED"}), encoding="utf-8")
    return path


def report_directories(suite, run_id):
    directories = [ROOT / "build/test-results" / suite, ROOT / "build/reports/tests" / suite,
                   ROOT / "build/reports/jacoco" / suite]
    if suite in {"openapi", "openapi-contract"}:
        directories.append(ROOT / "build/openapi" / run_id)
    if suite == "openapi-contract":
        directories.append(ROOT / "build/api01b/fixtures" / run_id)
    if suite == "openapi-settlement-wire":
        directories.append(ROOT / "build/api01b/diagnostic-verification-r4/form/runtime" / run_id)
    return directories


def bounded_report_path(path):
    """Reject links/reparse points, including any redirected ancestor of a report."""
    root = ROOT.absolute()
    path = path.absolute()
    if not path.is_relative_to(root / "build") or not path.resolve().is_relative_to(root / "build"):
        raise SafetyError("Report path outside the bounded build directory")
    for parent in [path, *path.parents]:
        if parent == root:
            break
        if parent.exists() or parent.is_symlink():
            info = parent.lstat()
            if stat.S_ISLNK(info.st_mode) or getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT:
                raise SafetyError("Redirected report path refused")
    return path


def stable_report_bytes(report):
    report = bounded_report_path(report)
    before = report.lstat()
    if not stat.S_ISREG(before.st_mode) or before.st_nlink != 1:
        raise SafetyError("Only exclusively owned regular report files are permitted")
    data = report.read_bytes()
    after = report.lstat()
    signature = lambda s: (s.st_dev, s.st_ino, s.st_size, s.st_mtime_ns, s.st_ctime_ns, s.st_nlink)
    if signature(before) != signature(after) or not after.st_ino:
        raise SafetyError("Unstable report identity")
    return data, (after.st_dev, after.st_ino)


def audited_reports(directories, password, suite):
    """Scan all candidates, regardless of timestamp; return stable bytes and file identities."""
    audited, identities, contents = {}, set(), {}
    def walk_error(error):
        raise SafetyError("Report enumeration failed") from error
    for directory in directories:
        bounded_report_path(directory)
        if not directory.exists():
            continue
        if not directory.is_dir():
            raise SafetyError("Report root must be a directory")
        for parent, folders, files in os.walk(directory, onerror=walk_error, followlinks=False):
            for name in folders:
                bounded_report_path(Path(parent) / name)
            for name in files:
                report = bounded_report_path(Path(parent) / name)
                data, identity = stable_report_bytes(report)
                relative = report.relative_to(ROOT.absolute()).as_posix()
                if (password in relative
                        or any(password.encode(encoding) in data for encoding in ("utf-8", "utf-16-le", "utf-16-be"))
                        or (suite in {"openapi", "openapi-contract", "openapi-settlement-wire"} and SENSITIVE.search(data))):
                    raise SafetyError("Credential in reports; publication refused")
                audited[relative] = hashlib.sha256(data).hexdigest()
                identities.add(identity)
                contents[relative] = data
    return audited, identities, contents


@contextmanager
def current_report_scope(directories, password, suite, run_id):
    """Give the fixed child empty suite roots, retaining old files as private evidence.

    A suite lock excludes cooperating launchers in this worktree. Directory isolation,
    not a content change or wall-clock comparison, establishes current materialization.
    This is not a sandbox against hostile processes running as the same OS user.
    """
    receipt_root = bounded_report_path(ROOT / "build/reports/ci-runs")
    receipt_root.mkdir(parents=True, exist_ok=True)
    lock = bounded_report_path(receipt_root / (suite + ".lock"))
    token = secrets.token_hex(16)
    try:
        with lock.open("x", encoding="utf-8") as handle:
            handle.write(token)
    except FileExistsError as error:
        raise SafetyError("Another invocation owns this suite; no report reuse permitted") from error
    try:
        _, previous_ids, _ = audited_reports(directories, password, suite)
        if suite in {"openapi", "openapi-contract", "openapi-settlement-wire"} and any(directory.exists() for directory in directories[3:]):
            raise SafetyError("Private generation directory already exists")
        archive = Path(tempfile.mkdtemp(prefix="previous-" + run_id + "-" + suite + "-", dir=receipt_root))
        for index, directory in enumerate(directories[:3]):
            if directory.exists():
                bounded_report_path(directory).rename(bounded_report_path(archive / str(index)))
            if directory.exists():
                raise SafetyError("Report isolation failed")
        yield archive, previous_ids
    except BaseException:
        block_artifacts(suite)
        raise
    finally:
        if lock.read_text(encoding="utf-8") != token:
            block_artifacts(suite)
            raise SafetyError("Report invocation ownership changed")
        lock.unlink()


def run_verified(manifest_path, docker, password, suite):
    status_path = block_artifacts(suite)
    RUN_PASSWORDS.add(password)
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    validate_local_context(docker)
    validate_container(inspect(docker, manifest["containerId"]), manifest, password)
    safe_print("CI02_VERIFIED " + json.dumps(manifest, sort_keys=True))
    directories = report_directories(suite, manifest["runId"])
    with current_report_scope(directories, password, suite, manifest["runId"]) as (archive, previous_ids):
        started = time.perf_counter()
        code = run_gradle(manifest_path, docker, password, suite)
        audited, identities, contents = audited_reports(directories, password, suite)
        if identities & previous_ids:
            raise SafetyError("Previous report identity restored; current-run provenance refused")
        prefix = "build/test-results/" + suite + "/"
        files = [name for name in contents if name.startswith(prefix)
                 and "/" not in name[len(prefix):] and name.endswith(".xml")]
        try:
            results = [ET.fromstring(contents[name]) for name in files]
            if not files or any(x.tag != "testsuite" for x in results):
                raise ValueError("Missing JUnit suites")
            counts = {key: sum(int(x.get(key, "0")) for x in results) for key in ("tests", "failures", "errors")}
            if counts["tests"] <= 0 or any(int(x.get("tests", "0")) <= 0 for x in results):
                raise ValueError("No discovered test cases")
        except (ET.ParseError, ValueError):
            if code:
                return code  # Keep BLOCKED; incomplete failed children must retain their exit code.
            raise SafetyError("Required database suite produced no valid current test results") from None
        if audited_reports(directories, password, suite) != (audited, identities, contents):
            raise SafetyError("Reports changed during receipt creation")
        summary = dict(manifest, suite=suite, exitCode=code,
                       elapsedSeconds=round(time.perf_counter() - started, 3), **counts,
                       artifactCredentialCheck="PASS", provenance="isolated-current-invocation",
                       previousReports=archive.relative_to(ROOT).as_posix())
        evidence = ROOT / "build/reports/ci-runs" / ("run-" + manifest["runId"] + "-" + suite + ".json")
        evidence.write_text(json.dumps(summary, sort_keys=True), encoding="utf-8")
        status_path.write_text(json.dumps({"status": "PASS", "runId": manifest["runId"], "files": audited,
                                          "provenance": summary["provenance"]}), encoding="utf-8")
        safe_print("CI02_RESULT " + json.dumps(summary, sort_keys=True))
        return code


def prepare_artifacts(group):
    """Export only allowlisted reports; raw application output stays local."""
    groups = {"quality": ["unit"], "schema": ["migration", "smoke"],
              "regression": ["integration"], "contract": []}
    if group not in groups:
        raise SafetyError("Unknown artifact group")
    destination = ROOT / "build/ci-artifacts" / group
    if destination.exists():
        raise SafetyError("Artifact destination already exists; use a fresh job workspace")
    exports = {}
    for suite in groups[group]:
        verified_bytes = {}
        if suite != "unit":
            status = json.loads((ROOT / "build/reports/ci-runs" / (suite + "-artifact-status.json")).read_text(encoding="utf-8"))
            if status.get("status") != "PASS":
                raise SafetyError("Database artifact audit incomplete; publication refused")
            # A removed, redirected or changed audited file invalidates the receipt too.
            for relative, expected in status.get("files", {}).items():
                source = bounded_report_path(ROOT / relative)
                if not source.is_file():
                    raise SafetyError("Audited report missing or changed; publication refused")
                data, _ = stable_report_bytes(source)
                if hashlib.sha256(data).hexdigest() != expected:
                    raise SafetyError("Audited report missing or changed; publication refused")
                verified_bytes[source] = data
            sources = list((ROOT / "build/test-results" / suite).glob("*.xml"))
            coverage = ROOT / "build/reports/jacoco" / suite / "coverage.xml"
            if coverage.is_file():
                sources.append(coverage)
            for source in sources:
                if source not in verified_bytes:
                    raise SafetyError("Unaudited or changed database artifact; publication refused")
        for report in (ROOT / "build/test-results" / suite).glob("*.xml"):
            # Export the exact checked bytes, never reopen a database report after its hash check.
            tree = ET.ElementTree(ET.fromstring(verified_bytes[report])) if suite != "unit" else ET.parse(report)
            # Test stdout, exception messages and stacks may contain fixture PII or credentials.
            # Keep outcome/type evidence, never those arbitrary application strings.
            for parent in tree.iter():
                for child in list(parent):
                    if child.tag in {"system-out", "system-err", "properties"}:
                        parent.remove(child)
                    elif child.tag in {"failure", "error", "skipped"}:
                        child.attrib.pop("message", None)
                        child.text = None
            exports[Path("tests") / suite / report.name] = ET.tostring(tree.getroot(), encoding="utf-8")
        coverage = ROOT / "build/reports/jacoco" / suite / "coverage.xml"
        if coverage.is_file():
            exports[Path("coverage") / suite / "coverage.xml"] = verified_bytes[coverage] if suite != "unit" else coverage.read_bytes()
    extra = {"quality": ["build/reports/ci-inventory/inventory.json"],
             "contract": ["build/reports/openapi/validation.json"],
             "schema": [], "regression": []}[group]
    for path in extra:
        source = ROOT / path
        if source.is_file():
            exports[Path(source.name)] = source.read_bytes()
    password = os.environ.get("FM_TEST_PASSWORD", "").encode()
    # Refuse token-shaped content even if GitHub would mask it. Never echo a match.
    for content in exports.values():
        if (password and password in content) or SENSITIVE.search(content):
            raise SafetyError("Artifact credential audit failed; publication refused")
    if not exports:
        raise SafetyError("No allowlisted reports available")
    for path, content in exports.items():
        target = destination / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(content)
    print("CI02_ARTIFACT_AUDIT PASS files=" + str(len(exports)), flush=True)


def run_local(suite, image=None):
    block_artifacts(suite)
    selected = select_image(image)
    docker = shutil.which("docker")
    if not docker:
        raise SafetyError("Docker CLI unavailable; no database fallback is allowed")
    docker = str(Path(docker).resolve())
    validate_local_context(docker)
    command([docker, "--context", "default", "compose", "version"])
    if suite == "openapi-settlement-wire":
        if image not in APPROVED_IMAGES:
            raise SafetyError("Wire action requires approved local immutable image; no download fallback")
    else:
        command([docker, "--context", "default", "pull", selected], timeout=300)
    digests = json.loads(command([docker, "--context", "default", "image", "inspect", selected,
                                 "--format", "{{json .RepoDigests}}"]))
    pinned = next((d for d in digests if re.fullmatch(r"pgvector/pgvector@sha256:[0-9a-f]{64}", d)), None)
    if not pinned:
        raise SafetyError("Verified repository digest unavailable")
    if image is not None and selected not in digests:
        raise SafetyError("Actual repository digest does not match approved selection")
    if image is not None:
        pinned = selected
    run_id = secrets.token_hex(8)
    project = "fmtest-" + run_id
    if command([docker, "--context", "default", "ps", "--all", "--filter",
                "label=com.docker.compose.project=" + project, "--format", "{{.ID}}"]):
        raise SafetyError("Refusing to reuse an existing test project")
    if command([docker, "--context", "default", "network", "ls", "--filter",
                "label=com.docker.compose.project=" + project, "--format", "{{.ID}}"]):
        raise SafetyError("Refusing to reuse an existing test network")
    password = secrets.token_hex(32)
    RUN_PASSWORDS.add(password)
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
            command(compose + ["up", *(["--pull", "never"] if suite == "openapi-settlement-wire" else []), "-d", "--wait", "--wait-timeout", "90"], env=env)
            container_id = command(compose + ["ps", "-q", "postgres"], env=env)
            manifest_path = temp / "run.json"
            manifest = emit_manifest(docker, container_id, run_id, password, manifest_path, expected_image=pinned)
            safe_print("CI01_VERIFIED " + json.dumps(manifest, sort_keys=True))
            return run_verified(manifest_path, docker, password, suite)
        finally:
            # Also recover a container created by an unsuccessful health wait.
            if not container_id:
                container_id = command(compose + ["ps", "--all", "-q", "postgres"], env=env)
            if container_id:
                cleanup(docker, container_id, run_id)
            # Remove only this run's unoccupied Compose network after checking its labels.
            network_name = project + "_default"
            result = capture([docker, "--context", "default", "network", "inspect", network_name],
                             env=child_environment(), timeout=30)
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
                safe_print("CI01_NETWORK_REMOVED " + network["Id"])
            elif command([docker, "--context", "default", "network", "ls", "--filter",
                          "label=com.docker.compose.project=" + project, "--format", "{{.ID}}"]):
                raise SafetyError("Network absence could not be confirmed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    subs = parser.add_subparsers(dest="action", required=True)
    artifacts = subs.add_parser("prepare-artifacts", help="Export credential-audited reports without raw test output")
    artifacts.add_argument("--group", choices=["quality", "schema", "regression", "contract"], required=True)
    run = subs.add_parser("run")
    run.add_argument("--suite", choices=["smoke", "migration", "integration"], required=True)
    run.add_argument("--image", help="Explicit approved immutable image; mandatory in CI")
    generation = subs.add_parser("generate-openapi", help="API-01A: fixed private generation task only")
    generation.add_argument("--image", help="Explicit approved immutable image; mandatory in CI")
    contract = subs.add_parser("verify-openapi-contract", help="API-01B: fixed guarded contract fixture task only")
    contract.add_argument("--image", help="Explicit approved immutable image; mandatory in CI")
    wire = subs.add_parser("verify-openapi-settlement-wire", help="API-01B R4: fixed guarded loopback HTTP fixture only")
    wire.add_argument("--image", required=True, help="Approved immutable image already present locally; no pulls")
    service_run = subs.add_parser("run-verified", help="Run a tagged DB suite against a verified disposable job service")
    service_run.add_argument("--suite", choices=["smoke", "migration", "integration"], required=True)
    service_run.add_argument("--manifest", type=Path, required=True)
    verify = subs.add_parser("verify-service", help="CI-02: verify a labeled disposable Actions service")
    verify.add_argument("--container-id", required=True)
    verify.add_argument("--run-id", required=True)
    verify.add_argument("--manifest", type=Path, required=True)
    check = subs.add_parser("check", help="Revalidate an existing manifest without connecting to PostgreSQL")
    check.add_argument("--manifest", type=Path, required=True)
    args = parser.parse_args()
    try:
        if args.action == "prepare-artifacts":
            prepare_artifacts(args.group)
            return 0
        if args.action in {"run", "generate-openapi", "verify-openapi-contract", "verify-openapi-settlement-wire"}:
            with termination_signals():
                suite = {"generate-openapi": "openapi", "verify-openapi-contract": "openapi-contract", "verify-openapi-settlement-wire": "openapi-settlement-wire"}.get(args.action)
                return run_local(suite or args.suite, args.image)
        docker = os.environ.get("FM_TEST_DOCKER") or shutil.which("docker")
        if not docker:
            raise SafetyError("Docker CLI unavailable")
        validate_local_context(docker)
        password = os.environ.get("FM_TEST_PASSWORD", "")
        if not re.fullmatch(r"[0-9a-f]{64}", password):
            raise SafetyError("Synthetic per-run password required")
        if args.action == "run-verified":
            return run_verified(args.manifest, docker, password, args.suite)
        if args.action == "check":
            manifest = json.loads(args.manifest.read_text(encoding="utf-8"))
            validate_container(inspect(docker, manifest["containerId"]), manifest, password)
        else:
            emit_manifest(docker, args.container_id, args.run_id, password, args.manifest)
        print("Disposable service verified; manifest contains no password")
        return 0
    except (RunInterrupted, KeyboardInterrupt) as error:
        print("CI-01 interrupted; owned-resource cleanup attempted; verify lifecycle evidence", file=sys.stderr)
        return 128 + (error.number if isinstance(error, RunInterrupted) else signal.SIGINT)
    except Exception:
        # Exception text/tracebacks may contain subprocess output, Config.Env or a credential.
        print("CI-01 failed closed: unsafe/unavailable test run; exception details withheld", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
