#!/usr/bin/env python3
"""C0 declared-contract protocol. No generator, services, downloads or enforcement.

The executable entry point is qualification-only. A caller must supply an externally
trusted policy digest, immutable input digests, and an approved official archive.
Future CI must call load_baseline_policy against immutable Git objects, not head.
No YAML parser or network resolver is installed implicitly.
"""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import tarfile
import tempfile
import uuid


POLICY_PATH = "ci/openapi-governance.json"
MANUAL_ADAPTER = {
    "inputRoot": "docker/swagger/", "configPath": "ci/redocly.yaml",
    "configSha256": "00969920855f7be3cd2ed4f68d751d9365097b625a0b7e562f98c6d829cb5e78",
    "trustedConfigRevision": "96ceef2ac3ff128a5aebac10af26a2933aadcff3",
    "image": "redocly/cli@sha256:912aba196b6879cf69b872946c89db937ea4ef663670cfae5a1dc87f743978fc",
    "version": "2.81.0", "network": "none", "maxFiles": 64, "maxTotalBytes": 16777216,
}
PARSER = {'name': 'yaml', 'version': '2.8.2', 'url': 'https://registry.npmjs.org/yaml/-/yaml-2.8.2.tgz', 'asset': 'yaml-2.8.2.tgz', 'sha256': 'bf99551503fa80b353bab949227e18bd05f28b4f3117b593614f478e37c443b2', 'integrity': 'sha512-mplynKqc1C2hTVYxd0PU2xQAc22TI1vShAYGksCCfxbn/dFwnHTNi1bvYsBTkhdUNtGIf5xNOg938rrSSYvS9A==', 'shasum': '5694f25eca0ce9c3e7a9d9e00ce0ddabbd9e35c5', 'manifestSha256': 'a2388a2284bc4ea52c010f068c7a01a384717783b27518d21a8584294a275a63', 'entry': 'package/dist/index.js', 'node': '>= 14.6', 'dependencies': {}}

PINS = {
    "windows-amd64": ("oasdiff_1.42.0_windows_amd64.tar.gz", "c21ac4963a53db2429740608df996ee97a29db91664b5b5fedccbe06ba8560ac", "oasdiff.exe"),
    "linux-amd64": ("oasdiff_1.42.0_linux_amd64.tar.gz", "38e86350eac8a1cb6e0dfe2e87b0fee04ebb44f552e2db693ce7284cbaed9462", "oasdiff"),
}
CHANGE_KEYS = {"id", "level", "text", "comment", "disclaimers", "sharedSchema", "operation", "operationId", "path", "section", "attributes", "baseSource", "revisionSource", "fingerprint"}
FINDING_KEYS = {"id", "text", "comment", "level", "operation", "path", "section", "source", "fingerprint"}
OUTCOMES = {"NON_BREAKING_DECLARED_CONTRACT", "BREAKING", "UNKNOWN", "VALIDATION_FAILED", "PROVENANCE_FAILED", "TOOL_FAILED", "AUDIT_FAILED"}
SAFE_CODES = {"UNCOMPLETED", "DECLARED_DOCUMENTS_ONLY", "INPUT_MISSING_OR_LINK", "INPUT_TOO_LARGE", "POLICY_HASH_MISMATCH",
              "POLICY_UNSUPPORTED_OR_SELF_WAIVER", "IMMUTABLE_REVISION_REQUIRED", "BASELINE_OBJECT_UNAVAILABLE",
              "CANDIDATE_POLICY_CHANGE_REQUIRES_SEPARATE_ROLLOUT", "JSON_REQUIRED_OR_INVALID", "EXTERNAL_REFERENCE_REJECTED",
              "INVALID_DOCUMENT_OR_UNRESOLVED_REFERENCE", "UNSUPPORTED_PLATFORM", "TOOL_ARCHIVE_IDENTITY_MISMATCH",
              "TOOL_ARCHIVE_INVALID", "TOOL_BYTES_CHANGED", "TOOL_OUTPUT_LIMIT", "TOOL_TIMEOUT",
              "TOOL_EXECUTION_BLOCKED_OR_MISSING", "UNEXPECTED_TOOL_DIAGNOSTIC", "UNSUPPORTED_TOOL_RESULT_SCHEMA",
              "UNEXPECTED_TOOL_EXIT", "UNEXPECTED_BREAKING_SEVERITY", "EXIT_RESULT_CONTRADICTION", "SPEC_HASH_MISMATCH",
              "SPEC_TOO_LARGE", "TOOL_VERSION_UNQUALIFIED", "VALIDATOR_TOOL_EXIT", "VALIDATOR_EXIT_CONTRADICTION",
              "TOOL_VALIDATION_FINDINGS", "UNSUPPORTED_DIFF_RESULT", "INPUT_BYTES_CHANGED"}
SAFE_CODES.update({"PARSER_ARTIFACT_IDENTITY_MISMATCH", "PARSER_PACKAGE_INVALID", "PARSER_MATERIALIZATION_FAILED", "MANUAL_OUTPUT_IDENTITY_MISMATCH", "MANUAL_TREE_UNAVAILABLE", "MANUAL_INPUT_MANIFEST_INVALID", "MANUAL_CONFIG_IDENTITY_MISMATCH",
                   "MANUAL_DOCKER_UNAVAILABLE", "MANUAL_IMAGE_IDENTITY_MISMATCH", "MANUAL_RUNTIME_FAILED",
                   "MANUAL_REFERENCE_GUARD_FAILED", "MANUAL_VALIDATION_FAILED", "MANUAL_PROVENANCE_MISMATCH"})
HEX = re.compile(r"[a-f0-9]{64}\Z")


class Rejected(Exception):
    def __init__(self, outcome, code, diagnostic=None):
        self.outcome, self.code, self.diagnostic = outcome, code, diagnostic
        super().__init__(code)


def digest(data):
    return hashlib.sha256(data).hexdigest()


INVOCATIONS = {"VERSION", "VERSION_CONFIG", "BREAKING", "VALIDATE", "DIFF", "PARSER_OPTION", "PARSER_ENUM", "MISSING_OPERAND", "REFERENCE_GUARD", "NODE_STARTUP", "HELP", "SCHEMA"}
PROCESS_REASONS = {"OBSERVED", "UNEXPECTED_TOOL_DIAGNOSTIC", "GUARD_OK", "GUARD_NODE", "GUARD_PARSER_MODULE", "GUARD_PARSER_IDENTITY", "GUARD_INPUT_IDENTITY", "GUARD_YAML_PARSE", "GUARD_REF_EXTERNAL", "GUARD_REF_OUTSIDE_ROOT", "GUARD_OUTPUT", "GUARD_UNCLASSIFIED", "DOCKER_INVOCATION"}
STREAM_CLASSES = {"EMPTY", "JSON", "VERSION", "INVALID_OPTION", "INVALID_ENUM", "NODE_VERSION", "OTHER"}


