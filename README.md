# herdr-kt

herdr-kt is an unofficial Kotlin SDK project for Herdr-core on JVM and Android.
See the [project roadmap](docs/progress/README.md) for implementation status.

## Set up the development environment

On x86-64 Linux, ARM64 Linux, or Apple silicon macOS, enable Nix flakes and run:

```sh
nix develop
```

The shell provides JDK 17, Python 3 with PyYAML, Git, OpenSSH, pre-commit,
nixfmt, and Statix. Nix pins these tools in [flake.lock](flake.lock). Use the Gradle Wrapper instead
of installing Gradle or Kotlin globally. Gradle verifies its distribution
checksum and resolves the Kotlin compiler, runtime, and quality plugins from
the pinned versions in [gradle/libs.versions.toml](gradle/libs.versions.toml).

Without Nix, install JDK 17 and Python 3 with PyYAML, then point `JAVA_HOME`
to the JDK. Run the same Gradle commands. On Windows, use `gradlew.bat` instead of
`./gradlew`. If Python is named `python`, pass `-PrpcPython=python` to Gradle.

## JSONL codec limits

`JsonLineCodec` defaults to a configurable maximum of 1 MiB of UTF-8 bytes per
message. Set `JsonLineLimits(maxLineBytes = ...)` when constructing the codec to
choose a different bound from 1 through `Int.MAX_VALUE / 3`. The codec caps the
limit to keep UTF-8 encoder size calculations and the appended LF length within
`Int`. This arithmetic bound does not guarantee that the runtime can allocate a line
of that size. The pinned Core JSONL specification defines message boundaries but no
line-length limit, so this SDK default is a local resource policy, not an upstream
protocol guarantee. The codec frames UTF-8 text and leaves JSON parsing
to its caller.

## RPC contract manifest

Regenerate schema-derived RPC artifacts after changing the pinned OpenRPC
schema or its `upstream.lock` entry:

```sh
python3 scripts/rpc_codegen.py \
  --kotlin-output src/commonMain/kotlin/dev/herdr/sdk/rpc/generated/TemplatesRpc.kt
```

If your Python 3 executable is named `python`, use `python` for this command.
Pass `-PrpcPython=python` to Gradle checks that run the generator.

`./gradlew check` runs generator tests and verifies that both
`codegen/rpc-contracts.json` and the generated `TemplatesRpc.kt` match the pinned
schema. The manifest preserves method, parameter, and result schema definitions.

The generator derives models, decoders, method objects, and parameter encoders
from schema descriptors: each model property and method parameter carries its
exact JSON name, Kotlin type, requiredness, and nullability. It renders the
methods listed in `BOUND_METHODS` (23 of the pinned 36): `templates.list`,
`server.status`, `doc.get`, `doc.set`, `file.read`, `file.write`, `file.edit`,
`machine.list`, `machine.exec`, `terminal.list`, `terminal.get`, `terminal.read`,
`terminal.label`, `terminal.keys`, `terminal.keep`, `terminal.kill`,
`terminal.rm`, `terminal.run`, `terminal.send`, `terminal.wait`,
`terminal.interrupt`, `terminal.put`, and `rpc.discover`. Models, enums, and
encoders are generated only for the schemas those methods reach, so the other
methods and their schemas cannot silently change the output. Call them through
`HerdrSession`: for example `TemplatesRpc.list(session)`,
`DocSetRpc.set(session, name, value, version)`,
`FileEditRpc.edit(session, edits, path)`, or
`TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", line)))`.

The other 13 methods stay out of `BOUND_METHODS` for these reasons.
`hello`, `events.subscribe`, `terminal.attach`, and the `terminal.put_begin` /
`put_chunk` / `put_finish` / `put_abort` transfer calls are session-managed, and
`HerdrSession.call` refuses them. `server.stop` and `server.restart` would end
the Core the calling session uses, so they need a dedicated lifecycle workload.
`machine.add`, `machine.connect`, `machine.rename`, and `machine.rm` need a
registered or SSH-reachable machine, which the isolated test harness does not
provide until the SSH phase; `machine.add` also passes a parameter named
`session`, which the generator reserves.

