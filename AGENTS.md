# herdr-kt agent guide

herdr-kt is an unofficial Kotlin SDK for Herdr-core on JVM and Android. Follow the pinned official contract, develop implementation and tests together, and keep evidence of coverage and behavior.

## Start a task

1. Open the [project roadmap and checklists](docs/progress/README.md). Choose an unblocked item and follow the worktree rules there.
2. Read the [project scope](docs/spec/scope.md), [upstream source policy](docs/spec/upstream.md), and [test-driven development rules](docs/spec/testing.md#test-driven-development).
3. Read the specification for your work below. Use the pinned upstream paths and SHAs when recording evidence.

| Work | Specification |
| --- | --- |
| Scope and completion | [Project scope](docs/spec/scope.md) |
| Upstream versions, sources, and updates | [Upstream source policy](docs/spec/upstream.md) |
| SDK modules and public API design | [Architecture](docs/spec/architecture.md) |
| Schema and typed RPC generation | [OpenRPC and code generation](docs/spec/rpc-codegen.md) |
| JSON-RPC, frames, sessions, channels, and streams | [Protocol](docs/spec/protocol.md) |
| Byte streams, local process, and SSH | [Transports](docs/spec/transports.md) |
| Trust, resource limits, and test isolation | [Security and reliability](docs/spec/security.md) |
| Test workflow and official test inventory | [Test policy](docs/spec/testing.md) |
| RPC and protocol coverage | [Conformance](docs/spec/conformance.md) |
| Build and quality gates | [CI](docs/spec/ci.md) |
| Release criteria, packaging, and licensing | [Release requirements](docs/spec/release.md) |

The specifications define requirements. The checklists record progress against them and do not override them.
