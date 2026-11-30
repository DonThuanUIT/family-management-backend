#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
out="$root/build/reports/openapi"
mkdir -p "$out"
# Official Redocly CLI 2.81.0; resolved and executed before pinning.
image='redocly/cli@sha256:912aba196b6879cf69b872946c89db937ea4ef663670cfae5a1dc87f743978fc'
common=(run --rm --network none --read-only --tmpfs /tmp
  --mount "type=bind,source=$root/docker/swagger,target=/spec,readonly"
  --mount "type=bind,source=$root/ci/redocly.yaml,target=/config/redocly.yaml,readonly"
  --mount "type=bind,source=$out,target=/out")
docker "${common[@]}" "$image" lint /spec/openapi.yaml --config /config/redocly.yaml \
  --format=json --max-problems 10000 > "$out/validation.json" 2> "$out/lint.log"
docker "${common[@]}" "$image" bundle /spec/openapi.yaml --config /config/redocly.yaml \
  --dereferenced --output /out/openapi.bundle.yaml > "$out/bundle.log" 2>&1
printf '%s\n' 'OpenAPI required validation and reference bundling PASS; inspect validation.json for optional warnings.'
