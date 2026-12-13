# EVENT-01 evidence

Status: every finding from [review.md](review.md), [review-2.md](review-2.md), and
[review-3.md](review-3.md) is fixed and green. Three independent reviews ran against this change; the
last found no functional defect and only prose defects, which are fixed. The three runs below are the
evidence for the final head.

Scope: every public event in the pinned Herdr-core contract, through the Kotlin SDK: a typed
`events.subscribe`, the initial snapshot, typed deltas for 12 terminal event types plus `doc`,
ordering, heartbeats, `missed` snapshots, unknown event types and methods kept whole, and framed
event-channel credit. EVENT-02 (subscription termination semantics, lost-event resynchronization,
plain-versus-framed compliance depth) stays out, and CHANNEL-02 still owns attach-stream credit.

Pins: Core v0.1.23 at `d21484342a1431b018f41e753b328ad049983649`; wire spec `schema/README.md`
SHA-256 `fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b`; OpenRPC
`schema/hc.openrpc.json` SHA-256 `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`.
The interop run uses the official Linux x86_64 asset that `scripts/build-03/lifecycle.py` downloads
and checksum-verifies from `releases.herdr.dev` for that pin, with `TMPDIR=/tmp` so the session
socket fits the path limit.

## Wire facts this work is built on

`wire-probe.py` drives the pinned binary with an isolated `HC_SESSION`, `HOME`, and XDG tree under
`/tmp`, a 1 s `HC_HEARTBEAT_MS`, and a document-only subscription; `wire-probe.log` records the run and
shows the started server PID exited after `server stop` (checked by `/proc`, because any CLI command
starts a core again). Observed, and matched in the pinned sources:

- `events.subscribe` in framed mode replies `{"channel":1,"seq":0,"terminals":[]}`; the channel is
  opened unpaused and starts with Core's 256 KiB credit (`crates/herdr-core/src/wire.rs`, `open`).
- Notifications on that channel are JSON-RPC without an id: `event` with `seq` plus `type`, and
  `heartbeat` with the current `seq` (5 heartbeats in 5 s; here `seq` 3 while the only delivered event
  was `doc` at `seq` 1, so a heartbeat above the last event is normal and raises the floor).
- Core writes a framed heartbeat only into an empty queue (`server.rs` `heartbeat`), but the plain
  connection's `tokio::select!` can pick a heartbeat over a queued event (`server.rs` `plain_events`).
  That asymmetry is why only a framed heartbeat raises the event floor.
- A document-only subscription hears `doc` events, carries no `terminal`, and receives no terminal
  facts: the probe started a terminal on the same core and got no `created` event.
- `doc.set` emits `{"type":"doc","data":{"name":…,"version":1}}`; the reply carries the new version.
- Frame kinds and envelope match `crates/herdr-core/src/{events,api,server}.rs`; a binary CLOSE on the
  event channel goes through `core.detach(conn, Some(channel))`, which removes that subscription
  (`events.rs` `unsubscribe`), which is why `EventSubscription.close()` sends an empty CLOSE.
- Event data shapes come from Core's emitters, not from prose: one `end` object for `lost` and
  `finished` (`runtime.rs` `record_finish`), `status` with `status`/`records`/`reported`/`status_ms`
  (`viewers.rs` `status_changed`), `turn` with `turn` and a nullable `state`, and `foreground` data
  that is the whole process or JSON null (`foreground.rs`).

## Red and Green

| Finding | Red | Green |
| --- | --- | --- |
| Known events accept quoted booleans, absent required fields, missing end facts | `event-decoder-red.log` (11 of 29 failed against the untouched decoder), `event-decoder-red-final.log` (4 of 29 with the new tests) | `event-decoder-green.xml` (29, 0 failures) |
| Unknown methods reject absent/array params | `unknown-params-red.log` (`SessionException: future params is not an object`) | `event-decoder-green.xml` |
| Unknown method `seq` advances the event floor and discards events | `unknown-floor-red.log` (`TimeoutCancellationException`: the following event never arrived) | `unknown-floor-green.log` |
| Framed reply with no channel accepted | `framed-channel-red.log` (`Expected SessionException … completed successfully`) | `subscription-green.log` |
| Plain `channel:null` and absent channel | covered, passing before and after: the plain path already returned | `event-subscription-green.xml` (16, 0 failures) |
| Multi-byte credit past the 256 KiB window | covered, passing before and after: credit already used the frame's byte count | `event-subscription-green.xml` |

