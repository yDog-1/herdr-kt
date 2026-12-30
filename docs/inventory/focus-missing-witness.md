# Typed focus missing-witness control

This record is for [#246](https://github.com/yDog-1/herdr-kt/issues/246) and the
[typed focus wire assertions](wire-contract.md#typed-focus-transitions). The
[verification run](https://github.com/yDog-1/herdr-kt/pull/252#issuecomment-8223924259)
used clean SDK revision `47649eb8928cc8fefcb8b32b246ecb520061f58c`, Nix JDK 17,
and disposable pinned Core v0.1.23. The official archive matched SHA-256
`c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`.

## Reproduce

From that clean revision, in `nix develop`, generate fresh JVM Core XML and
check the unmodified reports:

```bash
python3 scripts/build-03/with_pinned_core.py -- ./gradlew jvmCoreTest --no-daemon --rerun-tasks
xml=build/test-results/jvmCoreTest
python3 scripts/build-03/jvm_core_gate.py "$xml"
python3 scripts/conformance/wire_report.py --results "$xml"
```

The build passed, the strict gate printed `All required jvmCoreTest reports passed`,
and the wire reporter exited 1 because the inventory is incomplete. Before the
negative run, confirm that the selected XML has exactly
one testcase: class `jp.ydog.herdr.kt.conformance.PinnedCoreFocusInteropTest`,
name `twoViewersReportFocusLossAndReacquireSizeIndependently`. Remove only that
XML file in a disposable copy, leaving the original results untouched:

```bash
scratch=$(mktemp -d) || exit 1
cp -R "$xml" "$scratch/without-focus" || exit 1
rm -- "$scratch/without-focus/TEST-jp.ydog.herdr.kt.conformance.PinnedCoreFocusInteropTest.xml"
python3 scripts/build-03/jvm_core_gate.py "$scratch/without-focus"
python3 scripts/conformance/wire_report.py --results "$scratch/without-focus"
```

The strict gate exited 1 and named exactly that missing testcase. Both wire
reporter invocations exited 1. Only these two rows changed:

| Wire ledger row | Original XML | Without witness |
| --- | --- | --- |
| `frame.focus.typed-viewer-encoding` | `passed` | `incomplete` (`missing` evidence) |
| `stream.focus.active-viewer-transitions` | `partial` (passing evidence) | `incomplete` (`missing` evidence) |

The other rows and inventory blockers were unchanged. The result shows that
both focus rows depend on the witness; it does not establish full wire conformance.
