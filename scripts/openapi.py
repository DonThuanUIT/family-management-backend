"""API-01A private generation: fixed launcher, independent runs, fail-closed comparison."""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import sys
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("api01_launcher", ROOT / "scripts/test-db.py")
launcher = importlib.util.module_from_spec(spec)
spec.loader.exec_module(launcher)
METHODS = {"get", "post", "put", "patch", "delete", "head", "options", "trace"}


def pairs_unique(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate JSON member")
        result[key] = value
    return result


def load(path):
    return json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=pairs_unique)


def canonical(document):
    # Sort object members only: array order and every semantic field remain intact.
    return (json.dumps(document, ensure_ascii=False, sort_keys=True, indent=2, allow_nan=False) + "\n").encode("utf-8")


def digest(data):
    return hashlib.sha256(data).hexdigest()


def validate(document):
    if not str(document.get("openapi", "")).startswith("3.0."):
        raise ValueError("Actual OpenAPI 3.0 required; no header rewriting")
    ids = []
    operations = operations_by_route(document)
    if not operations:
        raise ValueError("No generated operations")
    for operation in operations.values():
        value = operation.get("operationId")
        if not isinstance(value, str) or not value:
            raise ValueError("Missing operation ID")
        ids.append(value)
    if len(ids) != len(set(ids)):
        raise ValueError("Duplicate operation ID")
    refs = 0
    def visit(node):
        nonlocal refs
        if isinstance(node, dict):
            if "$ref" in node:
                refs += 1
                ref = node["$ref"]
                if not isinstance(ref, str) or not ref.startswith("#/"):
                    raise ValueError("External or unsupported reference")
                target = document
                for part in ref[2:].split("/"):
                    key = part.replace("~1", "/").replace("~0", "~")
                    target = target[int(key)] if isinstance(target, list) else target[key]
            for value in node.values(): visit(value)
        elif isinstance(node, list):
            for value in node: visit(value)
    visit(document)
    return {"paths": len(document.get("paths", {})), "operations": len(operations),
            "schemas": len(document.get("components", {}).get("schemas", {})), "references": refs,
            "unresolvedReferences": 0}


def operations_by_route(document):
    result = {}
    for path, item in document.get("paths", {}).items():
        for method, operation in item.items():
            if method in METHODS:
                servers = operation.get("servers", item.get("servers", document.get("servers", [{"url": "/"}])))
                bases = set()
                for server in servers:
                    url = server["url"]
                    for name, variable in server.get("variables", {}).items():
                        url = url.replace("{" + name + "}", str(variable["default"]))
                    if "{" in url or "}" in url: raise ValueError("Unresolved server variable")
                    bases.add(urlsplit(url).path.rstrip("/"))
                if len(bases) != 1: raise ValueError("Ambiguous server base paths")
                effective_path = next(iter(bases)) + path
                key = method.upper() + " " + re.sub(r"\{[^}]+\}", "{}", effective_path)
                if key in result: raise ValueError("Ambiguous normalized operation")
                result[key] = operation
    return result


def differences(manual, generated, inventory):
    old, new = operations_by_route(manual), operations_by_route(generated)
    actual = {r["method"] + " " + re.sub(r"\{[^}]+\}", "{}", r["path"])
              for r in inventory["mappings"] if r["classification"] == "primary-candidate-private"}
    changed = {}
    # This is an initial structural comparison, not a claim of contract parity.
    for key in sorted(old.keys() & new.keys()):
        categories = [field for field in sorted(old[key].keys() | new[key].keys()) if old[key].get(field) != new[key].get(field)]
        if categories: changed[key] = categories
    before = manual.get("components", {}).get("schemas", {})
    after = generated.get("components", {}).get("schemas", {})
    return {"manualOnly": sorted(old.keys() - new.keys()), "generatedOnly": sorted(new.keys() - old.keys()),
            "runtimeMissingFromGenerated": sorted(actual - new.keys()), "generatedMissingFromRuntime": sorted(new.keys() - actual),
            "undocumentedPrimary": sorted(actual - old.keys()),
            "legacyMappings": [r for r in inventory["mappings"] if r["classification"] == "legacy-alias"],
            "changedOperations": changed,
            "schemaOnlyManual": sorted(before.keys() - after.keys()), "schemaOnlyGenerated": sorted(after.keys() - before.keys()),
            "changedSharedSchemas": sorted(k for k in before.keys() & after.keys() if before[k] != after[k]),
            "limitations": ["Initial structural comparison only; generic/error/security/schema parity requires API-01B.",
                            "Authorization expressions in runtime inventory are not inferred OpenAPI security guarantees."]}


def source_fingerprint():
    # Include dirty tracked and approved untracked source inputs, never .env or build outputs.
    paths = [ROOT / path for path in ("build.gradle.kts", "settings.gradle.kts", "scripts/openapi.py",
             "scripts/test-db.py", "ci/validate-openapi.sh", "ci/redocly.yaml", "docker/swagger/openapi.yaml")]
    for directory in ("src/main", "src/test", "src/openapi", "gradle"):
        paths.extend(p for p in (ROOT / directory).rglob("*") if p.is_file())
    return digest(canonical({p.relative_to(ROOT).as_posix(): digest(p.read_bytes()) for p in sorted(set(paths))}))


