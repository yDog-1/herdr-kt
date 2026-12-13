#!/usr/bin/env bash
# Run every TRANSFER-02 check against the current source and record each log beside this script.
# Usage: bash .audit/task-04-file-transfer/verify-transfer-02.sh   (from anywhere; no commit is made)
set -euo pipefail
cd "$(dirname "$0")/../.."
export TMPDIR=/tmp
AUDIT=.audit/task-04-file-transfer

echo "== unit green"
nix develop --command ./gradlew jvmTest --tests dev.herdr.sdk.session.FileTransferTest \
    --no-daemon -PrpcPython=python3 > "$AUDIT/unit-green-02.log" 2>&1
cp "build/test-results/jvmTest/TEST-dev.herdr.sdk.session.FileTransferTest.xml" "$AUDIT/unit-green-02.xml"

echo "== isolated pinned Core"
nix develop --command env TMPDIR=/tmp python3 "$AUDIT/run_isolated.py" \
    --ready-timeout 15 --command-timeout 900 \
    --workload-command python3 "$AUDIT/run_transfer_interop.py" > "$AUDIT/interop-green-02.log" 2>&1
cp "build/test-results/jvmTest/TEST-dev.herdr.sdk.session.FileTransferCoreInteropTest.xml" \
    "$AUDIT/interop-green-02.xml"
cp "build/test-results/jvmTest/TEST-dev.herdr.sdk.session.FileTransferTest.xml" \
    "$AUDIT/unit-green-02.xml"

echo "== mutations (each is expected to fail its targeted test)"
for m in m9-no-abort m10-abort-cancellable m11-abort-wrong-handle m12-write-cwd-dropped \
    m13-uncertain-begin-not-given-up m14-abort-failure-not-suppressed; do
    nix develop --command env TMPDIR=/tmp python3 "$AUDIT/mutate-transfer-02.py" "$m" || true
done
nix develop --command env TMPDIR=/tmp python3 "$AUDIT/mutate-transfer-02.py" m9-no-abort --interop || true

echo "== full check"
nix develop --command ./gradlew check --no-daemon -PrpcPython=python3 > "$AUDIT/full-check-02.log" 2>&1

echo "== done: $(sha256sum src/commonMain/kotlin/dev/herdr/sdk/session/FileTransfer.kt)"
