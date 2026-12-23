# Architecture and technical direction

## Communication core

Implement the communication core in Kotlin and place as much of it as practical in `commonMain`. The initial targets are JVM and Android. Do not prioritize build support for other targets. Follow the official guide for the selected Gradle version ([S16](upstream.md#source-catalog), [S19](upstream.md#source-catalog)). Split out an Android-specific module if needed.

The diagram shows a proposed responsibility flow. It does not pin the repository's final module boundaries.

```mermaid
flowchart TD
    A[Application] --> B[Typed public API / high-level API]
    B --> C[RPC dispatcher / Session / Channel]
    C --> D[JSONL / Frame codec]
    D --> E[Transport interface]
    E --> F[SSH exec transport]
    E --> G[Local process transport]
    E --> H[Custom byte stream transport]
    F --> I[hc connect]
    G --> I
    H --> J[Herdr-core]
    I --> J
```

| Responsibility | Direction |
| --- | --- |
| Protocol | Keep JSON-RPC, JSONL, frame, and event types and codecs independent of networks and UI. |
| RPC API | Generate typed methods from OpenRPC. Also expose a low-level call API. |
| Client and session | Own connection setup, capability negotiation, RPC dispatch, stream management, and lifecycle. |
| Transport | Define bidirectional byte reads and writes, shutdown, and errors. Keep SSH and other adapters replaceable. |
| High-level API | Provide thin helpers for operations such as terminal use. Do not change the meaning of raw RPC. |
| Code generation | Run as a separate Gradle task or tool. Do not include the generator in the runtime library. |

## Dependencies within the communication core

The RPC call objects depend on the session to send requests. The session depends
on the generated wire models and codecs, not on the RPC call objects. The
generator keeps the two groups in separate files in the same Kotlin package to
preserve the published class names. `FileTransfer.kt` is a high-level helper
that uses RPC call objects even though it lives in the session package.

`./gradlew checkLayerDependencies` scans `protocol`, `transport`, `session`, and
`rpc/generated/TemplatesRpc.kt` under `commonMain` for forbidden SDK-qualified
references. It also checks for unqualified call object names in the generated
wire file. This is a source check. The Kotlin compiler does not enforce the
file boundary.

## Technology choices

Use Kotlin, Gradle Kotlin DSL, `kotlinx.serialization`, `kotlinx.coroutines`, `kotlin.test`, and `kotlinx.coroutines.test` as the preferred stack ([S17](upstream.md#source-catalog), [S19](upstream.md#source-catalog)). Consider `kotlinx-io` for binary I/O and `com.github.mwiede:jsch` for SSH ([S18](upstream.md#source-catalog)).

Before adopting a dependency, use small tests to check Android support, host key verification, and shutdown on cancellation. Check the dependency license. Do not add a DI framework or Android APIs to the communication core without a need.

## Public API

- Make RPC calls `suspend` functions by default.
- Expose streams as `Flow` or as explicit read and write handles, depending on their use.
- You may expose connection state with `StateFlow`.
- Do not expose terminal output that requires consumption acknowledgments only through an unbounded `SharedFlow`.
- Expose a low-level arbitrary RPC call, but do not treat it as a replacement for typed bindings for every method.
- Provide an API to close the connection. Do not take ownership of a `CoroutineScope` supplied by the caller.
- Use Kotlin naming conventions and provide KDoc for return values, restrictions, and error conditions.

The following code is a usage example, not a pinned API contract. Actual signatures must follow the pinned schema.

```kotlin
val client = HerdrClient.connect(transport)
try {
    val terminals = client.terminals.list()
    println(terminals)
} finally {
    client.close()
}
```

## Proposed repository layout

This tree is a proposal. Adjust module boundaries to keep responsibilities clear.

```text
herdr-kt/
├── README.md
├── AGENTS.md                    # Agent entry point
├── LICENSE / NOTICE             # Preserve required upstream notices
├── upstream.lock
├── settings.gradle.kts
├── build.gradle.kts
├── gradlew / gradlew.bat / gradle/
├── sdk/                         # Shared protocol, RPC, client, and public API
│   └── src/
│       ├── commonMain/
│       ├── commonTest/
│       ├── jvmMain/
│       └── jvmTest/
├── transport-ssh/               # JVM / Android SSH adapter
├── transport-process/           # JVM local process adapter
├── codegen/                     # OpenRPC generator and tests
├── schema/                      # Pinned official schema
├── conformance/                 # Conformance, coverage, and real-server tests
├── fixtures/                    # Independent expected values and binary vectors
├── examples/
├── docs/
│   ├── decisions/
│   ├── progress/                # Checklists by workstream
│   ├── spec/                    # Requirements by topic
│   ├── compatibility.md
│   ├── upstream-tests.md
│   └── coverage.md
└── .github/workflows/
```

Module boundaries may change, but required scope must not. Follow [testing.md](testing.md) for TDD requirements and [conformance.md](conformance.md) for coverage and completeness requirements.