def dependency_fingerprint():
    # Actual resolved execution classpath, not dependency declarations or machine-specific paths.
    entries = (ROOT / "build/api01/child-classpath.txt").read_text().split(os.pathsep)
    artifacts = {}
    for entry in entries:
        path = Path(entry)
        if path.is_file(): artifacts[path.name] = digest(path.read_bytes())
    if not artifacts: raise ValueError("Resolved generation artifact inventory missing")
    return digest(canonical(artifacts))


def generation(image):
    fingerprint = source_fingerprint()
    result = launcher.capture([sys.executable, "-X", "utf8", "-B", str(ROOT / "scripts/test-db.py"),
                               "generate-openapi", "--image", image], env=launcher.child_environment(), timeout=1500)
    output = result.stdout + result.stderr
    # Keep private logs in ignored build; never echo arbitrary application logs.
    if launcher.SENSITIVE.search(output.encode()):
        raise ValueError("Sensitive generation output refused")
    receipts = [json.loads(line[len("CI02_RESULT "):]) for line in output.splitlines() if line.startswith("CI02_RESULT ")]
    if result.returncode or len(receipts) != 1:
        log = ROOT / "build/openapi/failed-generation.log"
        log.parent.mkdir(parents=True, exist_ok=True)
        log.write_text(output, encoding="utf-8")
        raise ValueError("Generation failed; inspect private failed-generation.log")
    receipt = receipts[0]
    run_id = receipt.get("runId", "")
    if not re.fullmatch(r"[a-f0-9]{16}", run_id) or receipt.get("tests") != 1 or receipt.get("failures") or receipt.get("errors"):
        raise ValueError("Incomplete generation test receipt")
    if "CI01_CONTAINER_REMOVED " + receipt["containerId"] not in output or "CI01_NETWORK_REMOVED " not in output:
        raise ValueError("Generation cleanup not proven")
    out = ROOT / "build/openapi" / run_id
    metadata = load(out / "generation-result.json")
    data = (out / "openapi.json").read_bytes()
    if metadata != {"status": "PASS", "runId": run_id, "specSha256": digest(data)} or source_fingerprint() != fingerprint:
        raise ValueError("Stale/tampered output or changed source")
    document = load(out / "openapi.json")
    counts = validate(document)
    dependencies = dependency_fingerprint()
    (out / "openapi.canonical.json").write_bytes(canonical(document))
    (out / "launcher.log").write_text(output, encoding="utf-8")
    (out / "provenance.json").write_bytes(canonical({"run": receipt, "sourceFingerprint": fingerprint, "dependencyFingerprint": dependencies,
            "rawSha256": digest(data), "canonicalSha256": digest(canonical(document)), "counts": counts}))
    return out, document, fingerprint, receipt, dependencies


def generate(image):
    status = ROOT / "build/openapi/comparison.json"
    status.parent.mkdir(parents=True, exist_ok=True)
    status.write_bytes(canonical({"status": "BLOCKED"}))
    launcher.select_image(image)
    first = generation(image)
    second = generation(image)
    if first[3]["runId"] == second[3]["runId"] or first[3]["containerId"] == second[3]["containerId"]:
        raise ValueError("Independent disposable runs required")
    if first[2] != second[2] or first[4] != second[4] or canonical(first[1]) != canonical(second[1]):
        raise ValueError("Independent generation is not deterministic")
    bash = shutil.which("bash")
    if not bash: raise ValueError("Bash required for pinned Redocly adapter")
    for out, document, _, _, _ in (first, second):
        # Posix path conversion is delegated to Git Bash; no arbitrary validator path is accepted.
        result = launcher.capture([bash, "ci/validate-openapi.sh", "--generated", out.name], env=launcher.child_environment(), timeout=300)
        if result.returncode: raise ValueError("Required Redocly generated validation failed")
        diff = differences(load(out / "validation/manual.json"), document, load(out / "inventory.json"))
        if diff["runtimeMissingFromGenerated"] or diff["generatedMissingFromRuntime"]:
            raise ValueError("Generated/runtime operation inventory mismatch")
        (out / "initial-differences.json").write_bytes(canonical(diff))
    status.write_bytes(canonical({"status": "PASS", "runIds": [first[0].name, second[0].name],
            "canonicalSha256": digest(canonical(first[1])), "sourceFingerprint": first[2], "dependencyFingerprint": first[4]}))
    print("API01 private independent generation PASS: " + first[0].name + " " + second[0].name)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["generate"])
    parser.add_argument("--repeat", type=int, choices=[2], default=2)
    parser.add_argument("--image", required=True)
    args = parser.parse_args()
    try:
        with launcher.termination_signals(): generate(args.image)
        return 0
    except (Exception, launcher.RunInterrupted, KeyboardInterrupt):
        print("API01 failed closed; private evidence remains unpromoted", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
