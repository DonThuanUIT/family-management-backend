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
if os.name == "nt":
    # Docker CLI locates the system Compose plugin under %ProgramFiles%\Docker.
    OS_KEYS.add("PROGRAMFILES")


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


HELPER_KEYS={"FM_TEST_HELPER_MODE","FM_TEST_HELPER_ROOT","FM_TEST_HELPER_EXECUTABLE","FM_TEST_HELPER_LIBRARY","FM_TEST_HELPER_INVOCATION"}
HELPER_EXE_SHA="a5230d8adbd26c2185d77fb003597c4ee9c44c2369fc179122ff7c3a3a58ae59"
HELPER_LIB_SHA="ce19367f84f6a9f096c0ccd2047aba8197101e5637e065471235aed8df7cbb3c"
POLICY_REASONS={"UNKNOWN_INTERNAL","MANIFEST_ENVIRONMENT","MANIFEST_SIZE","MANIFEST_PARSE","MANIFEST_SCHEMA","MANIFEST_IDENTITY","ACTIVE_PROFILE","DATASOURCE_EFFECTIVE","ALTERNATE_DATASOURCE","HIKARI_FLYWAY_OVERRIDE","DATASOURCE_COUNT","DATASOURCE_FACTORY","FLYWAY_FACTORY","CONNECTION_DETAILS_FACTORY","FLYWAY_CUSTOMIZER","HELPER_CONFIGURATION","HELPER_REDIRECTED","HELPER_EXECUTABLE_IDENTITY","HELPER_LIBRARY_IDENTITY","PYTHON_EXECUTABLE_RESOLUTION","PYTHON_STARTUP","PYTHON_NATIVE_LOADER","PYTHON_RUNTIME_IDENTITY","HELPER_LOADER_CONFIG","HELPER_TIMEOUT","HELPER_INTERRUPTED","HELPER_NONZERO","HELPER_OUTPUT","DOCKER_INSPECTION_REFUSED","WIRE_FACTORY_BIND","WIRE_CONNECTOR_BIND"}


class HelperRefusal(SafetyError):
    def __init__(self,reason):self.reason=reason;super().__init__(reason)


def helper_configuration(values=None,workspace=None,exe_sha=HELPER_EXE_SHA,lib_sha=HELPER_LIB_SHA):
    values=os.environ if values is None else values
    if not HELPER_KEYS&set(values):return {}
    if not HELPER_KEYS<=set(values) or values["FM_TEST_HELPER_MODE"]!="PINNED_PRIVATE_V1" or not re.fullmatch(r"[1-9][0-9]{0,19}-[1-9][0-9]{0,5}",values["FM_TEST_HELPER_INVOCATION"]):raise HelperRefusal("HELPER_CONFIGURATION")
    workspace=Path(__file__).resolve().parents[1] if workspace is None else workspace
    root=workspace/"build/api01b/ci-toolchains/python"
    if values["FM_TEST_HELPER_ROOT"]!=str(root) or values["FM_TEST_HELPER_EXECUTABLE"]!=str(root/"bin/python3.14") or values["FM_TEST_HELPER_LIBRARY"]!=str(root/"lib/libpython3.14.so.1.0"):raise HelperRefusal("HELPER_CONFIGURATION")
    for file,want,reason in ((root/"bin/python3.14",exe_sha,"HELPER_EXECUTABLE_IDENTITY"),(root/"lib/libpython3.14.so.1.0",lib_sha,"HELPER_LIBRARY_IDENTITY")):
        try:
            for part in (file,*file.parents):
                if part==workspace.parent:break
                if not part.exists() or part.is_symlink() or getattr(part.lstat(),"st_file_attributes",0)&stat.FILE_ATTRIBUTE_REPARSE_POINT:raise HelperRefusal("HELPER_REDIRECTED")
            if not file.is_file() or file.stat().st_nlink!=1 or file.resolve()!=file:raise HelperRefusal("HELPER_REDIRECTED")
            h=hashlib.sha256()
            with file.open('rb') as f:
                while data:=f.read(1024*1024):h.update(data)
            if h.hexdigest()!=want:raise HelperRefusal(reason)
        except HelperRefusal:raise
        except OSError:raise HelperRefusal("HELPER_REDIRECTED") from None
    return {key:values[key] for key in HELPER_KEYS}