def process_diagnostic(category, expected, rc, stdout, stderr, reason="OBSERVED"):
    require(category in INVOCATIONS and reason in PROCESS_REASONS)
    def classify(data):
        if not data.strip(): return "EMPTY"
        if re.fullmatch(rb"oasdiff version 1\.42\.0\s*", data): return "VERSION"
        if re.fullmatch(rb"24\.\d+\.\d+\s*", data): return "NODE_VERSION"
        try:
            value = strict_json(data)
            if (isinstance(value, dict) and set(value) == {"nodeVersion", "nodeBinarySha256", "inputReadable", "outputWritable"}
                    and isinstance(value["nodeVersion"], str) and re.fullmatch(r"24\.\d+\.\d+", value["nodeVersion"])
                    and isinstance(value["nodeBinarySha256"], str) and HEX.fullmatch(value["nodeBinarySha256"])
                    and value["inputReadable"] is True and value["outputWritable"] is True): return "NODE_VERSION"
            return "JSON"
        except (ValueError, UnicodeError):
            if b"unknown flag" in data.lower(): return "INVALID_OPTION"
            if b"not one of the allowed values" in data.lower(): return "INVALID_ENUM"
            return "OTHER"
    result = {"category": category, "expectedExits": list(expected), "observedExit": rc, "reason": reason,
              "stdoutClass": classify(stdout), "stderrClass": classify(stderr),
              "stdoutSha256": digest(stdout), "stderrSha256": digest(stderr)}
    validate_process_diagnostic(result)
    return result


def validate_process_diagnostic(row):
    require(isinstance(row, dict) and set(row) == {"category", "expectedExits", "observedExit", "reason", "stdoutClass", "stderrClass", "stdoutSha256", "stderrSha256"})
    require(row["category"] in INVOCATIONS and row["reason"] in PROCESS_REASONS)
    require(isinstance(row["expectedExits"], list) and 0 < len(row["expectedExits"]) <= 4)
    require(all(type(x) is int and -2147483648 <= x <= 4294967295 for x in [*row["expectedExits"], row["observedExit"]]))
    require(all(row[k] in STREAM_CLASSES for k in ("stdoutClass", "stderrClass")))
    require(all(isinstance(row[k], str) and HEX.fullmatch(row[k]) for k in ("stdoutSha256", "stderrSha256")))


def require(condition):
    # Validation must remain enabled under python -O.
    if not condition:
        raise ValueError("unsupported input")


def canonical(value):
    return (json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=True, allow_nan=False) + "\n").encode()


