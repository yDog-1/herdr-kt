# Pinned wire contract inventory

This inventory is intentionally separate from `official-tests.tsv` and OpenRPC methods. It is derived from Core `schema/README.md` at `d21484342a1431b018f41e753b328ad049983649` (SHA-256 `fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b`), `schema/hc.openrpc.json` at the same commit (SHA-256 `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`), server and App sources at the pinned revisions in `upstream.lock`. The CLOSE detach response is also described in Core `crates/herdr-core/src/server.rs` at the same commit. SDK compliance with this behavior remains unverified.

## Machine evidence gate

Run `python3 scripts/conformance/wire_report.py --results <combined-xml-directory>` after the JVM and pinned tests. Exit 0 means all declared obligations passed and all inventory completeness flags are true; exit 1 means incomplete evidence; exit 2 means invalid input. The JSON identifies missing, skipped, failed, partial and unmapped evidence. The manifest is a deliberately incomplete, manually audited subset, not a derived inventory. Its overall and four category completeness flags block release until an independent inventory audit establishes the complete obligations and SDK-facing evidence. The three original Core probes remain partial because they do not exercise the SDK. The source is S05 at the commit and SHA-256 recorded in the manifest. The audited test source is `src/jvmTest/kotlin/jp/ydog/herdr/kt/conformance/PinnedCoreAttachContractTest.kt` at baseline `48a5296824407de1f88f58bf89c9ce88d2d3241d`, SHA-256 `d279f2d98262c82f938f4852cc9ab05b2d4df59b4228bc02e85d184fbebbcba5`.

JUnit XML does not authenticate the test binary, source revision, or Core pin. CI must produce the results in a clean checkout using the pinned fixture; this report alone cannot establish provenance. A diagnostic run against prior `jvmCoreTest` XML from the exact baseline returned exit 1: the three registered probes passed as partial, with the inventory and all four categories incomplete. The parser rejects duplicate test identities and inconsistent suite counts, rather than merging conflicting runs.

## Assertion audit at 638af91

Core `schema/README.md` and App `src/hc.rs` were checked in local pinned source checkouts. Their commits are `d21484342a1431b018f41e753b328ad049983649` and `4e6c8b3b3a146925aeae9069d4c06d328c2c44a1`. Their SHA-256 values match `upstream.lock`. Core's wire specification requires both automatic-input confirmations, fallback to DATA, unchanged bytes, and ordered stream traffic. App's `src/hc.rs` is a client reference, not an override of S05.

The manifest maps narrow SDK assertions separately. `TerminalAutomaticInputTest` checks both confirmations, absent and false attach confirmation, fallback bytes, duplicate bytes, and closed streams. `WireAutomaticOrderingProofTest` checks sequential human and automatic input, including NUL and non-ASCII bytes, on confirmed and fallback paths. These use a recording transport and do not prove Core receives kind 6. `ChannelCoreInteropTest` exercises SDK attach, first paint, detach, and killed close against pinned Core. The manifest also names SDK event and observer-resize tests, but they require the isolated lifecycle runner and remain unverified when their XML says skipped. Event delivery does not prove every field or application state transition.

The gate accepts one XML directory. Combine fresh `jvmTest` and `jvmCoreTest` XML there without duplicate test identities. JVM test names include the `[jvm]` suffix. Do not replace missing, skipped, or partial rows with passing claims. All category and inventory completeness flags remain false. Explicit unmapped rows name outstanding areas and are not a complete enumeration. The frame and lifecycle descriptions below distinguish direct Core probes from SDK tests; the former alone do not prove SDK conformance.

## Frames

Header for all frames: channel `u32 LE`, kind `u8`, payload length `u32 LE`; payload max 16 MiB.