def helper_runtime_probe():
    import platform
    config=helper_configuration()
    if not config:raise HelperRefusal("HELPER_CONFIGURATION")
    root=Path(config["FM_TEST_HELPER_ROOT"]);library=Path(config["FM_TEST_HELPER_LIBRARY"])
    if os.environ.get("LD_LIBRARY_PATH")!=str(library.parent):raise HelperRefusal("HELPER_LOADER_CONFIG")
    if Path(sys.executable).resolve()!=Path(config["FM_TEST_HELPER_EXECUTABLE"]) or platform.python_version()!="3.14.8" or platform.python_implementation()!="CPython" or platform.machine()!="x86_64" or Path(sys.prefix).resolve()!=root:raise HelperRefusal("PYTHON_RUNTIME_IDENTITY")
    try:maps={line.split()[-1] for line in Path('/proc/self/maps').read_text().splitlines() if 'libpython3.14' in line}
    except OSError:raise HelperRefusal("PYTHON_RUNTIME_IDENTITY") from None
    if maps!={str(library)}:raise HelperRefusal("PYTHON_RUNTIME_IDENTITY")
    docker=shutil.which('docker')
    if not docker:raise HelperRefusal("DOCKER_INSPECTION_REFUSED")
    try:validate_local_context(docker)
    except Exception:raise HelperRefusal("DOCKER_INSPECTION_REFUSED") from None
    safe_print(json.dumps({"status":"PASS","version":"3.14.8","executableSha256":HELPER_EXE_SHA,"librarySha256":HELPER_LIB_SHA,"invocation":config['FM_TEST_HELPER_INVOCATION'],"dockerPolicy":"PASS"},sort_keys=True,separators=(',',':')))
    return 0


PYTHON_PROFILE_KEY = "API01B_PYTHON_PROFILE"
PYTHON_BOOTSTRAP = "BOOTSTRAP_V1"
PYTHON_ACTIVE = "ACTIVE_PRIVATE_V1"


def private_python_root():
    return Path(__file__).resolve().parents[1] / "build/api01b/ci-toolchains/python"


def interpreter_uses_private_root(root):
    # Check both spelling and resolution; deleting a mode marker cannot downgrade
    # an already active private interpreter, including its reviewed python alias.
    for value in (sys.executable, sys.prefix, sys.exec_prefix):
        path = Path(value)
        if path.absolute().is_relative_to(root) or path.resolve().is_relative_to(root):
            return True
    return False


def private_python_runtime_identity(config):
    import platform
    root = Path(config["FM_TEST_HELPER_ROOT"])
    executable = Path(config["FM_TEST_HELPER_EXECUTABLE"])
    library = Path(config["FM_TEST_HELPER_LIBRARY"])
    if (os.name != "posix" or platform.system() != "Linux"
            or platform.machine() != "x86_64" or platform.python_implementation() != "CPython"
            or platform.python_version() != "3.14.8"
            or Path(sys.executable).resolve() != executable
            or sys.prefix != str(root) or sys.exec_prefix != str(root)):
        raise HelperRefusal("PYTHON_RUNTIME_IDENTITY")
    try:
        libraries = {line.split()[-1] for line in Path("/proc/self/maps").read_text().splitlines()
                     if "libpython3.14" in line}
    except OSError:
        raise HelperRefusal("PYTHON_RUNTIME_IDENTITY") from None
    if libraries != {str(library)}:
        raise HelperRefusal("PYTHON_RUNTIME_IDENTITY")


def python_environment_profile():
    """Shared standard/bootstrap/active/helper boundary; never selects by ambient LD alone."""
    root = private_python_root()
    marker = os.environ.get(PYTHON_PROFILE_KEY)
    loader = os.environ.get("LD_LIBRARY_PATH", "")
    private_interpreter = interpreter_uses_private_root(root)
    helper_present = bool(HELPER_KEYS & set(os.environ))
    # Private-looking loader configuration is downgrade evidence, not permission
    # to forward it. Unrelated standard loader settings are dropped below.
    private_loader = str(root) in loader
    if marker not in {None, PYTHON_BOOTSTRAP, PYTHON_ACTIVE}:
        raise HelperRefusal("HELPER_CONFIGURATION")
    if marker == PYTHON_BOOTSTRAP:
        if private_interpreter or helper_present or private_loader:
            raise HelperRefusal("HELPER_CONFIGURATION")
        try:
            policy = json.loads((Path(__file__).resolve().parents[1] / "ci/api01b-inputs.json").read_text(encoding="utf-8"))
            qualification = policy["qualification"]
            expected = {"GITHUB_ACTIONS":"true", "RUNNER_ENVIRONMENT":"github-hosted", "GITHUB_EVENT_NAME":"push",
                        "GITHUB_REPOSITORY":qualification["repository"], "GITHUB_REF":qualification["ref"]}
            if any(os.environ.get(k) != v for k,v in expected.items()):
                raise HelperRefusal("HELPER_CONFIGURATION")
            for key in ("GITHUB_SHA", "API01B_SOURCE_COMMIT", "API01B_SOURCE_TREE"):
                if not re.fullmatch(r"[a-f0-9]{40}", os.environ.get(key,"")):
                    raise HelperRefusal("HELPER_CONFIGURATION")
            for key in ("API01B_SOURCE", "API01B_POLICY"):
                if not re.fullmatch(r"[a-f0-9]{64}", os.environ.get(key,"")):
                    raise HelperRefusal("HELPER_CONFIGURATION")
        except (OSError, ValueError, KeyError):
            raise HelperRefusal("HELPER_CONFIGURATION") from None
        return PYTHON_BOOTSTRAP, {}
    if marker == PYTHON_ACTIVE or helper_present:
        if loader != str(root / "lib") or any(c in loader for c in ("\r", "\n", os.pathsep)):
            raise HelperRefusal("HELPER_LOADER_CONFIG")
        values = dict(os.environ)
        if not helper_present:
            invocation = os.environ.get("GITHUB_RUN_ID", "") + "-" + os.environ.get("GITHUB_RUN_ATTEMPT", "")
            values.update(FM_TEST_HELPER_MODE="PINNED_PRIVATE_V1", FM_TEST_HELPER_ROOT=str(root),
                          FM_TEST_HELPER_EXECUTABLE=str(root/"bin/python3.14"),
                          FM_TEST_HELPER_LIBRARY=str(root/"lib/libpython3.14.so.1.0"), FM_TEST_HELPER_INVOCATION=invocation)
        config = helper_configuration(values, exe_sha=HELPER_EXE_SHA, lib_sha=HELPER_LIB_SHA)
        if os.environ.get("GITHUB_RUN_ID") and config["FM_TEST_HELPER_INVOCATION"] != os.environ["GITHUB_RUN_ID"] + "-" + os.environ.get("GITHUB_RUN_ATTEMPT", ""):
            raise HelperRefusal("HELPER_CONFIGURATION")
        private_python_runtime_identity(config)
        return PYTHON_ACTIVE, config
    if private_interpreter or private_loader:
        raise HelperRefusal("HELPER_CONFIGURATION")
    return "STANDARD", {}


