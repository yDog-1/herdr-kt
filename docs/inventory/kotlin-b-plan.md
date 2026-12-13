# Kotlin tests for class B official cases

This plan turns the 438 class B rows in [`official-tests.tsv`](official-tests.tsv) into named Kotlin
tests that run against the pinned Core. It is a plan, not a progress claim. A B row closes only when
its Kotlin test ID and a passing result against the pinned binary are recorded in the manifest.

Counts come from the manifest. Run `awk -F'\t' '$6=="B"||$6=="B-ignored"' docs/inventory/official-tests.tsv | wc -l`
instead of trusting a number written here.

## What a B row needs

The [test policy](../spec/testing.md#official-test-inventory) and [issue #3](https://github.com/yDog-1/herdr-kt/issues/3)
set the bar.

1. A Kotlin test that asserts the row's SDK-relevant assertions through a public SDK API or, for wire
   behavior, through the SDK session.
2. A pass against the pinned Core `d21484342a1431b018f41e753b328ad049983649` in an isolated session,
   with the command and the raw reply kept as evidence.
3. The manifest row's `kotlin_test_id` and `upstream_result` updated together.

Core-only, CLI, installer, and OS assertions stay `C-reviewed`. Do not port them.

## Test layers

| Layer | What it proves | Runs against |
| --- | --- | --- |
| Contract | Parameter and result serialization against the pinned schema, including error kinds | Recording transport and schema fixtures |
| Session | Request IDs, results, errors, notifications, framing, cancellation, limits | Fake peer and real Core |
| Real-Core behavior | The row's result, side effect, or stream on the pinned binary | Isolated real Core |
| Stream and event | Attach, events, capabilities, ordering, byte preservation | Isolated real Core |
| Transport | Local process and SSH through `hc connect` | Isolated real Core and a dedicated SSH server |

A B row lands in the cheapest layer that can assert its public result. Rows about an RPC result need
the real-Core layer. Rows about a frame or event need the stream layer.

## Test ID scheme

Use `sdk:<source set>#<ClassName>.<methodName>`, for example
`sdk:jvmTest#PinnedCoreWireContractTest.discoverMatchesTheCommittedSchema`.

- One class per public surface, such as `SessionPlainModeTest`, `TerminalRunTest`, `TerminalAttachTest`,
  `EventsTest`, `FileTransferTest`, `MachineTest`.
- One test method per B row or per group of rows that assert the same behavior. A grouped ID lists the
  rows it covers in a comment next to the test.
- The ID must resolve to a real test method. A release check fails on an ID with no method or a method
  with no ID.

## Prerequisites

| Prerequisite | State | Owner |
| --- | --- | --- |
| JSONL and binary codecs | `task/01-codecs` | codecs checklist |
| Byte stream and local process transport | `task/01-local-transport` | local transport checklist |
| Session, handshake, framing | `task/02-session` | session checklist |
| Typed RPC bindings | `task/03-typed-rpc` | typed RPC checklist |
| Isolated Core lifecycle runner | `task/00-build` BUILD-03 | build checklist |
| Pinned official binary | `upstream.lock` binary section, `hc 0.1.23` | upstream checklist |

This worktree (`task/00-inventory`) owns the manifest, the classification, and the shared real-Core
fixture. It does not own the SDK modules. Do not reimplement them here.

## Order of work

Each unit ends in a runnable check before the next starts.

1. **Fixture.** A JVM test fixture that starts the pinned binary in an isolated `HC_SESSION` and XDG
   tree, speaks JSON lines, enforces a deadline, and stops the daemon. This unit is started now.
2. **Wire contract.** Hello, discovery, the committed schema, unknown method, invalid params, and a
   malformed line. These cover the `tests/m0.rs` plain-mode and schema rows.
3. **Session.** Request ID matching, errors, notifications, and the framed switch. Covers
   `hello_switches_to_framed_mode`, `connect_carries_the_protocol_over_stdio`, and the `m1` to `m7`
   protocol rows.
4. **Typed RPC contract.** One contract test per method from the pinned schema, with independent
   fixtures. Covers parameter and result rows for every method in the pinned schema.
5. **Terminal RPCs.** `terminal.run`, `get`, `read`, `send`, `keys`, `wait`, `kill`, `keep`, `attach`,
   and `put`. Covers most of `keep`, `run`, `exec`, `stitch`, `windows`, and `m2` to `m7`.
6. **Files, machines, remote.** `file.read`, `file.write`, `file.edit`, `machine.*`, and the remote
   rows in `tests/remote.rs` and `tests/machines.rs`.
7. **Events and capabilities.** Subscription snapshots, sequencing, missed-event recovery, and the
   `automatic_input` and `resize_notifications` features.
8. **SSH and Android.** Only after the JVM layers pass.

The first two units need no typed binding. Unit 3 needs the session module. Units 4 to 7 need the
typed bindings. Start each unit when its prerequisite branch lands, not before.

## First unit: isolated pinned-Core fixture

Files:

- `src/jvmTest/kotlin/dev/herdr/sdk/conformance/PinnedCoreFixture.kt`
- `src/jvmTest/kotlin/dev/herdr/sdk/conformance/PinnedCoreWireContractTest.kt`

The fixture takes the binary path from `HERDR_CORE_BIN`. It creates a private temporary root with a
unique `HC_SESSION`, isolated `HOME`, `XDG_RUNTIME_DIR`, `XDG_STATE_HOME`, and `XDG_CONFIG_HOME`, and
a sanitized environment with `HC_TERMINAL_ID`, `HC_SOCKET`, and `SSH_*` removed. It starts
`herdr-core connect`, writes one JSON line, reads one line with a deadline, and on close runs
`herdr-core server stop` with the same session and verifies the daemon pid is gone.

The first test asserts, against the pinned binary:

- `hello` reports version `0.1.23`, generation `1`, and `framed` false.
- `rpc.discover` returns the committed `schema/hc.openrpc.json` document exactly.
- The `hello` method list equals the discovery method list.
- An unknown method returns code `-32601` with kind `unknown_method`.
- Invalid `hello` params return code `-32602` with kind `invalid_params`.
- A malformed line returns code `-32700`.

These assertions are the public-contract part of `tests/m0.rs::plain_mode_speaks_json_rpc_lines` and
`tests/m0.rs::the_schema_is_openrpc_and_the_committed_file_matches_the_code`. They do not close those
B rows. The rows close when the same assertions run through the SDK session, which needs
`task/02-session`.

## Gate and reporting

- The conformance report maps every B row to its Kotlin test ID and result. It fails on a missing ID,
  a failed test, or an unrun test.
- `HERDR_CORE_BIN` missing is a failed required check in CI, not a skip.
- Keep the raw `hello` and `rpc.discover` replies and the `server stop` result with the run.

## Blockers

- The SDK modules live on unmerged branches. Until they land in `main`, the real-Core layer can use
  only the wire fixture, and no B row can close.
- The build-03 lifecycle runner lives on `task/00-build`. When it merges, the Kotlin fixture should
  reuse its isolation and cleanup rules instead of keeping a second copy.
