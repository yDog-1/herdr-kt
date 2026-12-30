# herdr-kt

herdr-kt is an unofficial Kotlin SDK project for Herdr-core on JVM and Android.
See the [project roadmap](docs/progress/README.md) for implementation status and the [0.x release runbook](docs/release-preview-runbook.md) for publication steps.

## Install from Maven Central

[`0.4.0`](https://repo.maven.apache.org/maven2/jp/ydog/herdr-kt/herdr-kt/0.4.0/) is an unofficial early-access release. The 0.x API can change. Full conformance has not been established.

Add `mavenCentral()` to your project's dependency repositories. No credentials are required.

With Gradle module metadata enabled, declare the root coordinate in your JVM or Android module's `build.gradle.kts`. Gradle selects the JVM JAR or Android AAR for the target:

```kotlin
dependencies {
	implementation("jp.ydog.herdr-kt:herdr-kt:0.4.0")
}
```

In a Kotlin Multiplatform project with only JVM and Android targets, add the same `implementation` line to `kotlin.sourceSets.commonMain.dependencies`. If the project has other targets, add the dependency only to source sets for JVM and Android.

If your build reads only Maven POMs, use the platform coordinate instead. The root POM cannot select the platform variant.

| Target | Dependency |
| --- | --- |
| JVM | `jp.ydog.herdr-kt:herdr-kt-jvm:0.4.0` |
| Android | `jp.ydog.herdr-kt:herdr-kt-android:0.4.0` |

The Kotlin examples were compiled with Kotlin `2.4.21`. Use a compiler that can read Kotlin 2.4 metadata. For Android, use a build that can consume AARs and set `compileSdk` to at least 36. The library declares `minSdk` 26; that is not a runtime test result.

The public JVM artifact ran against pinned Core `0.1.23` through a local process on Linux x86-64. The public Android AAR compiled against SDK 36; separate hosted runtime checks used the release candidate on an API 36 x86-64 emulator over strict SSH. See the [compatibility table](docs/compatibility.md#040) for the verified operations and limits.

See the [API entry points](docs/api.md), [SDK usage sample](scripts/release/consumer/README.md), and [changelog](CHANGELOG.md). To build a preview from source for local testing, follow the [local bundle instructions](scripts/release/consumer/README.md#local-preview-bundle).

## Experimental management RPCs

Since `0.1.0`, the SDK includes 11 experimental management RPCs in
`jp.ydog.herdr.kt.rpc.preview`. They are separate from the 36 bindings for
official Core v0.1.23. Import the preview annotation and opt in at the call site:

```kotlin
import jp.ydog.herdr.kt.rpc.preview.NetworkStatusRpc
import jp.ydog.herdr.kt.rpc.preview.PreviewManagementRpc
import jp.ydog.herdr.kt.session.HerdrSession

@OptIn(PreviewManagementRpc::class)
suspend fun isNetworkJoined(session: HerdrSession): Boolean =
    NetworkStatusRpc.status(session).joined
```

The SDK throws `UnsupportedRpcMethodException` before sending a preview request
unless the connected Core advertises that method in `hello.methods`. Core still
checks permissions. See the [experimental compatibility limits](docs/compatibility.md#experimental-management-rpcs)
before using these bindings.

After updating the [separate candidate schema](schema/preview/source.lock), run
`python3 scripts/rpc_codegen.py --preview` to regenerate the experimental
bindings. `./gradlew check` verifies the output separately from the v0.1.23 bindings.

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
  --kotlin-output src/commonMain/kotlin/jp/ydog/herdr/kt/rpc/generated/TemplatesRpc.kt
```

If your Python 3 executable is named `python`, use `python` for this command.
Pass `-PrpcPython=python` to Gradle checks that run the generator.

`--kotlin-output` writes the wire models and codecs to the specified path and the
RPC calls to `RpcCalls.kt` in the same directory. The command also updates
`codegen/rpc-contracts.json`, which preserves method, parameter, and result schema
definitions. `./gradlew check` runs generator tests and verifies all three outputs.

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
`rpc.discover`, and `hello`. Models, enums, and encoders are
generated only for the schemas those methods reach. Call them through
`HerdrSession`: for example `TemplatesRpc.list(session)`,
`DocSetRpc.set(session, name, value, version)`,
`FileEditRpc.edit(session, edits, path)`,
`TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", line)))`,
or `MachineAddRpc.add(session, name = OptionalNullable.Value("vps"))`.

Terminal facts and document changes come through `jp.ydog.herdr.kt.events`:
`Events.subscribe(session, terminal = "t7").receive()` returns typed
`EventNotification`s in order, plus heartbeats, missed snapshots, and an
`UnknownEvent` for a type this SDK does not name yet. Prefer framed mode: the
reply names an event channel, the subscription credits what it reads, and calls
continue on the session. In plain mode the subscription owns the connection, so
later calls fail with `PlainSubscriptionOwnsConnectionException`. A call still
awaiting a reply when the subscription starts fails with the same exception.

When Core closes the event channel or the connection ends, `receive()` throws
`SubscriptionEndedException` with a `SubscriptionEnd` describing the closure.
Subscribe before the initial reads of watched documents. Snapshots contain only
terminals, not documents. Read watched documents with `doc.get` on all watched
machines after subscribing. In plain mode, use a separate session for these calls.

The SDK does not reconnect or resynchronize the subscription. After a disconnect,
connect a new session, subscribe again, and read the watched documents again. Core
does not replay changes made while disconnected. The pinned Core restarts `seq`
with each process.

A `MissedNotification` replaces the terminal snapshot. Read watched documents on
all watched machines again after a `MissedNotification`. Core reports a remote
stream's `missed` and each successful remote event subscription establishment,
including the first connection and reconnects, as a local `missed` to unfiltered
and document subscribers, using the local sequence.

`HelloRpc.connect(transport, framed = Optional.Value(true))` opens a session and
performs the typed `hello` handshake. Its optional arguments preserve omission and
explicit null where the schema permits them. `callsYou`, `core`, and `features`
describe a peer Core connection; the SDK does not manage peers. Use
`HelloRpc.result(session)` to read the typed result without another call.
`HerdrSession.connect(transport)` remains available and sends `framed: false` by
default. `HerdrSession.call("hello")` is refused with an
`UnsupportedRpcMethodException` because the mode switch belongs to connection
setup. Every pinned method has a typed binding, and the generator fails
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
The example uses `Paths.get`, which is available on Android API 26 and later.

```kotlin
import java.nio.file.Paths

val knownHosts = KnownHostsFile.load(Paths.get(home, ".ssh", "known_hosts"))
val config =
    SshExecConfig(
        host = "box",
        user = "me",
        credentials = SshCredentials.KeyFiles(listOf(Paths.get(home, ".ssh", "id_ed25519"))),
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

Host keys are always checked. If any matching entry trusts the presented key, the transport accepts it. If the
store has keys for the endpoint and algorithm but none matches, the transport rejects the key under every policy
(`SshTransportException.HostKeyRejected`, `reason = CHANGED`). If the store has no key for the endpoint and
algorithm, the default policy rejects it (`reason = UNKNOWN`). To approve a new key, record it yourself or use
`UnknownHostKeyPolicy.REGISTER_ON_FIRST_USE`.

Recording a key in `KnownHostsFile` replaces matching single-endpoint or hashed lines for that endpoint and
algorithm. Wildcard and other shared lines remain. To revoke an old key during rotation, remove every entry that
still trusts it for that endpoint. `InMemorySshHostKeyStore` keeps trust for one process. `KnownHostsFile` reads
OpenSSH `[host]:port`, wildcard, negated, and `|1|` hashed entries, and ignores `@cert-authority` and `@revoked` markers.

Credentials are `SshCredentials.KeyFiles` (OpenSSH or PKCS#8 PEM, optional passphrase supplier) or
`SshCredentials.Password`. Supplied functions run during connection setup and must not block on user input.
The SDK does not prompt or log credentials and clears its own temporary byte arrays. Caller-resolved opens
remove loaded private-key identities from JSch after authentication or setup failure. With `SshExecTransport.open`,
JSch can retain those identities until `close()`. JSch can also retain the password until `close()`.
The SDK does not support keyboard-interactive authentication, SSH agents, proxies, or jump hosts.
`SshExecConfig` validates the timeouts, `stderrTailBytes`, pending-operation counts, and per-call read and
write byte limits. The transport checks byte and pending-operation limits before starting a call or allocating a buffer.

### Show a server's host key before trusting it

Use `probeSshHostKey` on Android or JVM when the user needs to approve a key before connecting:

```kotlin
import jp.ydog.herdr.kt.transport.ssh.probeSshHostKey
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeout

val observed = probeSshHostKey(configuredHost, configuredPort, SshOpenTimeout(10_000))
// Show observed.algorithm and observed.fingerprint for out-of-band verification.
```

The returned key is **untrusted**. The probe returns a raw host key, not an OpenSSH host certificate.
It does not authenticate, open a channel, or access a trust store.
Have the user compare the fingerprint against a trusted source. After approval, persist `observed.blob()` for
that host and port. Parse the saved bytes with `SshHostKey.fromBlob` and supply that key through a
`SshHostKeyStore` with the default `SshHostKeyVerification` policy. If a later strict connection rejects a
changed key, do not replace the pin without a new verification and approval.

See the [SSH host-key probe checklist](docs/progress/05-ssh-host-key-probe.md) for test coverage.

### Open with caller-resolved addresses

If your application already resolves hosts, use the existing JVM or Android SDK artifact and import the
`jp.ydog.herdr.kt.transport.ssh.resolved` API:

```kotlin
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeout
import jp.ydog.herdr.kt.transport.ssh.resolved.openResolvedSshExec

val transport = openResolvedSshExec(config, resolvedAddresses, SshOpenTimeout(10_000))
```

Pass a nonempty list of `InetAddress` values. Do not include unspecified or multicast addresses. The SDK copies
the list and uses it only for TCP routing. It verifies the SSH host key for `config.host` and `config.port`, not the
address it dials. It can try the next address after a failed TCP connection. It does not retry the SSH exchange or
exec request. This API runs the same command and returns the same `SshExecTransport` as `open(config)`. Close the
transport when finished.

`SshOpenTimeout` sets one elapsed-time budget for opening, including loading credentials and delivering the
transport. Expiry throws `SshOpenTimeoutException`; coroutine cancellation still cancels the open. Neither
outcome can undo an exec request already sent or interrupt arbitrary application callbacks. To supply temporary
key files, pass a `SshCredentialProvider` that returns a `SshCredentialLease` with a cleanup callback. This
replaces `config.credentials` for that open. The setup worker runs cleanup when it finishes loading the
credentials, not when the caller stops waiting.

The SDK admits up to four resolved opens at once. When all slots are busy, it throws
`SshTransportException.LimitExceeded` without calling the credential provider or queuing the open. A blocked
callback can hold a slot even after its caller receives a timeout. A transport you have already received does
not count toward this limit. See the [bounded-open checklist](docs/progress/05-ssh-bounded-open.md) for the
test command and coverage.

### Connect to a remote Unix domain socket

Use `openResolvedSshStreamLocal` on JVM or Android when a service already listens on a remote Unix domain socket.
The path is absolute on the SSH server. The SDK opens a `direct-streamlocal@openssh.com` channel and returns
a `ByteStreamTransport`. It does not run a command, request a PTY, or create a TCP listener.

```kotlin
import jp.ydog.herdr.kt.transport.ssh.SshStreamLocalConfig
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeout
import jp.ydog.herdr.kt.transport.ssh.resolved.openResolvedSshStreamLocal

val config = SshStreamLocalConfig(
    host = "ssh.example.net",
    user = "app",
    credentials = credentials,
    hostKeys = hostKeys,
    socketPath = "/run/user/1000/example.sock",
)
val transport = openResolvedSshStreamLocal(config, resolvedAddresses, SshOpenTimeout(10_000))
try {
    // Use the socket's application protocol over transport.read and transport.write.
} finally {
    transport.close()
}
```

Use an OpenSSH server that permits local StreamLocal forwarding for the SSH account.
`AllowStreamLocalForwarding` must permit `local` forwarding, and `DisableForwarding` must not be enabled.
An `authorized_keys` entry with `no-port-forwarding` or bare `restrict` blocks this channel.
A key configured with `restrict,port-forwarding` still follows the server's forwarding rules.
OpenSSH 10.6p2 also applies its local forwarding permission table to StreamLocal channels. A policy such as
`AllowTcpForwarding no` or `PermitOpen none` can block them even when `AllowStreamLocalForwarding` allows them.
The SSH account must be able to connect to the socket.

The open uses the same host-key verification, credentials, optional credential lease, and total open timeout as
`openResolvedSshExec`. If the server lacks the channel, denies it, or cannot connect to the socket, the SDK
reports `SshTransportException.ConnectionFailed`. It does not fall back to a remote helper.
JSch 2.28.9 can also reject long paths with multibyte UTF-8 characters, even if the server accepts the path length.
`close()` shuts down both directions. The transport has no half-close operation.
SSH does not expose the remote socket's `SO_PEERCRED` to the client. Process discovery and application-level
session checks belong to the caller.

See the [StreamLocal checklist](docs/progress/05-ssh-streamlocal.md) for test commands and verified environments.

### Verify SSH

SSH transport support is verified on the JVM on Linux x86-64 in two layers. Generated ephemeral keys with an
embedded SSH server cover transport behavior. The E2E layer (SSH-02 in the [SSH checklist](docs/progress/05-ssh.md))
starts a dedicated OpenSSH server per test, runs `hc connect` through a real login shell to the pinned Core, and
covers key authentication, host keys, cancellation, and disconnection.

On Linux x86-64, run the standalone E2E gate with OpenSSH `sshd` and `ssh-keygen` on `PATH`:

```sh
python3 scripts/build-03/with_pinned_core.py -- python3 scripts/build-03/ssh_gate.py
```

The provisioning command downloads the official archive, verifies its SHA-256 against
[upstream.lock](upstream.lock), and provides the executable to the command in a temporary directory.
The gate runs only the SSH E2E class and fails if any required case is missing, skipped, or failed.
CI runs it in a separate Ubuntu 22.04 job. The test also verifies the executable SHA-256;
update its constant together with the pin. A regular `./gradlew check` can skip these tests
when the executable or OpenSSH is unavailable, so it is not a substitute for the gate.

## Run the development checks

To run the local checks from the CI `build` job without Nix, install JDK 17 and Python 3
with `venv`. From the repository root, run:

```sh
python3 -m venv .venv
.venv/bin/pip install -r .github/python-requirements.txt
./gradlew check -PrpcPython=.venv/bin/python
bash scripts/release/tests/tag.sh
.venv/bin/python -m unittest discover -s scripts/release/tests -p test_auto_trigger.py -v
.venv/bin/python -m unittest discover -s scripts/release/tests -p test_central_publisher.py -v
.venv/bin/python -m unittest discover -s scripts/release/tests -p test_publication_confirmation.py -v
.venv/bin/python -m unittest discover -s docs/inventory -p 'test_*.py'
python3 scripts/build-03/test_lifecycle.py
python3 scripts/build-03/test_ssh_gate.py
python3 scripts/build-03/test_jvm_core_gate.py
```

[CI](.github/workflows/ci.yml) also verifies the Actions lockfile and checks support for user and PID
namespaces. The lifecycle unit tests use a fake Core. The `jvm-core` and `ssh-e2e` jobs use the pinned
Core separately. The [release candidate checks](docs/release-preview-runbook.md#review-the-candidate-and-verify-publication)
add JVM and Android package and runtime checks. Passing these jobs does not establish
[full conformance](docs/progress/06-conformance.md).

Inside the Nix shell, run `./gradlew check` and `pre-commit run --all-files`.
Gradle runs the JVM tests, ktlint, and Detekt. Pre-commit runs the Gradle
check and verifies Actions lockfile coverage on every commit, including commits
without Kotlin changes. It also checks repository files and runs nixfmt and
Statix on Nix changes. Install the GitHub CLI and its `actions-lock` extension
as described below, then run `pre-commit install` once to enable the Git hook.
Commit from the Nix shell so the hook can find the other tools. The offline
lockfile check does not verify action provenance; CI verifies it online.

To format Kotlin and Nix, run:

```sh
./gradlew ktlintFormat
nix fmt -- flake.nix
```

Run `nix flake check` to check the flake and its Nix style without running Gradle.

## Update GitHub Actions dependencies

GitHub Actions dependencies are pinned in `.github/workflows/actions.lock`.
After changing workflow action references, install the authenticated
[GitHub CLI extension](https://github.com/github/gh-actions-lock) and run:

```sh
gh extension install github/gh-actions-lock --pin v0.5.1
gh actions-lock
gh actions-lock --verify
```

Review both the workflow and lockfile changes. CI verifies the lockfile online.
Reusable workflows and container images are not covered by this lockfile; pin
those separately. See the extension's documentation for its other limitations.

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
Install API 36 and Build Tools 36.0.0, and set `ANDROID_HOME`. Enable the
Android target explicitly to build the library and run its host tests:

```sh
./gradlew -Pandroid=true check assembleAndroidMain
```

The AAR is `build/outputs/aar/herdr-kt.aar`. It targets API 36 with minSdk 26.
The default `./gradlew check` remains JVM-only and does not require an Android SDK.
The local process transport is JVM-only; SSH is available on both targets.

On x86-64 Linux with procfs and pidfd support, run the isolated API 36 emulator
SSH test with the Android shell, OpenSSH, KVM access, and network access to the
pinned Core archive:

```sh
bash scripts/android-device-e2e.sh
```

The script rebuilds the test APK, verifies the Core archive checksum, generates
temporary SSH keys, and starts a private emulator, adb server, and loopback SSH
server. The test key is restricted to the fixture's Core connection command.

To check ADB startup and cleanup without booting an emulator, run this command
in the Android shell:

```sh
python3 scripts/test_android_adb_cleanup.py -v
```

## Run isolated Core checks

On Linux x86-64, run the fake-process checks and the pinned Core check from the
repository root:

```sh
python3 scripts/build-03/test_lifecycle.py
TMPDIR=/tmp python3 scripts/build-03/lifecycle.py --ready-timeout 15 --command-timeout 60 -- --version
```

The second command downloads Core v0.1.23, checks its archive SHA-256 against
`upstream.lock`, verifies `hello` readiness, runs the bounded workload, then
checks the PID reported by `server.status` in an independent session through a
Linux pidfd after requesting shutdown. It requires Python 3.10 or later, Linux
pidfd support, and a trusted system `curl`. BUILD-03 is complete: the fixed
real-Core run reports `server.status PID exited after server stop` and
`hc 0.1.23`. See the [BUILD-03 checklist](docs/progress/00-build.md).

## Run the pinned-Core conformance tests

`./gradlew check` does not require a live Core. Some tests in `jvmTest` exercise a real Core when configured.
The required pinned-Core conformance tests in `jp.ydog.herdr.kt.conformance` are excluded from `jvmTest`.
Run them through the separate `jvmCoreTest` task:

```sh
HERDR_CORE_BIN=/absolute/path/to/hc ./gradlew jvmCoreTest
```

Without `HERDR_CORE_BIN` the task fails instead of skipping, so a green `check`
never implies that Core conformance passed. CI runs the full task separately and
rejects missing, duplicate, skipped, or failed required test identities. The list is
`scripts/build-03/jvm_core_required.tsv`. When tests change, run the full task
with the checksum-verified Core binary and review the passing XML reports. Update
the list with one tab-separated class and method name per line, including deliberate
removals or renames. Run `python3 scripts/build-03/test_jvm_core_gate.py` and
`python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest`.

To provision the same
checksum-verified binary used by the SSH gate, run:

```sh
python3 scripts/build-03/with_pinned_core.py -- ./gradlew jvmCoreTest --no-daemon
```

## Package name and license

Import SDK types from `jp.ydog.herdr.kt`. The Maven group is `jp.ydog.herdr-kt`.

herdr-kt is licensed under the Apache License 2.0; see [LICENSE](LICENSE).
Redistributed and consulted upstream material is attributed in [NOTICE](NOTICE).
herdr-kt is unofficial and is not endorsed by the Herdr project.
