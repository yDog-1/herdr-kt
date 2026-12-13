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

## Android target

The project builds an Android library next to the JVM library, so the build also
needs an Android SDK: set `ANDROID_HOME`, or run the Android Nix shell. The Android
Nix shell exists for x86-64 Linux only and provides the SDK platform 36, build tools
36.0.0, and the emulator; enter it only if you accept the SDK license terms:

```sh
nix develop .#android
./gradlew check                 # JVM and Android host tests, lint, generators
./gradlew bundleAndroidMainAar  # build/outputs/aar/herdr-kt.aar
```

The Android library uses `compileSdk` 36, `minSdk` 26, and the package name
`dev.herdr.sdk`. The Android target is a proposal until the project owner approves
the minimum supported API level. `./gradlew check` fails without an Android SDK
because Gradle configures the Android host test task.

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
exact JSON name, Kotlin type, requiredness, and nullability. It renders all 36
pinned methods: `templates.list`, `server.status`, `server.stop`,
`server.restart`, `doc.get`, `doc.set`, `events.subscribe`, `file.read`,
`file.write`, `file.edit`,
`machine.list`, `machine.add`, `machine.connect`, `machine.rename`,
`machine.rm`, `machine.exec`, `terminal.list`, `terminal.get`, `terminal.attach`,
`terminal.read`,
`terminal.label`, `terminal.keys`, `terminal.keep`, `terminal.kill`,
`terminal.rm`, `terminal.run`, `terminal.send`, `terminal.wait`,
`terminal.interrupt`, `terminal.put`, `terminal.put_begin`,
`terminal.put_chunk`, `terminal.put_finish`, `terminal.put_abort`,
`rpc.discover`, and the typed `hello` result. Models, enums, and encoders are
generated only for the schemas those methods reach. Call them through
`HerdrSession`: for example `TemplatesRpc.list(session)`,
`DocSetRpc.set(session, name, value, version)`,
`FileEditRpc.edit(session, edits, path)`,
`TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", line)))`,
or `MachineAddRpc.add(session, name = OptionalNullable.Value("vps"))`.

Terminal facts and document changes come through `dev.herdr.sdk.events`:
`Events.subscribe(session, terminal = "t7").receive()` returns typed
`EventNotification`s in order, plus heartbeats, missed snapshots, and an
`UnknownEvent` for a type this SDK does not name yet. Prefer framed mode: the
reply names an event channel, and the subscription credits what it reads.

`hello` is negotiated by connect, so `HelloRpc.result(session)` returns the typed
result it negotiated and performs no second call; `HerdrSession.call("hello")` is
refused with an `UnsupportedRpcMethodException` that names the method and the
reason. Every other pinned method has a typed binding, and the generator fails
when a pinned method is neither bound nor refused (`assert_complete_coverage`). `machine.add`'s `session` parameter is
`sessionName` in Kotlin because each binding already takes a `session`; the wire
name stays `session`. `server.stop` and `server.restart` end the connection they
are called on, and this session never retries or reconnects on the caller's
behalf. The pinned Core requires framed mode for the chunked `terminal.put_*`
transfers, so connect with `HerdrSession.connect(transport, framed = true)`
before starting one.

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

## Connect over SSH

The SSH transport runs `hc connect` on a remote host through an SSH exec channel and carries the same byte
protocol as the local process transport. It never allocates a PTY: standard output and standard input carry
protocol bytes, and standard error only fills a bounded diagnostic buffer (`stderrTail()`).

```kotlin
val knownHosts = KnownHostsFile.load(Path.of(home, ".ssh", "known_hosts"))
val config =
    SshExecConfig(
        host = "box",
        user = "me",
        credentials = SshCredentials.KeyFiles(listOf(Path.of(home, ".ssh", "id_ed25519"))),
        hostKeys = SshHostKeyVerification(knownHosts),
    )
val transport = SshExecTransport.open(config)
try {
    val session = HerdrSession.connect(transport, framed = true)
    try {
        println(session.call("server.status"))
    } finally {
        session.close()
    }
} finally {
    transport.close()
}
```

`remoteCommand` is a list (`"hc", "connect"` by default) that the transport quotes for the remote shell, so a
session name becomes `listOf("hc", "connect", "--session", "scratch")`. The transport owns one session and
one exec channel; `close()` releases both and is safe to repeat, and cancelling `read`, `write`, or `awaitExit`
closes the transport.

Host keys are always checked. A key the `SshHostKeyStore` already holds is accepted. An unknown key is rejected
by default with `SshTransportException.HostKeyRejected` (`reason = UNKNOWN`, plus the presented fingerprint);
use `UnknownHostKeyPolicy.REGISTER_ON_FIRST_USE` or record the key yourself to approve it. Recording a key in a
`KnownHostsFile` replaces the line for that endpoint and algorithm, so a rotated key stops being trusted; delete
any extra hand-written line yourself. A stored key that changes for the same algorithm is rejected
(`reason = CHANGED`) under every policy. `InMemorySshHostKeyStore`
keeps trust for one process, and `KnownHostsFile` reads and appends OpenSSH `known_hosts` entries; it reads
`[host]:port`, wildcard, negated, and `|1|` hashed lines, and ignores `@cert-authority` and `@revoked` lines.

Credentials are `SshCredentials.KeyFiles` (OpenSSH or PKCS#8 PEM, optional passphrase supplier) or
`SshCredentials.Password`. Supplied functions run during connection setup and must not block on user input. The
SDK never prompts or logs them, and zeroes its own copies; JSch keeps the decrypted key and, for password auth,
the password bytes inside the live session until `close()`. Keyboard-interactive, SSH agent, proxy, and
jump-host authentication are not implemented. Limits and timeouts (`connectTimeoutMillis`,
`remoteExitTimeoutMillis`, `stderrTailBytes`, pending-operation counts, and per-call read and write byte caps)
are validated in `SshExecConfig`; byte and pending-operation limits are checked before a call starts or
allocates.

SSH transport support is verified on the JVM on Linux x86-64 in two layers. Generated ephemeral keys with an
embedded SSH server cover transport behavior. The E2E layer (SSH-02 in the [SSH checklist](docs/progress/05-ssh.md))
starts a dedicated OpenSSH server per test, runs `hc connect` through a real login shell to the pinned Core, and
covers key authentication, host keys, cancellation, and disconnection.

Run the E2E layer with the pinned Core executable and OpenSSH on `PATH`:

```sh
HERDR_SSH_E2E_CORE=/path/to/pinned/herdr-core ./gradlew check --no-daemon
```

Set the variable on the Gradle client. A reused Gradle daemon keeps the environment it started with, so pass
`--no-daemon` or use a fresh `GRADLE_USER_HOME` when the variable changes. Without the variable, or without
`sshd` and `ssh-keygen`, the nine E2E cases are skipped. The run fails when the executable's SHA-256 is not the
pinned one; update that test constant together with [upstream.lock](upstream.lock).

## Run the development checks

From the repository root, run these commands inside the Android Nix shell, because the
check set includes the Android host tests:

```sh
nix develop .#android
./gradlew check
pre-commit run --all-files
```

Gradle runs the JVM tests, the Android host tests, ktlint, and Detekt. Pre-commit
runs the Gradle check for Kotlin and Gradle changes, so a commit that touches Kotlin
needs the Android shell too. It also checks repository files and runs nixfmt and
Statix on Nix changes. Run `pre-commit install` once to enable the Git hook. Commit
from that shell so the hook can find the same tools.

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