The generator models every schema construct the pinned contract uses and fails
with a located error on any it does not recognize:

- scalars: strings, booleans, `uint`/`uint32`/`uint64`/`uint16`/`uint8`,
  `int32`, and `double`, each decoded from exact JSON tokens with its range
  checked; a `double` parameter is rejected before sending unless it is finite;
- arrays with `minItems`/`maxItems`, arrays of references, and objects with
  `additionalProperties` as `Map<String, T>`;
- enums as a sealed interface with one object per listed word plus
  `Unknown(value)`, so an unlisted server word survives decode and re-encode;
- inline objects, named from their containing model or method, with a collision
  check against component names;
- `anyOf` and `oneOf` in their one-value-plus-null form;
- schemaless values as `JsonElement`.

Generated models retain unknown JSON fields, reject missing required fields,
reject null for non-nullable members, check numeric ranges and token spelling,
and distinguish omitted, null, and supplied values. Optional nullable members use
`OptionalNullable<T>` (`Omitted` / `Null` / `Value`); optional non-nullable
members use `Optional<T>` (`Omitted` / `Value`), so an explicit null in a
response is rejected instead of coerced. A schema `default` is documentation
only: it never becomes a Kotlin default argument, so omission still reaches the
wire as omission. Remaining coverage and conformance requirements stay open in
the [phase 3 checklist](docs/progress/03-typed-rpc.md).

## Run the development checks

From the repository root, run these commands inside the Nix shell:

```sh
./gradlew check
pre-commit run --all-files
```

Gradle runs the JVM tests, ktlint, and Detekt. Pre-commit runs the Gradle
check for Kotlin and Gradle changes. It also checks repository files and runs
nixfmt and Statix on Nix changes. Run `pre-commit install` once to enable the
Git hook. Commit from the Nix shell so the hook can find the same tools.

To format Kotlin and Nix, run:

```sh
./gradlew ktlintFormat
nix fmt -- flake.nix
```

Run `nix flake check` to check the flake and its Nix style without running Gradle.

## Use the Android tools

On x86-64 Linux, review the [Android SDK terms](https://developer.android.com/studio/terms).
Enter the Android shell only if you accept them:

```sh
nix develop .#android
adb version
emulator -version
```

The shell adds Android API 36, Build Tools 36.0.0, `adb`, the emulator, and an
API 36 x86-64 system image. The first download is large. The shell sets
`ANDROID_HOME` and uses the SDK's `aapt2` for Gradle. The SDK is read-only;
change [flake.nix](flake.nix) to add SDK components. To run the emulator,
make sure your account can access `/dev/kvm`.

Use Android Studio's SDK Manager on other hosts or when working without Nix.
The Gradle project currently configures the JVM target only. The Android
library target and Android device tests are tracked in the
[roadmap](docs/progress/README.md).

## Run isolated Core checks

On Linux x86-64, run the fake-process checks and the pinned Core check from the
repository root:

```sh
python3 scripts/build-03/test_lifecycle.py
python3 scripts/build-03/lifecycle.py --ready-timeout 15 --command-timeout 60 -- --version
```

The second command downloads Core v0.1.23, checks its archive SHA-256 against
`upstream.lock`, verifies `hello` readiness, runs the bounded workload, then
checks the PID reported by `server.status` in an independent session through a
Linux pidfd after requesting shutdown. It requires Python 3.10 or later, Linux
pidfd support, and a trusted system `curl`. BUILD-03 remains open: the latest
real-Core run returned success from `server stop` but the observed PID did not
exit before the five-second deadline. The runner records that as failure and
preserves diagnostics. See the [BUILD-03 checklist](docs/progress/00-build.md).
