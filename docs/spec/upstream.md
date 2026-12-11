# Upstream source policy

Use S03 for the public RPC methods and types, S05 for wire behavior, and S06 and S07 for SSH and the trust boundary. Treat the pinned schema, wire specification, implementation, official tests, and official binary as evidence of the SDK-facing contract. Use S11 to inform the client implementation, but never let it override the official contract.

If these sources disagree, record the pinned evidence, reproduction steps or unrun status, observed results, and any supported interpretation in `docs/decisions/`. Record version-specific limitations. Do not silently invent guarantees or change upstream behavior in the SDK. An unresolved difference blocks the affected SDK contract or release claim when its required behavior cannot be established. It does not block unrelated, sufficiently specified SDK work. Do not mark an unresolved mandatory SDK check as passing.

## Source catalog

These links are starting points for research. Pin a tag or commit SHA for implementation and verification.

| ID | Source | What to use it for |
| --- | --- | --- |
| S01 | [Herdr-core repository](https://github.com/herdrdev/herdr-core) | Server implementation, official tests, and change history |
| S02 | [Herdr-core releases](https://github.com/herdrdev/herdr-core/releases) | Release selection and changes |
| S03 | [`schema/hc.openrpc.json`](https://github.com/herdrdev/herdr-core/blob/master/schema/hc.openrpc.json) | Official machine-readable RPC methods, parameters, results, and types |
| S04 | [`schema/released.openrpc.json`](https://github.com/herdrdev/herdr-core/blob/master/schema/released.openrpc.json) | Upstream compatibility baseline |
| S05 | [`schema/README.md`](https://github.com/herdrdev/herdr-core/blob/master/schema/README.md) | Connections, framing, events, and negotiation |
| S06 | [`docs/machines.md`](https://github.com/herdrdev/herdr-core/blob/master/docs/machines.md) | SSH and remote machines |
| S07 | [`docs/security.md`](https://github.com/herdrdev/herdr-core/blob/master/docs/security.md) | Trust boundaries, sessions, and test isolation |
| S08 | [`crates/herdr-core/tests/m0.rs`](https://github.com/herdrdev/herdr-core/blob/master/crates/herdr-core/tests/m0.rs) | Official tests for basic communication, schema, and connection |
| S09 | [Herdr-core test directory](https://github.com/herdrdev/herdr-core/tree/master/crates/herdr-core/tests) | Starting point for the official test inventory |
| S10 | [Herdr App repository](https://github.com/herdrdev/herdr-app) | Official client implementation |
| S11 | [Herdr App `src/hc.rs`](https://github.com/herdrdev/herdr-app/blob/master/src/hc.rs) | Client RPC, framing, routing, and tests |
| S12 | [Herdr App license](https://github.com/herdrdev/herdr-app/blob/master/LICENSE) and [Herdr-core license](https://github.com/herdrdev/herdr-core/blob/master/LICENSE) | License terms for porting and redistribution |
| S13 | [JSON-RPC 2.0](https://www.jsonrpc.org/specification) | Standard RPC envelope |
| S14 | [OpenRPC specification](https://spec.open-rpc.org/) | OpenRPC document interpretation |
| S15 | [JSON Schema](https://json-schema.org/specification) | Parameter and result validation |
| S16 | [Kotlin Multiplatform](https://kotlinlang.org/docs/multiplatform.html) | Shared code layout |
| S17 | [Kotlin coroutines](https://kotlinlang.org/docs/coroutines-guide.html) and [Kotlin serialization](https://kotlinlang.org/docs/serialization.html) | Asynchronous execution and type conversion |
| S18 | [kotlinx-io](https://github.com/Kotlin/kotlinx-io) and [mwiede/jsch](https://github.com/mwiede/jsch) | I/O and SSH dependency candidates |
| S19 | [Gradle Wrapper](https://docs.gradle.org/current/userguide/gradle_wrapper.html) and [GitHub Actions](https://docs.github.com/actions) | Reproducible builds and CI |

## Pin the upstream version

Select the initial target before other development tasks. Prefer the latest stable public Core release. If no stable release exists, name the preview release you choose. Verify that the Herdr App reference commit matches the selected Core version.

Record these values in `upstream.lock`:

- Core tag and commit SHA.
- Core binary source and SHA-256.
- Herdr App commit SHA and official OpenRPC file SHA-256.
- Verified protocol generation and capabilities.
- Retrieval dates for the official files.

Do not use a moving `master` ref in CI or code generation. Follow the [schema acquisition and comparison requirements](rpc-codegen.md).

## Track upstream changes

Use scheduled CI to detect new Core releases and relevant App changes. Compare the OpenRPC document, wire specification, related code, and official tests. Report method additions and removals, type and capability changes, and changes to frames and events.

In one update PR, update `upstream.lock`, retrieve the new schema, regenerate bindings, add or change tests before implementation, and update the compatibility table after testing. Include new official tests in the inventory. Review changes in wire behavior even when generated output is unchanged. Run every mandatory CI gate before merging, including regression tests against any older versions still supported.

## Research baseline

The original specification records that its December 10, 2026 survey consulted the Core repository, OpenRPC file, wire specification, `m0.rs`, App's `hc.rs`, and the SSH and security documents. It did not obtain the full official test directory or the JSON-RPC standard. It did not select or check out a fixed release, enumerate or run all official tests, analyze the full pinned schema, or test a real Core binary. Read S13 at the start of implementation. Consult the other general technology references as needed.
