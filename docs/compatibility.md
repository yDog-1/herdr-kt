# Compatibility

herdr-kt is an unofficial SDK. The project has not completed its full conformance or release checks. The observations below are not a claim that every operation works in each environment.

## Upstream contract

| Component | Pin | Evidence |
| --- | --- | --- |
| Herdr Core | `v0.1.23`, commit `d21484342a1431b018f41e753b328ad049983649` | Protocol generation 1, preview. The OpenRPC schema is version 1.3.2. |
| Herdr App reference | `v0.1.21`, commit `4e6c8b3b3a146925aeae9069d4c06d328c2c44a1` | Its source accepts generation 1 and Core 0.1.11 or later when required methods exist. The pinned Core meets those source-level criteria. The App was not run for this comparison. |

The App does not pin an exact Core release. See [upstream.lock](../upstream.lock) for source paths, checksums, binary provenance, and the limits of the pin evidence. Other Core versions and protocol generations have not been established as supported by this matrix.

## Herdr App layout snapshots

The opt-in layout reader supports the shared `herdr-app` document shape from
Herdr App `v0.1.21` (`4e6c8b3b3a146925aeae9069d4c06d328c2c44a1`). The
fixtures model the layouts defined in [`src/mirror.rs`][app-mirror] and
[`src/layout.rs`][app-layout]. The fallback uses `herdr.space` and `herdr.tab`
as described in [`src/SKILL.md`][app-labels]. This reader does not establish
compatibility with other App versions or add requirements to Core conformance.

[app-mirror]: https://github.com/herdrdev/herdr-app/blob/4e6c8b3b3a146925aeae9069d4c06d328c2c44a1/src/mirror.rs
[app-layout]: https://github.com/herdrdev/herdr-app/blob/4e6c8b3b3a146925aeae9069d4c06d328c2c44a1/src/layout.rs
[app-labels]: https://github.com/herdrdev/herdr-app/blob/4e6c8b3b3a146925aeae9069d4c06d328c2c44a1/src/SKILL.md

## Experimental management RPCs

Since `0.1.0`, the SDK includes opt-in types for
`machine.access`, `machine.block`, `network.status`, `network.leave`,
`network.relays`, `network.invite.create`, `network.invite.list`,
`network.invite.cancel`, `network.login.start`, `network.login.wait`, and
`network.login.cancel`.

The [candidate schema record](../schema/preview/source.lock) pins the official
schema at unreleased Core commit `87897769d249586853732804463d7932d8b5fcde`.
These bindings are not a support claim for that commit or for a new Core
release. Core v0.1.23 does not advertise these methods. Candidate verification
covers SDK-side generation and scripted calls, not live interoperability.

A preview call uses the session's normal request timeout. A caller timeout while
waiting for login does not guarantee Core cancelled the login attempt. To
interrupt a pending `network.login.wait`, send `network.login.cancel` on a
separate connection or use a framed session. Core processes a wait and a
cancel on the same plain connection in order. Do not log login codes, invite
tokens, or relay claim tokens.

The preview excludes `stream.check`, `stream.open`, and candidate terminal
framing changes. See the [upstream alignment checklist](progress/00-upstream-rpc-alignment.md)
for the remaining tests.

## Published suffix-free releases

### 0.4.0

Independent consumers resolved the root coordinate from Maven Central with Gradle module metadata and compiled against the selected JVM JAR and Android AAR. Separate POM-only Gradle builds used the explicit platform coordinates: the JVM codec sample ran and the Android sample compiled and assembled. The published AAR requires `compileSdk` 36 or later and declares `minSdk` 26. See the [publication record](progress/07-v040-publication.md) for the exact artifacts, commands, and hosted jobs.

| Environment and transport | Verified behavior |
| --- | --- |
| JVM on Linux x86-64, local process | The public JVM JAR ran the terminal lifecycle sample against checksum-verified Core `0.1.23`. It exchanged terminal input and output, handled an expected RPC rejection, and disconnected. The disposable fixture verified Core shutdown. |
| Android API 36 x86-64 emulator, strict SSH | The hosted release candidate passed codec checks, deliberately rejected a wrong host key, and used framed `hello` and typed `server.status` against pinned Core `0.1.23`. The release workflow later matched the public bytes to the signed bundle. The fresh public consumer did not run on an emulator or device. |

These checks do not verify the Kelpi app on a device, other Android API levels or architectures, or other Core versions. They do not establish full conformance or 1.0 acceptance.

### 0.2.0

A separate consumer resolved the `0.2.0` JVM JAR and Android AAR from Maven Central using the root coordinate. The public JVM artifact passed the codec sample and the live terminal lifecycle sample against pinned Core `0.1.23` on Linux x86-64. The public Android AAR compiled with `compileSdk` 36 and declares `minSdk` 26. To reproduce resolution and compilation, run the [consumer project](../scripts/release/consumer/README.md) with `-PreleaseRepository=https://repo.maven.apache.org/maven2 -PreleaseVersion=0.2.0 -Pandroid=true runSample verifyAndroidArtifact compileAndroidMain`.

