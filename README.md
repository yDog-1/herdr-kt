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
exact JSON name, Kotlin type, requiredness, and nullability. It renders a bounded
set of methods listed in `BOUND_METHODS`: `templates.list`, `server.status`,
`doc.get`, `file.read`, and `file.write`. Models are generated only for the
schemas those methods reach, so the remaining 31 methods and their schemas cannot
silently change the output. Call them through `HerdrSession`: for example
`TemplatesRpc.list(session)`, `ServerStatusRpc.status(session)`,
`DocGetRpc.get(session, name)`, `FileReadRpc.read(session, path)`, or
`FileWriteRpc.write(session, path = path, data = data)`.

Generated models retain unknown JSON fields, reject missing required fields and
null for non-nullable required values, check numeric ranges and token spelling,
and distinguish omitted, null, and supplied optional nullable values. Optional
parameters use the same three states in requests. The generator rejects schema
constructs it does not model, with a located error, rather than guessing: enums,
`oneOf`, dictionaries, inline objects, optional non-null fields, and non-scalar
parameters. Remaining binding and conformance requirements stay open in the
[phase 3 checklist](docs/progress/03-typed-rpc.md).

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
