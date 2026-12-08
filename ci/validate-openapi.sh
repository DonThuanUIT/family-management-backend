#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
out="$root/build/reports/openapi"
input='/spec/openapi.yaml'
extra=()
private_labels=()
if [[ $# -gt 0 ]]; then
  [[ $# -eq 2 && ( "$1" == '--generated' || "$1" == '--consumer' || "$1" == '--candidate' || "$1" == '--form-proposal' ) && "$2" =~ ^[a-f0-9]{16}$ ]] || { echo 'Invalid private generation identity' >&2; exit 2; }
  candidate="$root/build/openapi/$2"
  [[ -f "$candidate/openapi.json" && ! -L "$candidate" && ! -L "$candidate/openapi.json" ]] || exit 2
  [[ "$(cd "$candidate" && pwd -P)" == "$root/build/openapi/$2" ]] || exit 2
  out="$candidate/validation"
  input='/candidate/openapi.json'
  if [[ "$1" == '--consumer' ]]; then
    # A partial HOLD projection is never eligible. Python verifies hashes/freshness first.
    python -X utf8 -B "$root/scripts/openapi.py" review --run-id "$2"
    echo 'Consumer projection blocked pending explicit owner dispositions' >&2
    exit 2
  fi
  if [[ "$1" == '--candidate' ]]; then
    python -X utf8 -B "$root/scripts/openapi.py" review --run-id "$2"
    [[ -f "$candidate/contract-candidate.json" && ! -L "$candidate/contract-candidate.json" ]] || exit 2
    out="$candidate/candidate-validation"
    input='/candidate/contract-candidate.json'
  fi
  if [[ "$1" == '--form-proposal' ]]; then
    # Exact freshly derived review projection only, never publication or metadata acceptance.
    python -X utf8 -B "$root/scripts/openapi.py" form-proposal --run-id "$2"
    [[ -f "$candidate/form-review-candidate.json" && ! -L "$candidate/form-review-candidate.json" ]] || exit 2
    out="$candidate/form-proposal-validation"
    input='/candidate/form-review-candidate.json'
  fi
  extra=(--mount "type=bind,source=$candidate,target=/candidate,readonly")
  private_labels=(--label "com.familyfund.api01b.run=$2" --label 'com.familyfund.api01b.purpose=contract-validation')
fi
[[ ! -L "$out" ]] || { echo 'Symlink output refused' >&2; exit 2; }
mkdir -p "$out"
if [[ $# -gt 0 ]]; then
  [[ "$(cd "$out" && pwd -P)" == "$candidate/validation" || "$(cd "$out" && pwd -P)" == "$candidate/candidate-validation" || "$(cd "$out" && pwd -P)" == "$candidate/form-proposal-validation" ]] || exit 2
fi
# Git Bash requires native bind-source paths and must not rewrite container paths.
native_root="$root"
native_out="$out"
if command -v cygpath >/dev/null 2>&1; then
  native_root="$(cygpath -m "$root")"
  native_out="$(cygpath -m "$out")"
  if [[ $# -gt 0 ]]; then
    extra=(--mount "type=bind,source=$(cygpath -m "$candidate"),target=/candidate,readonly")
  fi
fi
# Official Redocly CLI 2.81.0; resolved and executed before pinning.
image='redocly/cli@sha256:912aba196b6879cf69b872946c89db937ea4ef663670cfae5a1dc87f743978fc'
common=(--context default run --rm --network none --read-only --tmpfs /tmp
  "${private_labels[@]}"
  --mount "type=bind,source=$native_root/docker/swagger,target=/spec,readonly"
  --mount "type=bind,source=$native_root/ci/redocly.yaml,target=/config/redocly.yaml,readonly"
  --mount "type=bind,source=$native_out,target=/out" "${extra[@]}")
MSYS_NO_PATHCONV=1 docker "${common[@]}" "$image" lint "$input" --config /config/redocly.yaml \
  --format=json --max-problems 10000 > "$out/validation.json" 2> "$out/lint.log"
MSYS_NO_PATHCONV=1 docker "${common[@]}" "$image" bundle "$input" --config /config/redocly.yaml \
  --dereferenced --output /out/openapi.bundle.yaml > "$out/bundle.log" 2>&1
if [[ $# -gt 0 ]]; then
  MSYS_NO_PATHCONV=1 docker "${common[@]}" "$image" bundle /spec/openapi.yaml --config /config/redocly.yaml \
    --output /out/manual.json > "$out/manual-bundle.log" 2>&1
fi
printf '%s\n' 'OpenAPI required validation and reference bundling PASS; inspect validation.json for optional warnings.'
