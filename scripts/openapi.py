"""API-01A private generation: fixed launcher, independent runs, fail-closed comparison."""
import argparse
import copy
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import xml.etree.ElementTree as ET
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("api01_launcher", ROOT / "scripts/test-db.py")
launcher = importlib.util.module_from_spec(spec)
spec.loader.exec_module(launcher)
METHODS = {"get", "post", "put", "patch", "delete", "head", "options", "trace"}


WITNESS_GUARDS={"NOT_STARTED","VERIFIED","FIXTURE_SOURCE","DEPENDENCY_IDENTITY","HISTORICAL_BOUNDARY","SOURCE_TRANSFORM","HISTORICAL_SOURCE_CHANGED","SOURCE_RUNTIME","RUNTIME_INVENTORY","OPERATION_INVENTORY","SNAPSHOT_MISSING","FIXTURE_AUDIT","FIXTURE_INVOCATION","JUNIT_IDENTITY","POINTER_REPRESENTATION","RELATED_PROVENANCE","MANUAL_ANCHOR","METADATA_APPLY","DUPLICATE_METADATA","PENDING_INVENTORY","CANDIDATE_VALIDATION","DETERMINISM","FINAL_AUDIT","UNKNOWN_REFUSAL"}
WITNESS_FUNCTIONS={"validate_boundary","refresh_metadata","fixture_receipt_chain","r2_related_fixture","r2_metadata_value","current_manual","apply_metadata","review_run","verify_ci","verify_current_runtime_audits","checked_source_identity"}
WITNESS_SLOT=None


class WitnessRefusal(ValueError):
    def __init__(self,guard):
        if guard not in WITNESS_GUARDS:raise ValueError("Unknown witness guard")
        self.guard=guard;super().__init__(guard)


def new_witness_evidence():
    return {"state":"UNKNOWN","guard":"NOT_STARTED","function":"refresh_metadata","runId":"","fixtureRunId":"","reviewed":0,"eligible":0,"held":0,"partialFiles":0,"applied":0,"chainsVerified":0,"heldReasons":{},"entryHashes":[],"sourceHash":""}


def validate_witness_evidence(value,slot):
    if not isinstance(value,dict) or set(value)!=set(new_witness_evidence()) or value['state'] not in {'UNKNOWN','PASS','FAIL'} or value['guard'] not in WITNESS_GUARDS or value['function'] not in WITNESS_FUNCTIONS:raise ValueError("Unsafe witness diagnostic schema")
    for key,pattern in [('runId',r'(?:[a-f0-9]{16})?'),('fixtureRunId',r'(?:[a-f0-9]{16})?'),('sourceHash',r'(?:[a-f0-9]{64})?')]:
        if not isinstance(value[key],str) or not re.fullmatch(pattern,value[key]):raise ValueError("Unsafe witness diagnostic identity")
    for key in ('reviewed','eligible','held','partialFiles','applied','chainsVerified'):
        if type(value[key])!=int or not 0<=value[key]<=176:raise ValueError("Unsafe witness count")
    if value['eligible']+value['held']>value['reviewed'] or value['applied']>value['eligible'] or value['chainsVerified']>value['applied'] or value['partialFiles']<value['eligible']:raise ValueError("Inconsistent witness count")
    if not isinstance(value['heldReasons'],dict) or not set(value['heldReasons'])<=WITNESS_GUARDS or any(type(v)!=int or not 0<=v<=176 for v in value['heldReasons'].values()) or sum(value['heldReasons'].values())!=value['held']:raise ValueError("Unsafe held witness reasons")
    if not isinstance(value['entryHashes'],list) or len(value['entryHashes'])>16 or len(set(value['entryHashes']))!=len(value['entryHashes']) or any(not isinstance(v,str) or not re.fullmatch('[a-f0-9]{64}',v) for v in value['entryHashes']):raise ValueError("Unsafe witness entry identity")
    if value['state']=='PASS' and (value['guard']!='VERIFIED' or value['held'] or (slot!='final' and any(value[k]!=176 for k in ('reviewed','eligible','partialFiles','applied','chainsVerified')))):raise ValueError("Unsupported witness pipeline success")
    return value


def witness_note(**values):
    if WITNESS_SLOT is None:return
    state=diagnostic_state();record=state['witnessEvidence'].setdefault(WITNESS_SLOT,new_witness_evidence())
    if record['state']=='FAIL':values={k:v for k,v in values.items() if k not in {'state','guard','function'}}
    record.update(values);validate_witness_evidence(record,WITNESS_SLOT);store_diagnostic(state)


def witness_call(guard,action,function):
    witness_note(guard=guard,function=function)
    try:return action()
    except WitnessRefusal as error:
        witness_note(state='FAIL',guard=error.guard,function=function);raise
    except Exception:
        witness_note(state='FAIL',guard=guard,function=function);raise WitnessRefusal(guard) from None


def with_witness_slot(slot,action):
    global WITNESS_SLOT
    if slot not in {'candidate-one','candidate-two','final'}:raise ValueError("Unknown witness slot")
    previous=WITNESS_SLOT;WITNESS_SLOT=slot
    try:return action()
    except WitnessRefusal as error:witness_note(state='FAIL',guard=error.guard);raise
    finally:WITNESS_SLOT=previous


def source_correspondences():
    path=ROOT/'ci/api01b-inputs.json'
    if not path.exists():return {}
    return load(checked_local_file('ci/api01b-inputs.json')).get('sourceCorrespondence',{}).get('files',{})


def git_blob_identity(data):
    return hashlib.sha1(b'blob '+str(len(data)).encode()+b'\0'+data).hexdigest()


def checked_source_identity(path,expected=None,records=None,strict=None):
    records=source_correspondences() if records is None else records
    data=checked_local_file(path).read_bytes();actual=digest(data);record=records.get(path)
    if record is None:
        if expected is not None and actual!=expected:raise WitnessRefusal('SOURCE_TRANSFORM')
        return actual
    strict=os.environ.get('GITHUB_ACTIONS')=='true' if strict is None else strict
    if actual==record['gitByteSha256']:
        canonical_bytes=data
    elif (not strict and actual==record['workingSha256'] and record['workingRepresentation']=='LF_TO_CRLF'):
        canonical_bytes=data.replace(b'\r\n',b'\n')
        if data!=canonical_bytes.replace(b'\n',b'\r\n'):raise WitnessRefusal('SOURCE_TRANSFORM')
    else:
        witness_note(state='FAIL',guard='SOURCE_TRANSFORM',function='checked_source_identity',sourceHash=digest(path.encode()));raise WitnessRefusal('SOURCE_TRANSFORM')
    if digest(canonical_bytes)!=record['gitByteSha256'] or git_blob_identity(canonical_bytes)!=record['gitBlobOid']:raise WitnessRefusal('SOURCE_TRANSFORM')
    if expected is not None and actual!=expected:
        historical=record['historical'].get(expected)
        if not historical or historical['relation'] not in {'EXACT_GIT','EXACT_CRLF'}:raise WitnessRefusal('HISTORICAL_SOURCE_CHANGED')
        represented=canonical_bytes if historical['relation']=='EXACT_GIT' else canonical_bytes.replace(b'\n',b'\r\n')
        if digest(represented)!=expected:raise WitnessRefusal('SOURCE_TRANSFORM')
    return actual


def validate_source_correspondence_policy(policy):
    provenance=policy['sourceCorrespondence']
    if provenance['version']!=1 or not re.fullmatch('[a-f0-9]{40}',provenance['gitRevision']):raise WitnessRefusal('SOURCE_TRANSFORM')
    boundary=load(checked_local_file(policy['inputs']['boundary']['path']));metadata=load(checked_local_file(policy['inputs']['metadata']['path']));expected={}
    for entry in boundary['rows']+metadata['entries']:
        for path,want in entry['sourceHashes'].items():expected.setdefault(path,set()).add(want)
    if set(expected)!=set(provenance['files']) or len(expected)!=693:raise WitnessRefusal('SOURCE_TRANSFORM')
    for path,wants in expected.items():
        record=provenance['files'][path]
        if set(record)!={'gitBlobOid','gitByteSha256','workingSha256','workingRepresentation','gitAttributes','historical'} or not isinstance(record['gitAttributes'],dict) or any(k in record['gitAttributes'] for k in ('filter','working-tree-encoding','ident')):raise WitnessRefusal('SOURCE_TRANSFORM')
        if set(record['historical'])!=wants or not re.fullmatch('[a-f0-9]{40}',record['gitBlobOid']) or any(not re.fullmatch('[a-f0-9]{64}',record[k]) for k in ('gitByteSha256','workingSha256')) or record['workingRepresentation'] not in {'IDENTITY','LF_TO_CRLF'}:raise WitnessRefusal('SOURCE_TRANSFORM')
        for want,historical in record['historical'].items():
            if historical['relation'] not in {'EXACT_GIT','EXACT_CRLF','SUBSTANTIVE_CURRENT_CHANGE'} or historical['proof']['historicalSha256']!=want:raise WitnessRefusal('SOURCE_TRANSFORM')
            if set(historical)!={'relation','proof'}:raise WitnessRefusal('SOURCE_TRANSFORM')
            proof=historical['proof']
            if 'commit' in proof:
                if set(proof)!={'commit','gitBlobOid','gitByteSha256','representation','historicalSha256','computedHistoricalBlobOid'} or proof['representation'] not in {'IDENTITY','LF_TO_CRLF'}:raise WitnessRefusal('SOURCE_TRANSFORM')
                if any(not re.fullmatch('[a-f0-9]{40}',proof[k]) for k in ('commit','gitBlobOid','computedHistoricalBlobOid')) or not re.fullmatch('[a-f0-9]{64}',proof['gitByteSha256']):raise WitnessRefusal('SOURCE_TRANSFORM')
            else:
                if set(proof)!={'kind','manifestSha256','R4ArtifactManifestSha256','historicalSha256','historicalBytes','historicalComputedBlobOid','historicalCanonicalBlobOid','gitAncestry','reviewPackage'} or proof['kind']!='ACCEPTED_SOURCE_MANIFEST_AND_INDEPENDENT_R4_PREIMAGE' or type(proof['historicalBytes'])!=int or not 0<proof['historicalBytes']<1048576:raise WitnessRefusal('SOURCE_TRANSFORM')
                if any(not re.fullmatch('[a-f0-9]{64}',proof[k]) for k in ('manifestSha256','R4ArtifactManifestSha256')) or any(not re.fullmatch('[a-f0-9]{40}',proof[k]) for k in ('historicalComputedBlobOid','historicalCanonicalBlobOid')):raise WitnessRefusal('SOURCE_TRANSFORM')

    return provenance['files']


def verify_source_correspondence_checkout(policy,strict=False):
    records=validate_source_correspondence_policy(policy)
    for path in records:checked_source_identity(path,records=records,strict=strict)
    return {'paths':len(records),'boundaryPaths':42,'metadataEntries':176,'historicalBindingMode':'SUBSTANTIVE_HISTORIES_STALE; FRESH_CURRENT_RUNTIME_REQUIRED'}