| Kind | Name | Direction | Payload / client behavior | Verification mapping |
|---:|---|---|---|---|
| 0 | DATA | Bidirectional | Channel 0 JSON-RPC; other channels opaque stream bytes. Client sends input and receives output. | Channel-0 request and reply frames verified against pinned Core (`PinnedCoreSessionContractTest.pipelinedRequestIdsKeepTheirOwnReplies`); event channel DATA verified (`::framedSubscriberGetsEventsOnItsOwnChannel`); attach stream DATA verified: first paint before any client input, typed bytes reach the program, output returns on the same channel (`PinnedCoreAttachContractTest.attachStreamsFirstPaintThenLiveBytesAndTyping`). Codec vectors pending. |
| 1 | CREDIT | Bidirectional | `u32 LE` bytes consumed. Client grants credit after consuming output; tracks received credit as needed. | Verified against pinned Core: an unacknowledged stream stops at the 256 KiB starting window while channel 0 keeps answering, and one credit resumes delivery under 6 MiB, not the whole 8 MB backlog (`PinnedCoreAttachContractTest.stalledViewerStaysWithinItsCreditWindow`). The 4 MiB pending bound and per-byte accounting stay pending. |
| 2 | CLOSE | Bidirectional | Client closes with empty payload. Core answers a detach with empty CLOSE; for terminal termination, Core sends a JSON reason. | Verified against pinned Core: a viewer CLOSE detaches and is answered with an empty CLOSE (`PinnedCoreAttachContractTest.detachAnswersWithAnEmptyClose`); a program that exits sends a JSON reason with `exit_code`, `signal`, and `finished_ms` (`::viewerLearnsWhenTheProgramEnds`); a kill sends `killed` with `signal: 1` and `exit_code: null` (`::killedProgramClosesWithItsSignal`); a `server stop` sends `server_stop` with `exit_code: null` (`::serverStopClosesViewersWithServerStop`), and the next connection's core keeps that finished record with `reason: server_stop` and `exit_code: null` while the next run gets `t3` (`PinnedCoreSessionContractTest.finishedTerminalsAndIdsSurviveServerStop`). The fixture resets SIGHUP to its default in every core it spawns (in `PinnedCoreFixture.connect()`), because a JVM launcher can inherit `SIG_IGN` and Core would then escalate to TERM and report `signal: 15`. Reasons `host_shutdown`, `signaled`, and `holder_lost` stay pending. |
| 3 | RESIZE | Viewer→core and core→observer | `u16 LE cols`, `u16 LE rows`; observers apply before subsequent DATA when negotiated. | Verified against pinned Core: a viewer RESIZE changes the terminal size, and an opted-in observer receives RESIZE before the repaint DATA for both an active attach and a viewer resize (`PinnedCoreAttachContractTest.activeViewerTakesSizeAndObserverSeesTheResize`); typing on a stream is what makes that viewer lead the size (`::focusAndTypingDecideWhichViewerLeads`). Pending: an observer that did not opt in. |
| 4 | FOCUS | Viewer→core | One byte: 1 gained, 0 lost focus. | Verified against pinned Core: a viewer that lost size leadership sends one byte 1 and the terminal size returns to that viewer, while byte 0 is not sent by any test (`PinnedCoreAttachContractTest.focusAndTypingDecideWhichViewerLeads`). SDK frame mapping pending. |
| 5 | FACTS | Viewer→core | JSON `Display` facts. | Verified against pinned Core: `bg`, `fg`, and `cell` facts from a stream that lost leadership never change the size or state, while FOCUS 1 on that same stream does; the same FACTS bytes never reach a `cat` program as input, while the same bytes over DATA do, so the payload is not forwarded as stream input (`PinnedCoreAttachContractTest.displayFactsNeverTakeSizeLeadership`). Whether Core stores those bytes as display state, and what they do to program query answers and DEC 2031 notifications, stays pending. |
| 6 | AUTOMATIC_INPUT | Viewer→core | Terminal-generated response bytes, not human input; requires both hello and attach capability confirmation. Fallback to DATA if absent/false. | Attach confirms it per path: a framed attach replies `automatic_input: true` (`PinnedCoreAttachContractTest.attachStreamsFirstPaintThenLiveBytesAndTyping`). Recording-transport tests cover SDK kind 6 and fallback. Pinned Core receipt of kind 6 stays pending. |