The [hosted candidate](https://github.com/yDog-1/herdr-kt/actions/runs/51325511751) also passed the packaged Android codec and strict SSH checks against pinned Core on an API 36 x86-64 emulator. The [publication record](progress/07-central-validation-status.md#v020-incident) verifies that the public payloads match the signed candidate. It also records the manual promotion after the automated run stopped.

The release adds [SSH StreamLocal](../README.md#connect-to-a-remote-unix-domain-socket). The [StreamLocal tests](progress/05-ssh-streamlocal.md) cover JVM on Linux x86-64 and the API 36 x86-64 Android emulator against OpenSSH 10.6p2. The Android StreamLocal test used a source test APK, not the published AAR. StreamLocal does not establish additional Core compatibility.

Earlier suffix-free releases are recorded in the [0.1.0](https://github.com/yDog-1/herdr-kt/releases/tag/v0.1.0) and [0.1.1](https://github.com/yDog-1/herdr-kt/releases/tag/v0.1.1) release notes.

## Published preview

### 0.1.0-alpha.2

The preview has no API stability guarantee. A fresh Gradle consumer resolved the JVM JAR and Android AAR from Maven Central through the root coordinate. Both targets compiled code that uses the [caller-resolved SSH API](../README.md#open-with-caller-resolved-addresses). The JVM codec sample ran, and the Android consumer compiled with `compileSdk` 36.

Separate hosted runtime checks used the unsigned candidate whose payloads match the public downloads. Both paths used pinned Core `0.1.23`.

| Environment and transport | Verified behavior |
| --- | --- |
| JVM on Linux x86-64, local process | The packaged SDK sample exchanged terminal input and output, handled an expected RPC rejection, and disconnected. The fixture verified Core exit. |
| Android API 36 x86-64 emulator with KVM, strict SSH | The packaged AAR passed codec checks. The caller-resolved open used framed hello and typed `server.status` and rejected a wrong host key for the configured host and port. |

The AAR requires `compileSdk` 36 or later and declares `minSdk` 26. The emulator check did not run the Kelpi app on a device. It does not establish runtime support for other devices, Android versions, or Core versions. See the [alpha.2 publication record](progress/07-alpha2-publication.md) for exact artifact and workflow evidence.

### 0.1.0-alpha.1

`0.1.0-alpha.1` has no API stability guarantee. Runtime verification for the published preview covers only these paths against Core `0.1.23`:

| Environment and transport | Verified behavior |
| --- | --- |
| JVM on Linux x86-64, local process | The packaged SDK sample exchanged terminal input and output, handled an expected RPC rejection, and disconnected. The fixture verified Core exit. |
| Android API 36 x86-64 emulator, strict SSH | The packaged AAR passed codec checks and used framed hello and typed `server.status` over strict SSH. |

A fresh Gradle consumer resolved the JVM JAR and Android AAR from Maven Central using the root coordinate and Gradle module metadata. The JVM codec sample ran, and the Android consumer compiled with SDK 36. The live Core and emulator runs were separate and used artifact bytes that matched the public downloads. The AAR requires `compileSdk` 36 or later. Its declared `minSdk` 26 is not evidence of runtime behavior on API 26.

See the [preview publication record](progress/07-preview-publication.md) for the exact source and artifact checks.

## Other development evidence

| Environment | Evidence | Scope |
| --- | --- | --- |
| JVM, Linux x86-64, local process | `hc connect` and `hello` passed against the official Core 0.1.23 binary. | Local process transport is JVM-only. Other operating systems have not been verified. |
| JVM, Linux x86-64, SSH | A dedicated OpenSSH server connected to the pinned Core. Tests covered plain and framed hello, RPC, host keys, cancellation, and disconnection. | The real-Core SSH fixture is Linux-only. |
| Android, Linux x86-64 host | The library built with compileSdk 36 and minSdk 26. An API 36 x86-64 emulator connected over SSH and ran framed `server.status` against the pinned Core. | The emulator test used RSA-SHA2 keys and strict host-key verification. It does not establish behavior on other Android versions or with other key algorithms. |

See the [local transport](progress/01-local-transport.md), [SSH](progress/05-ssh.md), [Android](progress/05-android.md), and [release](progress/07-release.md) checklists for the recorded commands and results.

## Known limits

- The SDK does not reconnect or resynchronize event subscriptions. After a disconnect, establish a new session, subscribe again, and reread watched documents. Core does not replay changes made while disconnected.
- A plain-mode event subscription owns its connection. Use a separate session for other calls. Chunked terminal uploads require framed mode.
- `SessionLimits.maxBufferedStreamBytes` applies per stream, not across the session. An empty buffer can accept one frame larger than that limit. The session retains stream state until it closes. Drain normally closed streams if you need their remaining output.
- SSH host keys are checked. The default policy rejects unknown keys. If the store has keys for the endpoint and algorithm but none matches the presented key, every policy rejects it. A key trusted by another matching entry is still accepted. The `known_hosts` certificate authority and revocation markers are ignored.
- SSH agent, keyboard-interactive, proxy, and jump-host authentication are not implemented.
- Typed bindings exist for the pinned schema, but full RPC and wire conformance verification remains open. See [full verification](progress/06-conformance.md).
