# Project scope

herdr-kt is an independent, unofficial Kotlin client SDK for the public Herdr-core (`hc`) API. Android is the primary consumer. The SDK must also work on JVM and remain independent of any UI or application.

The SDK handles JSON-RPC messages, request IDs, binary frames, event subscriptions, and stream multiplexing. Application developers own UI, application state, and service code. The SDK implements the [pinned upstream contract](upstream.md) in Kotlin, with Herdr App's `src/hc.rs` as the main client reference.

## Required scope

- Expose every RPC method in the pinned official OpenRPC schema with typed parameters and results. Cover newly added methods when updating the upstream pin. A subset, or a generic RPC method as a substitute for typed bindings, does not satisfy this requirement.
- Implement plain and framed modes, the handshake, capability negotiation, RPC results and errors, notifications, and concurrent requests.
- Implement every applicable client frame operation, including sending, receiving, validation, logical channel management, flow control, and channel termination.
- Support every public event and applicable client function in the pinned version. These include terminal attach, input, output, resizing, focus, display facts, terminal-generated responses, control ownership, and file transfer.
- Support local and SSH connections through `hc connect`. Expose an extension interface for arbitrary bidirectional byte streams.
- Support JVM and Android. Handle connection lifetime, cancellation, timeouts, disconnection, and structured errors. Provide public API documentation, samples, tests, and distribution artifacts.

Represent restrictions specific to a connection mode, OS, server capability, or permission in the types, errors, documentation, and tests.

SDK conformance means that the SDK exposes the supported contract for the pinned Core version correctly. It does not certify Core's internal behavior or freedom from defects. Test an observable Core behavior when it is needed to prove an SDK operation or interoperability, not merely because an RPC or stream exposes it. Record version-specific limitations and unresolved upstream differences without inventing SDK guarantees or changing Core behavior.

## Optional application compatibility

The SDK includes a UI-independent, read-only Herdr App layout reader for JVM
and Android. This extension interprets an App document and terminal labels on
request. It does not change the generated Core APIs or count toward Core
conformance. Rendering, focus, navigation, and layout mutations remain in the
client. Separate packaging is not decided. See [issue #218](https://github.com/yDog-1/herdr-kt/issues/218).

## Out of scope

The SDK does not contain a GUI, Jetpack Compose, ViewModels, application-specific repositories, terminal rendering, a complete VT emulator, a custom server, or a custom authentication scheme. Raw terminal I/O, display facts, and the ability to send terminal-generated responses are in scope for integration with external emulators.

The initial release does not require iOS, Kotlin/JS, WASM, Kotlin/Native, embedded Rust, Rust FFI, or dedicated Windows Named Pipe or Unix Domain Socket adapters. Keep the transport extensible for future adapters. Do not assume direct SSH from a browser. Report local process support on JVM only for OSes verified with actual tests.

## What complete means

The [release acceptance criteria](release.md#final-acceptance) apply to the pinned version and supported environments. Mechanical checks can verify full RPC coverage. Finite tests cannot prove freedom from defects for all inputs, concurrency schedules, and environments. Completion does not imply official certification.

These requirements replace the Japanese development specification in `AGENTS.md` at commit `7d237a4`. They govern design, implementation, verification, release, and upstream updates. To change a requirement, document the reason and impact and obtain approval from the project owner.
