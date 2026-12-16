# Compatibility

herdr-kt is an unofficial SDK. The project has not completed its full conformance or release checks. The observations below are not a claim that every operation works in each environment.

## Upstream contract

| Component | Pin | Evidence |
| --- | --- | --- |
| Herdr Core | `v0.1.23`, commit `d21484342a1431b018f41e753b328ad049983649` | Protocol generation 1, preview. The OpenRPC schema is version 1.3.2. |
| Herdr App reference | `v0.1.21`, commit `4e6c8b3b3a146925aeae9069d4c06d328c2c44a1` | Its source accepts generation 1 and Core 0.1.11 or later when required methods exist. The pinned Core meets those source-level criteria. The App was not run for this comparison. |

The App does not pin an exact Core release. See [upstream.lock](../upstream.lock) for source paths, checksums, binary provenance, and the limits of the pin evidence. Other Core versions and protocol generations have not been established as supported by this matrix.

## Observed environments

| Environment | Evidence | Scope |
| --- | --- | --- |
| JVM, Linux x86-64, local process | `hc connect` and `hello` passed against the official Core 0.1.23 binary. | Local process transport is JVM-only. Other operating systems have not been verified. |
| JVM, Linux x86-64, SSH | A dedicated OpenSSH server connected to the pinned Core. Tests covered plain and framed hello, RPC, host keys, cancellation, and disconnection. | The real-Core SSH fixture is Linux-only. |
| Android, Linux x86-64 host | The library built with compileSdk 36 and minSdk 26. An API 36 x86-64 emulator connected over SSH and ran framed `server.status` against the pinned Core. | The emulator test used RSA-SHA2 keys and strict host-key verification. It does not establish behavior on other Android versions or with other key algorithms. |
| Maven consumer | The separate JVM consumer resolved and ran from a temporary file repository. The Android consumer resolved the Android AAR and ran a codec assertion on an API 36 x86-64 emulator. | The recorded consumer run did not exercise SSH or RPC. No artifact was published externally. |

The held local preview candidate was built from commit `1b298c6578b576a1df8b8770806fabfdbd7a4e65` and consumed without republishing. On an API 36 x86-64 emulator, the packaged AAR passed the codec controls, rejected a changed SSH host key, and performed a framed hello and typed `server.status` against checksum-verified Core 0.1.23. The JVM usage sample also ran against that Core on Linux x86-64. This historical evidence applies to that candidate, not to later builds or other devices. The candidate is not eligible for signing or upload. See the [candidate review](preview-candidate-review.md) for its identity and gaps.

See the [local transport](progress/01-local-transport.md), [SSH](progress/05-ssh.md), [Android](progress/05-android.md), and [release](progress/07-release.md) checklists for the recorded commands and results.

## Known limits

- The SDK does not reconnect or resynchronize event subscriptions. After a disconnect, establish a new session, subscribe again, and reread watched documents. Core does not replay changes made while disconnected.
- A plain-mode event subscription owns its connection. Use a separate session for other calls. Chunked terminal uploads require framed mode.
- SSH host keys are checked. The default policy rejects unknown keys. If the store has keys for the endpoint and algorithm but none matches the presented key, every policy rejects it. A key trusted by another matching entry is still accepted. The `known_hosts` certificate authority and revocation markers are ignored.
- SSH agent, keyboard-interactive, proxy, and jump-host authentication are not implemented.
- Typed bindings exist for the pinned schema, but full RPC and wire conformance verification remains open. See [full verification](progress/06-conformance.md).