def unique_pairs(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("duplicate member")
        result[key] = value
    return result


def strict_json(data):
    return json.loads(data, object_pairs_hook=unique_pairs,
                      parse_constant=lambda _: (_ for _ in ()).throw(ValueError("nonfinite")))


def read_file(path, limit=8388608):
    path = Path(path)
    if not path.is_file() or any(p.is_symlink() for p in (path, *path.parents)):
        raise Rejected("PROVENANCE_FAILED", "INPUT_MISSING_OR_LINK")
    with path.open("rb") as stream:
        data = stream.read(limit + 1)
    if len(data) > limit:
        raise Rejected("PROVENANCE_FAILED", "INPUT_TOO_LARGE")
    return data


def policy_from_bytes(data, expected_sha256):
    if not HEX.fullmatch(expected_sha256) or digest(data) != expected_sha256:
        raise Rejected("PROVENANCE_FAILED", "POLICY_HASH_MISMATCH")
    try:
        p = strict_json(data)
        expected_keys = {"schemaVersion", "mode", "specPath", "inputFormat", "manualAdapter", "parser", "tool", "failOn", "allowExternalRefs", "waivers", "timeoutSeconds", "maxInputBytes", "maxOutputBytes", "reportFiles"}
        require(isinstance(p, dict) and set(p) == expected_keys)
        require(type(p["schemaVersion"]) is int and p["schemaVersion"] == 1 and p["mode"] == "C0_QUALIFICATION_ONLY")
        require(p["specPath"] == "docker/swagger/openapi.yaml" and p["inputFormat"] == "OPENAPI_3_0_JSON")
        require(p["manualAdapter"] == MANUAL_ADAPTER and p["parser"] == PARSER)
        require(p["failOn"] == "WARN" and p["allowExternalRefs"] is False and p["waivers"] == [])
        require(p["timeoutSeconds"] == 30 and p["maxInputBytes"] == p["maxOutputBytes"] == 8388608)
        require(p["reportFiles"] == ["result.json", "changes.json", "summary.md"])
        t = p["tool"]
        require(isinstance(t, dict) and set(t) == {"version", "releaseCommit", *PINS})
        require(t["version"] == "1.42.0" and t["releaseCommit"] == "4f4be2455f22b81560263486f1686ee7b0b0b620")
        for platform, (asset, sha, member) in PINS.items():
            require(t[platform] == {"asset": asset, "sha256": sha, "member": member})
        return p
    except (ValueError, TypeError, KeyError, AssertionError):
        raise Rejected("PROVENANCE_FAILED", "POLICY_UNSUPPORTED_OR_SELF_WAIVER") from None


def git_blob(repo, revision, path):
    if not re.fullmatch(r"[a-f0-9]{40}", revision):
        raise Rejected("PROVENANCE_FAILED", "IMMUTABLE_REVISION_REQUIRED")
    # Read objects only: no checkout, fetch, revision fallback, hooks or candidate code.
    env = {k: os.environ[k] for k in ("PATH", "SystemRoot", "WINDIR") if k in os.environ}
    cmd = ["git", "--no-optional-locks", "-c", "core.fsmonitor=false", "-C", str(repo), "show", f"{revision}:{path}"]
    try:
        r = subprocess.run(cmd, env=env, capture_output=True, timeout=10, check=False)
    except (OSError, subprocess.TimeoutExpired):
        raise Rejected("PROVENANCE_FAILED", "BASELINE_OBJECT_UNAVAILABLE") from None
    if r.returncode or len(r.stdout) > 8388608:
        raise Rejected("PROVENANCE_FAILED", "BASELINE_OBJECT_UNAVAILABLE")
    return r.stdout


def load_baseline_policy(repo, base_revision, candidate_revision, expected_sha256):
    base = git_blob(repo, base_revision, POLICY_PATH)
    policy = policy_from_bytes(base, expected_sha256)
    if git_blob(repo, candidate_revision, POLICY_PATH) != base:
        raise Rejected("PROVENANCE_FAILED", "CANDIDATE_POLICY_CHANGE_REQUIRES_SEPARATE_ROLLOUT")
    return policy


# Executed only inside the existing pinned Redocly image. Its bundled YAML
# dependency is reused; no host parser/package install or regex YAML parsing.
MANUAL_REFERENCE_GUARD = r"""'use strict';
const fs = require('fs'), path = require('path'), crypto = require('crypto');
let stage = 'GUARD_PARSER_MODULE';
try {
stage = 'GUARD_PARSER_IDENTITY';
const parser = JSON.parse(fs.readFileSync('/guard/parser.json', 'utf8'));
for (const file of parser.files) {
  if (!/^package\/[A-Za-z0-9_./-]+$/.test(file.path) || file.path.split('/').includes('..')) throw Error('parser-path');
  const stat = fs.lstatSync('/parser/' + file.path);
  if (!stat.isFile() || stat.nlink !== 1) throw Error('parser-type');
  const bytes = fs.readFileSync('/parser/' + file.path);
  if (bytes.length !== file.bytes || crypto.createHash('sha256').update(bytes).digest('hex') !== file.sha256) throw Error('parser-hash');
}
const cliRequire = require;
stage = 'GUARD_PARSER_MODULE';
const YAML = require('/parser/package/dist/index.js');
const packageVersion = require('/parser/package/package.json').version;
if (packageVersion !== '2.8.2') throw Error('parser-version');
stage = 'GUARD_INPUT_IDENTITY';
const manifest = JSON.parse(fs.readFileSync('/guard/inputs.json', 'utf8'));
const entries = new Map(manifest.files.map(x => [x.path, x]));
const references = [], hashes = [];
const hash = b => crypto.createHash('sha256').update(b).digest('hex');
for (const [name, entry] of entries) {
  stage = 'GUARD_INPUT_IDENTITY';
  if (!/^docker\/swagger\/[A-Za-z0-9_./-]+\.(yaml|yml|json)$/.test(name)) throw Error('path');
  const bytes = fs.readFileSync('/input/' + name);
  if (hash(bytes) !== entry.sha256) throw Error('hash');
  stage = 'GUARD_YAML_PARSE';
  const parsed = YAML.parseDocument(bytes.toString('utf8'), {uniqueKeys: true, strict: true});
  if (parsed.errors.length || parsed.warnings.length) throw Error('parse');
  const value = parsed.toJS({maxAliasCount: 0});
  stage = 'GUARD_REF_EXTERNAL';
  function visit(node) {
    if (!node || typeof node !== 'object') return;
    if (Object.hasOwn(node, '$dynamicRef')) throw Error('unsupported-ref');
    if (Object.hasOwn(node, '$ref')) {
      const ref = node.$ref;
      if (typeof ref !== 'string') throw Error('ref-type');
      const file = ref.split('#')[0];
      if (file) {
        if (!/^[A-Za-z0-9_./-]+$/.test(file) || file.startsWith('/')) throw Error('external-ref');
        const target = path.posix.normalize(path.posix.join(path.posix.dirname(name), file));
        if (!target.startsWith('docker/swagger/') || !entries.has(target)) { stage = 'GUARD_REF_OUTSIDE_ROOT'; throw Error('outside-root'); };
        references.push({from: name, target, sha256: entries.get(target).sha256});
      }
    }
    for (const item of Object.values(node)) visit(item);
  }
  visit(value); hashes.push({path: name, sha256: entry.sha256});
}
references.sort((a,b) => JSON.stringify(a).localeCompare(JSON.stringify(b), 'en'));
const result = {schemaVersion: 1, files: hashes, references,
  parserVersion: packageVersion, parserArchiveSha256: parser.archiveSha256, parserManifestSha256: parser.manifestSha256};
stage = 'GUARD_OUTPUT';
fs.writeFileSync('/out/reference-guard.json', JSON.stringify(result));
process.stdout.write(JSON.stringify({stage:'GUARD_OK'}));
} catch (_) {
  process.stdout.write(JSON.stringify({stage}));
  process.exitCode = 1;
}
"""


def manual_snapshot(repo, source_revision):
    if not re.fullmatch(r"[a-f0-9]{40}", source_revision):
        raise Rejected("PROVENANCE_FAILED", "IMMUTABLE_REVISION_REQUIRED")
    try:
        result = subprocess.run(["git", "--no-optional-locks", "-C", str(repo), "ls-tree", "-rz", source_revision, "--", MANUAL_ADAPTER["inputRoot"]],
                                capture_output=True, timeout=10, check=False)
        require(result.returncode == 0 and len(result.stdout) <= 65536)
        files, contents = [], {}
        for item in result.stdout.split(b"\0"):
            if not item:
                continue
            header, name = item.decode("utf-8").split("\t", 1)
            mode, kind, blob = header.split()
            require(mode in {"100644", "100755"} and kind == "blob" and re.fullmatch(r"[a-f0-9]{40}", blob))
            require(name.startswith(MANUAL_ADAPTER["inputRoot"]) and re.fullmatch(r"[A-Za-z0-9_./-]+\.(yaml|yml|json)", name))
            require(".." not in Path(name).parts and name not in contents)
            data = git_blob(repo, source_revision, name)
            require(hashlib.sha1(b"blob " + str(len(data)).encode() + b"\0" + data).hexdigest() == blob)
            contents[name] = data
            files.append({"path": name, "blob": blob, "sha256": digest(data), "bytes": len(data)})
        require(0 < len(files) <= MANUAL_ADAPTER["maxFiles"] and "docker/swagger/openapi.yaml" in contents)
        require(sum(len(v) for v in contents.values()) <= MANUAL_ADAPTER["maxTotalBytes"])
        files.sort(key=lambda f: f["path"])
        return {"revision": source_revision, "files": files, "manifestSha256": digest(canonical(files))}, contents
    except (ValueError, TypeError, UnicodeError, OSError, subprocess.TimeoutExpired):
        raise Rejected("PROVENANCE_FAILED", "MANUAL_INPUT_MANIFEST_INVALID") from None


def materialize_parser(archive, destination):
    """No install/execute/extractall: verify official bytes and every regular member."""
    if archive is None: raise Rejected("PROVENANCE_FAILED", "PARSER_ARTIFACT_IDENTITY_MISMATCH")
    data = read_file(archive, 2097152)
    if (Path(archive).name != PARSER["asset"] or digest(data) != PARSER["sha256"]
            or "sha512-" + base64.b64encode(hashlib.sha512(data).digest()).decode() != PARSER["integrity"]
            or hashlib.sha1(data).hexdigest() != PARSER["shasum"]):
        raise Rejected("PROVENANCE_FAILED", "PARSER_ARTIFACT_IDENTITY_MISMATCH")
    return materialize_parser_bytes(data, destination)


def materialize_parser_bytes(data, destination):
    # Called only after archive identity verification. Separate structural check
    # supports malicious synthetic archives without authorizing their execution.
    import io
    destination = Path(destination)
    try:
        require(not destination.exists() and not any(x.is_symlink() for x in destination.parents))
        contents = {}; seen = set(); total = 0
        with tarfile.open(fileobj=io.BytesIO(data), mode="r:gz") as tar:
            for index, member in enumerate(tar):
                require(index < 512 and len(member.name) <= 200 and member.name not in seen)
                seen.add(member.name)
                require(bool(re.fullmatch(r"package/[A-Za-z0-9_./-]+", member.name)))
                require(".." not in member.name.split("/") and "//" not in member.name)
                require(member.isfile() or member.isdir())
                if member.isdir(): continue
                require(0 <= member.size <= 2097152); total += member.size; require(total <= 4194304)
                content = tar.extractfile(member).read(member.size + 1); require(len(content) == member.size)
                contents[member.name] = content
        files = sorted([{"path": n, "sha256": digest(b), "bytes": len(b)} for n, b in contents.items()], key=lambda r: r["path"])
        require(digest(canonical(files)) == PARSER["manifestSha256"])
        package = strict_json(contents["package/package.json"])
        require(package["name"] == PARSER["name"] and package["version"] == PARSER["version"])
        require(package["engines"] == {"node": PARSER["node"]} and package["main"] == "./dist/index.js")
        require(not any(package.get(k) for k in ("dependencies", "optionalDependencies", "peerDependencies")))
        require(PARSER["entry"] in contents)
        destination.mkdir(mode=0o700)
        for name, content in contents.items():
            target = destination / name; target.parent.mkdir(parents=True, exist_ok=True)
            with target.open("xb") as stream: stream.write(content)
            require(read_file(target) == content)
        return {"version": PARSER["version"], "archiveSha256": PARSER["sha256"], "manifestSha256": PARSER["manifestSha256"], "files": files}
    except (ValueError, TypeError, KeyError, OSError, tarfile.TarError):
        raise Rejected("PROVENANCE_FAILED", "PARSER_PACKAGE_INVALID") from None


PERMISSION_FLAGS = {"inputReadOnly", "guardReadOnly", "configReadOnly", "parserReadOnly", "outputRegular"}
PERMISSION_NUMBERS = {"uid", "gid", "outputUid", "outputGid", "outputMode", "outputFileUid", "outputFileGid", "outputFileMode"}


def validate_permissions(proof):
    require(isinstance(proof, dict) and set(proof) == PERMISSION_FLAGS | PERMISSION_NUMBERS)
    require(all(proof[k] is True for k in PERMISSION_FLAGS))
    require(all(type(proof[k]) is int and 0 <= proof[k] <= 4294967295 for k in PERMISSION_NUMBERS))
    require(proof["uid"] > 0 and proof["uid"] == proof["outputUid"] == proof["outputFileUid"])
    require(proof["gid"] == proof["outputGid"] == proof["outputFileGid"])
    require(proof["outputMode"] == 0o700 and proof["outputFileMode"] == 0o600)


def verify_output_probe(work):
    try:
        target = Path(work) / "out/node-permission-probe"; meta = target.lstat()
        require(stat.S_ISREG(meta.st_mode) and meta.st_nlink == 1 and not target.is_symlink())
        require(read_file(target) == b"NODE_PERMISSION_PROBE\n")
        proof = strict_json(read_file(Path(work) / "out/permission-identity.json"))
        validate_permissions(proof)
        require(meta.st_uid == proof["uid"] == os.getuid() and meta.st_gid == proof["gid"] == os.getgid())
        return proof
    except (OSError, ValueError, TypeError, KeyError):
        raise Rejected("PROVENANCE_FAILED", "MANUAL_OUTPUT_IDENTITY_MISMATCH") from None


def owned_container_user(work):
    if not hasattr(os, "getuid") or os.getuid() == 0 or os.getuid() != os.geteuid():
        raise Rejected("PROVENANCE_FAILED", "MANUAL_OUTPUT_IDENTITY_MISMATCH")
    output = Path(work) / "out"
    meta = output.stat()
    if meta.st_uid != os.getuid() or meta.st_gid != os.getgid() or not output.is_dir() or output.is_symlink():
        raise Rejected("PROVENANCE_FAILED", "MANUAL_OUTPUT_IDENTITY_MISMATCH")
    output.chmod(0o700)
    return str(os.getuid()) + ":" + str(os.getgid())


def docker_call(args, timeout=120):
    env = {k: os.environ[k] for k in ("PATH", "SystemRoot", "WINDIR", "HOME") if k in os.environ}
    try:
        r = subprocess.run(["docker", "--context", "default", *args], env=env, capture_output=True, timeout=timeout, check=False)
        if len(r.stdout) + len(r.stderr) > 8388608:
            raise Rejected("TOOL_FAILED", "MANUAL_RUNTIME_FAILED")
        return r
    except (OSError, subprocess.TimeoutExpired):
        raise Rejected("TOOL_FAILED", "MANUAL_DOCKER_UNAVAILABLE") from None


def verify_redocly_image():
    try:
        context = docker_call(["context", "inspect", "default"])
        require(context.returncode == 0)
        require(strict_json(context.stdout)[0]["Endpoints"]["docker"]["Host"].startswith("unix:///"))
        result = docker_call(["image", "inspect", MANUAL_ADAPTER["image"]])
        image = strict_json(result.stdout)[0]
        require(result.returncode == 0 and image["Os"] == "linux" and image["Architecture"] == "amd64")
        expected = MANUAL_ADAPTER["image"].split("@", 1)[1]
        require(any(x.split("@")[-1] == expected for x in image["RepoDigests"]))
        require(re.fullmatch(r"sha256:[a-f0-9]{64}", image["Id"]))
        return {"image": MANUAL_ADAPTER["image"], "imageId": image["Id"], "platform": "linux-amd64"}
    except (ValueError, TypeError, KeyError, IndexError):
        raise Rejected("PROVENANCE_FAILED", "MANUAL_IMAGE_IDENTITY_MISMATCH") from None


def redocly_container(work, command, node=False):
    run_id = uuid.uuid4().hex
    cidfile = work / ("cid-" + run_id)
    label = "api01c.c0.run=" + run_id
    args = ["run", "--user", owned_container_user(work), "--pull", "never", "--rm", "--network", "none", "--read-only", "--cap-drop", "ALL",
            "--security-opt", "no-new-privileges", "--pids-limit", "128", "--memory", "512m", "--cpus", "2",
            "--tmpfs", "/tmp:rw,noexec,nosuid,size=128m", "--cidfile", str(cidfile), "--label", label,
            "--env", "REDOCLY_TELEMETRY=off", "--env", "HOME=/tmp"]
    for source, target, readonly in [(work / "input", "/input", True), (work / "guard", "/guard", True),
                                      (work / "config", "/config", True), (work / "parser", "/parser", True), (work / "out", "/out", False)]:
        args += ["--mount", f"type=bind,source={source},target={target}" + (",readonly" if readonly else "")]
    if node:
        args += ["--entrypoint", "node"]
    try:
        return docker_call([*args, MANUAL_ADAPTER["image"], *command])
    finally:
        # Timeout cleanup uses only the CID that this invocation actually created.
        # No name guessing, daemon-wide inventory, global kill or removal.
        if cidfile.exists():
            cid = cidfile.read_text().strip()
            if not re.fullmatch(r"[a-f0-9]{64}", cid):
                raise Rejected("PROVENANCE_FAILED", "MANUAL_PROVENANCE_MISMATCH")
            inspect = docker_call(["container", "inspect", cid])
            if inspect.returncode == 0:
                try:
                    meta = strict_json(inspect.stdout)[0]
                    require(meta["Id"] == cid and meta["Config"]["Labels"].get("api01c.c0.run") == run_id)
                    removed = docker_call(["container", "rm", "--force", cid])
                    require(removed.returncode == 0)
                except (ValueError, TypeError, KeyError, IndexError):
                    raise Rejected("PROVENANCE_FAILED", "MANUAL_PROVENANCE_MISMATCH") from None
            elif b"No such container" not in inspect.stderr:
                raise Rejected("TOOL_FAILED", "MANUAL_RUNTIME_FAILED")


def validation_passed(result):
    if result.returncode != 0:
        raise Rejected("VALIDATION_FAILED", "MANUAL_VALIDATION_FAILED")
    try:
        value = strict_json(result.stdout)
        if isinstance(value, list):
            problems = value
        else:
            require(isinstance(value, dict) and isinstance(value.get("problems"), list))
            require(value.get("totals", {}).get("errors", 0) == 0)
            problems = value["problems"]
        require(all(isinstance(p, dict) and p.get("severity") in {"warn", "warning", "info"} for p in problems))
    except (ValueError, TypeError, AttributeError):
        raise Rejected("VALIDATION_FAILED", "MANUAL_VALIDATION_FAILED") from None


def bundle_manual(repo, source_revision, parser_archive=None):
    """Immutable YAML + approved local refs -> required Redocly checks -> JSON.

    Actual Docker/tool execution belongs to hosted qualification, not DB-free tests.
    Returns private provenance separately; it is never automatically exported.
    """
    snapshot, contents = manual_snapshot(repo, source_revision)
    config = git_blob(repo, MANUAL_ADAPTER["trustedConfigRevision"], MANUAL_ADAPTER["configPath"])
    if digest(config) != MANUAL_ADAPTER["configSha256"]:
        raise Rejected("PROVENANCE_FAILED", "MANUAL_CONFIG_IDENTITY_MISMATCH")
    image = verify_redocly_image()
    with tempfile.TemporaryDirectory(prefix="api01c-manual-") as tmp:
        work = Path(tmp).resolve()
        for folder in ("input", "guard", "config", "out"):
            (work / folder).mkdir()
        for name, data in contents.items():
            target = work / "input" / name
            target.parent.mkdir(parents=True, exist_ok=True); target.write_bytes(data)
        parser = materialize_parser(parser_archive, work / "parser")
        (work / "guard/parser.json").write_bytes(canonical(parser))
        (work / "guard/guard.cjs").write_bytes(MANUAL_REFERENCE_GUARD.encode())
        (work / "guard/inputs.json").write_bytes(canonical(snapshot))
        (work / "config/redocly.yaml").write_bytes(config)
        preflight = redocly_container(work, ["/guard/guard.cjs"], node=True)
        if preflight.returncode != 0:
            raise Rejected("VALIDATION_FAILED", "MANUAL_REFERENCE_GUARD_FAILED", guard_observation(preflight))
        try:
            guard = strict_json(read_file(work / "out/reference-guard.json"))
            require(guard["parserVersion"] == PARSER["version"] and guard["parserArchiveSha256"] == PARSER["sha256"] and guard["parserManifestSha256"] == PARSER["manifestSha256"])
            require(guard["schemaVersion"] == 1 and guard["files"] == [{"path": f["path"], "sha256": f["sha256"]} for f in snapshot["files"]])
            require(isinstance(guard["references"], list) and isinstance(guard["parserVersion"], str))
            for ref in guard["references"]:
                require(set(ref) == {"from", "target", "sha256"} and ref["from"] in contents and ref["target"] in contents)
                require(ref["sha256"] == digest(contents[ref["target"]]))
        except (ValueError, TypeError, KeyError):
            raise Rejected("PROVENANCE_FAILED", "MANUAL_PROVENANCE_MISMATCH") from None
        version = redocly_container(work, ["--version"])
        if version.returncode != 0 or version.stdout.strip() != b"2.81.0":
            raise Rejected("PROVENANCE_FAILED", "MANUAL_IMAGE_IDENTITY_MISMATCH")
        common = ["--config", "/config/redocly.yaml"]
        lint = redocly_container(work, ["lint", "/input/docker/swagger/openapi.yaml", *common, "--format=json", "--max-problems", "10000"])
        validation_passed(lint)
        bundled = redocly_container(work, ["bundle", "/input/docker/swagger/openapi.yaml", *common, "--output", "/out/manual.json"])
        if bundled.returncode != 0:
            raise Rejected("VALIDATION_FAILED", "MANUAL_VALIDATION_FAILED")
        json_data = read_file(work / "out/manual.json")
        validate_document(json_data)
        lint_json = redocly_container(work, ["lint", "/out/manual.json", *common, "--format=json", "--max-problems", "10000"])
        validation_passed(lint_json)
        for name, data in contents.items():
            if (work / "input" / name).read_bytes() != data:
                raise Rejected("PROVENANCE_FAILED", "MANUAL_PROVENANCE_MISMATCH")
        if (work / "config/redocly.yaml").read_bytes() != config or (work / "out/manual.json").read_bytes() != json_data:
            raise Rejected("PROVENANCE_FAILED", "MANUAL_PROVENANCE_MISMATCH")
        provenance = {"source": snapshot, "referencedFiles": guard["references"],
                      "sourceYamlSha256": digest(contents["docker/swagger/openapi.yaml"]),
                      "config": {"revision": MANUAL_ADAPTER["trustedConfigRevision"], "path": MANUAL_ADAPTER["configPath"], "sha256": digest(config)},
                      "validatorBundler": {**image, "version": "2.81.0", "parserVersion": guard["parserVersion"], "guardSha256": digest(MANUAL_REFERENCE_GUARD.encode()), "parserArchiveSha256": PARSER["sha256"], "parserManifestSha256": PARSER["manifestSha256"]},
                      "validation": {"yamlExit": lint.returncode, "yamlReportSha256": digest(lint.stdout), "jsonExit": lint_json.returncode, "jsonReportSha256": digest(lint_json.stdout)},
                      "bundleSha256": digest(json_data), "comparison": "NOT_EXECUTED_BY_ADAPTER"}
        return json_data, provenance


def validate_document(data):
    """JSON/internal-reference preflight; the pinned validator still runs afterwards."""
    try:
        doc = strict_json(data)
    except (ValueError, UnicodeError, RecursionError):
        raise Rejected("VALIDATION_FAILED", "JSON_REQUIRED_OR_INVALID") from None
    try:
        require(isinstance(doc, dict) and isinstance(doc.get("openapi"), str) and re.fullmatch(r"3\.0\.\d+", doc["openapi"]))
        require(isinstance(doc["info"]["title"], str) and doc["info"]["title"])
        require(isinstance(doc["info"]["version"], str) and doc["info"]["version"])
        require(isinstance(doc["paths"], dict))
        operations = set()
        for path, item in doc["paths"].items():
            require(path.startswith("/") and isinstance(item, dict))
            for method, op in item.items():
                if method in {"get", "put", "post", "delete", "options", "head", "patch", "trace"}:
                    require(isinstance(op, dict) and isinstance(op.get("responses"), dict) and op["responses"])
                    if "operationId" in op:
                        require(isinstance(op["operationId"], str) and op["operationId"] not in operations)
                        operations.add(op["operationId"])
        def walk(value):
            if isinstance(value, dict):
                if "$ref" in value:
                    ref = value["$ref"]
                    if not isinstance(ref, str) or not (ref == "#" or ref.startswith("#/")):
                        raise Rejected("VALIDATION_FAILED", "EXTERNAL_REFERENCE_REJECTED")
                    target = doc
                    if ref != "#":
                        for token in ref[2:].split("/"):
                            require(not re.search(r"~(?![01])", token))
                            token = token.replace("~1", "/").replace("~0", "~")
                            target = target[int(token)] if isinstance(target, list) else target[token]
                for v in value.values():
                    walk(v)
            elif isinstance(value, list):
                for v in value:
                    walk(v)
        walk(doc)
        return doc
    except (AssertionError, KeyError, TypeError, ValueError, IndexError, RecursionError):
        raise Rejected("VALIDATION_FAILED", "INVALID_DOCUMENT_OR_UNRESOLVED_REFERENCE") from None


def extract_tool(archive, platform, work):
    if platform not in PINS:
        raise Rejected("TOOL_FAILED", "UNSUPPORTED_PLATFORM")
    asset, pinned, member = PINS[platform]
    data = read_file(archive, 100 * 1024 * 1024)
    if Path(archive).name != asset or digest(data) != pinned:
        raise Rejected("PROVENANCE_FAILED", "TOOL_ARCHIVE_IDENTITY_MISMATCH")
    try:
        import io
        with tarfile.open(fileobj=io.BytesIO(data), mode="r:gz") as tar:
            matches = [m for m in tar.getmembers() if m.name == member]
            if len(matches) != 1 or not matches[0].isfile() or matches[0].size > 100 * 1024 * 1024:
                raise ValueError("invalid member")
            binary = tar.extractfile(matches[0]).read()
    except (tarfile.TarError, OSError, ValueError):
        raise Rejected("PROVENANCE_FAILED", "TOOL_ARCHIVE_INVALID") from None
    target = work / member
    target.write_bytes(binary)
    target.chmod(0o700)
    return target, {"archiveSha256": pinned, "binarySha256": digest(binary)}


def tool_command(tool, args, config):
    # Pinned upstream Test_Version exercises standalone -v. Semantic commands
    # retain the explicit trusted config; no ambient config/env fallback.
    if args in (["--version"], ["-v"]):
        return [str(tool), "-v"]
    return [str(tool), *args, "--config", str(config)]


def guard_observation(result):
    reason = "DOCKER_INVOCATION" if result.returncode in {125, 126, 127} else "GUARD_UNCLASSIFIED"
    try:
        value = strict_json(result.stdout)
        require(set(value) == {"stage"} and value["stage"] in PROCESS_REASONS and value["stage"].startswith("GUARD_"))
        reason = value["stage"]
        require((result.returncode == 0) == (reason == "GUARD_OK"))
        require(not result.stderr.strip())
    except (ValueError, TypeError, UnicodeError):
        if result.returncode not in {125, 126, 127}: reason = "GUARD_UNCLASSIFIED"
    return process_diagnostic("REFERENCE_GUARD", [0], result.returncode, result.stdout, result.stderr, reason)


def execute(tool, args, work, policy):
    # No caller environment, proxies, Go/oasdiff configuration, HOME or Git credentials.
    # Explicit empty config also prevents cwd default lookup and ambient ignores.
    env = {k: os.environ[k] for k in ("SystemRoot", "WINDIR") if k in os.environ}
    env.update({"HOME": str(work), "USERPROFILE": str(work), "TMP": str(work), "TEMP": str(work), "LANG": "C", "TZ": "UTC"})
    config = work / "fixed-config.json"
    config.write_bytes(b"{}\n")
    if digest(tool.read_bytes()) != policy["_binarySha256"]:
        raise Rejected("PROVENANCE_FAILED", "TOOL_BYTES_CHANGED")
    try:
        with tempfile.TemporaryFile() as out, tempfile.TemporaryFile() as err:
            r = subprocess.run(tool_command(tool, args, config), cwd=work, env=env,
                               stdout=out, stderr=err, timeout=policy["timeoutSeconds"], check=False)
            if out.tell() > policy["maxOutputBytes"] or err.tell() > policy["maxOutputBytes"]:
                raise Rejected("TOOL_FAILED", "TOOL_OUTPUT_LIMIT")
            out.seek(0); err.seek(0)
            stdout, stderr = out.read(), err.read()
    except subprocess.TimeoutExpired:
        raise Rejected("TOOL_FAILED", "TOOL_TIMEOUT") from None
    except OSError:
        raise Rejected("TOOL_FAILED", "TOOL_EXECUTION_BLOCKED_OR_MISSING") from None
    category = "VERSION" if args in (["--version"], ["-v"]) else {"breaking": "BREAKING", "diff": "DIFF", "validate": "VALIDATE"}.get(args[0], "HELP")
    diagnostic = process_diagnostic(category, [0] if category in {"VERSION", "DIFF"} else [0, 1], r.returncode, stdout, stderr,
                                    "UNEXPECTED_TOOL_DIAGNOSTIC" if stderr.strip() else "OBSERVED")
    policy.setdefault("_diagnostics", []).append(diagnostic)
    if stderr.strip():
        raise Rejected("UNKNOWN", "UNEXPECTED_TOOL_DIAGNOSTIC", diagnostic)
    return r.returncode, stdout


def parse_findings(data, allowed_keys):
    try:
        rows = strict_json(data)
        require(isinstance(rows, list) and len(rows) <= 10000)
        for row in rows:
            require(isinstance(row, dict) and set(row) <= allowed_keys)
            require(isinstance(row.get("id"), str) and row["id"])
            require(type(row.get("level")) is int and row["level"] in {1, 2, 3})
        return rows
    except (ValueError, TypeError, AssertionError, RecursionError):
        raise Rejected("UNKNOWN", "UNSUPPORTED_TOOL_RESULT_SCHEMA") from None


def classify_breaking(exit_code, output):
    if exit_code not in (0, 1):
        raise Rejected("TOOL_FAILED", "UNEXPECTED_TOOL_EXIT")
    rows = parse_findings(output, CHANGE_KEYS)
    if any(r["level"] == 1 for r in rows):
        raise Rejected("UNKNOWN", "UNEXPECTED_BREAKING_SEVERITY")
    if exit_code != int(bool(rows)):
        raise Rejected("UNKNOWN", "EXIT_RESULT_CONTRADICTION")
    outcome = "BREAKING" if any(r["level"] == 3 for r in rows) else "UNKNOWN" if rows else "NON_BREAKING_DECLARED_CONTRACT"
    changes = [{"severity": {2: "WARN", 3: "ERR"}[r["level"]],
                "id": digest(canonical({"rule": r["id"], "section": r.get("section"), "method": r.get("operation"), "path": r.get("path"), "fingerprint": r.get("fingerprint")}))} for r in rows]
    changes.sort(key=lambda x: (x["id"], x["severity"]))
    return outcome, changes


def compare(policy_bytes, policy_sha, base, candidate, base_sha, candidate_sha, archive, platform):
    """Returns schema-bound data only. Test doubles of execute are not tool qualification."""
    receipt = {"schemaVersion": 1, "scope": "C0_QUALIFICATION_ONLY", "outcome": "UNKNOWN", "code": "UNCOMPLETED",
               "policySha256": digest(policy_bytes), "baseSha256": digest(base), "candidateSha256": digest(candidate),
               "tool": {}, "childExits": [], "changes": []}
    policy = None
    try:
        policy = policy_from_bytes(policy_bytes, policy_sha)
        if not HEX.fullmatch(base_sha) or not HEX.fullmatch(candidate_sha) or digest(base) != base_sha or digest(candidate) != candidate_sha:
            raise Rejected("PROVENANCE_FAILED", "SPEC_HASH_MISMATCH")
        if max(len(base), len(candidate)) > policy["maxInputBytes"]:
            raise Rejected("VALIDATION_FAILED", "SPEC_TOO_LARGE")
        validate_document(base); validate_document(candidate)
        # All subprocess-visible paths and bytes are owned, fresh, local and stable.
        with tempfile.TemporaryDirectory(prefix="api01c-c0-") as temporary:
            work = Path(temporary).resolve()
            tool, identity = extract_tool(archive, platform, work)
            receipt["tool"] = identity
            policy["_binarySha256"] = identity["binarySha256"]
            rc, out = execute(tool, ["--version"], work, policy)
            receipt["childExits"].append(rc)
            if rc != 0 or not re.fullmatch(rb"oasdiff version 1\.42\.0\s*", out):
                raise Rejected("TOOL_FAILED", "TOOL_VERSION_UNQUALIFIED")
            inputs = [work / "base.json", work / "candidate.json"]
            for path, data in zip(inputs, (base, candidate)):
                path.write_bytes(data)
                rc, out = execute(tool, ["validate", "--format", "json", "--fail-on", "WARN", "--allow-external-refs=false", str(path)], work, policy)
                receipt["childExits"].append(rc)
                if rc not in (0, 1):
                    raise Rejected("TOOL_FAILED", "VALIDATOR_TOOL_EXIT")
                findings = parse_findings(out, FINDING_KEYS)
                has_failure = any(r["level"] >= 2 for r in findings)
                if rc != int(has_failure):
                    raise Rejected("UNKNOWN", "VALIDATOR_EXIT_CONTRADICTION")
                if has_failure:
                    raise Rejected("VALIDATION_FAILED", "TOOL_VALIDATION_FINDINGS")
            rc, out = execute(tool, ["breaking", "--format", "json", "--fail-on", "WARN", "--allow-external-refs=false", *(str(p) for p in inputs)], work, policy)
            receipt["childExits"].append(rc)
            receipt["outcome"], receipt["changes"] = classify_breaking(rc, out)
            # Structural differences are diagnostic, not an independent semantic detector.
            rc, out = execute(tool, ["diff", "--format", "json", "--allow-external-refs=false", *(str(p) for p in inputs)], work, policy)
            receipt["childExits"].append(rc)
            try:
                diff = strict_json(out)
                require(rc == 0 and isinstance(diff, dict)
                        and set(diff) <= {"extensions", "openAPI", "info", "paths", "webhooks", "endpoints", "security", "servers", "tags", "externalDocs", "components", "jsonSchemaDialect"}
                        and all(isinstance(value, dict) for value in diff.values()))
            except (ValueError, TypeError, AssertionError):
                raise Rejected("UNKNOWN", "UNSUPPORTED_DIFF_RESULT") from None
            receipt["diffEmpty"] = not bool(diff)
            for path, data in zip(inputs, (base, candidate)):
                if path.read_bytes() != data:
                    raise Rejected("PROVENANCE_FAILED", "INPUT_BYTES_CHANGED")
            receipt["code"] = "DECLARED_DOCUMENTS_ONLY"
    except Rejected as error:
        if error.diagnostic is not None:
            receipt["childExits"].append(error.diagnostic["observedExit"])
        receipt.update(outcome=error.outcome, code=error.code, changes=[])
        receipt.pop("diffEmpty", None)
    if policy and policy.get("_diagnostics"):
        receipt["executionDiagnostics"] = policy["_diagnostics"]
    return receipt


def report_bytes(receipt):
    """No tool text, raw paths, schemas, examples or source snippets leave this API."""
    allowed = {"schemaVersion", "scope", "outcome", "code", "policySha256", "baseSha256", "candidateSha256", "tool", "childExits", "changes", "diffEmpty", "manualInputs", "executionDiagnostics"}
    if not isinstance(receipt, dict) or set(receipt) - allowed or receipt.get("outcome") not in OUTCOMES:
        raise Rejected("AUDIT_FAILED", "REPORT_SCHEMA_REJECTED")
    required = allowed - {"diffEmpty", "manualInputs", "executionDiagnostics"}
    if (not required <= set(receipt) or receipt["schemaVersion"] != 1
            or receipt["scope"] != "C0_QUALIFICATION_ONLY"
            or not isinstance(receipt["changes"], list) or len(receipt["changes"]) > 10000
            or not isinstance(receipt["childExits"], list)
            or len(receipt["childExits"]) > 5
            or any(type(x) is not int or not -2147483648 <= x <= 4294967295 for x in receipt["childExits"])
            or ("diffEmpty" in receipt and type(receipt["diffEmpty"]) is not bool)):
        raise Rejected("AUDIT_FAILED", "REPORT_SCHEMA_REJECTED")
    if "executionDiagnostics" in receipt:
        try:
            require(isinstance(receipt["executionDiagnostics"], list) and len(receipt["executionDiagnostics"]) <= 5)
            for row in receipt["executionDiagnostics"]: validate_process_diagnostic(row)
        except (ValueError, TypeError, KeyError):
            raise Rejected("AUDIT_FAILED", "REPORT_SCHEMA_REJECTED") from None
    for change in receipt["changes"]:
        if set(change) != {"id", "severity"} or not HEX.fullmatch(change["id"]) or change["severity"] not in {"WARN", "ERR"}:
            raise Rejected("AUDIT_FAILED", "REPORT_CHANGE_REJECTED")
    # Code is selected by this module, never copied from tool text.
    if receipt["code"] not in SAFE_CODES:
        raise Rejected("AUDIT_FAILED", "REPORT_CODE_REJECTED")
    for key in ("policySha256", "baseSha256", "candidateSha256"):
        if not HEX.fullmatch(receipt[key]):
            raise Rejected("AUDIT_FAILED", "REPORT_HASH_REJECTED")
    if set(receipt["tool"]) not in (set(), {"archiveSha256", "binarySha256"}) or any(not HEX.fullmatch(v) for v in receipt["tool"].values()):
        raise Rejected("AUDIT_FAILED", "REPORT_TOOL_REJECTED")
    if "manualInputs" in receipt:
        try:
            require(isinstance(receipt["manualInputs"], list) and len(receipt["manualInputs"]) == 2)
            hashes = {"sourceYamlSha256", "sourceManifestSha256", "referencedManifestSha256", "configSha256", "validatorImageSha256", "bundleSha256", "yamlValidationReportSha256", "jsonValidationReportSha256", "guardSha256", "parserArchiveSha256", "parserManifestSha256"}
            for item in receipt["manualInputs"]:
                require(set(item) == hashes | {"sourceRevision", "configRevision", "validatorVersion"})
                require(all(isinstance(item[k], str) and HEX.fullmatch(item[k]) for k in hashes))
                require(all(re.fullmatch(r"[a-f0-9]{40}", item[k]) for k in ("sourceRevision", "configRevision")))
                require(item["validatorVersion"] == "2.81.0" and item["configSha256"] == MANUAL_ADAPTER["configSha256"])
                require(item["parserArchiveSha256"] == PARSER["sha256"] and item["parserManifestSha256"] == PARSER["manifestSha256"])
                require(item["validatorImageSha256"] == MANUAL_ADAPTER["image"].split("sha256:")[1])
        except (ValueError, TypeError, KeyError):
            raise Rejected("AUDIT_FAILED", "REPORT_SCHEMA_REJECTED") from None
    result = {k: v for k, v in receipt.items() if k != "changes"}
    return {"result.json": canonical(result), "changes.json": canonical({"schemaVersion": 1, "changes": receipt["changes"]}),
            "summary.md": f"C0 qualification only\n\nOutcome: {receipt['outcome']}\nCode: {receipt['code']}\nChanges: {len(receipt['changes'])}\n\nNo runtime, consumer or security acceptance; no enforcement.\n".encode()}


def write_reports(receipt, destination):
    reports = report_bytes(receipt)
    destination = Path(destination)
    if destination.exists() or any(p.is_symlink() for p in destination.parents):
        raise Rejected("AUDIT_FAILED", "FRESH_REPORT_DIRECTORY_REQUIRED")
    destination.mkdir(parents=True)
    for name, data in reports.items():
        with (destination / name).open("xb") as stream:
            stream.write(data)


def compare_manual(policy_bytes, policy_sha, repo, base_revision, candidate_revision, archive, platform, provenance_sink=None, parser_archive=None):
    """C0 reviewed seed policy + immutable manual objects; never B candidates."""
    policy_from_bytes(policy_bytes, policy_sha)
    base, base_provenance = bundle_manual(repo, base_revision, parser_archive)
    candidate, candidate_provenance = bundle_manual(repo, candidate_revision, parser_archive)
    if provenance_sink is not None:
        provenance_sink.extend((base_provenance, candidate_provenance))
    receipt = compare(policy_bytes, policy_sha, base, candidate, digest(base), digest(candidate), archive, platform)
    receipt["manualInputs"] = []
    for p in (base_provenance, candidate_provenance):
        receipt["manualInputs"].append({"sourceRevision": p["source"]["revision"], "sourceYamlSha256": p["sourceYamlSha256"],
            "sourceManifestSha256": p["source"]["manifestSha256"], "referencedManifestSha256": digest(canonical(p["referencedFiles"])),
            "configRevision": p["config"]["revision"], "configSha256": p["config"]["sha256"],
            "validatorImageSha256": p["validatorBundler"]["image"].split("sha256:")[1], "validatorVersion": p["validatorBundler"]["version"],
            "guardSha256": p["validatorBundler"]["guardSha256"], "parserArchiveSha256": p["validatorBundler"]["parserArchiveSha256"], "parserManifestSha256": p["validatorBundler"]["parserManifestSha256"], "bundleSha256": p["bundleSha256"],
            "yamlValidationReportSha256": p["validation"]["yamlReportSha256"], "jsonValidationReportSha256": p["validation"]["jsonReportSha256"]})
    return receipt


def compare_immutable(repo, base_revision, candidate_revision, policy_sha, archive, platform, parser_archive=None):
    """Baseline-owned policy path: no seed or candidate-controlled fallback."""
    load_baseline_policy(repo, base_revision, candidate_revision, policy_sha)
    policy_bytes = git_blob(repo, base_revision, POLICY_PATH)
    return compare_manual(policy_bytes, policy_sha, repo, base_revision, candidate_revision, archive, platform, parser_archive=parser_archive)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["qualify", "compare", "manual"])
    for name in ("policy-sha256", "tool-archive", "platform", "report-dir"):
        parser.add_argument("--" + name, required=True)
    for name in ("policy", "base", "base-sha256", "candidate", "candidate-sha256", "repo", "base-revision", "candidate-revision", "parser-archive"):
        parser.add_argument("--" + name)
    args = parser.parse_args()
    local = (args.policy, args.base, args.base_sha256, args.candidate, args.candidate_sha256)
    immutable = (args.repo, args.base_revision, args.candidate_revision)
    if args.action == "qualify" and (not all(local) or any(immutable)):
        parser.error("qualify requires local inputs and independent digests, no revision options")
    if args.action == "compare" and (not all(immutable) or any(local)):
        parser.error("compare requires immutable Git inputs, no local or candidate policy override")
    if args.action == "manual" and (not all(immutable) or not args.policy or any(local[1:])):
        parser.error("manual requires reviewed seed policy digest and immutable Git inputs only")
    try:
        if args.action == "compare":
            receipt = compare_immutable(args.repo, args.base_revision, args.candidate_revision, args.policy_sha256,
                                        args.tool_archive, args.platform, parser_archive=args.parser_archive)
        elif args.action == "manual":
            receipt = compare_manual(read_file(args.policy), args.policy_sha256, args.repo, args.base_revision,
                                     args.candidate_revision, args.tool_archive, args.platform, parser_archive=args.parser_archive)
        else:
            receipt = compare(read_file(args.policy), args.policy_sha256, read_file(args.base), read_file(args.candidate),
                              args.base_sha256, args.candidate_sha256, args.tool_archive, args.platform)
        write_reports(receipt, args.report_dir)
        print(receipt["outcome"])
        return 0 if receipt["outcome"] == "NON_BREAKING_DECLARED_CONTRACT" else 1
    except (Rejected, OSError):
        print("C0_INPUT_OR_REPORT_REJECTED")
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