def child_environment():
    env = {k: v for k, v in os.environ.items() if k.upper() in OS_KEYS}
    profile, config = python_environment_profile()
    if profile != "STANDARD":
        env[PYTHON_PROFILE_KEY] = profile
    if profile == PYTHON_ACTIVE:
        env["LD_LIBRARY_PATH"] = str(private_python_root() / "lib")
        env.update(config)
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
    result = form_call("run_gradle","CHILD_EXECUTION",lambda:capture([wrapper, *tasks, *(["--offline"] if suite == "openapi-settlement-wire" else []), "--no-daemon", "--console=plain"],
                     env=env, timeout=1800 if suite == "integration" else 900))
    form_note(gradleExit=result.returncode,timeout="NONE")
    output = result.stdout + result.stderr
    if password in output:
        form_note(state="FAIL",function="run_gradle",guard="STDOUT_CREDENTIAL_AUDIT")
        raise SafetyError("Synthetic database credential detected in Gradle output; output withheld")
    form_call("run_gradle","STDOUT_CREDENTIAL_AUDIT",lambda:safe_print(output))
    if FORM_TRACE is not None and result.returncode:
        identifiers=list(FORM_TRACE["assertionIds"])
        for marker,category in (("available for offline mode","GRADLE_OFFLINE_CACHE_MISS"),("No tests found for given includes","GRADLE_TEST_SELECTION"),("No matching tests found","GRADLE_TEST_SELECTION"),("Execution failed for task","GRADLE_TASK_FAILURE"),("Gradle Test Executor","JVM_PROCESS_FAILURE"),("Compilation failed","JAVA_COMPILE_FAILURE")):
            if marker in output and category not in identifiers:identifiers.append(category)
        form_note(state="FAIL",function="run_gradle",guard="CHILD_NONZERO",assertionIds=identifiers[:16])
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
    with form_context("run_verified","REPORT_SCOPE",current_report_scope(directories,password,suite,manifest["runId"])) as (archive,previous_ids):
        started = time.perf_counter()
        code = form_call("run_verified","CHILD_EXECUTION",lambda:run_gradle(manifest_path, docker, password, suite))
        audited, identities, contents = form_call("run_verified","REPORT_AUDIT",lambda:audited_reports(directories,password,suite))
        form_note(artifactAudit="PASS")
        form_report_observations(contents,manifest["runId"])
        if identities & previous_ids:
            form_note(state="FAIL",function="run_verified",guard="REPORT_PROVENANCE")
            raise SafetyError("Previous report identity restored; current-run provenance refused")
        prefix = "build/test-results/" + suite + "/"
        files = [name for name in contents if name.startswith(prefix)
                 and "/" not in name[len(prefix):] and name.endswith(".xml")]
        try:
            results = [ET.fromstring(contents[name]) for name in files]
            if not files or any(x.tag != "testsuite" for x in results):
                raise ValueError("Missing JUnit suites")
            counts = {key: sum(int(x.get(key, "0")) for x in results) for key in ("tests", "failures", "errors")}
            form_junit_observations(results)
            if suite=="openapi-settlement-wire":counts["skipped"]=sum(int(x.get("skipped","0")) for x in results)
            if counts["tests"] <= 0 or any(int(x.get("tests", "0")) <= 0 for x in results):
                raise ValueError("No discovered test cases")
        except (ET.ParseError, ValueError):
            form_note(state="FAIL",function="run_verified",guard="JUNIT_INVENTORY")
            if code:
                return code  # Keep BLOCKED; incomplete failed children must retain their exit code.
            raise SafetyError("Required database suite produced no valid current test results") from None
        if form_call("run_verified","REPORT_AUDIT",lambda:audited_reports(directories,password,suite)) != (audited, identities, contents):
            form_note(state="FAIL",function="run_verified",guard="REPORT_AUDIT",artifactAudit="FAIL")
            raise SafetyError("Reports changed during receipt creation")
        summary = dict(manifest, suite=suite, exitCode=code,
                       elapsedSeconds=round(time.perf_counter() - started, 3), **counts,
                       artifactCredentialCheck="PASS", provenance="isolated-current-invocation",
                       previousReports=archive.relative_to(ROOT).as_posix())
        evidence = ROOT / "build/reports/ci-runs" / ("run-" + manifest["runId"] + "-" + suite + ".json")
        form_call("run_verified","RECEIPT_WRITE",lambda:evidence.write_text(json.dumps(summary,sort_keys=True),encoding="utf-8"))
        form_note(receiptCount=1)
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