def checked_local_file(relative, *, evidence=False):
    """A metadata record cannot read credentials or escape the source/evidence roots."""
    path = Path(relative)
    permitted = ("build/openapi/", "build/api01b/") if evidence else ("src/main/", "src/test/", "src/openapi/", "docker/swagger/", "ci/")
    if path.is_absolute() or ".." in path.parts or not path.as_posix().startswith(permitted):
        raise ValueError("Metadata file outside controlled roots")
    resolved = (ROOT / path).resolve(strict=True)
    if not resolved.is_relative_to(ROOT.resolve()) or not resolved.is_file():
        raise ValueError("Metadata file escape or missing file")
    current = ROOT / path
    if any(p.is_symlink() or getattr(p.lstat(), "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT
           for p in [current, *current.parents] if p != ROOT.parent):
        raise ValueError("Symlink or reparse-point metadata input refused")
    return resolved


def read_pointer(document, pointer):
    if not isinstance(pointer, str) or not pointer.startswith("/"):
        raise ValueError("Explicit JSON pointer required")
    value = document
    for part in pointer[1:].split("/"):
        if re.search(r"~(?![01])", part): raise ValueError("Invalid pointer escape")
        key = part.replace("~1", "/").replace("~0", "~")
        value = value[int(key)] if isinstance(value, list) else value[key]
    return value


def fixture_receipt_chain(receipt,expected_source=None):
    """Require audited fixture bytes and a successful targeted JUnit case from the corrected launcher."""
    if "fullSourceFingerprintAtExecution" in receipt and receipt["fullSourceFingerprintAtExecution"]!=(expected_source if expected_source is not None else source_fingerprint()):raise WitnessRefusal("FIXTURE_SOURCE")
    loaded = {}
    for key in ("runtimeReceipt", "audit", "junit", "fixture"):
        record = receipt[key]
        path = checked_local_file(record["path"], evidence=True)
        if digest(path.read_bytes()) != record["sha256"]:
            raise WitnessRefusal("FIXTURE_AUDIT")
        loaded[key] = path
    runtime, audit = load(loaded["runtimeReceipt"]), load(loaded["audit"])
    run = runtime.get("runId", "")
    if (not re.fullmatch(r"[a-f0-9]{16}", run) or runtime.get("suite") != "openapi-contract"
            or runtime.get("provenance") != "isolated-current-invocation"
            or runtime.get("exitCode") != 0 or runtime.get("failures") != 0 or runtime.get("errors") != 0
            or runtime.get("tests", 0) <= 0 or audit.get("status") != "PASS"
            or audit.get("runId") != run or audit.get("provenance") != "isolated-current-invocation"):
        raise WitnessRefusal("FIXTURE_INVOCATION")
    for key, prefix in (("fixture", "build/api01b/fixtures/" + run + "/"), ("junit", "build/test-results/openapi-contract/")):
        record = receipt[key]
        original = record["originalPath"]
        if not original.startswith(prefix) or ".." in Path(original).parts or audit.get("files", {}).get(original) != record["sha256"]:
            raise WitnessRefusal("FIXTURE_AUDIT")
    junit = witness_call("JUNIT_IDENTITY",lambda:ET.fromstring(loaded["junit"].read_bytes()),"fixture_receipt_chain")
    cases = [case for case in junit.findall("testcase")
             if case.get("name") == receipt["testMethod"] and case.get("classname") == receipt["testClass"]]
    if len(cases) != 1 or any(cases[0].find(tag) is not None for tag in ("failure", "error", "skipped")):
        raise WitnessRefusal("JUNIT_IDENTITY")
    fixture = load(loaded["fixture"])
    if fixture.get("runId") != run or fixture.get("evidenceLevel") != "NEW_FIXTURE_OBSERVED":
        raise WitnessRefusal("FIXTURE_INVOCATION")
    if read_pointer(fixture, receipt["fixturePointer"]) != receipt["observed"]:
        raise WitnessRefusal("POINTER_REPRESENTATION")


def validate_discovery_binding(boundary):
    # Accepted immutable row anchors are tracked; historical snapshots are not CI runtime inputs.
    policy = ci_manifest()
    expected = load(checked_local_file(policy["inputs"]["boundary"]["path"]))
    if boundary != expected: raise WitnessRefusal("HISTORICAL_BOUNDARY")


def mapping_identity(row):
    # Retain overload conditions and literal path variables, not only normalized URL.
    return canonical({k: row[k] for k in ("method", "path", "controller", "handler", "consumes", "produces", "params", "headers")})


def validate_boundary(boundary, inventory, document):
    if boundary.get("version") != 1 or not isinstance(boundary.get("rows"), list):
        raise ValueError("Unsupported boundary format")
    rows = boundary["rows"]
    ids, routes, actual, expected = set(), set(), [], []
    primary = set()
    included, held = [], []
    source_records=source_correspondences();validated_sources=set()
    for row in rows:
        identity, route = row["rowId"], row["route"]
        if identity in ids or route in routes:
            raise ValueError("Duplicate boundary row or route")
        ids.add(identity); routes.add(route)
        relation, decision = row["relation"], row["decision"]
        if relation not in {"matched", "generated-only", "legacy", "framework-excluded", "manual-only"}:
            raise ValueError("Unknown boundary partition")
        if decision not in {"HOLD", "INCLUDE", "EXCLUDE_BUSINESS"}:
            raise ValueError("Unknown boundary decision")
        if decision != "HOLD" and row.get("approval") != "EXPLICIT_OWNER_APPROVED":
            raise ValueError("Boundary decision lacks approval")
        if relation == "manual-only" and (decision != "HOLD" or row["runtimeMappings"]):
            raise ValueError("Absent manual route must remain HOLD")
        if relation == "framework-excluded" and any(not m["controller"].startswith("org.") for m in row["runtimeMappings"]):
            raise ValueError("Business handler disguised as framework")
        for source, expected_hash in row["sourceHashes"].items():
            if (source,expected_hash) not in validated_sources:
                checked_source_identity(source,expected_hash,source_records);validated_sources.add((source,expected_hash))
        expected.extend(mapping_identity(m) for m in row["runtimeMappings"])
        if relation in {"matched", "generated-only"}:
            primary.add(route)
        if decision == "INCLUDE": included.append(route)
        if decision == "HOLD": held.append(route)
    actual = [mapping_identity(m) for m in inventory["mappings"]]
    if sorted(actual) != sorted(expected):
        raise WitnessRefusal("RUNTIME_INVENTORY")
    if primary != set(operations_by_route(document)):
        raise WitnessRefusal("OPERATION_INVENTORY")
    return {"status": "INVENTORY_VALIDATED_PUBLICATION_BLOCKED" if held else "INVENTORY_VALIDATED",
            "rows": len(rows), "runtimeDeclarations": len(actual), "included": sorted(included), "held": sorted(held)}


def pointer_parent(document, pointer):
    if not isinstance(pointer, str) or not pointer.startswith("/paths/"):
        raise ValueError("Only explicit operation metadata targets are supported")
    parts = pointer[1:].split("/")
    if any(re.search(r"~(?![01])", p) for p in parts):
        raise ValueError("Invalid JSON pointer escape")
    parts = [p.replace("~1", "/").replace("~0", "~") for p in parts]
    if len(parts) != 4 or parts[2] not in METHODS or parts[3] not in {"responses", "security", "parameters", "requestBody", "summary", "description"}:
        raise ValueError("Unsupported metadata target; require reviewed operation field")
    return document["paths"][parts[1]][parts[2]], parts[-1]



def r2_related_fixture(receipt,key):
    return witness_call("RELATED_PROVENANCE",lambda:_r2_related_fixture(receipt,key),"r2_related_fixture")


def _r2_related_fixture(receipt, key):
    """A shared mechanism witness must be audited by the same successful fixture invocation."""
    record = receipt[key]
    path = checked_local_file(record["path"], evidence=True)
    if digest(path.read_bytes()) != record["sha256"]:
        raise WitnessRefusal("RELATED_PROVENANCE")
    audit_path=checked_local_file(receipt["audit"]["path"],evidence=True)
    if digest(audit_path.read_bytes())!=receipt["audit"]["sha256"]:raise WitnessRefusal("RELATED_PROVENANCE")
    audit=load(audit_path)
    value = load(path)
    if (audit.get("files", {}).get(record["originalPath"]) != record["sha256"]
            or value.get("runId") != audit.get("runId") or value.get("evidenceLevel") != "NEW_FIXTURE_OBSERVED"):
        raise WitnessRefusal("RELATED_PROVENANCE")
    return value["facts"]


def r3_report_export_value(entry, receipt, row, operation):
    """R3 permits only four measured financial export representations, never tenant acceptance."""
    allowed = {
        "BINARY_MEDIA_HEADERS-dc86cd75fb": "GET /api/v1/reports/annual-fund-flow/export",
        "BINARY_MEDIA_HEADERS-6843b15518": "GET /api/v1/reports/branch-contributions/export",
        "BINARY_MEDIA_HEADERS-1889189fab": "GET /api/v1/reports/contributions-list/export",
        "BINARY_MEDIA_HEADERS-fa8b1370f1": "GET /api/v1/reports/financial-vouchers/export"}
    if (allowed.get(entry["id"]) != row["route"] or entry["action"] != "REPLACE_OBSERVED_EXPORT_RESPONSE"
            or entry.get("scope") != "EXPORT_REPRESENTATION_ONLY_PUBLICATION_HOLD"):
        raise ValueError("R3 export target or approved scope mismatch")
    path = row["route"].split(" ", 1)[1]
    handlers = {m["handler"] for m in row["runtimeMappings"]}
    if len(handlers) != 1 or any(m["method"] != "GET" or m["path"] != path for m in row["runtimeMappings"]):
        raise ValueError("R3 export handler/route changed")
    facts = load(checked_local_file(receipt["fixture"]["path"], evidence=True))["facts"]
    observations = [o for o in facts.get("observations", []) if o.get("case", "").startswith(path + " filtered ")]
    types = {"xlsx": "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
             "csv": "text/csv;charset=UTF-8", "pdf": "application/pdf"}
    if len(observations) != 3 or {o.get("formatValidated") for o in observations} != set(types):
        raise ValueError("R3 export lacks all three decoded actual formats")
    for o in observations:
        fmt = o["formatValidated"]; headers = {k.lower(): v for k, v in o.get("responseHeaders", {}).items()}
        if (o.get("case") != path + " filtered " + fmt or o.get("status") != 200
                or o.get("handler") not in handlers or o.get("contentType", "").replace("; ", ";") != types[fmt]
                or headers.get("cache-control") != ["no-store"]
                or len(headers.get("content-disposition", [])) != 1
                or not headers["content-disposition"][0].startswith("attachment;") or o.get("bytes", 0) <= 0):
            raise ValueError("R3 export lacks successful exact handler, media or headers")
    replacement = copy.deepcopy(operation["responses"])
    replacement["200"]["content"] = {mime.split(";", 1)[0]: {"schema": {"type": "string", "format": "binary"}}
                                     for mime in types.values()}
    replacement["200"]["headers"] = {
        "Content-Disposition": {"schema": {"type": "string"}, "description": "Attachment filename depends on report filters and requested format."},
        "Cache-Control": {"schema": {"type": "string", "enum": ["no-store"]}}}
    if entry["value"] != replacement:
        raise ValueError("R3 export replacement exceeds measured representation")
    return replacement


def r2_metadata_value(entry, receipt, row, operation, document=None):
    """R2 grants only these exact measured translations, never arbitrary field replacement."""
    facts = load(checked_local_file(receipt["fixture"]["path"], evidence=True))["facts"]
    approval = entry["approval"]
    if approval == "API01B_OWNER_DECISIONS_R3_REPORT_EXPORT_ONLY":
        return r3_report_export_value(entry, receipt, row, operation)
    if approval == "API01B_CONTRACT_PARITY_R2_AUTH_REQUIREMENT_ONLY":
        review = candidate_intents()
        matches = [c for c in review if c["id"] == entry["id"]]
        if (len(matches) != 1 or not entry["id"].startswith("SECURITY-JWT-")
                or matches[0]["reviewClassification"] == "NEEDS_OWNER_DECISION"
                or matches[0]["route"] != row["route"] or entry["pointer"] not in [t["pointer"] for t in matches[0]["targetChecks"]]
                or entry["action"] != "ADD_BEARER_REQUIREMENT" or entry.get("scope") != "AUTHENTICATION_ONLY"
                or entry["value"] != [{"BearerAuth": []}] or "security" in operation):
            raise ValueError("R2 authentication target or approved scope mismatch")
        scheme = entry.get("scheme", "")
        if scheme != "BearerAuth": raise ValueError("R2 scheme mismatch")
        mechanism = r2_related_fixture(receipt, "authenticationMechanism")
        if (mechanism.get("validAccessTokenStatus") != 200 or mechanism.get("unrelatedRoleStatus") != 403
                or mechanism.get("refreshTokenStatus") not in {401, 403}):
            raise ValueError("Real JWT and role mechanism not verified")
        for mapping in row["runtimeMappings"]:
            observations = [o for o in facts.get("observations", []) if all(o.get(k) == mapping[k]
                            for k in ("method", "path", "handler", "controller", "consumes"))]
            if len(observations) != 1:
                raise ValueError("R2 authentication witness lacks exact handler/media variant")
            observation = observations[0]
            if (observation.get("missingCredentialsStatus") != 401 or observation.get("invalidCredentialsStatus") != 401
                    or observation.get("requiresBearer") is not True or observation.get("metadataValue") != entry["value"]
                    or "com.familyfund.core.security.JwtAuthenticationFilter" not in observation.get("filters", [])):
                raise ValueError("R2 authentication was not measured for this target")
        return entry["value"]
    if approval == "API01B_CONTRACT_PARITY_R2_CREATED_STATUS_ONLY":
        allowed = {"STATUS-ADVANCE": "POST /api/v1/advances", "STATUS-CASH": "POST /api/v1/contributions/cash",
                   "STATUS-SETTLEMENT": "POST /api/v1/settlements/submit-receipts"}
        if allowed.get(entry["id"]) != row["route"] or entry["action"] != "MOVE_CREATED_STATUS" or entry["value"] != 201:
            raise ValueError("R2 status target mismatch")
        observations = facts.get("observations", [facts])
        if not any(o.get("status") == 201 for o in observations):
            raise ValueError("R2 lacks successful creation observation")
        if entry["id"] == "STATUS-SETTLEMENT":
            if ({o.get("requestMedia") for o in observations} != {"application/json", "multipart/form-data"}
                    or any(o.get("status") != 201 for o in observations)
                    or {o.get("handler") for o in observations} != {"submitReceiptsJson", "submitReceiptsMultipart"}):
                raise ValueError("R2 status does not cover both actual media handlers")
        return 201
    if approval == "API01B_CONTRACT_PARITY_R2_PAGEABLE_BINDING_ONLY":
        if (entry["id"] != "PAGE-JOIN" or row["route"] != "GET /api/v1/join-requests"
                or entry["action"] != "REPLACE_PAGEABLE_PARAMETERS"):
            raise ValueError("R2 pageable target mismatch")
        observations = facts.get("observations", [])
        if (len(observations) != 2 or observations[0].get("query") != ""
                or [o.get("status") for o in observations] != [200, 200]
                or observations[0]["data"]["number"] != 0 or observations[0]["data"]["size"] != 20
                or observations[1]["data"]["number"] != 2 or observations[1]["data"]["size"] != 5):
            raise ValueError("R2 pageable lacks successful exact route/default observations")
        resolver = r2_related_fixture(receipt, "pageableResolver")
        if (resolver.get("defaultPage") != 0 or resolver.get("defaultSize") != 20
                or resolver.get("defaultSort") != "createdAt: DESC"
                or resolver.get("repeatedSort") != "createdAt: ASC,requestId: DESC"):
            raise ValueError("R2 configured pageable resolver witness differs")
        parameters = operation.get("parameters", [])
        if sum(p.get("name") == "pageable" and p.get("in") == "query" for p in parameters) != 1:
            raise ValueError("R2 pageable original representation changed")
        replacement = [copy.deepcopy(p) for p in parameters if p.get("name") != "pageable"]
        replacement.extend([
            {"name": "page", "in": "query", "required": False, "schema": {"type": "integer", "default": 0}},
            {"name": "size", "in": "query", "required": False, "schema": {"type": "integer", "default": 20}},
            {"name": "sort", "in": "query", "required": False, "style": "form", "explode": True,
             "schema": {"type": "array", "items": {"type": "string"}, "default": ["createdAt,desc"]}}])
        if entry["value"] != replacement: raise ValueError("R2 pageable replacement exceeds measured binding")
        return replacement
    if approval == "API01B_CONTRACT_PARITY_R2_EXPORTED_MEDIA_ONLY":
        allowed = {"BINARY_MEDIA_HEADERS-745593d5c6": "GET /api/v1/events/{}/transparency-report/export",
                   "BINARY_MEDIA_HEADERS-17e719aa94": "GET /api/v1/events/{}/transparency/export"}
        if allowed.get(entry["id"]) != row["route"] or entry["action"] != "REPLACE_OBSERVED_EXPORT_RESPONSE":
            raise ValueError("R2 export target mismatch")
        observations = [o for o in facts.get("observations", [])
                        if "GET " + re.sub(r"\{[^}]+\}", "{}", row["runtimeMappings"][0]["path"]) == row["route"]
                        and re.sub(r"/events/[^/]+/", "/events/{}/", o.get("path", "")) == row["route"].split(" ", 1)[1]]
        expected_types = {"xlsx": "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                          "csv": "text/csv; charset=UTF-8", "pdf": "application/pdf"}
        if (len(observations) != 3 or {o.get("format") for o in observations} != set(expected_types)
                or any(o.get("status") != 200 or o.get("contentType") != expected_types[o["format"]]
                       or o.get("cacheControl") != "no-store" or not o.get("contentDisposition", "").startswith("attachment;")
                       or o.get("bytes", 0) <= 0 for o in observations)):
            raise ValueError("R2 export lacks all successful actual formats/headers")
        replacement = copy.deepcopy(operation["responses"])
        replacement["200"]["content"] = {mime.split(";", 1)[0]: {"schema": {"type": "string", "format": "binary"}}
                                         for mime in expected_types.values()}
        replacement["200"]["headers"] = {
            "Content-Disposition": {"schema": {"type": "string"}, "description": "Attachment filename depends on event and requested format."},
            "Cache-Control": {"schema": {"type": "string", "enum": ["no-store"]}}}
        if entry["value"] != replacement: raise ValueError("R2 export replacement exceeds measured representation")
        return replacement
    if approval == "API01B_CONTRACT_PARITY_R2_JSON_MAP_VALUES_ONLY":
        allowed = {"MAP-MEMBER-DETAIL": "GET /api/v1/members/{}", "MAP-AVATAR-DELETE": "DELETE /api/v1/members/{}/avatar"}
        if allowed.get(entry["id"]) != row["route"] or entry["action"] != "REPLACE_OBSERVED_MAP_RESPONSE":
            raise ValueError("R2 map target mismatch")
        if (facts.get("status") != 200 or facts.get("contentType") != "application/json"
                or facts.get("method") + " " + re.sub(r"/members/[^/]+", "/members/{}", facts.get("path", "")) != row["route"]):
            raise ValueError("R2 map lacks exact successful handler route/media")
        data = facts.get("body", {}).get("data")
        if (not isinstance(data, dict) or not any(v is None for v in data.values())
                or not any(v is not None and not isinstance(v, (dict, list)) for v in data.values())):
            raise ValueError("R2 map lacks scalar and null endpoint observations")
        envelope = copy.deepcopy(document["components"]["schemas"]["ApiResponseMapStringObject"])
        if envelope.get("properties", {}).get("data", {}).get("additionalProperties") != {"type": "object"}:
            raise ValueError("R2 original weak-map representation changed")
        # JSON-native value union, explicitly nullable per typed OAS3 branch. No observed value is turned into an enum/example.
        envelope["properties"]["data"]["additionalProperties"] = {"anyOf": [
            {"type": "string", "nullable": True}, {"type": "number", "nullable": True},
            {"type": "boolean", "nullable": True}, {"type": "object", "nullable": True, "additionalProperties": {}},
            {"type": "array", "nullable": True, "items": {}}]}
        replacement = copy.deepcopy(operation["responses"])
        if replacement["200"]["content"] != {"*/*": {"schema": {"$ref": "#/components/schemas/ApiResponseMapStringObject"}}}:
            raise ValueError("R2 original map operation response changed")
        replacement["200"]["content"] = {"application/json": {"schema": envelope}}
        if entry["value"] != replacement: raise ValueError("R2 map replacement exceeds qualified JSON value union")
        return replacement
    raise ValueError("Unsupported R2 policy")

def apply_metadata(document, ledger, inventory, boundary, dependencies, manual_document=None):
    """Apply only receipt-backed explicit values to a copy; UNKNOWN never turns green."""
    validate_boundary(boundary, inventory, document)
    if ledger.get("version") != 1 or ledger.get("dependencyFingerprint") != dependencies:
        raise WitnessRefusal("DEPENDENCY_IDENTITY")
    original, candidate = document, copy.deepcopy(document)
    if any(e.get("approval", "").startswith("API01B_CONTRACT_PARITY_R2_") for e in ledger["entries"]):
        review = candidate_intents()
        original_ids = {c["id"] for c in review}
        applied_ids = [e["id"] for e in ledger["entries"]]
        pending_ids = ledger.get("pendingCandidateIds", [])
        if (len(original_ids) != 200 or len(set(applied_ids)) != len(applied_ids)
                or len(set(pending_ids)) != len(pending_ids) or set(applied_ids) & set(pending_ids)
                or set(applied_ids) | set(pending_ids) != original_ids):
            raise WitnessRefusal("PENDING_INVENTORY")
        if any(e.get("approval") == "API01B_CONTRACT_PARITY_R2_AUTH_REQUIREMENT_ONLY" for e in ledger["entries"]):
            scheme = document.get("components", {}).get("securitySchemes", {}).get("BearerAuth", {})
            if scheme.get("type") != "http" or scheme.get("scheme") != "bearer" or scheme.get("bearerFormat") != "JWT":
                raise ValueError("R2 verified authentication scheme changed")
    ids, targets = set(), set()
    source_records=source_correspondences();execution_fingerprint=None
    boundary_ids = {r["rowId"]: r for r in boundary["rows"]}
    for entry in ledger["entries"]:
        if entry["id"] in ids or entry["pointer"] in targets:
            raise WitnessRefusal("DUPLICATE_METADATA")
        ids.add(entry["id"]); targets.add(entry["pointer"])
        row = boundary_ids[entry["rowId"]]
        if not row["runtimeMappings"] or entry["handlers"] != sorted({m["handler"] for m in row["runtimeMappings"]}):
            raise WitnessRefusal("RUNTIME_INVENTORY")
        operation, field = pointer_parent(original, entry["pointer"])
        if digest(canonical(operation)) != entry["operationSha256"]:
            raise WitnessRefusal("POINTER_REPRESENTATION")
        if operations_by_route(original).get(row["route"]) is not operation:
            raise WitnessRefusal("POINTER_REPRESENTATION")
        r2_policy = entry.get("approval") in {"API01B_CONTRACT_PARITY_R2_AUTH_REQUIREMENT_ONLY",
                "API01B_CONTRACT_PARITY_R2_CREATED_STATUS_ONLY", "API01B_CONTRACT_PARITY_R2_PAGEABLE_BINDING_ONLY",
                "API01B_CONTRACT_PARITY_R2_EXPORTED_MEDIA_ONLY", "API01B_CONTRACT_PARITY_R2_JSON_MAP_VALUES_ONLY",
                "API01B_OWNER_DECISIONS_R3_REPORT_EXPORT_ONLY"}
        conditional_status = entry.get("approval") in {"API01B_RECON_R1_CONDITIONAL_G_R_STATUS_ONLY",
                "API01B_CONTRACT_PARITY_R2_CREATED_STATUS_ONLY"}
        if (entry["approval"] != "EXPLICIT_OWNER_APPROVED" and not conditional_status and not r2_policy) or entry["axis"] != "G-R" or entry["evidenceLevel"] != "NEW_FIXTURE_OBSERVED":
            raise ValueError("Unapproved or insufficient metadata evidence")
        if not entry["sourceHashes"]:
            raise ValueError("Metadata source bindings required")
        for source, expected_hash in entry["sourceHashes"].items():
            checked_source_identity(source,expected_hash,source_records)
        receipt_path = checked_local_file(entry["receipt"], evidence=True)
        if digest(receipt_path.read_bytes()) != entry["receiptSha256"]:
            raise WitnessRefusal("FIXTURE_AUDIT")
        receipt = load(receipt_path)
        if "historicalIntent" in receipt:validate_historical_intent_link(entry,receipt)
        if receipt.get("status") != "PASS" or receipt.get("evidenceLevel") != "NEW_FIXTURE_OBSERVED" or entry["id"] not in receipt.get("metadataIds", []):
            raise WitnessRefusal("FIXTURE_AUDIT")
        if receipt.get("sourceHashes") != entry["sourceHashes"] or receipt.get("dependencyFingerprint") != dependencies:
            raise WitnessRefusal("DEPENDENCY_IDENTITY")
        translated_pageable = entry.get("approval") in {"API01B_CONTRACT_PARITY_R2_PAGEABLE_BINDING_ONLY",
                "API01B_CONTRACT_PARITY_R2_EXPORTED_MEDIA_ONLY", "API01B_CONTRACT_PARITY_R2_JSON_MAP_VALUES_ONLY",
                "API01B_OWNER_DECISIONS_R3_REPORT_EXPORT_ONLY"}
        if receipt.get("pointer") != entry["pointer"] or (not translated_pageable and receipt.get("observed") != entry["value"]):
            raise WitnessRefusal("POINTER_REPRESENTATION")
        if "fullSourceFingerprintAtExecution" in receipt and execution_fingerprint is None:execution_fingerprint=source_fingerprint()
        witness_call("FIXTURE_AUDIT",lambda:fixture_receipt_chain(receipt,expected_source=execution_fingerprint),"fixture_receipt_chain")
        if r2_policy:
            if r2_metadata_value(entry, receipt, row, operation, original) != entry["value"]:
                raise ValueError("R2 metadata differs from qualified observation")
        parent, field = pointer_parent(candidate, entry["pointer"])
        if conditional_status:
            # Conditional authorization is limited to an observed201 already documented by manual intent.
            # It grants neither generic field replacement nor publication disposition.
            if manual_document is None: raise ValueError("Current generated manual bundle required")
            manual = operations_by_route(validate_manual_intent(manual_document)).get(row["route"], {})
            actual_fixture = load(checked_local_file(receipt["fixture"]["path"], evidence=True)).get("facts", {})
            if (entry["action"] != "MOVE_CREATED_STATUS" or field != "responses" or entry["value"] != 201
                    or not row["route"].startswith("POST ") or "201" not in manual.get("responses", {})
                    or actual_fixture.get("method") != "POST"
                    or "POST " + re.sub(r"\{[^}]+\}", "{}", actual_fixture.get("path", "")) != row["route"]
                    or "200" not in parent[field] or "201" in parent[field]):
                raise ValueError("Conditional status correction lacks exact approved intent")
            parent[field]["201"] = parent[field].pop("200")
        elif r2_policy and entry["action"] == "ADD_BEARER_REQUIREMENT" and field == "security" and field not in parent:
            parent[field] = entry["value"]
        elif r2_policy and entry["action"] == "REPLACE_PAGEABLE_PARAMETERS" and field == "parameters" and field in parent:
            parent[field] = entry["value"]
        elif r2_policy and entry["action"] in {"REPLACE_OBSERVED_EXPORT_RESPONSE", "REPLACE_OBSERVED_MAP_RESPONSE"} and field == "responses":
            parent[field] = entry["value"]
        elif entry["action"] == "ADD" and field not in parent:
            parent[field] = entry["value"]
        elif entry["action"] == "REPLACE" and field in parent:
            parent[field] = entry["value"]
        else:
            raise ValueError("Metadata action/target existence mismatch")
    validate(candidate)
    if execution_fingerprint is not None and source_fingerprint()!=execution_fingerprint:raise WitnessRefusal("FIXTURE_SOURCE")
    return candidate


def review_run(run_id):
    """Review a proven fresh generation run; never publish a partial consumer projection."""
    if not re.fullmatch(r"[a-f0-9]{16}", run_id):
        raise ValueError("Invalid private generation identity")
    out = ROOT / "build/openapi" / run_id
    if out.is_symlink() or out.resolve() != ROOT.resolve() / "build/openapi" / run_id:
        raise ValueError("Private run escape")
    status = out / "contract-review.json"
    status.write_bytes(canonical({"status": "BLOCKED"}))
    provenance = load(out / "provenance.json")
    raw = out / "openapi.json"
    if provenance["sourceFingerprint"] != source_fingerprint() or provenance["rawSha256"] != digest(raw.read_bytes()):
        raise WitnessRefusal("FIXTURE_SOURCE")
    if provenance["run"]["runId"] != run_id or provenance["dependencyFingerprint"] != dependency_fingerprint():
        raise WitnessRefusal("DEPENDENCY_IDENTITY")
    audit_path = out / "launcher-audit.json"
    if digest(audit_path.read_bytes()) != provenance["launcherAuditSha256"]:
        raise ValueError("Changed generation audit snapshot")
    audit = load(audit_path)
    if (audit.get("status") != "PASS" or audit.get("runId") != run_id
            or audit.get("provenance") != "isolated-current-invocation"
            or provenance["run"].get("provenance") != "isolated-current-invocation"):
        raise ValueError("Generation current-invocation provenance missing")
    for name in ("inventory.json", "context-evidence.json"):
        if provenance.get("artifactSha256", {}).get(name) != digest((out / name).read_bytes()):
            raise ValueError("Tampered runtime inventory or context evidence")
    for name in ("openapi.json", "inventory.json", "context-evidence.json", "generation-result.json"):
        if audit.get("files", {}).get((out / name).relative_to(ROOT).as_posix()) != digest((out / name).read_bytes()):
            raise ValueError("Generation artifact no longer matches launcher audit")
    document, inventory = load(raw), load(out / "inventory.json")
    boundary = load(ROOT / "src/openapi/resources/openapi-consumer-boundary.json")
    ledger = load(ROOT / "src/openapi/resources/openapi-contract-metadata.json")
    if (out / "current-metadata.json").exists():
        refresh = load(out / "witness-refresh.json")
        if refresh.get("sourceFingerprint") != source_fingerprint() or refresh.get("dependencyFingerprint") != dependency_fingerprint():
            raise WitnessRefusal("FIXTURE_SOURCE")
        current = load(out / "current-metadata.json")
        if digest((out / "current-metadata.json").read_bytes()) != refresh.get("ledgerSha256"):
            raise WitnessRefusal("METADATA_APPLY")
        approved = {e["id"]: e for e in ledger["entries"]}
        for entry in current["entries"]:
            intent = approved.get(entry["id"])
            mutable = {"sourceHashes", "operationSha256", "receipt", "receiptSha256"}
            if (intent is None or {k: v for k, v in entry.items() if k not in mutable} != {k: v for k, v in intent.items() if k not in mutable}
                    or set(entry["sourceHashes"]) != set(intent["sourceHashes"])):
                raise WitnessRefusal("METADATA_APPLY")
        ledger = current
    validate_discovery_binding(boundary)
    result = validate_boundary(boundary, inventory, document)
    candidate = apply_metadata(document, ledger, inventory, boundary, provenance["dependencyFingerprint"], manual_document=current_manual(out))
    (out / "contract-candidate.json").write_bytes(canonical(candidate))
    result.update(appliedMetadata=[e["id"] for e in ledger["entries"]],
                  pendingMetadata=ledger["pendingCandidateIds"],
                  threeAxes={"M-R": "UNKNOWN", "G-R": "PARTIAL_FIXTURE_REVIEW_REQUIRED", "M-G": "UNKNOWN"},
                  consumerProjection="BLOCKED_OWNER_DISPOSITIONS", publication="NOT_AUTHORIZED")
    status.write_bytes(canonical(result))
    return result


def parity_gate(run_id):
    """A successful inventory/report/validator is never a full semantic-parity PASS."""
    result = review_run(run_id)
    blocked = (any(value != "PASS" for value in result["threeAxes"].values())
               or bool(result["pendingMetadata"]) or result["consumerProjection"] != "APPROVED")
    out = ROOT / "build/openapi" / run_id / "parity-gate.json"
    out.write_bytes(canonical({"status": "BLOCKED" if blocked else "PASS", "threeAxes": result["threeAxes"],
                              "pendingMetadata": result["pendingMetadata"], "consumerProjection": result["consumerProjection"]}))
    if blocked: raise ValueError("Required semantic, metadata or owner decisions remain unresolved")
    return result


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
        # Isolated Windows cache roots can exceed MAX_PATH; never silently omit a real JAR.
        native = Path(chr(92) * 2 + "?" + chr(92) + str(path.absolute())) if os.name == "nt" and not str(path).startswith(chr(92) * 2 + "?" + chr(92)) else path
        if native.is_file(): artifacts[path.name] = digest(native.read_bytes())
    if not artifacts: raise ValueError("Resolved generation artifact inventory missing")
    return digest(canonical(artifacts))


def generation(image):
    fingerprint = source_fingerprint()
    result = launcher.capture([sys.executable, "-X", "utf8", "-B", str(ROOT / "scripts/test-db.py"),
                               "generate-openapi", "--image", image], env=ci_child_environment(), timeout=1500)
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
    audit = load(ROOT / "build/reports/ci-runs/openapi-artifact-status.json")
    runtime_receipt = load(ROOT / "build/reports/ci-runs" / ("run-" + run_id + "-openapi.json"))
    if (receipt != runtime_receipt or audit.get("status") != "PASS" or audit.get("runId") != run_id
            or audit.get("provenance") != "isolated-current-invocation"
            or receipt.get("provenance") != "isolated-current-invocation"):
        raise ValueError("Generation lacks corrected current-invocation audit")
    for name in ("openapi.json", "inventory.json", "context-evidence.json", "generation-result.json"):
        if audit.get("files", {}).get((out / name).relative_to(ROOT).as_posix()) != digest((out / name).read_bytes()):
            raise ValueError("Generation input was not audited by the corrected launcher")
    freeze_runtime_audit(audit, output, receipt)
    (out / "launcher-audit.json").write_bytes(canonical(audit))
    counts = validate(document)
    dependencies = dependency_fingerprint()
    (out / "openapi.canonical.json").write_bytes(canonical(document))
    (out / "launcher.log").write_text(output, encoding="utf-8")
    (out / "provenance.json").write_bytes(canonical({"run": receipt, "sourceFingerprint": fingerprint, "dependencyFingerprint": dependencies,
            "rawSha256": digest(data), "canonicalSha256": digest(canonical(document)), "counts": counts,
            "launcherAuditSha256": digest(canonical(audit)),
            "artifactSha256": {name: digest((out / name).read_bytes()) for name in ("inventory.json", "context-evidence.json")}}))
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
        result = launcher.capture([bash, "ci/validate-openapi.sh", "--generated", out.name], env=ci_child_environment(), timeout=300)
        if result.returncode: raise ValueError("Required Redocly generated validation failed")
        diff = differences(load(out / "validation/manual.json"), document, load(out / "inventory.json"))
        if diff["runtimeMissingFromGenerated"] or diff["generatedMissingFromRuntime"]:
            raise ValueError("Generated/runtime operation inventory mismatch")
        (out / "initial-differences.json").write_bytes(canonical(diff))
    status.write_bytes(canonical({"status": "PASS", "runIds": [first[0].name, second[0].name],
            "canonicalSha256": digest(canonical(first[1])), "sourceFingerprint": first[2], "dependencyFingerprint": first[4]}))
    print("API01 private independent generation PASS: " + first[0].name + " " + second[0].name)



FORM_HANDLERS = {
    "application/json": "public org.springframework.http.ResponseEntity<com.familyfund.core.dto.ApiResponse<com.familyfund.finance.internal.dto.response.SettlementResponse>> com.familyfund.finance.internal.controller.SettlementController.submitReceiptsJson(com.familyfund.finance.internal.dto.request.SubmitReceiptsRequest)",
    "multipart/form-data": "public org.springframework.http.ResponseEntity<com.familyfund.core.dto.ApiResponse<com.familyfund.finance.internal.dto.response.SettlementResponse>> com.familyfund.finance.internal.controller.SettlementController.submitReceiptsMultipart(java.lang.String,java.math.BigDecimal,java.lang.String,java.lang.String,java.util.List<org.springframework.web.multipart.MultipartFile>,org.springframework.web.multipart.MultipartFile,org.springframework.web.multipart.MultipartHttpServletRequest)"}


def canonical_form_candidate(document, inventory):
    """Private review projection only; never a metadata/publication acceptance decision."""
    path = "/api/v1/settlements/submit-receipts"
    mappings = [m for m in inventory["mappings"] if m["method"] == "POST" and m["path"] == path]
    if (len(mappings) != 2 or {m["consumes"][0] for m in mappings} != {"application/json", "multipart/form-data"}
            or not all(len(m["consumes"]) == 1 and m["handler"] == FORM_HANDLERS.get(m["consumes"][0]) for m in mappings)):
        raise ValueError("Canonical FORM handler/media identity changed")
    result = copy.deepcopy(document)
    operation = result["paths"][path]["post"]
    names = {"advanceVoucherId", "actualExpenseAmount", "expenseNotes", "invoiceAttachmentUrl"}
    parameters = operation.get("parameters", [])
    if any(p.get("in") != "query" or p.get("name") not in names for p in parameters):
        raise ValueError("Unreviewed FORM parameter would be removed")
    properties = operation["requestBody"]["content"]["multipart/form-data"]["schema"]["properties"]
    files = {k: copy.deepcopy(v) for k, v in properties.items() if k in {"file", "files"}}
    if files != {"file": {"type": "string", "format": "binary"},
                 "files": {"type": "array", "items": {"type": "string", "format": "binary"}}}:
        raise ValueError("FORM file aliases changed")
    if result["components"]["schemas"]["SubmitReceiptsRequest"].get("required") != ["actualExpenseAmount", "advanceVoucherId"]:
        raise ValueError("JSON body required fields changed")
    operation["parameters"] = []
    operation["requestBody"] = {"required": True, "content": {
        "application/json": {"schema": {"$ref": "#/components/schemas/SubmitReceiptsRequest"}},
        "multipart/form-data": {"schema": {"type": "object", "required": ["advanceVoucherId", "actualExpenseAmount"],
            "properties": {"advanceVoucherId": {"type": "string"}, "actualExpenseAmount": {"type": "number"},
                "expenseNotes": {"type": "string"}, "invoiceAttachmentUrl": {"type": "string"}, **files}}}}}
    operation["description"] = ("Canonical consumer construction is a JSON SubmitReceiptsRequest body or multipart named text parts. "
        "Query-only multipart requests remain an observed runtime compatibility variant. This canonical schema is intentionally "
        "not exhaustive of all servlet parameter combinations. Query/form conflicts,duplicates and file/storage behavior are not approved business guarantees.")
    operation["x-api01b-canonical-construction"] = {
        "decision": "CANONICAL_BODY_AND_FORM_PARTS_OBSERVED_QUERY_COMPATIBILITY_RETAINED",
        "canonicalMultipart": "Required named text parts advanceVoucherId,actualExpenseAmount; optional expenseNotes,invoiceAttachmentUrl",
        "jsonQueryRequirements": "NONE", "runtimeCompatibility": "Query-only multipart201 observed and retained operationally;not exhaustively modeled by canonical parts schema",
        "conflicts": "Not approved as rule;observed404 arose from joined voucher-ID lookup",
        "fileStorageVerification": "UNRESOLVED; file and files aliases preserved without an execution success claim",
        "metadataActivation": "NOT_ACCEPTED_PUBLICATION_HOLD"}
    validate(result)
    return result


def contract_fixture(image):
    """Run the fixed audited fixture and freeze exact audited bytes, never historical PASS inputs."""
    fingerprint = source_fingerprint()
    execution = launcher.capture([sys.executable, "-X", "utf8", "-B", str(ROOT / "scripts/test-db.py"),
        "verify-openapi-contract", "--image", image], env=ci_child_environment(), timeout=1800)
    output = execution.stdout + execution.stderr
    if launcher.SENSITIVE.search(output.encode()): raise ValueError("Sensitive contract output refused")
    log = ROOT / "build/api01b/ci-hosted" / ("contract-invocation-" + os.urandom(8).hex() + ".log")
    log.parent.mkdir(parents=True, exist_ok=True)
    log.write_text(output, encoding="utf-8")
    rows = [json.loads(line[len("CI02_RESULT "):]) for line in output.splitlines() if line.startswith("CI02_RESULT ")]
    if execution.returncode or len(rows) != 1 or source_fingerprint() != fingerprint:
        raise ValueError("Contract fixture failed or source changed")
    run = rows[0]["runId"]
    if not re.fullmatch(r"[a-f0-9]{16}", run): raise ValueError("Invalid contract run")
    audit_path = ROOT / "build/reports/ci-runs/openapi-contract-artifact-status.json"
    audit = load(audit_path)
    runtime_path = ROOT / "build/reports/ci-runs" / ("run-" + run + "-openapi-contract.json")
    runtime = load(runtime_path)
    if (runtime != rows[0] or audit.get("runId") != run or audit.get("status") != "PASS"
            or runtime.get("exitCode") != 0 or runtime.get("failures") or runtime.get("errors")
            or runtime.get("provenance") != "isolated-current-invocation"
            or audit.get("provenance") != "isolated-current-invocation"
            or "CI01_CONTAINER_REMOVED " + runtime["containerId"] not in output):
        raise ValueError("Current fixture audit/cleanup missing")
    freeze_runtime_audit(audit, output, runtime)
    out = ROOT / "build/api01b/ci-hosted/fixture-snapshots" / run
    out.mkdir(parents=True, exist_ok=False)
    records = {}
    def freeze(path, original=None):
        data = path.read_bytes()
        if original is not None and audit.get("files", {}).get(original) != digest(data):
            raise ValueError("Un-audited fixture bytes")
        dest = out / path.name
        if dest.exists(): raise ValueError("Duplicate fixture basename")
        dest.write_bytes(data)
        return {"path": dest.relative_to(ROOT).as_posix(), "sha256": digest(data),
                **({"originalPath": original} if original else {})}
    records["runtimeReceipt"] = freeze(runtime_path)
    records["audit"] = freeze(audit_path)
    junit_files = [p for p in audit.get("files", {}) if p.startswith("build/test-results/openapi-contract/")
        and p.endswith("TEST-com.familyfund.openapi.OpenApiContractParityTest.xml")]
    if len(junit_files) != 1: raise ValueError("Exact fixture JUnit missing")
    records["junit"] = freeze(launcher.bounded_report_path(ROOT / junit_files[0]), junit_files[0])
    for original in audit.get("files", {}):
        if original.startswith("build/api01b/fixtures/" + run + "/") and original.endswith(".json"):
            records[Path(original).name] = freeze(checked_local_file(original, evidence=True), original)
    snapshot = {"runId": run, "sourceFingerprint": fingerprint, "dependencyFingerprint": dependency_fingerprint(), "records": records}
    (out / "snapshot.json").write_bytes(canonical(snapshot))
    return snapshot


def historical_intent_link(entry):
    return {"id":entry["id"],"intentSha256":digest(canonical(static_intent(entry))),"historicalEntrySha256":digest(canonical(entry)),"historicalSourceBindingsSha256":digest(canonical(entry["sourceHashes"]))}


def validate_historical_intent_link(entry,receipt):
    historical=load(checked_local_file("src/openapi/resources/openapi-contract-metadata.json"))
    matches=[old for old in historical["entries"] if old["id"]==entry["id"]]
    if len(matches)!=1 or receipt["historicalIntent"]!=historical_intent_link(matches[0]):raise WitnessRefusal("HISTORICAL_BOUNDARY")
    mutable={"sourceHashes","operationSha256","receipt","receiptSha256"}
    if {k:v for k,v in entry.items() if k not in mutable}!={k:v for k,v in matches[0].items() if k not in mutable} or set(entry["sourceHashes"])!=set(matches[0]["sourceHashes"]):raise WitnessRefusal("HISTORICAL_BOUNDARY")


def refresh_metadata(run_id, snapshot):
    """Fresh chains for immutable historical intent; old byte identities are never rewritten in place."""
    if not isinstance(snapshot,dict):raise WitnessRefusal('SNAPSHOT_MISSING')
    if not re.fullmatch('[a-f0-9]{16}',run_id) or not isinstance(snapshot.get('runId'),str) or not re.fullmatch('[a-f0-9]{16}',snapshot['runId']):raise WitnessRefusal('FIXTURE_INVOCATION')
    witness_note(runId=run_id,fixtureRunId=snapshot.get('runId',''))
    if snapshot.get('sourceFingerprint')!=source_fingerprint():raise WitnessRefusal('FIXTURE_SOURCE')
    dependencies=dependency_fingerprint()
    if snapshot.get('dependencyFingerprint')!=dependencies:raise WitnessRefusal('DEPENDENCY_IDENTITY')
    if not isinstance(snapshot.get('records'),dict) or not {'runtimeReceipt','audit','junit'}<=set(snapshot['records']):raise WitnessRefusal('SNAPSHOT_MISSING')
    runtime_record=snapshot['records']['runtimeReceipt']
    runtime_path=witness_call('SNAPSHOT_MISSING',lambda:checked_local_file(runtime_record['path'],evidence=True),'refresh_metadata')
    if digest(runtime_path.read_bytes())!=runtime_record.get('sha256'):raise WitnessRefusal('FIXTURE_AUDIT')
    runtime=witness_call('SNAPSHOT_MISSING',lambda:load(runtime_path),'refresh_metadata')
    if not isinstance(runtime,dict):raise WitnessRefusal('SNAPSHOT_MISSING')
    if runtime.get('runId')!=snapshot['runId']:raise WitnessRefusal('FIXTURE_INVOCATION')

    out=ROOT/'build/openapi'/run_id
    document=witness_call('SNAPSHOT_MISSING',lambda:load(out/'openapi.json'),'refresh_metadata')
    inventory=witness_call('SNAPSHOT_MISSING',lambda:load(out/'inventory.json'),'refresh_metadata')
    boundary=load(ROOT/'src/openapi/resources/openapi-consumer-boundary.json')
    witness_call('HISTORICAL_BOUNDARY',lambda:validate_discovery_binding(boundary),'refresh_metadata')
    witness_call('RUNTIME_INVENTORY',lambda:validate_boundary(boundary,inventory,document),'validate_boundary')
    historical=load(ROOT/'src/openapi/resources/openapi-contract-metadata.json')
    if len(historical['entries'])!=176 or len(set(e['id'] for e in historical['entries']))!=176 or len(historical['pendingCandidateIds'])!=24:raise WitnessRefusal('PENDING_INVENTORY')
    records=source_correspondences()
    current_sources={path:checked_source_identity(path,records=records) for path in {p for e in historical['entries'] for p in e['sourceHashes']}}
    ledger=copy.deepcopy(historical);ledger['dependencyFingerprint']=dependencies;ledger['entries']=[]
    dispositions=[];held_reasons={};held_hashes=[];written=0
    witness_dir=out/'witnesses';witness_call('SNAPSHOT_MISSING',lambda:witness_dir.mkdir(exist_ok=False),'refresh_metadata')
    rows={r['rowId']:r for r in boundary['rows']}
    for index,old in enumerate(historical['entries']):
        entry=copy.deepcopy(old);witness_note(reviewed=index+1)
        try:
            intent=entry['witnessIntent']
            fixture=witness_call('SNAPSHOT_MISSING',lambda:snapshot['records'][intent['fixtureName']],'refresh_metadata')
            observed=witness_call('POINTER_REPRESENTATION',lambda:read_pointer(load(checked_local_file(fixture['path'],evidence=True)),intent['fixturePointer']),'refresh_metadata')
            sources={path:current_sources[path] for path in entry['sourceHashes']}
            witness={'status':'PASS','evidenceLevel':'NEW_FIXTURE_OBSERVED','metadataIds':[entry['id']],'sourceHashes':sources,'dependencyFingerprint':dependencies,'pointer':entry['pointer'],'observed':observed,'fixturePointer':intent['fixturePointer'],'testClass':intent['testClass'],'testMethod':intent['testMethod'],'fullSourceFingerprintAtExecution':snapshot['sourceFingerprint'],'fixture':fixture,'historicalIntent':historical_intent_link(old),**{key:snapshot['records'][key] for key in ('runtimeReceipt','audit','junit')}}
            for key in ('authenticationMechanism','pageableResolver'):
                if key in intent:witness[key]=witness_call('RELATED_PROVENANCE',lambda:snapshot['records'][intent[key]],'refresh_metadata')
            witness_call('FIXTURE_AUDIT',lambda:fixture_receipt_chain(witness,expected_source=snapshot['sourceFingerprint']),'fixture_receipt_chain')
            operation,field=witness_call('POINTER_REPRESENTATION',lambda:pointer_parent(document,entry['pointer']),'refresh_metadata')
            entry.update(sourceHashes=sources,operationSha256=digest(canonical(operation)))
            if entry['approval']!='API01B_RECON_R1_CONDITIONAL_G_R_STATUS_ONLY':
                value=witness_call('POINTER_REPRESENTATION',lambda:r2_metadata_value(entry,witness,rows[entry['rowId']],operation,document),'r2_metadata_value')
                if value!=entry['value']:raise WitnessRefusal('POINTER_REPRESENTATION')
            elif observed!=entry['value']:raise WitnessRefusal('POINTER_REPRESENTATION')
            wp=witness_dir/(entry['id']+'.json');wp.write_bytes(canonical(witness));written+=1
            entry.update(receipt=wp.relative_to(ROOT).as_posix(),receiptSha256=digest(wp.read_bytes()))
            ledger['entries'].append(entry);dispositions.append({'id':entry['id'],'disposition':'ELIGIBLE','dimension':entry.get('scope','EXACT_PRIVATE_REPRESENTATION_ONLY'),'publication':'HOLD'})
        except (ValueError,KeyError,AssertionError,IndexError) as error:
            guard=error.guard if isinstance(error,WitnessRefusal) else 'UNKNOWN_REFUSAL';held_reasons[guard]=held_reasons.get(guard,0)+1
            if len(held_hashes)<16:held_hashes.append(digest(entry['id'].encode()))
            witness_note(state='FAIL',guard=guard,entryHashes=held_hashes)
            dispositions.append({'id':entry['id'],'disposition':'HOLD','reason':guard,'publication':'HOLD'})
        witness_note(eligible=len(ledger['entries']),partialFiles=written,held=sum(held_reasons.values()),heldReasons=held_reasons,entryHashes=held_hashes)
    if len(ledger['entries'])!=176:raise WitnessRefusal('METADATA_APPLY')
    original_ids={e['id'] for e in historical['entries']}|set(historical['pendingCandidateIds'])
    ledger['pendingCandidateIds']=sorted(original_ids-{e['id'] for e in ledger['entries']})
    if set(ledger['pendingCandidateIds'])!=set(historical['pendingCandidateIds']):raise WitnessRefusal('PENDING_INVENTORY')
    manual=witness_call('MANUAL_ANCHOR',lambda:current_manual(out),'current_manual')
    witness_call('METADATA_APPLY',lambda:apply_metadata(document,ledger,inventory,boundary,dependencies,manual_document=manual),'apply_metadata')
    if source_fingerprint()!=snapshot['sourceFingerprint']:raise WitnessRefusal('FIXTURE_SOURCE')
    witness_note(applied=176,chainsVerified=176)
    (out/'current-metadata.json').write_bytes(canonical(ledger))
    report={'sourceFingerprint':source_fingerprint(),'dependencyFingerprint':dependencies,'ledgerSha256':digest((out/'current-metadata.json').read_bytes()),'fixtureRun':snapshot['runId'],'historicalCorrectionsReviewed':176,'dispositions':dispositions,'pendingCandidateIds':ledger['pendingCandidateIds'],'publication':'ALL305_HOLD','FORM':'PRIVATE_PROPOSAL_NOT_ACTIVATED'}
    (out/'witness-refresh.json').write_bytes(canonical(report));return report


CI_INPUTS = "ci/api01b-inputs.json"
CI_WORKFLOW = ".github/workflows/api01b-foundation-qualification.yml"

DURABLE_MODE = "DURABLE_MAIN_V1"
DURABLE_WORKFLOW = ".github/workflows/api01b-qualification.yml"
DURABLE_POLICY = {"version": 1, "repository": "DonThuanUIT/family-management-backend",
                  "event": "workflow_dispatch", "ref": "refs/heads/main", "workflow": DURABLE_WORKFLOW,
                  "baseline": {"commit": "f6e0d6429090a833cc3651d00e91c9eca764dbc5",
                               "tree": "fe72b70fc337e7e74b063c4bcc33a1fe8a89ff5f"}}


def qualification_workflow_path():
    mode = os.environ.get("API01B_EXECUTION_MODE")
    if mode is None:
        return CI_WORKFLOW  # Historical temporary source/sole-parent workflow mode.
    if mode != DURABLE_MODE:
        raise ValueError("Unapproved qualification execution mode")
    return DURABLE_WORKFLOW


def verify_durable_workflow(candidate_sha, head, policy):
    """Dispatch inputs are independently reviewed anchors, never checkout-derived defaults."""
    if policy.get("durableQualification") != DURABLE_POLICY:
        raise ValueError("Unapproved durable execution policy")
    required = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted",
                "GITHUB_REPOSITORY": DURABLE_POLICY["repository"], "GITHUB_EVENT_NAME": "workflow_dispatch",
                "GITHUB_REF": "refs/heads/main", "GITHUB_SHA": candidate_sha,
                "GITHUB_WORKFLOW_SHA": candidate_sha,
                "GITHUB_WORKFLOW_REF": DURABLE_POLICY["repository"] + "/" + DURABLE_WORKFLOW + "@refs/heads/main"}
    if head != candidate_sha or any(os.environ.get(k) != v for k, v in required.items()):
        raise ValueError("Unapproved durable workflow/source envelope")
    expected = os.environ.get("API01B_WORKFLOW_SHA", "")
    if not re.fullmatch(r"[a-f0-9]{64}", expected) or expected == "0" * 64:
        raise ValueError("Independently reviewed workflow digest required")
    workflow = ci_source_file(DURABLE_WORKFLOW).read_bytes()
    if digest(workflow) != expected:
        raise ValueError("Workflow differs from reviewed identity")
    blob = launcher.capture(["git", "--no-optional-locks", "show", head + ":" + DURABLE_WORKFLOW],
                            env=ci_child_environment(), timeout=30)
    if blob.returncode or blob.stdout.encode() != workflow:
        raise ValueError("Durable workflow checkout differs from immutable source")
    if launcher.command(["git", "--no-optional-locks", "rev-parse", "--is-shallow-repository"]) != "false":
        raise ValueError("Full durable history required")
    baseline = DURABLE_POLICY["baseline"]
    if launcher.command(["git", "--no-optional-locks", "rev-parse", baseline["commit"] + "^{tree}"]) != baseline["tree"]:
        raise ValueError("Accepted integrated C1 baseline tree differs")
    if launcher.capture(["git", "--no-optional-locks", "merge-base", "--is-ancestor", baseline["commit"], candidate_sha],
                        env=ci_child_environment(), timeout=30).returncode:
        raise ValueError("Accepted integrated C1 baseline ancestry unavailable")



def static_intent(entry):
    return {k: entry[k] for k in ("id", "rowId", "pointer", "action", "value", "approval", "axis", "scope", "manualIntent", "witnessIntent") if k in entry}


# Historical C0 anchors remain immutable. C1 authorizes exactly two reviewed transitions.
GOVERNANCE_C0_BASELINE = {'commit': '01a0a19bbc853a0a4ec4ced310d889fbe31ed460', 'tree': '7a408024cf99cd0837c177c2b02723e89880b332'}
GOVERNANCE_C0_HISTORY = {'historicalBoundaryReconciliation': 'PRESERVED_AT_ORIGINAL_IDENTITY_NOT_REFRESHED', 'historicalSource': '80b41928069de717fdec14fe7e834045e267925d', 'integratedFiles': {'.github/workflows/ci.yml': '7cd5758c861ba78e6db16e6719ee6ef4444c60498937ed4a8a841034045a3d5d', 'ci/openapi-governance.json': 'e9d1a23e6cc8e49dcef8a36d61410f9265890e7d540583b2e1a1824eb85a4795', 'docs/testing/openapi-contract-governance.md': '1dc6c3fd573fa83b1e321e35b47e4f856ec6844a71c0273d25db291628fdb2ec', 'scripts/contract-governance.py': '71b8065c45ab15b4e02f84e40e4a2a779e6a48827df5172b49a8b1ac7af582d3', 'scripts/tests/test_contract_governance.py': '67ff83af1d82d24bedffef485911b0914ce20540d90aa414a2e3eab384362c8d'}, 'integratedHead': 'e802fdc2ce4dcd53518f5cbff71515e2f55446d0', 'integrationCommit': '9fff2d414a25ce59879a441e0831fc7052d1be3e', 'previousBaseline': {'commit': '96ceef2ac3ff128a5aebac10af26a2933aadcff3', 'tree': 'a7d9c63a11c4da04688f57c2f12da93dbd87422f'}}
GOVERNANCE_C0_FILES = {'.github/workflows/ci.yml': {'blob': '215642c354686a6584d31a12eb04a27ec45641f6',
                              'sha256': '7cd5758c861ba78e6db16e6719ee6ef4444c60498937ed4a8a841034045a3d5d'},
 'ci/openapi-governance.json': {'blob': '38476c66daf5b50041fc0bc893aec2a58a6c40d8',
                                'sha256': 'e9d1a23e6cc8e49dcef8a36d61410f9265890e7d540583b2e1a1824eb85a4795'},
 'docs/testing/openapi-contract-governance.md': {'blob': 'c9c4f782ae383c21ed6d4620f9ad1358d2787837',
                                                 'sha256': '1dc6c3fd573fa83b1e321e35b47e4f856ec6844a71c0273d25db291628fdb2ec'},
 'scripts/contract-governance.py': {'blob': 'b034400798dd848fbb70e36343672466380b82af',
                                    'sha256': '71b8065c45ab15b4e02f84e40e4a2a779e6a48827df5172b49a8b1ac7af582d3'},
 'scripts/tests/test_contract_governance.py': {'blob': 'ea4fe4ce8c5cddf1c51cd8e7bce377b423077354',
                                               'sha256': '67ff83af1d82d24bedffef485911b0914ce20540d90aa414a2e3eab384362c8d'}}
GOVERNANCE_C1_TRANSITION = {'acceptedParent': '01a0a19bbc853a0a4ec4ced310d889fbe31ed460',
 'acceptedRevision': 'ac0c08f347f6bea5b491d7c96e6eb55685349073',
 'acceptedTree': '1cadab2820ca515792e3f8cbcdad35d386b4bcc4',
 'files': {'docs/testing/openapi-contract-governance.md': {'newBlob': 'f4e536b42dfb610d7ada8ad8e06f1b55f9beb132',
                                                           'newSha256': '143d9b3c54d557916f9d577ee9ed6d016556cec3f75e833419f516e7ba72b7ff',
                                                           'oldBlob': 'c9c4f782ae383c21ed6d4620f9ad1358d2787837',
                                                           'oldSha256': '1dc6c3fd573fa83b1e321e35b47e4f856ec6844a71c0273d25db291628fdb2ec'},
           'scripts/tests/test_contract_governance.py': {'newBlob': '614aefc616ecc5c1543aacc69e6a5162d3d7fbfa',
                                                         'newSha256': 'b2211af077cb0eb94fff9334e46a75c32c27de8b20795069d24d947b12f803dc',
                                                         'oldBlob': 'ea4fe4ce8c5cddf1c51cd8e7bce377b423077354',
                                                         'oldSha256': '67ff83af1d82d24bedffef485911b0914ce20540d90aa414a2e3eab384362c8d'}},
 'historicalRevision': '01a0a19bbc853a0a4ec4ced310d889fbe31ed460',
 'mode': 'EXPLICIT_ACCEPTED_C1_TWO_FILE_TRANSITION',
 'requiredIntegratedMain': '07c7337c7b95e45988d8bad580caa0120c46b796',
 'schemaVersion': 1}

def current_governance_identities(policy):
    """Pure policy validation: no subprocess or self-approved checkout digests."""
    if policy.get("baseline") != GOVERNANCE_C0_BASELINE or policy.get("rebaselineHistory") != GOVERNANCE_C0_HISTORY:
        raise ValueError("Historical governance anchors differ")
    record = policy.get("currentGovernanceIdentity")
    if (type(record) is not dict or type(record.get("schemaVersion")) is not int
            or record != GOVERNANCE_C1_TRANSITION):
        raise ValueError("Unapproved current governance transition")
    current = copy.deepcopy(GOVERNANCE_C0_FILES)
    for path, row in record["files"].items():
        if row["oldBlob"] != current[path]["blob"] or row["oldSha256"] != current[path]["sha256"]:
            raise ValueError("Historical transition preimage differs")
        current[path] = {"blob": row["newBlob"], "sha256": row["newSha256"]}
    return current


def governance_git_blob(revision, path):
    if not re.fullmatch(r"[a-f0-9]{40}", revision) or path not in GOVERNANCE_C0_FILES:
        raise ValueError("Unapproved immutable governance object")
    result = subprocess.run(["git", "--no-optional-locks", "-c", "core.fsmonitor=false", "-C", str(ROOT),
                             "show", revision + ":" + path], env=ci_child_environment(), capture_output=True, timeout=30)
    if result.returncode or len(result.stdout) > 8388608:
        raise ValueError("Immutable governance object unavailable")
    return result.stdout


def verify_governance_checkout(policy):
    current = current_governance_identities(policy)
    for path, identity in current.items():
        # Current reviewed identities require exact native bytes, not a general newline waiver.
        if ci_input_digest(path, identity["sha256"], policy, True) != identity["sha256"]:
            raise ValueError("Current governance checkout differs")
    return current


def ci_manifest(*, strict_checkout=False):
    """Reviewed tracked policy replaces transport of historical review packages, never runtime proof."""
    policy = load(checked_local_file(CI_INPUTS))
    if policy.get("version") != 3 or policy.get("delivery") != "TRACKED_MINIMUM_SOURCE_POLICY_FRESH_RUNTIME_OUTPUTS_NO_PRIVATE_BUNDLE":
        raise ValueError("Unsupported clean-checkout input policy")
    inputs = policy["inputs"]
    if digest(canonical(inputs)) != policy["inputsSha256"]: raise ValueError("Input policy digest changed")
    for key, path in (("boundary", "src/openapi/resources/openapi-consumer-boundary.json"),
                      ("metadata", "src/openapi/resources/openapi-contract-metadata.json"), ("manual", "docker/swagger/openapi.yaml")):
        record = inputs[key]
        if record["path"] != path or ci_input_digest(path, record["sha256"], policy, strict_checkout) != record["sha256"]:
            raise ValueError("Tracked input identity changed")
    for path, expected in inputs["fixedSourceFiles"].items():
        # Fixed files outside metadata-reader roots are explicit source policy, not arbitrary evidence access.
        if path not in {"build.gradle.kts", "settings.gradle.kts", "scripts/test-db.py", "compose.test.yml", "ci/validate-openapi.sh", "ci/redocly.yaml", "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties"}:
            raise ValueError("Unknown fixed CI source")
        if ci_input_digest(path, expected, policy, strict_checkout) != expected: raise ValueError("Fixed source identity changed")
    for path,expected in policy["privateHelperPolicy"]["testSupportFiles"].items():
        if ci_input_digest(path,expected,policy,strict_checkout)!=expected:raise ValueError("Unreviewed test-support identity")
    boundary = load(checked_local_file(inputs["boundary"]["path"]))
    rows = boundary["rows"]; anchors = inputs["boundary"]["anchors"]
    if (len(rows) != 305 or len(anchors) != 305 or len({r["rowId"] for r in rows}) != 305
            or boundary["baseline"] != inputs["boundary"]["originalBaseline"]
            or boundary["discoveryManifestSha256"] != inputs["boundary"]["originalDiscoveryManifestSha256"]
            or boundary.get("reconciliation", {}).get("baseline") != policy["rebaselineHistory"]["previousBaseline"]["commit"]
            or boundary.get("reconciliation", {}).get("tree") != policy["rebaselineHistory"]["previousBaseline"]["tree"]):
        raise ValueError("CI boundary provenance/count differs")
    verify_governance_checkout(policy)
    for row in rows:
        immutable = {k: row[k] for k in ("rowId", "route", "relation", "runtimeMappings")}
        if row["decision"] != "HOLD" or anchors.get(row["rowId"]) != digest(canonical(immutable)):
            raise ValueError("CI boundary anchor changed or publication activated")
    ledger = load(checked_local_file(inputs["metadata"]["path"])); entries = ledger["entries"]
    candidates = inputs["metadata"]["candidates"]
    ids = [c["id"] for c in candidates]; applied = [e["id"] for e in entries]; pending = ledger["pendingCandidateIds"]
    if (len(ids) != len(set(ids)) or len(ids) != 200 or len(applied) != len(set(applied)) or len(applied) != 176
            or len(pending) != len(set(pending)) or len(pending) != 24 or set(applied) & set(pending)
            or set(applied) | set(pending) != set(ids) or set(inputs["metadata"]["intentAnchors"]) != set(applied)):
        raise ValueError("CI intent inventory changed")
    for entry in entries:
        if inputs["metadata"]["intentAnchors"][entry["id"]] != digest(canonical(static_intent(entry))):
            raise ValueError("Unreviewed metadata intent")
    expected_tools = {"jdk": ("25.0.4.1", "https://download.oracle.com/java/25/archive/jdk-25.0.4.1_linux-x64_bin.tar.gz"),
                      "gradle": ("9.7.1", "https://services.gradle.org/distributions/gradle-9.7.1-bin.zip"),
                      "python": ("3.14.8", "https://github.com/actions/python-versions/releases/download/3.14.8-36806082737/python-3.14.8-linux-24.04-x64.tar.gz")}
    if set(policy["toolchains"]) != set(expected_tools): raise ValueError("Unknown toolchain")
    for name, (version, url) in expected_tools.items():
        tool = policy["toolchains"][name]
        if tool["version"] != version or tool["url"] != url or not re.fullmatch(r"[a-f0-9]{64}", tool["sha256"]):
            raise ValueError("Unreviewed toolchain distribution")
    if policy["images"]["postgres"] not in launcher.APPROVED_IMAGES or policy["images"]["redocly"] != "redocly/cli@sha256:912aba196b6879cf69b872946c89db937ea4ef663670cfae5a1dc87f743978fc":
        raise ValueError("Unreviewed container identity")
    if len(policy["formCases"]) != 25 or list(policy["formCases"].values()).count(201) != 6:
        raise ValueError("FORM case inventory changed")
    validate_source_correspondence_policy(policy)
    return policy


def ci_input_digest(path, expected, policy, strict_checkout):
    data=ci_source_file(path).read_bytes();actual=digest(data)
    if actual==expected:return actual
    transform=policy.get("checkoutPolicy",{}).get("approvedLocalTransforms",{}).get(path)
    if (strict_checkout or transform is None or transform.get("workingSha256")!=actual
            or transform.get("gitByteSha256")!=expected or transform.get("transform")!="GIT_CLEAN_VERIFIED_CRLF_TO_LF"
            or digest(data.replace(b"\r\n",b"\n"))!=expected):raise ValueError("Unapproved source checkout bytes")
    return expected


def ci_source_file(relative):
    path = ROOT / relative
    if Path(relative).is_absolute() or ".." in Path(relative).parts or not path.resolve().is_relative_to(ROOT.resolve()):
        raise ValueError("CI source escape")
    for part in [path, *path.parents]:
        if part == ROOT.parent: break
        if part.exists() and (part.is_symlink() or getattr(part.lstat(), "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT):
            raise ValueError("Redirected CI source")
    if not path.is_file(): raise ValueError("CI source missing")
    return path


def candidate_intents():
    return ci_manifest()["inputs"]["metadata"]["candidates"]


def validate_manual_intent(document):
    anchors = ci_manifest()["inputs"]["manual"]["createdOperationAnchors"]
    operations = operations_by_route(document)
    for route, expected in anchors.items():
        if route not in operations or digest(canonical(operations[route])) != expected:
            raise WitnessRefusal("MANUAL_ANCHOR")
    return document


def current_manual(out):
    return validate_manual_intent(load(checked_local_file((out / "validation/manual.json").relative_to(ROOT).as_posix(), evidence=True)))


def ci_policy_fingerprint():
    return digest(canonical({"sourceFingerprint": source_fingerprint(), "ciFiles": {
        p: digest(ci_source_file(p).read_bytes()) for p in (CI_INPUTS, ".github/workflows/ci.yml", "scripts/tests/test_openapi.py")}}))


def ci_output(relative):
    path = ROOT / relative
    if not str(relative).startswith("build/api01b/") or ".." in Path(relative).parts:
        raise ValueError("CI output escape")
    return launcher.bounded_report_path(path)


def write_ci_json(relative, value):
    path = ci_output(relative); path.parent.mkdir(parents=True, exist_ok=True)
    data = canonical(value)
    if path.exists():
        if path.read_bytes() != data: raise ValueError("Existing CI evidence differs")
    else:
        with path.open("xb") as target: target.write(data)
    return path


def prepare_ci_inputs(inputs=CI_INPUTS):
    if inputs != CI_INPUTS: raise ValueError("Fixed CI manifest required")
    policy = ci_manifest()
    verify_source_correspondence_checkout(policy)
    result = {"status": "TRACKED_SOURCE_INPUTS_VALIDATED_NOT_RUNTIME_PASS", "sourceFingerprint": source_fingerprint(),
              "ciPolicyFingerprint": ci_policy_fingerprint(), "manifestSha256": digest(ci_source_file(CI_INPUTS).read_bytes()),
              "boundaryRows": 305, "metadataIntents": 176, "candidateIds": 200, "pendingDecisions": 24,
              "historicalRuntimeInputs": 0, "externalPrivateInputTransport": "NOT_REQUIRED", "publication": "ALL305_HOLD"}
    write_ci_json("build/api01b/ci-inputs/" + result["ciPolicyFingerprint"] + "/source-inputs.json", result)
    return result


def hosted_preflight(expected_source, expected_policy, expected_workflow, candidate_sha):
    import platform
    release=native_ubuntu()
    policy=ci_manifest(strict_checkout=True);q=policy["qualification"]
    workflow_path = qualification_workflow_path()
    durable = workflow_path == DURABLE_WORKFLOW
    required = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted",
                "GITHUB_EVENT_NAME": "workflow_dispatch" if durable else "push",
                "GITHUB_REPOSITORY": DURABLE_POLICY["repository"] if durable else q["repository"],
                "GITHUB_REF": "refs/heads/main" if durable else q["ref"]}
    if any(os.environ.get(k)!=v for k,v in required.items()):raise ValueError("Unapproved hosted push context")
    verify_source_correspondence_checkout(policy,strict=True)
    if any(not re.fullmatch(r"[A-Za-z0-9._-]{1,80}",os.environ.get(k,"")) for k in ("ImageOS","ImageVersion")):raise ValueError("Actual runner identity missing")
    if expected_workflow is not None:raise ValueError("Self-referential workflow hash input prohibited")
    if not re.fullmatch(r"[a-f0-9]{40}",candidate_sha or "") or candidate_sha=="0"*40:raise ValueError("Exact reviewed source commit required")
    if any(not re.fullmatch(r"[a-f0-9]{64}",v or "") for v in (expected_source,expected_policy)):raise ValueError("Reviewed source/policy required")
    if source_fingerprint()!=expected_source or ci_policy_fingerprint()!=expected_policy:raise ValueError("Unreviewed checkout bytes")
    head=launcher.command(["git","--no-optional-locks","rev-parse","HEAD"])
    if head!=os.environ.get("GITHUB_SHA") or candidate_sha!=os.environ.get("API01B_SOURCE_COMMIT"):raise ValueError("Source/orchestration identity mismatch")
    source_tree=os.environ.get("API01B_SOURCE_TREE","")
    if not re.fullmatch(r"[a-f0-9]{40}",source_tree) or launcher.command(["git","--no-optional-locks","rev-parse",candidate_sha+"^{tree}"])!=source_tree:raise ValueError("Source tree differs from independently reviewed projection")
    if durable:
        verify_durable_workflow(candidate_sha, head, policy)
    else:
        verify_workflow_ancestry(candidate_sha,head)
    verify_integration_history(candidate_sha,policy)
    workflow=ci_source_file(workflow_path).read_bytes()
    return {"os":release["ID"],"version":release["VERSION_ID"],"architecture":platform.machine(),"kernel":platform.release(),
            "ImageOS":os.environ["ImageOS"],"ImageVersion":os.environ["ImageVersion"],"sourceCommit":candidate_sha,"sourceTree":source_tree,"workflowCommit":head,
            "workflowSha256":digest(workflow),"sourceFingerprint":expected_source,"ciPolicyFingerprint":expected_policy}


def native_ubuntu():
    import platform
    if (os.name != "posix" or platform.system() != "Linux" or platform.machine() != "x86_64"
            or Path("/.dockerenv").exists() or "microsoft" in platform.release().lower()):
        raise ValueError("Native Ubuntu x86_64 qualification required")
    release=platform.freedesktop_os_release()
    if release.get("ID")!="ubuntu" or release.get("VERSION_ID")!="24.04":raise ValueError("Ubuntu24.04 required")
    return release


def verify_integration_history(candidate_sha,policy):
    current_governance_identities(policy)
    if not isinstance(candidate_sha, str) or not re.fullmatch(r"[a-f0-9]{40}", candidate_sha):
        raise ValueError("Immutable current candidate required")
    history=policy["rebaselineHistory"];baseline=policy["baseline"]
    for revision in (baseline["commit"],history["historicalSource"],history["integrationCommit"]):
        if launcher.capture(["git","--no-optional-locks","merge-base","--is-ancestor",revision,candidate_sha],env=ci_child_environment(),timeout=30).returncode:raise ValueError("Required integrated ancestry unavailable")
    actual=launcher.command(["git","--no-optional-locks","rev-list","--parents","-n","1",history["integrationCommit"]]).split()
    if actual!=[history["integrationCommit"],history["historicalSource"],baseline["commit"]]:raise ValueError("Integration merge parents differ")
    if launcher.command(["git","--no-optional-locks","rev-parse",baseline["commit"]+"^{tree}"])!=baseline["tree"]:raise ValueError("Integrated baseline tree differs")
    expected=[baseline["commit"],history["previousBaseline"]["commit"],history["integratedHead"]]
    if launcher.command(["git","--no-optional-locks","rev-list","--parents","-n","1",baseline["commit"]]).split()!=expected:raise ValueError("Integrated main parents differ")
    delta=launcher.command(["git","--no-optional-locks","diff","--name-only",history["previousBaseline"]["commit"],baseline["commit"]]).splitlines()
    if sorted(delta)!=sorted(history["integratedFiles"]):raise ValueError("Integrated main delta differs")
    current = current_governance_identities(policy)
    transition = GOVERNANCE_C1_TRANSITION
    accepted = transition["acceptedRevision"]
    for required in (accepted, transition["requiredIntegratedMain"]):
        if launcher.capture(["git","--no-optional-locks","merge-base","--is-ancestor",required,candidate_sha],env=ci_child_environment(),timeout=30).returncode:
            raise ValueError("Accepted C1/current main ancestry unavailable")
    if launcher.command(["git","--no-optional-locks","rev-list","--parents","-n","1",accepted]).split() != [accepted,transition["acceptedParent"]]:
        raise ValueError("Accepted C1 parents differ")
    if launcher.command(["git","--no-optional-locks","rev-parse",accepted+"^{tree}"]) != transition["acceptedTree"]:
        raise ValueError("Accepted C1 tree differs")
    for path, old in GOVERNANCE_C0_FILES.items():
        historical = governance_git_blob(baseline["commit"], path)
        if digest(historical) != old["sha256"] or git_blob_identity(historical) != old["blob"]:
            raise ValueError("Historical C0 immutable identity differs")
        expected = current[path]
        candidate = governance_git_blob(candidate_sha, path)
        if digest(candidate) != expected["sha256"] or git_blob_identity(candidate) != expected["blob"]:
            raise ValueError("Unapproved current governance identity")
        accepted_bytes = governance_git_blob(accepted, path)
        if digest(accepted_bytes) != expected["sha256"] or git_blob_identity(accepted_bytes) != expected["blob"]:
            raise ValueError("Accepted C1 immutable identity differs")
    verify_governance_checkout(policy)



def verify_workflow_ancestry(candidate_sha, head):
    parents=launcher.command(["git","--no-optional-locks","rev-list","--parents","-n","1",head]).split()
    if parents!=[head,candidate_sha]:raise ValueError("Workflow commit must have exactly the reviewed sole parent")
    delta=launcher.command(["git","--no-optional-locks","diff-tree","--no-commit-id","--name-status","-r",candidate_sha,head]).splitlines()
    if delta!=["A\t"+CI_WORKFLOW]:raise ValueError("Workflow commit must add exactly one workflow path")
    if launcher.command(["git","--no-optional-locks","ls-tree",candidate_sha,"--",CI_WORKFLOW]):raise ValueError("Qualification workflow already exists in source parent")
    workflow=ci_source_file(CI_WORKFLOW).read_bytes()
    blob=launcher.capture(["git","--no-optional-locks","show",head+":"+CI_WORKFLOW],env=ci_child_environment(),timeout=30)
    if blob.returncode or blob.stdout.encode()!=workflow:raise ValueError("Workflow checkout differs from immutable Git bytes")


SDK_DIGESTS = {"jdk":"dd7e7f51d23bcffe85f1a439577ce1c0190a33417b34afdb338f9b3897bdeaec","gradle":"acd53f1edaf02f1a8ff99879f8a34b302661a057d9b063ae9e35b552f804d20a","python":"fa74abc70a55c10f6631967784878704eef81bbde9b8ec27469534f6ba997cb3"}
ARCHIVE_GUARDS = {"VALIDATED","MATERIALIZED","RUNTIME_PROBED","INSTALLED_VERIFIED","PATH_REFUSED","DUPLICATE_MEMBER","REDIRECTED_ANCESTOR","SPECIAL_MEMBER","MEMBER_LIMIT","EXPANSION_LIMIT","LINK_ESCAPE","LINK_MISSING","LINK_TYPE","LINK_CYCLE","LINK_CHAIN_LIMIT","DESTINATION_EXISTS","OS_MATERIALIZATION_REFUSED","ARCHIVE_READ_REFUSED","INTEGRITY_REFUSED","IDENTITY_REFUSED","ACQUISITION_REFUSED"}


class ArchiveRefusal(ValueError):
    def __init__(self, guard, member_type="none", member="", count=0, expanded=0):
        self.guard=guard;self.member_type=member_type;self.member_identity=digest(member.encode(errors="surrogatepass")) if member else ""
        self.count=min(count,100000);self.expanded=min(expanded,2*1024**3)
        super().__init__(guard) # Never arbitrary member paths or vendor exception text.


def archive_plan(archive, kind, installation_prefix=""):
    """Complete bounded metadata validation, before creating any destination."""
    import tarfile,zipfile,posixpath
    from pathlib import PurePosixPath
    entries={};order=[];total=0;count=0;root_seen=False
    def refuse(code, typ="none", name=""):raise ArchiveRefusal(code,typ,name,count,total)
    def normalized(value):
        p=PurePosixPath(value)
        if not value or p.is_absolute() or ".." in p.parts or any(c in value for c in ("\\",":","\x00")):refuse("PATH_REFUSED","none",value)
        return p.as_posix().removeprefix("./")
    prefix=normalized(installation_prefix) if installation_prefix else ""
    if kind=="zip":
        with zipfile.ZipFile(archive) as z:
            if len(z.infolist())>100000:refuse("MEMBER_LIMIT")
            metadata=[(i.filename,"directory" if i.is_dir() else "symlink" if stat.S_ISLNK(i.external_attr>>16) else "special" if stat.S_IFMT(i.external_attr>>16) not in (0,stat.S_IFREG) else "file",i.file_size,i.external_attr>>16,"",i.filename) for i in z.infolist()]
    elif kind=="tar":
        with tarfile.open(archive) as t:
            metadata=[]
            for i in t:
                if len(metadata)>=100000:refuse("MEMBER_LIMIT")
                typ="directory" if i.isdir() else "file" if i.isfile() and not i.issparse() else "symlink" if i.issym() else "hardlink" if i.islnk() else "special"
                metadata.append((i.name,typ,i.size,i.mode,i.linkname,i.name))
    else:refuse("SPECIAL_MEMBER")
    for raw,typ,size,mode,link,original in metadata:
        count+=1
        if count>100000:refuse("MEMBER_LIMIT",typ)
        name=normalized(raw)
        if name==".":
            if typ!="directory":refuse("PATH_REFUSED",typ,name)
            if root_seen:refuse("DUPLICATE_MEMBER",typ,name)
            root_seen=True;continue
        if name in entries:refuse("DUPLICATE_MEMBER",typ,name)
        if prefix and name!=prefix and not name.startswith(prefix+"/"):refuse("PATH_REFUSED",typ,name)
        if typ not in {"directory","file","symlink"} or (kind=="zip" and typ=="symlink"):refuse("SPECIAL_MEMBER",typ,name)
        if size<0:refuse("EXPANSION_LIMIT",typ,name)
        total+=size
        if total>2*1024**3:refuse("EXPANSION_LIMIT",typ,name)
        entry={"name":name,"type":typ,"bytes":size,"mode":mode,"original":original,"link":link}
        if typ=="symlink":
            if PurePosixPath(link).is_absolute() or any(c in link for c in ("\\",":","\x00")):refuse("LINK_ESCAPE",typ,name)
            target=posixpath.normpath(posixpath.join(posixpath.dirname(name),link))
            if target in ("",".","..") or target.startswith("../") or (prefix and target!=prefix and not target.startswith(prefix+"/")):refuse("LINK_ESCAPE",typ,name)
            entry["target"]=normalized(target)
        entries[name]=entry;order.append(name)
    for name,entry in entries.items():
        for parent in PurePosixPath(name).parents:
            other=entries.get(parent.as_posix())
            if other and other["type"]!="directory":refuse("REDIRECTED_ANCESTOR",entry["type"],name)
    def resolve(name,chain):
        while True:
            if name in chain:refuse("LINK_CYCLE","symlink",name)
            if len(chain)>64:refuse("LINK_CHAIN_LIMIT","symlink",name)
            chain.add(name);entry=entries.get(name)
            if entry is None:refuse("LINK_MISSING","symlink",name)
            if entry["type"]=="symlink":name=entry["target"];continue
            if entry["type"]!="file":refuse("LINK_TYPE","symlink",name)
            return name
    for name,entry in entries.items():
        if entry["type"]=="symlink":entry["resolved"]=resolve(name,set())
    return {"entries":entries,"order":order,"members":count,"expandedBytes":total,"kind":kind,"prefix":prefix}


def materialize_archive(archive, destination, plan):
    import tarfile,zipfile
    from pathlib import PurePosixPath
    destination=Path(destination)
    if destination.exists() or destination.is_symlink():raise ArchiveRefusal("DESTINATION_EXISTS")
    for parent in destination.parents:
        if parent.exists() and (parent.is_symlink() or getattr(parent.lstat(),"st_file_attributes",0)&stat.FILE_ATTRIBUTE_REPARSE_POINT):raise ArchiveRefusal("REDIRECTED_ANCESTOR")
    entries=plan["entries"];records={};current=None
    try:
        destination.mkdir(parents=True)
        # Include implicit parents of links as well as files, before creating ANY links.
        directories={p.as_posix() for name in entries for p in PurePosixPath(name).parents if p.as_posix()!="."}
        directories.update(name for name,e in entries.items() if e["type"]=="directory")
        for name in sorted(directories,key=lambda n:(len(PurePosixPath(n).parts),n)):(destination/name).mkdir(exist_ok=True)
        handle=zipfile.ZipFile(archive) if plan["kind"]=="zip" else tarfile.open(archive)
        with handle:
            for name in plan["order"]:
                current=entries[name]
                if current["type"]!="file":continue
                reader=handle.open(current["original"]) if plan["kind"]=="zip" else handle.extractfile(current["original"])
                size=0;h=hashlib.sha256()
                with reader, (destination/name).open("xb") as output:
                    while data:=reader.read(1024*1024):
                        size+=len(data)
                        if size>current["bytes"]:raise ArchiveRefusal("EXPANSION_LIMIT","file",name,plan["members"],plan["expandedBytes"])
                        output.write(data);h.update(data)
                if size!=current["bytes"]:raise ArchiveRefusal("INTEGRITY_REFUSED","file",name)
                (destination/name).chmod((current["mode"]&0o755) or 0o644);records[name]=h.hexdigest()
        for name in plan["order"]:
            current=entries[name]
            if current["type"]=="symlink":(destination/name).symlink_to(current["link"])
        for name,current in entries.items():
            if current["type"]=="symlink":
                path=destination/name
                if not path.is_symlink() or path.resolve(strict=True)!=(destination/current["resolved"]).resolve(strict=True) or not path.resolve().is_relative_to(destination.resolve()):raise ArchiveRefusal("LINK_ESCAPE","symlink",name)
        return records
    except OSError as error:
        raise ArchiveRefusal("OS_MATERIALIZATION_REFUSED",current["type"] if current else "none",current["name"] if current else "",plan["members"],plan["expandedBytes"]) from None


def safe_tool_archive(archive, destination, kind, *, installation_prefix=""):
    plan=archive_plan(archive,kind,installation_prefix)
    return materialize_archive(archive,destination,plan)


def archive_diagnostic(tool, phase, state, guard, plan=None, failure=None):
    value=diagnostic_state()
    value["archiveEvidence"][tool]={"tool":tool,"archiveSha256":SDK_DIGESTS[tool],"phase":phase,"state":state,"guard":guard,
        "memberType":failure.member_type if failure else "none","memberIdentity":failure.member_identity if failure else "",
        "members":failure.count if failure else plan["members"] if plan else 0,"expandedBytes":failure.expanded if failure else plan["expandedBytes"] if plan else 0}
    store_diagnostic(value)


def materialize_approved_sdk(name, archive, destination, tool):
    if tool["sha256"]!=SDK_DIGESTS[name]:raise ArchiveRefusal("INTEGRITY_REFUSED")
    phase="validation";plan=None
    try:
        plan=archive_plan(archive,tool["kind"],tool["prefix"])
        archive_diagnostic(name,phase,"PASS","VALIDATED",plan)
        phase="materialization";records=materialize_archive(archive,destination,plan)
        archive_diagnostic(name,phase,"PASS","MATERIALIZED",plan)
        return records
    except ArchiveRefusal as error:
        archive_diagnostic(name,phase,"FAIL",error.guard,plan,error);raise
    except Exception:
        error=ArchiveRefusal("ARCHIVE_READ_REFUSED")
        archive_diagnostic(name,phase,"FAIL",error.guard,plan,error)
        raise error from None


def sdk_identity_probe(name, action):
    previous=diagnostic_state()["archiveEvidence"][name];counts={"members":previous["members"],"expandedBytes":previous["expandedBytes"]}
    try:result=qualification_stage("installed-identity",action)
    except BaseException:
        archive_diagnostic(name,"installed-identity","FAIL","IDENTITY_REFUSED",counts);raise
    archive_diagnostic(name,"installed-identity","PASS","RUNTIME_PROBED",counts)
    return result


def verify_sdk_installed(identity, policy):
    try:verify_installed_tools(identity,policy)
    except BaseException as error:
        tool=None;trace=error.__traceback__
        while trace:
            if trace.tb_frame.f_code.co_name=="verify_installed_tools":tool=trace.tb_frame.f_locals.get("name")
            trace=trace.tb_next
        if tool in SDK_DIGESTS:
            previous=diagnostic_state()["archiveEvidence"][tool];counts={"members":previous["members"],"expandedBytes":previous["expandedBytes"]}
            archive_diagnostic(tool,"installed-identity","FAIL",error.guard if isinstance(error,ArchiveRefusal) else "IDENTITY_REFUSED",counts,error if isinstance(error,ArchiveRefusal) else None)
        raise
    for tool in policy["toolchains"]:
        previous=diagnostic_state()["archiveEvidence"][tool]
        archive_diagnostic(tool,"installed-identity","PASS","INSTALLED_VERIFIED",{"members":previous["members"],"expandedBytes":previous["expandedBytes"]})


def ci_child_environment():
    # One reviewed standard/bootstrap/private decision path for every Python launcher.
    return launcher.child_environment()


def download_tool(tool, target):
    import urllib.request, time
    from urllib.parse import urlsplit
    allowed = {"download.oracle.com", "services.gradle.org", "downloads.gradle.org", "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com"}
    start = time.monotonic(); size = 0; h = hashlib.sha256()
    with urllib.request.urlopen(tool["url"], timeout=60) as response:
        final = urlsplit(response.geturl())
        if final.scheme != "https" or (final.hostname not in allowed and not (final.hostname or "").endswith(".blob.core.windows.net")):
            raise ValueError("Unapproved SDK redirect")
        with target.open("xb") as output:
            while data := response.read(1024*1024):
                size += len(data)
                if size > 400*1024**2 or time.monotonic()-start > 600: raise ValueError("SDK download bound")
                h.update(data); output.write(data)
    if h.hexdigest() != tool["sha256"]: raise ArchiveRefusal("INTEGRITY_REFUSED")
    return size


def ci_bootstrap(inputs, expected_source, expected_policy, expected_workflow, candidate_sha):
    import platform
    if inputs != CI_INPUTS: raise ValueError("Fixed manifest required")
    runner = hosted_preflight(expected_source, expected_policy, expected_workflow, candidate_sha)
    prepare_ci_inputs(inputs); policy = ci_manifest(); root = ci_output("build/api01b/ci-toolchains")
    if root.exists(): raise ValueError("Fresh toolchain workspace required")
    root.mkdir(parents=True); installed = {}; tool_dirs = {}
    for name, tool in policy["toolchains"].items():
        archive = root / (name + (".zip" if tool["kind"] == "zip" else ".tar.gz"))
        try: size = download_tool(tool, archive)
        except BaseException as error:
            archive_diagnostic(name,"acquisition","FAIL",error.guard if isinstance(error,ArchiveRefusal) else "ACQUISITION_REFUSED",failure=error if isinstance(error,ArchiveRefusal) else None);raise
        if name == "gradle":
            # Same URL hash/path algorithm as the existing Gradle Wrapper; verified distribution is seeded privately.
            value = int.from_bytes(hashlib.md5(tool["url"].encode(), usedforsecurity=False).digest(), "big"); encoded = ""
            while value: value, rem = divmod(value, 36); encoded = "0123456789abcdefghijklmnopqrstuvwxyz"[rem] + encoded
            destination = root / "gradle-user/wrapper/dists/gradle-9.7.1-bin" / encoded
        else: destination = root / name
        records = qualification_stage("archive-verification", lambda: materialize_approved_sdk(name, archive, destination, tool))
        home = destination / tool["prefix"] if tool["prefix"] else destination
        executable = home / tool["executable"]; key = executable.relative_to(destination).as_posix()
        if key not in records or digest(executable.read_bytes()) != records[key]: raise ValueError("Installed SDK identity mismatch")
        installed[name] = {"version": tool["version"], "url": tool["url"], "archiveSha256": tool["sha256"], "archiveBytes": size,
                           "executable": str(executable), "executableSha256": records[key], "home": str(home)}
        tool_dirs[name] = home
        if name == "gradle": (destination / "gradle-9.7.1-bin.zip.ok").touch(exist_ok=False)
    # Reproduce only the required local alias; never execute vendor setup.sh or upgrade pip.
    alias = tool_dirs["python"] / "bin/python"
    if not alias.exists(): alias.symlink_to("python3.14")
    if alias.resolve() != Path(installed["python"]["executable"]).resolve(): raise ValueError("Unexpected Python alias")
    env = ci_child_environment(); temp = root / "tmp"; temp.mkdir()
    env.update(JAVA_HOME=str(tool_dirs["jdk"]), GRADLE_USER_HOME=str(root/"gradle-user"), TEMP=str(temp), TMP=str(temp), TMPDIR=str(temp), LD_LIBRARY_PATH=str(tool_dirs["python"]/"lib"))
    env["PATH"] = str(tool_dirs["python"]/"bin") + os.pathsep + str(tool_dirs["jdk"]/"bin") + os.pathsep + env.get("PATH", "")
    def python_probe():
        py = launcher.command([installed["python"]["executable"], "-B", "-I", "-c", 'import sys,platform,json,ssl,pathlib,hashlib;paths=sorted({str(pathlib.Path(line.split()[-1]).resolve()) for line in pathlib.Path("/proc/self/maps").read_text().splitlines() if "/libpython3.14.so" in line});print(json.dumps({"version":platform.python_version(),"implementation":platform.python_implementation(),"machine":platform.machine(),"ssl":ssl.OPENSSL_VERSION,"prefix":sys.prefix,"execPrefix":sys.exec_prefix,"sslModule":ssl.__file__,"sharedLibraries":paths,"sharedLibrarySha256":hashlib.sha256(pathlib.Path(paths[0]).read_bytes()).hexdigest() if len(paths)==1 else ""}))'], env=env)
        python_identity = json.loads(py)
        if python_identity["version"] != "3.14.8" or python_identity["implementation"] != "CPython" or python_identity["machine"] != "x86_64": raise ValueError("Interpreter identity differs")
        if any(Path(python_identity[k]).resolve()!=tool_dirs["python"].resolve() for k in ("prefix","execPrefix")) or not Path(python_identity["sslModule"]).resolve().is_relative_to(tool_dirs["python"].resolve()):raise ArchiveRefusal("IDENTITY_REFUSED")
        expected_library=(tool_dirs["python"]/"lib/libpython3.14.so.1.0").resolve(strict=True)
        if python_identity["sharedLibraries"]!=[str(expected_library)] or python_identity["sharedLibrarySha256"]!=digest(expected_library.read_bytes()):raise ArchiveRefusal("IDENTITY_REFUSED")
        return python_identity
    python_identity=sdk_identity_probe("python",python_probe)
    def jdk_probe():
        java = launcher.capture([installed["jdk"]["executable"], "-XshowSettings:properties", "-version"], env=env, timeout=30)
        properties = dict(re.findall(r"^\s*(java.version|java.vendor|java.runtime.version|os.arch)\s*=\s*(.*)$", java.stdout+java.stderr, re.M))
        if java.returncode or properties.get("java.version") != "25.0.4.1" or properties.get("java.vendor") != "Oracle Corporation" or properties.get("os.arch") != "amd64": raise ValueError("JVM identity differs")
        return properties
    properties=sdk_identity_probe("jdk",jdk_probe)
    def gradle_probe():
        gradle = launcher.command([installed["gradle"]["executable"], "--version"], env=env, timeout=120)
        if not re.search(r"(?m)^Gradle 9\.7\.1\s*$", gradle): raise ValueError("Gradle identity differs")
        return gradle
    gradle=sdk_identity_probe("gradle",gradle_probe)
    receipt = {"status": "VERIFIED_PINNED_ACQUISITION_AND_INSTALLED_IDENTITIES", "runner": runner, "installed": installed,
               "pythonRuntime": python_identity, "javaRuntime": properties, "gradleRuntime": "9.7.1",
               "environment": {k: env[k] for k in ("JAVA_HOME", "GRADLE_USER_HOME", "TEMP", "TMP", "TMPDIR", "LD_LIBRARY_PATH")}}
    qualification_stage("installed-identity", lambda: verify_sdk_installed(receipt, policy))
    record_tool_identities(receipt)
    write_ci_json("build/api01b/ci-toolchains/identity.json", receipt)
    return receipt


def verify_installed_tools(identity, policy):
    import tarfile, zipfile
    from pathlib import PurePosixPath
    root = ci_output("build/api01b/ci-toolchains")
    for name, tool in policy["toolchains"].items():
        archive = root / (name + (".zip" if tool["kind"] == "zip" else ".tar.gz"))
        if digest(archive.read_bytes()) != tool["sha256"]: raise ValueError("Acquisition archive changed")
        record = identity["installed"][name]
        member = (tool["prefix"]+"/" if tool["prefix"] else "")+tool["executable"]
        if tool["kind"] == "zip":
            with zipfile.ZipFile(archive) as z: expected = digest(z.read(member))
        else:
            with tarfile.open(archive) as t:
                selected = [m for m in t.getmembers() if PurePosixPath(m.name).as_posix()==member]
                if len(selected)!=1 or not selected[0].isfile(): raise ValueError("SDK executable member differs")
                expected = digest(t.extractfile(selected[0]).read())
        if name == "gradle":
            value=int.from_bytes(hashlib.md5(tool["url"].encode(),usedforsecurity=False).digest(),"big"); encoded=""
            while value:value,rem=divmod(value,36);encoded="0123456789abcdefghijklmnopqrstuvwxyz"[rem]+encoded
            destination=root/"gradle-user/wrapper/dists/gradle-9.7.1-bin"/encoded
        else:destination=root/name
        expected_home=destination/tool["prefix"] if tool["prefix"] else destination
        if record["home"]!=str(expected_home) or record["executable"]!=str(expected_home/tool["executable"]):raise ValueError("Unreviewed SDK installation location")
        # Re-derive installed file identities from the hash-pinned archive, not the self-reported receipt.
        if tool["kind"]=="zip":
            with zipfile.ZipFile(archive) as z:
                for item in z.infolist():
                    if not item.is_dir():
                        target=destination/PurePosixPath(item.filename)
                        if not target.resolve().is_relative_to(root.resolve()) or digest(target.read_bytes())!=digest(z.read(item)):raise ValueError("Installed SDK file changed")
        else:
            with tarfile.open(archive) as t:
                for item in t.getmembers():
                    if item.isfile():
                        target=destination/PurePosixPath(item.name)
                        if not target.resolve().is_relative_to(root.resolve()) or digest(target.read_bytes())!=digest(t.extractfile(item).read()):raise ValueError("Installed SDK file changed")
        plan=archive_plan(archive,tool["kind"],tool["prefix"])
        for member,entry in plan["entries"].items():
            target=destination/member
            if entry["type"]=="symlink":
                if not target.is_symlink() or target.readlink().as_posix()!=entry["link"] or target.resolve(strict=True)!=(destination/entry["resolved"]).resolve(strict=True):raise ArchiveRefusal("IDENTITY_REFUSED","symlink",member)
            elif entry["type"]=="file" and (target.is_symlink() or not target.is_file()):raise ArchiveRefusal("IDENTITY_REFUSED","file",member)
        path = Path(record["executable"])
        if (record["archiveSha256"] != tool["sha256"] or record["version"] != tool["version"]
                or record["executableSha256"] != expected or not path.resolve().is_relative_to(root.resolve())
                or digest(path.read_bytes()) != expected): raise ValueError("Installed tool is not pinned archive executable")
    expected_environment = {"JAVA_HOME":identity["installed"]["jdk"]["home"], "GRADLE_USER_HOME":str(root/"gradle-user"),
                            "TEMP":str(root/"tmp"), "TMP":str(root/"tmp"), "TMPDIR":str(root/"tmp"), "LD_LIBRARY_PATH":str(Path(identity["installed"]["python"]["home"])/"lib")}
    if identity["environment"] != expected_environment: raise ValueError("Unreviewed tool/cache/temp locations")


def validate_helper_evidence(value):
    expected={"schema","invocation","executableSha256","librarySha256","version","comparisons","failureReasons","gradleExit","timeout"}
    if not isinstance(value,dict) or set(value)!=expected or type(value["schema"])!=int or value["schema"]!=1:raise ValueError("Helper diagnostic schema differs")
    binding=qualification_binding()
    if value["invocation"]!=binding["runId"]+'-'+binding["attempt"] or value["executableSha256"]!=launcher.HELPER_EXE_SHA or value["librarySha256"]!=launcher.HELPER_LIB_SHA or value["version"]!="3.14.8":raise ValueError("Helper diagnostic identity differs")
    if value["gradleExit"] is not None and (type(value["gradleExit"])!=int or not -(2**31)<=value["gradleExit"]<=2**32-1):raise ValueError("Helper Gradle exit differs")
    if value["timeout"] not in {"UNKNOWN","NONE","TIMEOUT","INTERRUPTED"}:raise ValueError("Helper timeout differs")
    if not isinstance(value["failureReasons"],list) or len(value["failureReasons"])>16 or len(set(value["failureReasons"]))!=len(value["failureReasons"]) or not set(value["failureReasons"])<=launcher.POLICY_REASONS:raise ValueError("Helper reason inventory differs")
    if not isinstance(value["comparisons"],dict) or set(value["comparisons"])!={"A_APPROVED","B_FILTERED","C_CORRECTED"}:raise ValueError("Helper comparison slots differ")
    for record in value["comparisons"].values():
        if not isinstance(record,dict) or set(record)!={"state","reason","exit"} or record["state"] not in {"PASS","FAIL","UNKNOWN"} or record["reason"] not in launcher.POLICY_REASONS|{"VERIFIED","NOT_OBSERVED"}:raise ValueError("Helper observation differs")
        if record["exit"] is not None and (type(record["exit"])!=int or not -(2**31)<=record["exit"]<=2**32-1):raise ValueError("Helper process exit differs")
        if record["state"]=="PASS" and (record["reason"]!="VERIFIED" or record["exit"]!=0):raise ValueError("Helper success unsupported")
        if record["state"]=="FAIL" and (record["reason"] not in launcher.POLICY_REASONS or record["exit"] is None):raise ValueError("Helper failure unsupported")
        if record["state"]=="UNKNOWN" and (record["reason"]!="NOT_OBSERVED" or record["exit"] is not None):raise ValueError("Helper unknown observation differs")
    return value


def jvm_helper_preflight(identity):
    root=Path(identity["installed"]["python"]["home"])
    binding=qualification_binding()
    config={"FM_TEST_HELPER_MODE":"PINNED_PRIVATE_V1","FM_TEST_HELPER_ROOT":str(root),"FM_TEST_HELPER_EXECUTABLE":str(root/"bin/python3.14"),"FM_TEST_HELPER_LIBRARY":str(root/"lib/libpython3.14.so.1.0"),"FM_TEST_HELPER_INVOCATION":binding['runId']+'-'+binding['attempt']}
    receipt={"schema":1,"invocation":config['FM_TEST_HELPER_INVOCATION'],"executableSha256":launcher.HELPER_EXE_SHA,"librarySha256":launcher.HELPER_LIB_SHA,"version":"3.14.8","comparisons":{key:{"state":"UNKNOWN","reason":"NOT_OBSERVED","exit":None} for key in ('A_APPROVED','B_FILTERED','C_CORRECTED')},"failureReasons":[],"gradleExit":None,"timeout":"UNKNOWN"}
    result=None
    try:
        launcher.helper_configuration(config)
        os.environ.update(config) # Metadata only; Gradle still excludes all loader keys from Java.
        env=ci_child_environment();env["FM_TEST_HELPER_PREFLIGHT"]="true"
        result=launcher.capture([str(ROOT/'gradlew'),'--no-daemon','--console=plain','testSafetyTest','--tests','com.familyfund.testsupport.IsolatedDatabasePolicyTest.privateHelperJvmBoundaryQualification'],env=env,timeout=900)
        receipt['gradleExit']=result.returncode;receipt['timeout']='NONE'
        data=(result.stdout+result.stderr).encode()
        if launcher.SENSITIVE.search(data):raise ValueError("Private helper output audit refused")
        log=ci_output('build/api01b/ci-hosted/jvm-helper-preflight.log')
        with log.open('xb') as f:f.write(data)
        path=ci_output('build/api01b/ci-hosted/jvm-helper-preflight.json')
        if path.exists():
            observed=json.loads(stable_regular_bytes(path),object_pairs_hook=pairs_unique)
            if set(observed)!=(set(receipt)-{'failureReasons','gradleExit','timeout'}):raise ValueError("Helper receipt schema differs")
            receipt=dict(observed,failureReasons=[],gradleExit=result.returncode,timeout="NONE")
        else:
            trace=launcher.new_form_evidence()
            for path in (ROOT/'build/test-results/testSafetyTest').glob('*.xml'):
                data,_=launcher.stable_report_bytes(path)
                if launcher.SENSITIVE.search(data):raise ValueError("Helper JUnit audit refused")
                previous=launcher.FORM_TRACE
                try:
                    launcher.FORM_TRACE=trace;launcher.form_junit_observations([ET.fromstring(data)])
                finally:launcher.FORM_TRACE=previous
            receipt['failureReasons']=trace['policyReasons']
        validate_helper_evidence(receipt)
        if result.returncode or any(receipt['comparisons'][key]['state']!='PASS' for key in ('A_APPROVED','C_CORRECTED')) or receipt['comparisons']['B_FILTERED']['state']!='FAIL' or receipt['comparisons']['B_FILTERED']['reason'] not in {'PYTHON_NATIVE_LOADER','HELPER_LOADER_CONFIG'}:raise ValueError("JVM helper qualification refused")
    except launcher.HelperRefusal as error:
        receipt["failureReasons"]=[error.reason];raise ValueError("Private helper identity refused") from None
    except (subprocess.TimeoutExpired,KeyboardInterrupt,launcher.RunInterrupted) as error:
        receipt["timeout"]="TIMEOUT" if isinstance(error,subprocess.TimeoutExpired) else "INTERRUPTED"
        receipt["failureReasons"]=["HELPER_TIMEOUT" if isinstance(error,subprocess.TimeoutExpired) else "HELPER_INTERRUPTED"];raise
    finally:
        state=diagnostic_state();state['helperEvidence']=validate_helper_evidence(receipt);store_diagnostic(state)
    return receipt


def ci_fixed_run(args, name, timeout=1800):
    try:result = launcher.capture(args, env=ci_child_environment(), timeout=timeout)
    except BaseException as error:
        if name in {"form-one","form-two"}:
            code="CHILD_TIMEOUT" if isinstance(error,subprocess.TimeoutExpired) else "CHILD_INTERRUPTED" if isinstance(error,(KeyboardInterrupt,launcher.RunInterrupted)) else "CHILD_EXECUTION"
            form_observe(name,state="FAIL",function="ci_fixed_run",guard=code,timeout="TIMEOUT" if code=="CHILD_TIMEOUT" else "INTERRUPTED" if code=="CHILD_INTERRUPTED" else "UNKNOWN")
            raise FormRefusal(code) from None
        raise
    data = (result.stdout+result.stderr).encode()
    if launcher.SENSITIVE.search(data):
        if name in {"form-one","form-two"}:form_require(name,"STDOUT_CREDENTIAL_AUDIT",False,function="ci_fixed_run",processExit=result.returncode)
        raise ValueError("Sensitive CI output refused")
    log = ci_output("build/api01b/ci-hosted/"+name+".log"); log.parent.mkdir(parents=True, exist_ok=True)
    with log.open("xb") as output: output.write(data)
    if name in {"form-one","form-two"}:ingest_form_child_output(name,result)
    if result.returncode: raise ValueError("Fixed CI phase failed: "+name)
    return result.stdout+result.stderr


class FormRefusal(ValueError):
    def __init__(self,guard):self.guard=guard;super().__init__(guard)


def form_observe(name, **values):
    if name not in {"form-one","form-two"}:raise ValueError("Unknown FORM diagnostic slot")
    state=diagnostic_state();record=state["formEvidence"].setdefault(name,launcher.new_form_evidence())
    record.update(values);launcher.validate_form_evidence(record);store_diagnostic(state)
    return record


def form_require(name,guard,condition,function="ci_form",**values):
    form_observe(name,function=function,guard=guard,**values)
    if not condition:
        record=diagnostic_state()["formEvidence"][name]
        identifiers=record["assertionIds"]
        if guard not in identifiers and len(identifiers)<16:identifiers=identifiers+[guard]
        form_observe(name,state="FAIL",assertionIds=identifiers);raise FormRefusal(guard)


def form_read(name,path,guard):
    try:
        value=load(launcher.bounded_report_path(path))
        if not isinstance(value,dict):raise ValueError("Expected object")
        return value
    except Exception:
        form_observe(name,state="FAIL",function="ci_form",guard=guard);raise FormRefusal(guard) from None


def ci_form(image, name, policy):
    form_observe(name,function="ci_form",guard="CHILD_RUNNING")
    try:
        output=ci_fixed_run([sys.executable,"-X","utf8","-B","scripts/test-db.py","verify-openapi-settlement-wire","--image",image],name)
        raw=[line[len("CI02_RESULT "):] for line in output.splitlines() if line.startswith("CI02_RESULT ")]
        form_require(name,"RECEIPT_COUNT",len(raw)==1,receiptCount=min(len(raw),100000))
        try:receipt=json.loads(raw[0],object_pairs_hook=pairs_unique)
        except Exception:form_require(name,"RECEIPT_INVALID",False)
        form_require(name,"RECEIPT_INVALID",isinstance(receipt,dict))
        run=receipt.get("runId")
        form_require(name,"RECEIPT_IDENTITY",isinstance(run,str) and re.fullmatch(r"[a-f0-9]{16}",run) is not None)
        form_require(name,"RECEIPT_IDENTITY",receipt.get("suite")=="openapi-settlement-wire" and isinstance(receipt.get("containerId"),str) and re.fullmatch(r"[a-f0-9]{64}",receipt["containerId"]) is not None)
        observed=diagnostic_state()["formEvidence"][name]
        form_require(name,"RECEIPT_IDENTITY",observed["runId"] in {"",run},runId=run)
        runtime=form_read(name,ROOT/"build/reports/ci-runs"/("run-"+run+"-openapi-settlement-wire.json"),"RECEIPT_CORRESPONDENCE")
        form_require(name,"RECEIPT_CORRESPONDENCE",runtime==receipt)
        counts={key:receipt.get(key,-1) for key in ("tests","failures","errors","skipped")}
        good=all(type(v)==int and 0<=v<=100000 for v in counts.values())
        form_require(name,"RECEIPT_TEST_COUNTS",good and counts=={"tests":1,"failures":0,"errors":0,"skipped":0} and type(receipt.get("exitCode"))==int and receipt["exitCode"]==0,**{k:v if type(v)==int and -1<=v<=100000 else -1 for k,v in counts.items()})
        form_require(name,"RECEIPT_PROVENANCE",receipt.get("provenance")=="isolated-current-invocation" and receipt.get("artifactCredentialCheck")=="PASS")
        audit=form_read(name,ROOT/"build/reports/ci-runs/openapi-settlement-wire-artifact-status.json","ARTIFACT_AUDIT")
        valid=audit.get("status")=="PASS" and audit.get("runId")==run and audit.get("provenance")=="isolated-current-invocation"
        form_require(name,"ARTIFACT_AUDIT",valid,artifactAudit="PASS" if valid else "FAIL")
        form_require(name,"CONTAINER_CLEANUP","CI01_CONTAINER_REMOVED "+receipt["containerId"] in output)
        form_require(name,"NETWORK_CLEANUP","CI01_NETWORK_REMOVED " in output)
        root=ROOT/"build/api01b/diagnostic-verification-r4/form/runtime"/run
        def audited(filename,guard):
            try:path=launcher.bounded_report_path(root/filename);data=path.read_bytes()
            except Exception:form_require(name,"ARTIFACT_MISSING",False)
            form_require(name,"ARTIFACT_HASH",audit.get("files",{}).get(path.relative_to(ROOT).as_posix())==digest(data))
            try:
                value=json.loads(data,object_pairs_hook=pairs_unique)
                if not isinstance(value,dict):raise ValueError("Expected object")
                return value
            except Exception:form_require(name,"ARTIFACT_JSON",False)
        observations=audited("wire-matrix.json","CASE_INVENTORY").get("observations",[])
        form_require(name,"CASE_INVENTORY",isinstance(observations,list) and all(isinstance(x,dict) and isinstance(x.get("case"),str) and type(x.get("status"))==int for x in observations))
        form_observe(name,observedCases=min(len(observations),100000))
        form_require(name,"CASE_INVENTORY",len(observations)==25 and len({x["case"] for x in observations})==25 and {x["case"]:x["status"] for x in observations}==policy["formCases"])
        for filename,key,phase in (("phase-context-started.json","contextStarted","CONTEXT_STARTED"),("phase-test-entered.json","testMethodEntered","TEST_METHOD_ENTERED"),("phase-http-executed.json","httpFixtureExecuted","HTTP_RESPONSE_OBSERVED")):
            form_require(name,"STARTUP_ISOLATION",audited(filename,"STARTUP_ISOLATION")=={"phase":phase})
            form_observe(name,**{key:"OBSERVED"})
        startup=audited("startup-safety.json","STARTUP_ISOLATION")
        valid=all(startup.get(k)==v for k,v in {"address":"127.0.0.1","scheduledTasks":0,"databaseGuard":"VERIFIED","storage":"SYNTHETIC_INVALID_ENDPOINT_NO_FILES","push":"LOG_ONLY","backupLifecycle":"NOT_EXECUTED"}.items())
        form_require(name,"STARTUP_ISOLATION",valid,startupIsolation="PASS" if valid else "FAIL")
        for index,case in enumerate(policy["formCases"]):
            good=audited("state-"+case+".json","STATE_ASSERTION").get("assertions")=="PASS"
            form_require(name,"STATE_ASSERTION",good,stateAssertionCount=index+1 if good else index)
        cleanup=audited("listener-cleanup.json","FRAMEWORK_CLEANUP")
        valid=all(cleanup.get(k) is True for k in ("listenerAbsent","contextInactive","datasourceClosed"))
        form_require(name,"FRAMEWORK_CLEANUP",valid,frameworkCleanup="PASS" if valid else "FAIL")
        pid=cleanup.get("pid");form_require(name,"JVM_IDENTITY",type(pid)==int and pid>0)
        absence=owned_jvm_absence(pid)
        form_require(name,"JVM_ABSENCE",absence=="PASS",jvmAbsence=absence)
        try:freeze_runtime_audit(audit,output,receipt)
        except FormRefusal as error:
            observation={"containerAbsence":"FAIL"} if error.guard=="CONTAINER_ABSENCE" else {"networkAbsence":"FAIL"} if error.guard=="NETWORK_ABSENCE" else {"artifactAudit":"FAIL"}
            form_require(name,error.guard,False,function="freeze_runtime_audit",**observation)
        except Exception:form_require(name,"FINAL_ARTIFACT_AUDIT",False,function="freeze_runtime_audit",artifactAudit="FAIL")
        write_ci_json("build/api01b/ci-hosted/"+name+"-audit.json",audit)
        form_observe(name,state="PASS",function="ci_form",guard="VERIFIED",processExit=0,containerAbsence="PASS",networkAbsence="PASS")
        return {"runId":run,"containerId":receipt["containerId"],"cases":25,"cleanup":"PASS","audit":name+"-audit.json"}
    except FormRefusal:raise
    except Exception:
        form_observe(name,state="FAIL",guard="UNKNOWN_REFUSAL");raise FormRefusal("UNKNOWN_REFUSAL") from None


def owned_jvm_absence(pid):
    if os.name!="posix":return "UNKNOWN" # Never use Windows os.kill(pid,0) as a probe.
    try:os.kill(pid,0)
    except ProcessLookupError:return "PASS"
    except OSError:return "UNKNOWN"
    return "FAIL"


def ingest_form_child_output(name,result):
    lines=[line[len("CI03_FORM_DIAGNOSTIC "):] for line in (result.stdout+result.stderr).splitlines() if line.startswith("CI03_FORM_DIAGNOSTIC ")]
    form_observe(name,function="ci_fixed_run",processExit=result.returncode,timeout="NONE")
    if lines:
        form_require(name,"CHILD_DIAGNOSTIC_INVALID",len(lines)==1,function="ci_fixed_run")
        try:observed=launcher.validate_form_evidence(json.loads(lines[0],object_pairs_hook=pairs_unique))
        except Exception:form_require(name,"CHILD_DIAGNOSTIC_INVALID",False,function="ci_fixed_run")
        observed=dict(observed,processExit=result.returncode)
        form_observe(name,**observed)
        if observed["state"]=="FAIL" and not result.returncode:form_require(name,observed["guard"],False,function=observed["function"])
    elif not result.returncode:form_require(name,"CHILD_DIAGNOSTIC_INVALID",False,function="ci_fixed_run")
    if result.returncode:
        current=diagnostic_state()["formEvidence"][name]
        guard=current["guard"] if current["state"]=="FAIL" else "CHILD_NONZERO"
        form_require(name,guard,False,function=current["function"])


def verify_ci(inputs, image, expected_source=None, expected_policy=None, expected_workflow=None, candidate_sha=None):
    runner = hosted_preflight(expected_source, expected_policy, expected_workflow, candidate_sha)
    if inputs != CI_INPUTS: raise ValueError("Fixed manifest required")
    policy = ci_manifest()
    if image != policy["images"]["postgres"]: raise ValueError("Exact approved image required")
    identity = load(checked_local_file("build/api01b/ci-toolchains/identity.json", evidence=True))
    if identity["runner"] != runner or identity["status"] != "VERIFIED_PINNED_ACQUISITION_AND_INSTALLED_IDENTITIES": raise ValueError("Toolchain receipt belongs to other source/runner")
    qualification_stage("installed-identity", lambda: verify_sdk_installed(identity, policy))
    for item in identity["installed"].values():
        path = Path(item["executable"])
        if not path.resolve().is_relative_to((ROOT/"build/api01b/ci-toolchains").resolve()) or digest(path.read_bytes()) != item["executableSha256"]: raise ValueError("Installed tool modified")
    if Path(sys.executable).resolve() != Path(identity["installed"]["python"]["executable"]).resolve(): raise ValueError("Wrong active interpreter")
    if any(os.environ.get(k) != v for k,v in identity["environment"].items()): raise ValueError("Private tool/cache/temp environment differs")
    def docker_check():
        docker = shutil.which("docker")
        if not docker: raise ValueError("Docker unavailable")
        launcher.validate_local_context(docker)
        endpoint = json.loads(launcher.command([docker,"context","inspect","--format","{{json .Endpoints.docker.Host}}","default"]))
        security = json.loads(launcher.command([docker,"--context","default","info","--format","{{json .SecurityOptions}}"])); architecture=launcher.command([docker,"--context","default","info","--format","{{.Architecture}}"])
        if endpoint != "unix:///var/run/docker.sock" or any("rootless" in x for x in security) or architecture not in {"x86_64","amd64"}: raise ValueError("Local rootful Unix Docker required")
        docker_identity = {"endpoint":endpoint,"architecture":architecture,"client":launcher.command([docker,"--context","default","version","--format","{{.Client.Version}}"]),"server":launcher.command([docker,"--context","default","version","--format","{{.Server.Version}}"]),"compose":launcher.command([docker,"--context","default","compose","version","--short"])}
        image_identities={}
        for name,pinned in policy["images"].items():
            launcher.command([docker,"--context","default","pull",pinned],timeout=300)
            actual_id=launcher.command([docker,"--context","default","image","inspect",pinned,"--format","{{.Id}}"])
            digests=json.loads(launcher.command([docker,"--context","default","image","inspect",pinned,"--format","{{json .RepoDigests}}"]))
            image_os=launcher.command([docker,"--context","default","image","inspect",pinned,"--format","{{.Os}}"] )
            image_arch=launcher.command([docker,"--context","default","image","inspect",pinned,"--format","{{.Architecture}}"])
            if pinned not in digests or not re.fullmatch(r"sha256:[a-f0-9]{64}",actual_id) or image_os!="linux" or image_arch!="amd64":raise ValueError("Resolved container identity differs")
            image_identities[name]={"reference":pinned,"imageId":actual_id,"os":image_os,"architecture":image_arch}
        docker_identity["images"]=image_identities
        return docker_identity
    docker_identity=qualification_stage("docker-identity",docker_check)
    state=diagnostic_state()
    for name,item in docker_identity["images"].items():state["observedIdentities"][name+"Image"]=item["imageId"][7:]
    state["observedRuntime"].update({"dockerClient":docker_identity["client"],"dockerServer":docker_identity["server"],"compose":docker_identity["compose"]})
    store_diagnostic(state)
    qualification_stage("jvm-helper-preflight",lambda:jvm_helper_preflight(identity))
    prepare_ci_inputs(inputs)
    qualification_stage("python-safety", lambda: ci_fixed_run([sys.executable,"-X","utf8","-B","-m","unittest","discover","-s","scripts/tests","-v"],"python-safety"))
    qualification_stage("java-safety", lambda: ci_fixed_run([str(ROOT/"gradlew"),"--no-daemon","--console=plain","testSafetyTest","openApiGenerationSafetyTest","openApiAnnotationCompatibilityTest","verifyTestInventory"],"java-safety"))
    qualification_stage("java-safety",verify_bind_negative_inventory)
    forms=[]
    for form_name in ("form-one","form-two"):
        forms.append(qualification_stage(form_name,lambda:ci_form(image,form_name,policy)))
        diagnostic_counts(formCases=25*len(forms))
    if forms[0]["runId"]==forms[1]["runId"] or forms[0]["containerId"]==forms[1]["containerId"]: raise ValueError("Independent FORM runs required")
    snapshot=qualification_stage("contract-fixtures",lambda:contract_fixture(image));qualification_stage("raw-generation",lambda:generate(image));comparison=load(ROOT/"build/openapi/comparison.json")
    if comparison["status"]!="PASS": raise ValueError("Independent raw generation incomplete")
    runs = comparison["runIds"]
    if len(runs) != 2 or len(set(runs)) != 2 or any(not re.fullmatch(r"[a-f0-9]{16}", run) for run in runs):
        raise ValueError("Exactly two independent generation identities required")
    private=[];form=[];counts=[]
    for candidate_index,run in enumerate(comparison["runIds"]):
        slot=("candidate-one","candidate-two")[candidate_index]
        out=ROOT/"build/openapi"/run;refresh=qualification_stage("witness-refresh",lambda:with_witness_slot(slot,lambda:refresh_metadata(run,snapshot)))
        diagnostic_counts(freshWitnesses=sum(counts)+sum(e["disposition"]=="ELIGIBLE" for e in refresh["dispositions"]))
        qualification_stage("private-form-validation",lambda:with_witness_slot(slot,lambda:witness_call("CANDIDATE_VALIDATION",lambda:review_run(run),"review_run")))
        for mode in ("--candidate","--form-proposal"):
            qualification_stage("private-form-validation",lambda:with_witness_slot(slot,lambda:witness_call("CANDIDATE_VALIDATION",lambda:ci_fixed_run(["bash","ci/validate-openapi.sh",mode,run],mode[2:]+"-"+run,timeout=600),"verify_ci")))
        private.append((out/"contract-candidate.json").read_bytes());form.append((out/"form-review-candidate.json").read_bytes())
        qualification_stage("parity-disposition",lambda:with_witness_slot(slot,lambda:witness_call("PENDING_INVENTORY",lambda:verify_expected_parity_block(run,policy),"verify_ci")))
        with_witness_slot(slot,lambda:witness_note(state="PASS",guard="VERIFIED"))
        counts.append(sum(e["disposition"]=="ELIGIBLE" for e in refresh["dispositions"]))
    if counts != [176,176]: raise ValueError("Not all approved private corrections have fresh supported witnesses")
    def require_determinism():
        if private[0]!=private[1] or form[0]!=form[1] or source_fingerprint()!=expected_source:raise WitnessRefusal("DETERMINISM")
    with_witness_slot("final",lambda:witness_call("DETERMINISM",require_determinism,"verify_ci"))
    summary={"status":"HOSTED_TECHNICAL_EXECUTION_PASS_OWNER_REVIEW_REQUIRED","sourceFingerprint":expected_source,"ciPolicyFingerprint":expected_policy,
             "rawRuns":2,"privateDeterministic":True,"formReviewDeterministic":True,"formCasesPerRun":25,"freshCorrectionCounts":counts,
             "pendingDecisions":24,"publicationHolds":305,"FORMMetadata":"NOT_ACTIVATED","actualDart":"NOT_RUN","fullCompatibility":"HOLD","CI_FOUNDATION_VERIFIED":"REQUIRES_OWNER_REVIEW_OF_RUN"}
    diagnostic_counts(freshWitnesses=sum(counts))
    qualification_stage("cleanup-artifact-safety",lambda:with_witness_slot("final",lambda:witness_call("FINAL_AUDIT",lambda:verify_current_runtime_audits(forms,snapshot,runs),"verify_current_runtime_audits")))
    with_witness_slot("final",lambda:witness_note(state="PASS",guard="VERIFIED"))
    return summary



# B-Q01/B-Q03: fixed hosted qualification envelope, safe diagnostics and activation.
QUALIFICATION_STAGES = ("source-policy", "source-binding", "tool-acquisition", "archive-verification", "installed-identity",
    "environment-activation", "docker-identity", "jvm-helper-preflight", "python-safety", "java-safety", "form-one", "form-two", "contract-fixtures",
    "raw-generation", "witness-refresh", "private-form-validation", "parity-disposition", "cleanup-artifact-safety", "verification")
DIAGNOSTIC_STATES = {"PASS", "FAIL", "NOT_RUN", "UNKNOWN"}
DIAGNOSTIC_CODES = {"OBSERVED", "REFUSED", "NOT_STARTED", "NOT_OBSERVED", "INTERRUPTED"}
SAFE_SUMMARIES = ("build/api01b/ci-hosted/safe/summary.json", "build/api01b/ci-hosted/safe/identities.json")


def qualification_binding():
    values = {"runId": os.environ.get("GITHUB_RUN_ID", ""), "attempt": os.environ.get("GITHUB_RUN_ATTEMPT", ""),
              "workflowCommit": os.environ.get("GITHUB_SHA", ""), "sourceCommit": os.environ.get("API01B_SOURCE_COMMIT", ""),
              "sourceTree":os.environ.get("API01B_SOURCE_TREE",""),
              "sourceFingerprint": os.environ.get("API01B_SOURCE", ""), "policyFingerprint": os.environ.get("API01B_POLICY", ""),
              "workflowSha256": digest(ci_source_file(qualification_workflow_path()).read_bytes())}
    for key,value in values.items():
        if key=="runId":pattern=r"[1-9][0-9]{0,19}"
        elif key=="attempt":pattern=r"[1-9][0-9]{0,5}"
        elif key.endswith("Commit") or key=="sourceTree":pattern=r"[a-f0-9]{40}"
        else:pattern=r"[a-f0-9]{64}"
        if not re.fullmatch(pattern,value) or value == "0"*len(value): raise ValueError("Unbound qualification identity")
    return values


def stable_regular_bytes(path, limit=65536):
    path=Path(path)
    for part in (path,*path.parents):
        if part.is_symlink() or getattr(part.lstat(),"st_file_attributes",0)&stat.FILE_ATTRIBUTE_REPARSE_POINT:
            raise ValueError("Redirected diagnostic path")
    first=path.stat()
    if not stat.S_ISREG(first.st_mode) or first.st_nlink!=1 or first.st_size>limit: raise ValueError("Unsafe diagnostic file")
    with path.open("rb") as handle:
        opened=os.fstat(handle.fileno());data=handle.read(limit+1);closed=os.fstat(handle.fileno())
    last=path.stat()
    # Windows path-stat creation time and handle-stat ctime can differ after rename.
    # Keep inode/device/size/mtime and repeated exact bytes; native POSIX also binds ctime.
    stamp=lambda s:(s.st_dev,s.st_ino,s.st_size,s.st_mtime_ns,s.st_ctime_ns if os.name=="posix" else None)
    if len(data)>limit or len(data)!=first.st_size or any(stamp(s)!=stamp(first) for s in (opened,closed,last)):
        raise ValueError("Unstable diagnostic bytes")
    if path.read_bytes()!=data: raise ValueError("Diagnostic bytes changed")
    return data


def diagnostic_state():
    path=ci_output("build/api01b/ci-hosted/diagnostic-state.json");binding=qualification_binding()
    if not path.exists():
        value={"binding":binding,"stages":{stage:{"state":"NOT_RUN","reason":"NOT_STARTED"} for stage in QUALIFICATION_STAGES},"counts":{"formCases":0,"freshWitnesses":0,"pendingDecisions":24,"publicationHolds":305},"observedIdentities":{},"observedRuntime":{},"archiveEvidence":{},"formEvidence":{},"helperEvidence":{},"witnessEvidence":{}}
        value["stages"]["cleanup-artifact-safety"]={"state":"UNKNOWN","reason":"NOT_OBSERVED"}
        return value
    value=json.loads(stable_regular_bytes(path),object_pairs_hook=pairs_unique)
    if value.get("binding")!=binding: raise ValueError("Other qualification invocation")
    validate_diagnostic_payload(value)
    return value


def validate_diagnostic_payload(value):
    if set(value)!={"binding","stages","counts","observedIdentities","observedRuntime","archiveEvidence","formEvidence","helperEvidence","witnessEvidence"} or value["binding"]!=qualification_binding(): raise ValueError("Diagnostic schema/binding differs")
    if set(value["stages"])!=set(QUALIFICATION_STAGES): raise ValueError("Unexpected diagnostic stage")
    for item in value["stages"].values():
        if set(item)!={"state","reason"} or item["state"] not in DIAGNOSTIC_STATES or item["reason"] not in DIAGNOSTIC_CODES: raise ValueError("Diagnostic enum differs")
        if (item["state"],item["reason"]) not in {("PASS","OBSERVED"),("FAIL","REFUSED"),("FAIL","INTERRUPTED"),("NOT_RUN","NOT_STARTED"),("UNKNOWN","NOT_OBSERVED")}:
            raise ValueError("Diagnostic disposition mismatch")
    limits={"formCases":50,"freshWitnesses":352,"pendingDecisions":24,"publicationHolds":305}
    if set(value["counts"])!=set(limits): raise ValueError("Unexpected count field")
    for name,maximum in limits.items():
        count=value["counts"][name]
        if type(count)!=int or not 0<=count<=maximum: raise ValueError("Unbounded diagnostic count")
    if value["counts"]["pendingDecisions"]!=24 or value["counts"]["publicationHolds"]!=305: raise ValueError("Acceptance boundary changed")
    allowed={"jdkArchive","gradleArchive","pythonArchive","jdkExecutable","gradleExecutable","pythonExecutable","postgresImage","redoclyImage","pythonSharedLibrary"}
    if not set(value["observedIdentities"])<=allowed: raise ValueError("Unapproved identity field")
    if any(not re.fullmatch(r"[a-f0-9]{64}",v) for v in value["observedIdentities"].values()): raise ValueError("Invalid identity digest")
    runtime=value["observedRuntime"]
    if not set(runtime)<={"python","jdk","gradle","dockerClient","dockerServer","compose","ImageOS","ImageVersion"}:raise ValueError("Unexpected runtime identity")
    for key,item in runtime.items():
        if not isinstance(item,str) or len(item)>64 or not (item=="ubuntu24" if key=="ImageOS" else re.fullmatch(r"v?[0-9]+(?:\.[0-9]+){1,5}(?:[-+](?:rc|beta|ea)[0-9]+)?",item)):raise ValueError("Unapproved runtime version")
    evidence=value["archiveEvidence"]
    if not isinstance(evidence,dict) or not set(evidence)<=set(SDK_DIGESTS):raise ValueError("Unknown archive diagnostic tool")
    for name,record in evidence.items():
        if set(record)!={"tool","archiveSha256","phase","state","guard","memberType","memberIdentity","members","expandedBytes"}:raise ValueError("Unknown archive diagnostic field")
        if record["tool"]!=name or record["archiveSha256"]!=SDK_DIGESTS[name] or record["phase"] not in {"acquisition","validation","materialization","installed-identity"} or record["state"] not in {"PASS","FAIL","UNKNOWN"} or record["guard"] not in ARCHIVE_GUARDS:raise ValueError("Archive diagnostic identity/enum mismatch")
        pass_guards={"validation":{"VALIDATED"},"materialization":{"MATERIALIZED"},"installed-identity":{"RUNTIME_PROBED","INSTALLED_VERIFIED"},"acquisition":set()}
        positive=set().union(*pass_guards.values())
        if record["state"]=="PASS" and record["guard"] not in pass_guards[record["phase"]] or record["state"]!="PASS" and record["guard"] in positive:raise ValueError("Archive diagnostic disposition mismatch")
        if record["memberType"] not in {"none","directory","file","symlink","hardlink","special"} or not re.fullmatch(r"(?:[a-f0-9]{64})?",record["memberIdentity"]):raise ValueError("Unsafe archive member diagnostic")
        for key,maximum in (("members",100000),("expandedBytes",2*1024**3)):
            if type(record[key])!=int or not 0<=record[key]<=maximum:raise ValueError("Unbounded archive diagnostic")
    if not isinstance(value["formEvidence"],dict) or not set(value["formEvidence"])<={"form-one","form-two"}:raise ValueError("Unknown FORM diagnostic slot")
    for evidence in value["formEvidence"].values():launcher.validate_form_evidence(evidence)
    if not isinstance(value["witnessEvidence"],dict) or not set(value["witnessEvidence"])<={"candidate-one","candidate-two","final"}:raise ValueError("Unsafe witness slots")
    for slot,record in value["witnessEvidence"].items():validate_witness_evidence(record,slot)
    if not isinstance(value["helperEvidence"],dict):raise ValueError("Helper evidence type differs")
    if value["helperEvidence"]:validate_helper_evidence(value["helperEvidence"])
    if value["stages"]["jvm-helper-preflight"]["state"]=="PASS":
        helper=value["helperEvidence"]
        if not helper or helper["gradleExit"]!=0 or helper["timeout"]!="NONE" or any(helper["comparisons"][k]["state"]!="PASS" for k in ("A_APPROVED","C_CORRECTED")) or helper["comparisons"]["B_FILTERED"]["state"]!="FAIL" or helper["comparisons"]["B_FILTERED"]["reason"] not in {"PYTHON_NATIVE_LOADER","HELPER_LOADER_CONFIG"}:raise ValueError("JVM helper stage success unsupported")
    return value


def store_diagnostic(value):
    validate_diagnostic_payload(value)
    path=ci_output("build/api01b/ci-hosted/diagnostic-state.json");path.parent.mkdir(parents=True,exist_ok=True)
    if path.exists():stable_regular_bytes(path)
    temporary=path.with_suffix(".next")
    with temporary.open("xb") as output:output.write(canonical(value))
    os.replace(temporary,path)


def qualification_stage(name, action):
    if name not in QUALIFICATION_STAGES: raise ValueError("Unapproved qualification stage")
    state=diagnostic_state();previous=state["stages"][name]
    if previous["state"]=="FAIL": raise ValueError("Failed stage cannot be relabelled")
    state["stages"][name]={"state":"UNKNOWN","reason":"NOT_OBSERVED"};store_diagnostic(state)
    try: result=action()
    except BaseException as error:
        state=diagnostic_state();state["stages"][name]={"state":"FAIL","reason":"INTERRUPTED" if isinstance(error,(KeyboardInterrupt,launcher.RunInterrupted)) else "REFUSED"};store_diagnostic(state)
        print("API01B_STAGE "+name+" FAIL "+state["stages"][name]["reason"],flush=True)
        raise
    state=diagnostic_state();state["stages"][name]={"state":"PASS","reason":"OBSERVED"};store_diagnostic(state)
    print("API01B_STAGE "+name+" PASS OBSERVED",flush=True)
    return result


def diagnostic_counts(**values):
    state=diagnostic_state();state["counts"].update(values);store_diagnostic(state)


def record_tool_identities(identity):
    state=diagnostic_state()
    for key,record in identity["installed"].items():
        state["observedIdentities"][key+"Archive"]=record["archiveSha256"]
        state["observedIdentities"][key+"Executable"]=record["executableSha256"]
        state["observedRuntime"][key]=record["version"]
    state["observedRuntime"].update({key:identity["runner"][key] for key in ("ImageOS","ImageVersion")})
    state["observedIdentities"]["pythonSharedLibrary"]=identity["pythonRuntime"]["sharedLibrarySha256"]
    store_diagnostic(state)


def audit_qualification_summaries():
    """Independent strict content/path/current-run audit before the two-path upload."""
    state=diagnostic_state();validate_diagnostic_payload(state)
    summary={"schema":6,"binding":state["binding"],"stages":state["stages"],"counts":state["counts"],"compatibility":"HOLD","publication":"ALL305_HOLD","formEvidence":state["formEvidence"],"helperEvidence":state["helperEvidence"],"witnessEvidence":state["witnessEvidence"]}
    identities={"schema":6,"binding":state["binding"],"observedIdentities":state["observedIdentities"],"observedRuntime":state["observedRuntime"],"archiveEvidence":state["archiveEvidence"]}
    for relative,value in zip(SAFE_SUMMARIES,(summary,identities)):write_ci_json(relative,value)
    return validate_qualification_summaries()


def validate_qualification_summaries():
    records={};values=[]
    for relative in SAFE_SUMMARIES:
        path=ci_output(relative);data=stable_regular_bytes(path);value=json.loads(data,object_pairs_hook=pairs_unique)
        if launcher.SENSITIVE.search(data):raise ValueError("Sensitive sanitized artifact refused")
        if canonical(value)!=data: raise ValueError("Noncanonical summary bytes")
        values.append(value);records[relative]=digest(data)
    summary,identities=values
    if (set(summary)!={"schema","binding","stages","counts","compatibility","publication","formEvidence","helperEvidence","witnessEvidence"}
            or type(summary["schema"])!=int or summary["schema"]!=6 or summary["compatibility"]!="HOLD" or summary["publication"]!="ALL305_HOLD"
            or set(identities)!={"schema","binding","observedIdentities","observedRuntime","archiveEvidence"} or type(identities["schema"])!=int or identities["schema"]!=6
            or summary["binding"]!=identities["binding"]):raise ValueError("Unsafe summary schema")
    payload={"binding":summary["binding"],"stages":summary["stages"],"counts":summary["counts"],"observedIdentities":identities["observedIdentities"],"observedRuntime":identities["observedRuntime"],"archiveEvidence":identities["archiveEvidence"],"formEvidence":summary["formEvidence"],"helperEvidence":summary["helperEvidence"],"witnessEvidence":summary["witnessEvidence"]}
    validate_diagnostic_payload(payload)
    if payload!=diagnostic_state(): raise ValueError("Summary not exact current invocation")
    for relative in SAFE_SUMMARIES:
        if digest(stable_regular_bytes(ci_output(relative)))!=records[relative]:raise ValueError("Summary changed during audit")
    write_ci_json("build/api01b/ci-hosted/safe-artifact-audit.json",{"binding":payload["binding"],"files":records,"status":"STRICT_SAFE_UPLOAD_AUDITED"})
    print("API01B_SAFE_ARTIFACTS "+canonical(records).decode().strip(),flush=True)
    return records


def activate_ci_environment():
    identity=load(checked_local_file("build/api01b/ci-toolchains/identity.json",evidence=True))
    if identity.get("status")!="VERIFIED_PINNED_ACQUISITION_AND_INSTALLED_IDENTITIES": raise ValueError("Unverified activation receipt")
    binding=qualification_binding();runner=identity.get("runner",{})
    for key,other in (("sourceCommit","sourceCommit"),("workflowCommit","workflowCommit"),("sourceFingerprint","sourceFingerprint"),("ciPolicyFingerprint","policyFingerprint"),("workflowSha256","workflowSha256")):
        if runner.get(key)!=binding[other]:raise ValueError("Activation receipt belongs to another invocation source")
    verify_sdk_installed(identity,ci_manifest())
    root=ci_output("build/api01b/ci-toolchains").resolve(strict=True)
    values=identity["environment"]
    if set(values)!={"JAVA_HOME","GRADLE_USER_HOME","TEMP","TMP","TMPDIR","LD_LIBRARY_PATH"}:raise ValueError("Activation environment keys differ")
    def directory(value):
        if not isinstance(value,str) or any(c in value for c in "\r\n\x00") or len(value)>2048:raise ValueError("Unsafe activation value")
        p=Path(value)
        if not p.is_absolute() or not p.is_dir() or not p.resolve(strict=True).is_relative_to(root) or str(p)!=str(p.resolve(strict=True)):raise ValueError("Activation directory escape/alias")
        for part in (p,*p.parents):
            if part==root.parent:break
            if part.is_symlink() or getattr(part.lstat(),"st_file_attributes",0)&stat.FILE_ATTRIBUTE_REPARSE_POINT:raise ValueError("Redirected activation directory")
        return str(p)
    environment="".join(key+"="+directory(values[key])+"\n" for key in sorted(values))
    environment += launcher.PYTHON_PROFILE_KEY + "=" + launcher.PYTHON_ACTIVE + "\n"
    paths="".join(directory(str(Path(identity["installed"][key]["home"])/"bin"))+"\n" for key in ("jdk","python"))
    temp=Path(os.environ.get("RUNNER_TEMP",""))
    if not temp.is_absolute() or not temp.is_dir() or str(temp)!=str(temp.resolve(strict=True)):raise ValueError("Invalid runner command root")
    targets=[]
    for key,prefix,payload in (("GITHUB_ENV","set_env_",environment),("GITHUB_PATH","add_path_",paths)):
        value=os.environ.get(key,"")
        if not value or any(c in value for c in "\r\n\x00"):raise ValueError("Invalid command-file value")
        path=Path(value)
        if not path.is_absolute() or not path.resolve(strict=True).is_relative_to(temp) or not re.fullmatch(prefix+r"[a-f0-9-]{36}",path.name):raise ValueError("Command-file escape")
        stable_regular_bytes(path);targets.append((path,payload))
    if targets[0][0].resolve()==targets[1][0].resolve():raise ValueError("Command files alias")
    # Validate both complete payloads and targets before writing either command file.
    for path,payload in targets:
        before=path.stat();flags=os.O_WRONLY|os.O_APPEND|getattr(os,"O_NOFOLLOW",0)
        fd=os.open(path,flags)
        try:
            opened=os.fstat(fd)
            if not stat.S_ISREG(opened.st_mode) or opened.st_nlink!=1 or (opened.st_dev,opened.st_ino)!=(before.st_dev,before.st_ino):raise ValueError("Command file changed")
            with os.fdopen(fd,"ab",closefd=False) as output:output.write(payload.encode());output.flush()
        finally:os.close(fd)
    return {"environmentKeys":7,"pathEntries":2}


def verify_expected_parity_block(run, policy):
    expected_pending=load(ROOT/policy["inputs"]["metadata"]["path"])["pendingCandidateIds"]
    def pending_inventory(ids):
        if not isinstance(ids,list) or len(ids)!=24 or any(not isinstance(x,str) or not x for x in ids) or len(set(ids))!=24:raise ValueError("Pending inventory count/type/duplicates refused")
        return sorted(ids)
    expected_pending=pending_inventory(expected_pending)
    expected={"status":"BLOCKED","threeAxes":{"M-R":"UNKNOWN","G-R":"PARTIAL_FIXTURE_REVIEW_REQUIRED","M-G":"UNKNOWN"},
              "pendingMetadata":expected_pending,"consumerProjection":"BLOCKED_OWNER_DISPOSITIONS"}
    try:parity_gate(run)
    except ValueError:
        gate=load(ROOT/"build/openapi"/run/"parity-gate.json")
        if not isinstance(gate,dict) or set(gate)!=set(expected):raise ValueError("Unexpected parity disposition schema")
        gate=dict(gate,pendingMetadata=pending_inventory(gate["pendingMetadata"]))
        if gate!=expected:raise ValueError("Unexpected parity disposition or blocking reason")
    else:raise ValueError("Unresolved compatibility gate was waived")


def verify_current_runtime_audits(forms, snapshot, runs):
    """Normal-return evidence only. No claim for abnormal exit or hostile processes."""
    expected_runs={item["runId"] for item in forms}|{snapshot["runId"]}|set(runs)
    if len(expected_runs)!=5:raise ValueError("Runtime audit inventory differs")
    for run in expected_runs:
        root=ci_output("build/api01b/ci-hosted/audit-snapshots/"+run);index=load(root/"index.json")
        if index.get("binding")!=qualification_binding() or index.get("runId")!=run or index.get("normalOwnedResourceAbsence")!="PASS":raise ValueError("Runtime audit binding/cleanup differs")
        for expected in index["auditedFiles"].values():
            if digest((root/expected).read_bytes())!=expected:raise ValueError("Audited runtime bytes changed")
    return {"normalReturnAudits":5}


def verify_bind_negative_inventory():
    path=ci_output("build/api01b/ci-hosted/bind-negative-inventory.json")
    junit=launcher.bounded_report_path(ROOT/"build/test-results/openapi-safety/TEST-com.familyfund.openapi.OpenApiSettlementWireSafetyTest.xml")
    data=stable_regular_bytes(junit,2*1024**2);suite=ET.fromstring(data);tests=suite.findall("testcase")
    if suite.tag!="testsuite" or suite.get("name")!="com.familyfund.openapi.OpenApiSettlementWireSafetyTest" or any(suite.get(k)!=v for k,v in {"tests":"17","failures":"0","errors":"0","skipped":"0"}.items()):raise ValueError("Bind-negative suite identity/counts differ")
    expected=("missing-effective-address","ipv4-wildcard-effective","ipv6-wildcard-effective","external-effective","non-ephemeral-effective-port","missing-effective-port",
              "missing-factory-address","factory-ipv4-wildcard","factory-ipv6-wildcard","factory-external-address","factory-port-mismatch",
              "missing-connector-address","connector-ipv4-wildcard","connector-ipv6-wildcard","connector-external-address","connector-port-mismatch")
    if len(tests)!=17 or any(any(c.tag in {"skipped","failure","error"} for c in test) for test in tests):raise ValueError("Bind-negative inventory incomplete")
    for case in expected:
        if sum(case in test.get("name","") for test in tests)!=1:raise ValueError("Independent bind-negative case missing")
    if sum("acceptsValidFactoryAndConnectorWithoutBind" in test.get("name","") for test in tests)!=1:raise ValueError("Positive binding baseline missing")
    write_ci_json(path.relative_to(ROOT).as_posix(),{"binding":qualification_binding(),"negativeCases":16,"positiveCases":1,"junitSha256":digest(data)})
    return {"negativeCases":16,"positiveCases":1}


def freeze_runtime_audit(audit, output, receipt):
    run=receipt["runId"]
    if not re.fullmatch(r"[a-f0-9]{16}",run) or audit.get("runId")!=run or audit.get("status")!="PASS" or audit.get("provenance")!="isolated-current-invocation":raise ValueError("Unsafe runtime audit")
    docker=shutil.which("docker")
    if not docker:raise ValueError("Docker unavailable for own cleanup observation")
    launcher.validate_local_context(docker)
    for kind,prefix in (("container","CONTAINER"),("network","NETWORK")):
        ids=re.findall(r"(?m)^CI01_"+prefix+r"_REMOVED ([a-f0-9]{64})\s*$",output)
        if len(ids)!=1 or (kind=="container" and ids[0]!=receipt["containerId"]):raise ValueError("Exact own cleanup identity missing")
        args=[docker,"--context","default",kind,"ls"]+(["--all"] if kind=="container" else [])+["--filter","id="+ids[0],"--format","{{.ID}}"]
        if launcher.command(args):raise FormRefusal("CONTAINER_ABSENCE" if kind=="container" else "NETWORK_ABSENCE")
    root=ci_output("build/api01b/ci-hosted/audit-snapshots/"+run);root.mkdir(parents=True,exist_ok=False)
    for relative,expected in audit["files"].items():
        path=launcher.bounded_report_path(ROOT/relative);data=path.read_bytes()
        if digest(data)!=expected:raise ValueError("Runtime artifact changed before freezing")
        target=root/expected
        if not target.exists():
            with target.open("xb") as f:f.write(data)
    write_ci_json((root/"index.json").relative_to(ROOT).as_posix(),{"binding":qualification_binding(),"runId":run,"auditedFiles":audit["files"],"normalOwnedResourceAbsence":"PASS"})


def qualification_step(stage, inputs, image, expected_source, expected_policy, source_commit):
    if stage=="diagnostics":return audit_qualification_summaries()
    if stage=="prepare":
        qualification_stage("source-policy",lambda:prepare_ci_inputs(inputs))
        return qualification_stage("source-binding",lambda:hosted_preflight(expected_source,expected_policy,None,source_commit))
    if stage=="bootstrap":
        return qualification_stage("tool-acquisition",lambda:ci_bootstrap(inputs,expected_source,expected_policy,None,source_commit))
    if stage=="activate":return qualification_stage("environment-activation",activate_ci_environment)
    if stage=="verify":return qualification_stage("verification",lambda:verify_ci(inputs,image,expected_source,expected_policy,None,source_commit))
    raise ValueError("Unapproved qualification step")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["generate", "review", "verify-parity", "verify-ci", "form-proposal", "prepare-ci-inputs", "ci-bootstrap", "qualification-step"])
    parser.add_argument("--stage", choices=["prepare","bootstrap","activate","verify","diagnostics"])
    parser.add_argument("--run-id")
    parser.add_argument("--inputs")
    parser.add_argument("--expected-source")
    parser.add_argument("--expected-policy")
    parser.add_argument("--expected-workflow")
    parser.add_argument("--candidate-sha")
    parser.add_argument("--repeat", type=int, choices=[2], default=2)
    parser.add_argument("--image")
    args = parser.parse_args()
    try:
        if args.action == "qualification-step":
            with launcher.termination_signals():
                qualification_step(args.stage,args.inputs,args.image,args.expected_source,args.expected_policy,args.candidate_sha)
        elif args.action == "prepare-ci-inputs":
            prepare_ci_inputs(args.inputs)
        elif args.action == "ci-bootstrap":
            ci_bootstrap(args.inputs, args.expected_source, args.expected_policy, args.expected_workflow, args.candidate_sha)
        elif args.action == "verify-ci":
            with launcher.termination_signals():
                verify_ci(args.inputs, args.image, args.expected_source, args.expected_policy, args.expected_workflow, args.candidate_sha)
        elif args.action == "form-proposal":
            review_run(args.run_id or "")
            out = ROOT / "build/openapi" / args.run_id
            proposal = canonical_form_candidate(load(out / "contract-candidate.json"), load(out / "inventory.json"))
            (out / "form-review-candidate.json").write_bytes(canonical(proposal))
        elif args.action == "review":
            review_run(args.run_id or "")
        elif args.action == "verify-parity":
            parity_gate(args.run_id or "")
        else:
            if not args.image: raise ValueError("Explicit image required")
            with launcher.termination_signals(): generate(args.image)
        return 0
    except (Exception, launcher.RunInterrupted, KeyboardInterrupt):
        print("API01 failed closed; private evidence remains unpromoted", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