## Events

Every notification is JSON-RPC without an ID. Sequence increments once per event. `heartbeat` carries current sequence; `missed` carries fresh snapshot and sequence. Take a new snapshot after reconnect; sequence restarts with the Core process.

Verified against pinned Core: the subscription snapshot shape, notification-without-ID, strictly rising `seq`, and `heartbeat` sequence at or above the last delivered event sequence, with the configured interval honored (`PinnedCoreSessionContractTest.eventsArriveInOrderAfterTheSnapshot` and `::heartbeatCarriesTheCurrentSequence`). `missed` recovery is verified on the plain path: a subscriber that reads nothing while 6000 status reports arrive gets `missed` and a fresh snapshot once its plain queue fills, with a snapshot naming the terminal in its final `done` state, a sequence above Core's internal 1024-event queue bound at this pin and at or above every event already sent, and a following heartbeat that carries that sequence (`PinnedCoreEventsContractTest.slowSubscriberGetsMissedAndAFreshSnapshot`). The framed `missed` path stays pending.

| Type | Data | Client state transition | Verification mapping |
|---|---|---|---|
| `created` | full Terminal | Add record | Core wire verified: delivery shape and order; record `address` and `state` checked, remaining Terminal fields pending (`eventsArriveInOrderAfterTheSnapshot`). |
| `lost` | reason, exit_code, signal, finished_ms | Keep live record, clear pid and foreground | Pending |
| `restarted` | full Terminal | Replace record; reattach | Pending |
| `keep` | keep | Replace keep flag | Pending |
| `finished` | reason, exit_code, signal, finished_ms | Mark finished; clear foreground | Core wire verified: delivery with reason `killed`; `exit_code`, `signal`, and `finished_ms` still pending (`eventsArriveInOrderAfterTheSnapshot`). |
| `removed` | `{}` | Remove record | Core wire verified: delivery and order; SDK record removal pending (`eventsArriveInOrderAfterTheSnapshot`). |
| `status` | status, records, reported, status_ms | Replace provided status fields; preserve timestamp for older peers omitting it | Pending |
| `turn` | turn, state | Replace turn data | Pending |
| `title` | title | Replace title | Pending |
| `labels` | labels and optional full record | Replace labels; add newly matching record or remove nonmatching filtered record | Core wire verified: delivery and order; filtered add/remove rules pending (`eventsArriveInOrderAfterTheSnapshot`). |
| `size` | cols, rows | Replace dimensions | Pending |
| `foreground` | process identity and cwd, or null | Replace foreground process | Pending |
| `doc` | name, version; optional machine | Invalidate/refetch document; no value in event | Pending |

Unknown event behavior must be determined from pinned server and client implementation before SDK implementation; do not silently claim support.

## Capabilities and negotiation

| Flag | Advertised / confirmed at | Client rule | Verification mapping |
|---|---|---|---|
| `automatic_input` | `hello.features` and per-attach `automatic_input` | Send kind 6 only if both are true; otherwise send DATA. | A framed attach replies `automatic_input: true` (`PinnedCoreAttachContractTest.attachStreamsFirstPaintThenLiveBytesAndTyping`). Recording-transport tests cover SDK kind 6 and fallback. Pinned Core receipt of kind 6 stays pending. |
| `resize_notifications` | hello request/reply and per-attach confirmation | For confirmed observer, apply server RESIZE before following paint DATA; otherwise rely on size events. | Partial: an observer attach with the flag replies `true` and receives RESIZE before the repaint; an active attach replies `false` (`PinnedCoreAttachContractTest.observerKeepsTheSizeTheTerminalStartedWith`, `::activeViewerTakesSizeAndObserverSeesTheResize`). |