def _run_local(suite, image=None):
    block_artifacts(suite)
    selected = form_call("run_local","IMAGE_PIN",lambda:select_image(image))
    form_note(function="run_local",guard="DOCKER_PREFLIGHT")
    docker = shutil.which("docker")
    if not docker:
        raise SafetyError("Docker CLI unavailable; no database fallback is allowed")
    docker = str(Path(docker).resolve())
    form_call("run_local","DOCKER_PREFLIGHT",lambda:validate_local_context(docker))
    form_call("run_local","DOCKER_PREFLIGHT",lambda:command([docker,"--context","default","compose","version"]))
    if suite == "openapi-settlement-wire":
        if image not in APPROVED_IMAGES:
            raise SafetyError("Wire action requires approved local immutable image; no download fallback")
    else:
        command([docker, "--context", "default", "pull", selected], timeout=300)
    form_note(function="run_local",guard="IMAGE_PIN")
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
    form_note(runId=run_id)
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
    with form_context("run_local","TEMPORARY_SCOPE",tempfile.TemporaryDirectory(prefix="fm-ci01-")) as temporary:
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
            form_call("run_local","DB_START",lambda:command(compose+["up",*(["--pull","never"] if suite=="openapi-settlement-wire" else []),"-d","--wait","--wait-timeout","90"],env=env))
            container_id = command(compose + ["ps", "-q", "postgres"], env=env)
            manifest_path = temp / "run.json"
            manifest = form_call("run_local","DB_MANIFEST",lambda:emit_manifest(docker,container_id,run_id,password,manifest_path,expected_image=pinned))
            safe_print("CI01_VERIFIED " + json.dumps(manifest, sort_keys=True))
            return form_call("run_verified","VERIFIED_EXECUTION",lambda:run_verified(manifest_path,docker,password,suite))
        finally:
            # Also recover a container created by an unsuccessful health wait.
            if not container_id:
                container_id = command(compose + ["ps", "--all", "-q", "postgres"], env=env)
            if container_id:
                form_call("run_local","CONTAINER_CLEANUP",lambda:cleanup(docker,container_id,run_id))
                form_note(containerAbsence="PASS")
            # Remove only this run's unoccupied Compose network after checking its labels.
            def network_cleanup():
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
                    form_note(networkAbsence="PASS")
                elif command([docker, "--context", "default", "network", "ls", "--filter",
                              "label=com.docker.compose.project=" + project, "--format", "{{.ID}}"]):
                    form_note(networkAbsence="FAIL",state="FAIL",function="run_local",guard="NETWORK_CLEANUP")
                    raise SafetyError("Network absence could not be confirmed")
                else:form_note(networkAbsence="PASS")
            form_call("run_local","NETWORK_CLEANUP",network_cleanup)