- `compile-red.log` — the first Red is the missing API: `EventNotificationDecoder`, the typed event
  variants, and `Events` do not exist, so the new tests do not compile.
- `ordering-red.log` — the behavioral Red for the floor. With the sequence floor removed from
  `EventSubscription.accept`, the three ordering tests fail; the other subscription tests still pass.
- `plain-heartbeat-red.log`, `plain-heartbeat-green.log` — the review's first finding: a plain
  heartbeat no longer advances the floor, so it cannot discard an already queued event.
- `event-unit-green.log` — `EventNotificationDecoderTest` (30) and `EventSubscriptionTest` (17) pass.
- `events-core-interop.log`, `events-core-interop.xml` — `EventsCoreInteropTest`, 3 tests, 0 skipped,
  0 failures against the pinned official Core through `scripts/build-03/lifecycle.py` with
  `TMPDIR=/tmp`. The runner printed the observed `server.status` PID and reported that it exited after
  `server stop`.
- `final-check-full.log` — `./gradlew check --rerun-tasks` under `nix develop` (JDK 17 toolchain),
  including `rpcCodegenTest`, `verifyRpcContracts`, `detekt`, and `ktlintCheck`: 211 jvm tests, 0
  failures, 0 errors, 27 skipped.
- `lint-15.log` — `ktlintCheck detekt` green after the last source edits.
- `final-check-full.log` and `events-core-interop.log` are the last runs, taken after the comment pass
  deleted restating comments only.
- `review.md` — the first independent review; `review-2.md` records the second, which closed findings
  1 to 4 and raised D1 to D4; `review-3.md` records the third, which closed D1 to D4 and raised the
  two prose defects D5 and D6.

## The change

- `scripts/rpc_codegen.py`: `events.subscribe` moves from unbound to bound, so the generator renders
  `EventsSubscribeRpc.subscribe(session, childrenOf, docs, labels, terminal): SubscribeResult` from
  the pinned schema. Three generated decoders (`decodeTerminal`, `decodeForeground`, `decodeStatus`)
  become `internal`, so an event's nested shapes come from the same schema-derived code as an RPC
  result instead of a second copy. `TemplatesRpc.kt` is regenerated; `codegen/rpc-contracts.json` is
  unchanged because the manifest does not depend on the bound list.
- `dev.herdr.sdk.events.EventNotifications`: the public sealed `EventNotification` (with the whole wire
  `params` kept on every variant as `JsonElement?`, re-narrowed to `JsonObject` for terminal events),
  `TerminalEventNotification`, one data class per pinned type (`CreatedEvent`, `LostEvent`,
  `RestartedEvent`, `KeepEvent`, `FinishedEvent`, `RemovedEvent`, `StatusEvent`, `TurnEvent`,
  `TitleEvent`, `LabelsEvent`, `SizeEvent`, `ForegroundEvent`, `DocEvent`), `UnknownEvent`,
  `HeartbeatNotification`, `MissedNotification`, `UnknownNotification`, and `EventSnapshot`. Typed
  fields reuse the generated `Terminal`, `Foreground`, and `Status` models. A terminal on an added
  machine is named by its address from here (`rohan/t7`): Core sets no separate machine field on a
  terminal event at the pin (`events.rs` `deliver` builds `{type, terminal, data}`; only `doc_event`
  adds `machine`), so the field exists on `DocEvent` and `UnknownEvent` only.
- `EventNotificationDecoder` decodes strictly at the wire boundary. The envelope must be JSON-RPC 2.0
  with a string `method` and no `id`, `result`, or `error`. A modelled field of the wrong type, a
  missing required one, or a quoted boolean throws `SessionException` instead of becoming a quiet
  null. `lost` and `finished` require all four end facts, with `finished_ms` non-null only on
  `finished`; `status` requires `status`, `records`, and `reported` and keeps `status_ms` optional so
  an older peer's omission and an explicit null stay distinguishable; `turn.state` is required and
  nullable; `foreground` data is the process object or explicit null; `removed` data is an object.
  A type or method this SDK does not name becomes `UnknownEvent`/`UnknownNotification` with `data`,
  `params`, `machine`, and `terminal` preserved. Omitted and array params are kept as they are, and an
  unreadable `seq` on an unknown method reads as null rather than failing the session.
