import hashlib, os, subprocess, sys
from pathlib import Path

target = Path("src/commonMain/kotlin/dev/herdr/sdk/session/FileTransfer.kt")
green = target.read_text()
Path(".audit/task-04-file-transfer/FileTransfer.kt.green").write_text(green)
print("green sha256", hashlib.sha256(green.encode()).hexdigest())
mutations = {
    "m1-upload-size-guard": ("if (size > MAX_TRANSFER_BYTES) {", "if (false) {", "refusesAPayloadAboveEightMebibytesBeforeAnyRequest"),
    "m2-single-piece": ("val end = minOf(offset + MAX_TRANSFER_PIECE_BYTES, bytes.size)", "val end = bytes.size", "splitsAFileAtTheOneMebibytePieceBoundary"),
    "m3-ack-not-checked": ("if (piece.bytes != end.toULong()) {", "if (false) {", "failsWhenCoreAcknowledgesFewerBytesThanSent"),
    "m4-framed-not-checked": ("if (!HelloRpc.result(this).framed) {", "if (false) {", "refusesTheChunkedUploadOnAPlainConnection"),
    "m5-wrong-chunk-offset": ("offset = offset.toULong(),", "offset = end.toULong(),", "splitsAFileAtTheOneMebibytePieceBoundary"),
    "m6-finish-size-not-checked": ("if (finished.bytes != size.toULong()) {", "if (false) {", "failsWhenTheFinishedPutReportsAnotherSize"),
    "m7-write-size-guard": ("if (bytes.size > MAX_TRANSFER_BYTES) {", "if (false) {", "writesBytesAsBase64AndRefusesMoreThanEightMebibytes"),
    "m8-handle-echo-not-checked": ("if (begun.transfer != transfer) {", "if (false) {", "failsWhenCoreEchoesAnotherHandle"),
}
name = sys.argv[1]
old, new, test = mutations[name]
assert green.count(old) == 1, (name, old, green.count(old))
target.write_text(green.replace(old, new))
log = f".audit/task-04-file-transfer/mutation-{name}.log"
with open(log, "w") as out:
    result = subprocess.run(
        ["nix", "develop", "--command", "./gradlew", "jvmTest",
         "--tests", f"dev.herdr.sdk.session.FileTransferTest.{test}",
         "--no-daemon", "-PrpcPython=python3"],
        stdout=out, stderr=subprocess.STDOUT, env={**os.environ, "TMPDIR": "/tmp"},
    )
target.write_text(green)
print(name, "exit", result.returncode)