# R3: fixed safe FORM observations, independent from private Gradle/HTTP reports.
FORM_FUNCTIONS={"run_local","run_verified","run_gradle","ci_fixed_run","ci_form","freeze_runtime_audit"}
FORM_GUARDS={"NOT_STARTED","CHILD_RUNNING","CHILD_COMPLETED","VERIFIED","IMAGE_PIN","DOCKER_PREFLIGHT","DB_START","DB_MANIFEST","REPORT_SCOPE","VERIFIED_EXECUTION","CHILD_EXECUTION","CHILD_TIMEOUT","CHILD_INTERRUPTED","CHILD_NONZERO","STDOUT_CREDENTIAL_AUDIT","REPORT_AUDIT","REPORT_PROVENANCE","JUNIT_INVENTORY","JUNIT_CONTEXT_FAILURE","JUNIT_ASSERTION_FAILURE","JUNIT_ERROR","JUNIT_SKIPPED","RECEIPT_WRITE","CONTAINER_CLEANUP","NETWORK_CLEANUP","CHILD_DIAGNOSTIC_INVALID","RECEIPT_COUNT","RECEIPT_INVALID","RECEIPT_IDENTITY","RECEIPT_CORRESPONDENCE","RECEIPT_TEST_COUNTS","RECEIPT_PROVENANCE","ARTIFACT_AUDIT","ARTIFACT_MISSING","ARTIFACT_JSON","ARTIFACT_HASH","CASE_INVENTORY","STARTUP_ISOLATION","STATE_ASSERTION","FRAMEWORK_CLEANUP","JVM_IDENTITY","JVM_ABSENCE","CONTAINER_ABSENCE","NETWORK_ABSENCE","FINAL_ARTIFACT_AUDIT","UNKNOWN_REFUSAL","TEMPORARY_SCOPE","GRADLE_OFFLINE_CACHE_MISS","GRADLE_TEST_SELECTION","GRADLE_TASK_FAILURE","JVM_PROCESS_FAILURE","JAVA_COMPILE_FAILURE","MOCKITO_INITIALIZATION","MOCKITO_FAILURE","JAVA_CLASS_LOADING","JAVA_NATIVE_LINKAGE","LOOPBACK_BIND_GUARD"}
FORM_STATUS={"UNKNOWN","PASS","FAIL","BLOCKED"}
FORM_TRACE=None

# R4: classify only audited JUnit exception classes and exact source guard phrases.
NESTED_CATEGORIES={"UNKNOWN_STARTUP","TEST_CONFIGURATION","BEAN_CREATION","DEPENDENCY_INJECTION","MOCKITO_INITIALIZATION","DATABASE_CONNECTIVITY","MIGRATION","ISOLATED_DATABASE_POLICY","TOMCAT_STARTUP","LOOPBACK_BIND","FILESYSTEM","NATIVE_JVM"}
NESTED_GUARDS={"NONE","DATABASE_POLICY_REFUSED","WIRE_FACTORY_BIND_REFUSED","WIRE_CONNECTOR_BIND_REFUSED","WIRE_OUTPUT_REDIRECTED","WIRE_OUTPUT_UNAVAILABLE","WIRE_TEMP_UNAVAILABLE"}
NESTED_CLASS_CATEGORIES={
    "BeanCreationException":"BEAN_CREATION","BeanInstantiationException":"BEAN_CREATION",
    "UnsatisfiedDependencyException":"DEPENDENCY_INJECTION","NoSuchBeanDefinitionException":"DEPENDENCY_INJECTION",
    "MockitoInitializationException":"MOCKITO_INITIALIZATION","MockitoException":"MOCKITO_INITIALIZATION",
    "SQLException":"DATABASE_CONNECTIVITY","PSQLException":"DATABASE_CONNECTIVITY","CannotGetJdbcConnectionException":"DATABASE_CONNECTIVITY","JDBCConnectionException":"DATABASE_CONNECTIVITY",
    "FlywayException":"MIGRATION","FlywayMigrateException":"MIGRATION","FlywayValidateException":"MIGRATION",
    "WebServerException":"TOMCAT_STARTUP","LifecycleException":"TOMCAT_STARTUP","BindException":"LOOPBACK_BIND",
    "AccessDeniedException":"FILESYSTEM","NoSuchFileException":"FILESYSTEM","FileSystemException":"FILESYSTEM",
    "UnsatisfiedLinkError":"NATIVE_JVM","UnsupportedClassVersionError":"NATIVE_JVM","OutOfMemoryError":"NATIVE_JVM",
    "BeanDefinitionStoreException":"TEST_CONFIGURATION","ConfigurationPropertiesBindException":"TEST_CONFIGURATION"}
NESTED_SOURCE_GUARDS=(("CI-01: verified disposable database required; use scripts/test-db.py","DATABASE_POLICY_REFUSED","ISOLATED_DATABASE_POLICY"),
    ("Wire bind refused before startup","WIRE_FACTORY_BIND_REFUSED","LOOPBACK_BIND"),("Wire connector bind refused","WIRE_CONNECTOR_BIND_REFUSED","LOOPBACK_BIND"),
    ("Redirected wire output","WIRE_OUTPUT_REDIRECTED","FILESYSTEM"),("Wire output unavailable","WIRE_OUTPUT_UNAVAILABLE","FILESYSTEM"),("Wire temp directory unavailable","WIRE_TEMP_UNAVAILABLE","FILESYSTEM"))


def new_nested_evidence():
    return {"depth":0,"truncated":False,"chain":[],"deepestCategory":"UNKNOWN_STARTUP","chainSha256":""}


