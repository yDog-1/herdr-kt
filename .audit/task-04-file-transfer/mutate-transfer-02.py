#!/usr/bin/env python3
"""Break the TRANSFER-02 abort and path pass-through one guard at a time and watch a test fail.

Every mutation is applied to the current `FileTransfer.kt`, the targeted test is run, and the file
is restored from the snapshot taken at start. The snapshot is written to
`.audit/task-04-file-transfer/FileTransfer.kt.green-02` so a reader can check the restored source.

    nix develop --command env TMPDIR=/tmp python3 .audit/task-04-file-transfer/mutate-transfer-02.py m9
    nix develop --command env TMPDIR=/tmp python3 .audit/task-04-file-transfer/mutate-transfer-02.py m9 --interop
"""

import hashlib
import os
import subprocess
import sys
from pathlib import Path

AUDIT = Path(".audit/task-04-file-transfer")
TARGET = Path("src/commonMain/kotlin/dev/herdr/sdk/session/FileTransfer.kt")
SNAPSHOT = AUDIT / "FileTransfer.kt.green-02"

MUTATIONS = {
    "m9-no-abort": (
        "    } catch (failure: Throwable) {\n        abandonTransfer(transfer, failure)\n        throw failure\n    }",
        "    } catch (failure: Throwable) {\n        throw failure\n    }",
        "dev.herdr.sdk.session.FileTransferTest.failsWhenCoreAcknowledgesFewerBytesThanSentAndAbortsThePart",
        "dev.herdr.sdk.session.FileTransferCoreInteropTest.aCancelledPutAbortsItsPartAndKeepsTheConnection",
    ),
    "m10-abort-cancellable": (
        "        withContext(NonCancellable) { TerminalPutAbortRpc.putAbort(this@abandonTransfer, transfer = transfer) }",
        "        TerminalPutAbortRpc.putAbort(this@abandonTransfer, transfer = transfer)",
        "dev.herdr.sdk.session.FileTransferTest.abortsItsBegunTransferWhenTheCallerIsCancelled",
        None,
    ),
    "m11-abort-wrong-handle": (
        "        withContext(NonCancellable) { TerminalPutAbortRpc.putAbort(this@abandonTransfer, transfer = transfer) }",
        "        withContext(NonCancellable) { TerminalPutAbortRpc.putAbort(this@abandonTransfer, transfer = transfer.reversed()) }",
        "dev.herdr.sdk.session.FileTransferTest.abortsItsBegunTransferWhenTheCallerIsCancelled",
        "dev.herdr.sdk.session.FileTransferCoreInteropTest.aCancelledPutAbortsItsPartAndKeepsTheConnection",
    ),
    "m13-uncertain-begin-not-given-up": (
        "        if (failure is RpcOutcomeUnknownException || failure is CancellationException) {",
        "        if (failure is RpcOutcomeUnknownException && failure is CancellationException) {",
        "dev.herdr.sdk.session.FileTransferTest.abortsWhenTheCallerIsCancelledBeforeTheBeginAnswers",
        None,
    ),
    "m14-abort-failure-not-suppressed": (
        "    } catch (abandonFailure: Throwable) {\n        if (abandonFailure !== failure) failure.addSuppressed(abandonFailure)\n    }",
        "    } catch (abandonFailure: Throwable) {\n        failure.addSuppressed(abandonFailure)\n        throw abandonFailure\n    }",
        "dev.herdr.sdk.session.FileTransferTest.suppressesAFailedAbortOnTheOriginalFailure",
        None,
    ),
    "m12-write-cwd-dropped": (
        "        cwd = cwd,\n        on = on,",
        "        cwd = OptionalNullable.Omitted,\n        on = on,",
        "dev.herdr.sdk.session.FileTransferTest.writesBytesAsBase64AndRefusesMoreThanEightMebibytes",
        None,
    ),
}


def main(argv: list[str]) -> int:
    if not argv or argv[0] not in MUTATIONS:
        raise SystemExit(f"pass one of {sorted(MUTATIONS)}, optionally followed by --interop")
    interop = "--interop" in argv
    name = argv[0]
    old, new, unit_test, interop_test = MUTATIONS[name]
    green = TARGET.read_text()
    SNAPSHOT.write_text(green)
    print("green sha256", hashlib.sha256(green.encode()).hexdigest())
    if green.count(old) != 1:
        raise SystemExit(f"{name}: expected exactly one match for {old!r}, found {green.count(old)}")
    TARGET.write_text(green.replace(old, new))
    test = interop_test if interop else unit_test
    if test is None:
        raise SystemExit(f"{name} has no {'interop' if interop else 'unit'} target")
    log = AUDIT / f"mutation-{name}{'-interop' if interop else ''}.log"
    if interop:
        command = [
            "nix", "develop", "--command", "env", "TMPDIR=/tmp", "python3",
            str(AUDIT / "run_isolated.py"), "--ready-timeout", "15", "--command-timeout", "900",
            "--workload-command", "python3", str(AUDIT / "run_transfer_interop.py"),
            "--tests", test, "--allow-failures",
        ]
    else:
        command = [
            "nix", "develop", "--command", "./gradlew", "jvmTest", "--tests", test,
            "--no-daemon", "-PrpcPython=python3",
        ]
    with open(log, "w") as out:
        result = subprocess.run(command, stdout=out, stderr=subprocess.STDOUT, env={**os.environ, "TMPDIR": "/tmp"})
    TARGET.write_text(green)
    print(name, "exit", result.returncode)
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