- `dev.herdr.sdk.events.EventSubscription` and `Events.subscribe`: the typed call, then an ordered
  receiver over the framed channel (or, in plain mode, over the session's notification queue). It
  drops an event whose sequence is not above the applied snapshot or notification, raises the floor on
  a framed heartbeat but not a plain one or an unknown method, and replaces the snapshot and floor on
  `missed`. In framed mode it sends a CREDIT frame for every channel frame it reads, counting the
  frame's bytes, so a subscription is not limited to Core's starting 256 KiB. `close()` sends an empty
  CLOSE and waits for Core's answer.
- `HerdrSession`: the channel table becomes `Map<String, ChannelPolicy>` with `terminal.attach`
  `REQUIRED` and `events.subscribe` `WHEN_PRESENT` (a plain-mode reply has `"channel": null` or none,
  a framed reply must name one), and `creditChannel` owns the CREDIT frame layout. The
  `events.subscribe` refusal is gone.
- Surface checks: `RpcSurfaceCheck.REFUSED_METHODS` is empty, the channel-routing test compares the
  stream table's keys, and the unbound branch is exercised by handing the checker a synthetic
  `Refused` declaration for `events.subscribe`. `HerdrSessionTest` and `RemainingBindingsRpcTest` drop
  the removed refusal. `README.md` documents the bound surface and the events API.

Exact variant coverage, one test per pinned type in `EventNotificationDecoderTest`:

| Type | Typed data asserted |
| --- | --- |
| `created`, `restarted` | the whole `Terminal` record |
| `lost`, `finished` | all four end facts, including which one may be non-null |
| `removed` | address and the empty data object |
| `keep` | `keep` true and false |
| `status` | root `Status`, `records`, `reported`, `status_ms`, and the null-versus-absent case |
| `turn` | `turn` and a nullable `state` |
| `title` | `title` |
| `labels` | `labels`, plus the whole `record` when it newly matches |
| `size` | `cols`, `rows` |
| `foreground` | the whole `Foreground` and the explicit null |
| `doc` | `name`, `version`, optional `machine` |
| unknown type | `type`, `data`, `params`, `machine`, `terminal` |
| unknown method | absent and array params, an opaque `seq` read as null; explicit `params: null` is rejected |

## Limits recorded, not claimed

- EVENT-02 owns what a caller sees when Core ends the subscription channel, lost-event
  resynchronization beyond applying a `missed` snapshot, and plain-versus-framed compliance depth. The
  SDK drops stale sequences and exposes `missed`, but it does not refetch documents or resubscribe.
  `close()` is unit-tested for its frame and Core's answer; its termination semantics against a live
  Core are not in this item.
- Credit is granted only for the framed event channel this item owns. Attach-stream credit, the 4 MiB
  repaint threshold, and slow-consumer load tests stay CHANNEL-02.
- Unknown events are preserved by type and method. A *known* type whose data breaks the pinned shape
  fails the session instead, which is deliberate strictness, not forward compatibility.
- The heartbeat interop test waits the default 15 s interval once (bounded at 25 s); the honoured
  short interval is shown by the wire probe with `HC_HEARTBEAT_MS`, not by the SDK test.
- `./gradlew check` skips the pinned-Core cases, so CI alone does not repeat the interop proof. The
  isolated runner (`scripts/build-03/lifecycle.py`) is the only place those tests run.
- Open, found by the comment pass: with `UNBOUND_METHODS` now empty, the generator's unbound branch
  and the tests that loop over that table assert nothing. Deleting the table and its tests belongs to
  the typed-RPC checklist (task/03), so it is recorded here rather than widened into this change.
- Stale notes in `docs/progress/03-typed-rpc.md` ("34 of 36 methods have a typed declaration",
  "`events.subscribe` … no typed call") and `docs/progress/04-channels.md` ("`events.subscribe` stays
  refused until EVENT-01") are superseded by this item. Those checklists belong to other tasks and are
  not edited here.