The pinned Core advertises both hello features as established by `.audit/upstream-01/hello-plain.jsonl` and
`hello-framed.jsonl`. Per-attach confirmation and the observer RESIZE order are now verified at the wire
level for the two tests above. Recording-transport tests now check SDK framing and fallback. Pinned Core receipt of kind 6 remains unverified in this inventory run.

## Stream lifecycle and state transitions

| State / transition | Contract | Verification mapping |
|---|---|---|
| Plain → framed | Start newline-delimited JSON-RPC. Switch only after successful `hello` with `framed:true`; reply precedes frames. | Verified against pinned Core (`framedHelloSwitchesChannelZeroToDataFrames`, `connectKeepsTheProtocolOverStdio`); SDK session mapping pending. |
| Attach pending → active | `terminal.attach` returns channel; reply precedes stream frames, including first paint/data. | Verified against pinned Core: the reply carries the channel and terminal record, then the stream sends RESIZE (observer) and the grid paint (`PinnedCoreAttachContractTest.attachStreamsFirstPaintThenLiveBytesAndTyping`, `::observerKeepsTheSizeTheTerminalStartedWith`). SDK mapping pending. |
| Attach request `history` | Scrollback lines to show above the screen in the first paint; main screen only. | Verified against pinned Core: `history: N` prepends exactly the N scrollback lines below the no-history paint and no other line, and `history: 300` reaches line 1 (`PinnedCoreAttachContractTest.historyPrependsScrollbackToTheFirstPaint`). Alternate-screen history and the reconnect paint stay pending. |
| Attach request `resumed` | A viewer rejoining after `restarted`: no size or input leadership. | Verified against pinned Core: a `resumed` attach still receives a first paint and never takes size leadership, while a later attach without `resumed` does take it (`PinnedCoreAttachContractTest.resumedViewerRejoinsWithoutSizeLeadership`). Input leadership by a resumed viewer stays pending. |
| Active → output consumption | Core starts with 256 KiB credit. Client consumes output and sends CREDIT for consumed bytes. | Partial: the starting window holds and a credit resumes delivery (`PinnedCoreAttachContractTest.stalledViewerStaysWithinItsCreditWindow`); per-byte accounting over many frames pending. |
| Slow consumer | More than 4 MiB behind receives fresh repaint; channel 0 and unrelated streams remain unblocked. | Partial: channel 0 stays responsive under a stalled stream and resume delivers under 6 MiB, not the 8 MB backlog (`PinnedCoreAttachContractTest.stalledViewerStaysWithinItsCreditWindow`). The 4 MiB bound, unrelated streams, and coalescing pending. |
| Active → detached | Viewer sends CLOSE; core answers empty CLOSE. | Verified against pinned Core (`PinnedCoreAttachContractTest.detachAnswersWithAnEmptyClose`); SDK mapping pending. |
| Active → terminal ended | Core sends CLOSE JSON reason (`exited`, `killed`, `server_stop`, etc.). | Verified for `exited` with `exit_code`, `signal`, and `finished_ms` (`PinnedCoreAttachContractTest.viewerLearnsWhenTheProgramEnds`); the other reasons pending. |
| Capable path → capability lost | Close stream after reconnect; reattach and negotiate fallback. | Pending |
| Observer resize | With confirmed opt-in, RESIZE precedes authoritative repaint; pending output superseded and intermediate grids coalesced. | Partial: RESIZE precedes the repaint for an active attach and a viewer resize (`PinnedCoreAttachContractTest.activeViewerTakesSizeAndObserverSeesTheResize`). Superseding and coalescing pending. |
| Events connected → gap | `missed` replaces terminal snapshot; ignore stale/equal sequence events and refetch documents as applicable. | Partial: heartbeat sequence and strictly rising event sequence verified; `missed` recovery pending. |
| Disconnect → reconnect | New session, fresh channel/capabilities/credits; snapshot required; do not replay state blindly. | Pending |