def validate_nested_evidence(value):
    if not isinstance(value,dict) or set(value)!=set(new_nested_evidence()):raise SafetyError("Nested schema refused")
    if type(value["depth"])!=int or not 0<=value["depth"]<=16 or type(value["truncated"])!=bool or not isinstance(value["chain"],list) or len(value["chain"])!=value["depth"]:raise SafetyError("Nested bounds refused")
    for item in value["chain"]:
        if not isinstance(item,dict) or set(item)!={"category","classSha256","guard"} or item["category"] not in NESTED_CATEGORIES or item["guard"] not in NESTED_GUARDS or not isinstance(item["classSha256"],str) or not re.fullmatch('[a-f0-9]{64}',item["classSha256"]):raise SafetyError("Nested class refused")
    expected=value["chain"][-1]["category"] if value["chain"] else "UNKNOWN_STARTUP"
    if value["deepestCategory"]!=expected:raise SafetyError("Nested category differs")
    encoded=json.dumps(value["chain"],sort_keys=True,separators=(',',':')).encode()
    if value["chainSha256"]!=(hashlib.sha256(encoded).hexdigest() if value["chain"] else ""):raise SafetyError("Nested hash differs")
    return value


def nested_exception_observations(text):
    # Input was credential-audited first; no arbitrary message or path leaves this function.
    limit=262144;bounded=text[:limit]
    matches=list(re.finditer(r'(?:^|\n)\s*(?:Caused by:\s*)?([A-Za-z_$][A-Za-z0-9_.$]{0,199}(?:Exception|Error|\$Refusal))(?=[:\s]|$)',bounded))
    chain=[]
    for index,match in enumerate(matches[:16]):
        classname=match[1];segment=bounded[match.end():matches[index+1].start() if index+1<len(matches) else len(bounded)]
        category=NESTED_CLASS_CATEGORIES.get(classname.rsplit('.',1)[-1],"UNKNOWN_STARTUP");guard="NONE"
        if re.search(r"CI05_POLICY (?:"+"|".join(sorted(POLICY_REASONS))+r") EXIT -?[0-9]{1,10}",segment):category="ISOLATED_DATABASE_POLICY";guard="DATABASE_POLICY_REFUSED"
        for phrase,identifier,classified in NESTED_SOURCE_GUARDS:
            if phrase in segment:guard=identifier;category=classified;break
        chain.append({"category":category,"classSha256":hashlib.sha256(classname.encode()).hexdigest(),"guard":guard})
    value={"depth":len(chain),"truncated":len(matches)>16 or len(text)>limit,"chain":chain,"deepestCategory":chain[-1]["category"] if chain else "UNKNOWN_STARTUP","chainSha256":hashlib.sha256(json.dumps(chain,sort_keys=True,separators=(',',':')).encode()).hexdigest() if chain else ""}
    return validate_nested_evidence(value)



def new_form_evidence():
    return {"state":"UNKNOWN","function":"ci_form","guard":"NOT_STARTED","runId":"","processExit":None,"gradleExit":None,"timeout":"UNKNOWN","receiptCount":0,"tests":-1,"failures":-1,"errors":-1,"skipped":-1,"expectedCases":25,"observedCases":-1,"stateAssertionCount":-1,"assertionIds":[],"javaFixtureLines":[],"nestedCause":new_nested_evidence(),"contextStarted":"UNKNOWN","testMethodEntered":"UNKNOWN","httpFixtureExecuted":"UNKNOWN","policyReasons":[],"policyExit":None,"artifactAudit":"UNKNOWN","startupIsolation":"UNKNOWN","frameworkCleanup":"UNKNOWN","jvmAbsence":"UNKNOWN","containerAbsence":"UNKNOWN","networkAbsence":"UNKNOWN"}


