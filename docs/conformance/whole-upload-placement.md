# Local whole-upload placement

At Core commit `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/tests/put.rs::a_file_lands_beside_the_terminal_keeps_its_name_and_goes_with_it` uses a 300,000-byte file. The file SHA-256 is `e14104f97d35ee0b53963e21e1c3aee28ebf0de8df7f80c793a581facd469b18`.

The [partial mapping](../../scripts/conformance/official-evidence.json) cites the mandatory `PinnedCoreUploadRpcProofTest.wholePutWorksInPlainAndFramedModes`. Both tests check local placement under the state directory, the retained filename, the returned byte count, exact readback, and the `-2` suffix on a second upload with the same filename. The Kotlin test uses a four-byte first payload and a one-byte second payload. It also checks the exact terminal-specific path and both files' contents in plain and framed modes. The upstream test checks the suffix of the second path, not its contents.

The mapping does not cover deletion when the terminal is removed, remote placement, oversized payload rejection, a successful upload after rejection, or CLI behavior. The Kotlin witness does not exercise these assertions.

## Verification

With Nix JDK 17 and default SIGHUP, `with_pinned_core.py` verified the official Core archive SHA-256 `c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`. Fresh Gradle `check` and `jvmCoreTest` passed. The tracked strict `jvm_core_gate.py` passed against the original XML.

Removing the exact witness testcase from a physical copy of the XML made the strict gate exit 1 with the missing tuple `('jp.ydog.herdr.kt.conformance.PinnedCoreUploadRpcProofTest', 'wholePutWorksInPlainAndFramedModes')`. The final strict run on the original XML passed.

The unchanged `official_report.py` and `junit.py` from `07f6910a82fdcc70339d5f147a33f33d94d52cb3` exit 2 in stock mode with `inventory SHA-256 mismatch`. Calling the reporter with the current inventory digest `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e` and fresh Core XML compares all 702 cases. Only the mapped case changes, from `unmapped` to `partial`, with its witness passed. Omitting the witness makes that case `missing`. The original XML has zero missing cases. This diagnostic is not a release pass.
