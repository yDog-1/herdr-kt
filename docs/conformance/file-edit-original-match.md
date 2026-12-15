# File edit matching

At Core commit `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/src/files.rs::edits_each_match_once_in_the_original_and_never_overlap` tests `apply` with successful edits and several refusals. The file SHA-256 is `7039f759a5a27e7560c4ebea2a0c97e8b1808457603773e4e88852af80d7d638`.

The [partial mapping](../../scripts/conformance/official-evidence.json) cites the mandatory raw RPC test `PinnedCoreFileContractTest.editRulesMatchOnceInTheOriginalAndNeverOverlap`. Both tests use `a b c\nd b e\n` and check the exact results for `a` to `A` plus `e\n` to `E\n`, and for `a` to `b` plus `b c` to `x`. The second example by itself cannot distinguish original matching from sequential matching. The Kotlin test also checks a different input where a later match exists only in an earlier replacement.

The cited test does not check the official refusal inputs for overlapping finds, absent or repeated matches, overlapping edits, or an empty old string. Its separate refusal uses a different input. The mapping does not claim the official errors or their messages, CLI behavior, typed SDK parity, or rendering. The integration test mapping for `crates/herdr-core/tests/files.rs` is separate and unchanged.

## Verification

With Nix JDK 17 and default SIGHUP, `with_pinned_core.py` verified the official archive SHA-256 `c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`. Gradle `check` and `jvmCoreTest`, the gate self-test, the strict gate on fresh results, and `scripts/conformance/test_report.py` passed.

Removing the exact witness testcase from a physical copy of the XML made the strict gate exit 1 and name `('jp.ydog.herdr.kt.conformance.PinnedCoreFileContractTest', 'editRulesMatchOnceInTheOriginalAndNeverOverlap')`. The final strict gate on the original XML passed.

The unchanged reporter and JUnit parser from `07f6910a82fdcc70339d5f147a33f33d94d52cb3` exit 2 in stock mode with `inventory SHA-256 mismatch`. Calling the reporter with the current inventory digest `2e429506233dd46a41bdd8fd4e36ba6124cd96be9a2e2f4d8ee7387160e1c08e` and the fresh Core XML compares all 702 cases. Only this unit case changes, from `unmapped` to `partial`, with its witness passed. Removing the witness makes that case `missing`. The original XML has zero missing cases. This diagnostic is not a release pass.