def validate_form_evidence(value):
    if not isinstance(value,dict) or set(value)!=set(new_form_evidence()):raise SafetyError("FORM diagnostic schema refused")
    if value["state"] not in {"UNKNOWN","PASS","FAIL"} or value["function"] not in FORM_FUNCTIONS or value["guard"] not in FORM_GUARDS:raise SafetyError("FORM diagnostic enum refused")
    if not isinstance(value["runId"],str) or not re.fullmatch(r"(?:[a-f0-9]{16})?",value["runId"]):raise SafetyError("FORM diagnostic identity refused")
    for key in ("processExit","gradleExit"):
        if value[key] is not None and (type(value[key])!=int or not -(2**31)<=value[key]<=2**32-1):raise SafetyError("FORM diagnostic exit refused")
    if value["timeout"] not in {"UNKNOWN","NONE","TIMEOUT","INTERRUPTED"} or type(value["expectedCases"])!=int or value["expectedCases"]!=25:raise SafetyError("FORM diagnostic expectation refused")
    for key in ("tests","failures","errors","skipped","observedCases","stateAssertionCount","receiptCount"):
        if type(value[key])!=int or not (-1 if key!="receiptCount" else 0)<=value[key]<=100000:raise SafetyError("FORM diagnostic count refused")
    if not isinstance(value["assertionIds"],list) or len(value["assertionIds"])>16 or len(set(value["assertionIds"]))!=len(value["assertionIds"]) or not set(value["assertionIds"])<=FORM_GUARDS:raise SafetyError("FORM diagnostic assertions refused")
    if not isinstance(value["javaFixtureLines"],list) or len(value["javaFixtureLines"])>16 or len(set(value["javaFixtureLines"]))!=len(value["javaFixtureLines"]) or any(type(n)!=int or not 1<=n<=2000 for n in value["javaFixtureLines"]):raise SafetyError("FORM fixture location refused")
    for key in ("artifactAudit","startupIsolation","frameworkCleanup","jvmAbsence","containerAbsence","networkAbsence"):
        if value[key] not in FORM_STATUS:raise SafetyError("FORM diagnostic observation refused")
    if not isinstance(value["policyReasons"],list) or len(value["policyReasons"])>16 or len(set(value["policyReasons"]))!=len(value["policyReasons"]) or not set(value["policyReasons"])<=POLICY_REASONS:raise SafetyError("Policy reasons refused")
    if value["policyExit"] is not None and (type(value["policyExit"])!=int or not -(2**31)<=value["policyExit"]<=2**32-1):raise SafetyError("Policy exit refused")
    validate_nested_evidence(value["nestedCause"])
    for key in ("contextStarted","testMethodEntered","httpFixtureExecuted"):
        if value[key] not in {"UNKNOWN","OBSERVED"}:raise SafetyError("FORM lifecycle refused")
    if value["state"]=="PASS" and (value["guard"]!="VERIFIED" or value["processExit"]!=0 or value["gradleExit"]!=0 or value["timeout"]!="NONE" or value["assertionIds"] or value["receiptCount"]!=1 or value["tests"]!=1 or any(value[k]!=0 for k in ("failures","errors","skipped")) or value["observedCases"]!=25 or value["stateAssertionCount"]!=25 or any(value[k]!="OBSERVED" for k in ("contextStarted","testMethodEntered","httpFixtureExecuted")) or any(value[k]!="PASS" for k in ("artifactAudit","startupIsolation","frameworkCleanup","jvmAbsence","containerAbsence","networkAbsence"))):raise SafetyError("FORM diagnostic success unsupported")
    return value


def form_note(**values):
    if FORM_TRACE is not None:
        # Keep the first observed failure when later owned cleanup also executes.
        if FORM_TRACE["state"]=="FAIL":values={k:v for k,v in values.items() if k not in {"state","function","guard"}}
        FORM_TRACE.update(values)


def form_call(function, guard, action):
    if FORM_TRACE is None:return action()
    form_note(function=function,guard=guard)
    try:return action()
    except BaseException as error:
        code="CHILD_TIMEOUT" if isinstance(error,subprocess.TimeoutExpired) else "CHILD_INTERRUPTED" if isinstance(error,(RunInterrupted,KeyboardInterrupt)) else guard
        form_note(state="FAIL",function=function,guard=code)
        if code=="CHILD_TIMEOUT":form_note(timeout="TIMEOUT")
        if code=="CHILD_INTERRUPTED":form_note(timeout="INTERRUPTED")
        if guard=="CONTAINER_CLEANUP":form_note(containerAbsence="FAIL")
        if guard=="NETWORK_CLEANUP":form_note(networkAbsence="FAIL")
        if guard=="REPORT_AUDIT":form_note(artifactAudit="FAIL")
        raise


@contextmanager
def form_context(function,guard,context):
    form_note(function=function,guard=guard)
    try:
        with context as value:yield value
    except BaseException:
        form_note(state="FAIL",function=function,guard=guard);raise


def form_junit_observations(results):
    if FORM_TRACE is None:return
    values={key:sum(int(x.get(key,"0")) for x in results) for key in ("tests","failures","errors","skipped")}
    form_note(**{k:min(100000,max(-1,v)) for k,v in values.items()})
    identifiers=list(FORM_TRACE["assertionIds"]);locations=[]
    for result in results:
        for case in result.findall("testcase"):
            for problem in case:
                if problem.tag not in {"failure","error","skipped"}:continue
                text=problem.get("message","")+"\n"+(problem.text or "")
                reasons=list(FORM_TRACE["policyReasons"])
                for reason,exitcode in re.findall(r"CI05_POLICY ([A-Z_]+) EXIT (-?[0-9]{1,10})",text):
                    if reason in POLICY_REASONS and -(2**31)<=int(exitcode)<=2**32-1:
                        if reason not in reasons:reasons.append(reason)
                        form_note(policyExit=int(exitcode))
                form_note(policyReasons=reasons[:16])
                nested=nested_exception_observations(text)
                if nested["depth"]>FORM_TRACE["nestedCause"]["depth"]:form_note(nestedCause=nested)
                code="JUNIT_CONTEXT_FAILURE" if "Failed to load ApplicationContext" in text else "JUNIT_ASSERTION_FAILURE" if problem.tag=="failure" else "JUNIT_ERROR" if problem.tag=="error" else "JUNIT_SKIPPED"
                if code not in identifiers:identifiers.append(code)
                for marker,category in (("MockitoInitializationException","MOCKITO_INITIALIZATION"),("org.mockito.exceptions","MOCKITO_FAILURE"),("NoClassDefFoundError","JAVA_CLASS_LOADING"),("ClassNotFoundException","JAVA_CLASS_LOADING"),("UnsatisfiedLinkError","JAVA_NATIVE_LINKAGE"),("Wire bind refused","LOOPBACK_BIND_GUARD"),("Wire connector bind refused","LOOPBACK_BIND_GUARD")):
                    if marker in text and category not in identifiers:identifiers.append(category)
                for location in re.findall(r"OpenApi(?:SettlementWireTest|ContractParityTest)(?:\$[A-Za-z0-9]+)?\.[^( ]+\(OpenApiContractParityTest.java:([0-9]+)\)",text):
                    number=int(location)
                    if 1<=number<=2000 and number not in locations:locations.append(number)
    form_note(assertionIds=identifiers[:16],javaFixtureLines=locations[:16])


