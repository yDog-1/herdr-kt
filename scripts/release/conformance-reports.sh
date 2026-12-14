#!/usr/bin/env bash
set -uo pipefail
status=0
mkdir -p build/release-conformance
for report in official wire; do
  output="build/release-conformance/$report.json"
  if [[ "$report" == official ]]; then
    args=(--inventory docs/inventory/official-tests.tsv --results build/test-results/jvmCoreTest)
  else
    args=(--results build/test-results/jvmCoreTest)
  fi
  if [[ -f "scripts/conformance/${report}_report.py" ]]; then
    python3 "scripts/conformance/${report}_report.py" "${args[@]}" > "$output"
    result=$?
  else
    printf '{"status":"incomplete","error":"%s report tool missing"}\n' "$report" > "$output"
    result=1
  fi
  printf '%s report (exit %s):\n' "$report" "$result"
  cat "$output"
  if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
    { printf '### %s report\n```json\n' "$report"; cat "$output"; printf '\n```\n'; } >> "$GITHUB_STEP_SUMMARY"
  fi
  (( result == 0 )) || status=1
done
exit "$status"