def form_report_observations(contents,run):
    if FORM_TRACE is None:return
    prefix="build/api01b/diagnostic-verification-r4/form/runtime/"+run+"/"
    local={name[len(prefix):]:data for name,data in contents.items() if name.startswith(prefix) and "/" not in name[len(prefix):]}
    cases=[name for name in local if name.startswith("case-") and name.endswith(".json")]
    states=[data for name,data in local.items() if name.startswith("state-") and name.endswith(".json")]
    form_note(observedCases=min(len(cases),100000))
    for filename,key,phase in (("phase-context-started.json","contextStarted","CONTEXT_STARTED"),("phase-test-entered.json","testMethodEntered","TEST_METHOD_ENTERED"),("phase-http-executed.json","httpFixtureExecuted","HTTP_RESPONSE_OBSERVED")):
        if filename in local:
            try:
                if json.loads(local[filename])=={"phase":phase}:form_note(**{key:"OBSERVED"})
            except (ValueError,TypeError):pass
    try:
        passed=sum(json.loads(data).get("assertions")=="PASS" for data in states)
        form_note(stateAssertionCount=min(passed,100000))
        if "startup-safety.json" in local:
            startup=json.loads(local["startup-safety.json"])
            expected={"address":"127.0.0.1","scheduledTasks":0,"databaseGuard":"VERIFIED","storage":"SYNTHETIC_INVALID_ENDPOINT_NO_FILES","push":"LOG_ONLY","backupLifecycle":"NOT_EXECUTED"}
            form_note(startupIsolation="PASS" if all(startup.get(k)==v for k,v in expected.items()) else "FAIL")
        if "listener-cleanup.json" in local:
            cleanup=json.loads(local["listener-cleanup.json"])
            form_note(frameworkCleanup="PASS" if all(cleanup.get(k) is True for k in ("listenerAbsent","contextInactive","datasourceClosed")) else "FAIL")
    except (ValueError,TypeError,AttributeError):pass # Unknown is never converted to PASS.


def run_local(suite,image=None):
    global FORM_TRACE
    if suite!="openapi-settlement-wire":return _run_local(suite,image)
    if FORM_TRACE is not None:raise SafetyError("Concurrent FORM diagnostic refused")
    FORM_TRACE=new_form_evidence()
    try:
        try:code=_run_local(suite,image)
        except BaseException:
            form_note(state="FAIL");raise
        if code:form_note(state="FAIL",guard="CHILD_NONZERO")
        else:form_note(guard="CHILD_COMPLETED")
        return code
    finally:
        value=FORM_TRACE;FORM_TRACE=None
        validate_form_evidence(value)
        safe_print("CI03_FORM_DIAGNOSTIC "+json.dumps(value,sort_keys=True,separators=(",",":")))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    subs = parser.add_subparsers(dest="action", required=True)
    subs.add_parser("helper-probe",help="Fixed non-mutating pinned JVM/Python identity and local Docker policy probe")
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
        if args.action == "helper-probe":return helper_runtime_probe()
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
    except HelperRefusal as error:
        safe_print("CI05_POLICY "+error.reason)
        return 2
    except (RunInterrupted, KeyboardInterrupt) as error:
        print("CI-01 interrupted; owned-resource cleanup attempted; verify lifecycle evidence", file=sys.stderr)
        return 128 + (error.number if isinstance(error, RunInterrupted) else signal.SIGINT)
    except Exception:
        # Exception text/tracebacks may contain subprocess output, Config.Env or a credential.
        if args.action=="check":print("CI05_POLICY DOCKER_INSPECTION_REFUSED",file=sys.stderr)
        print("CI-01 failed closed: unsafe/unavailable test run; exception details withheld", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
