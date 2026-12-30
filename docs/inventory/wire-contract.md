# Pinned wire contract inventory

This inventory is intentionally separate from `official-tests.tsv` and OpenRPC methods. It is derived from Core `schema/README.md` at `d21484342a1431b018f41e753b328ad049983649` (SHA-256 `fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b`), `schema/hc.openrpc.json` at the same commit (SHA-256 `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`), server and App sources at the pinned revisions in `upstream.lock`. The CLOSE detach response is also described in Core `crates/herdr-core/src/server.rs` at the same commit. The typed SDK evidence below covers the detach response, normal exit, `killed`, `server_stop`, and `signaled`, not the full CLOSE lifecycle.

## Frames

Header for all frames: channel `u32 LE`, kind `u8`, payload length `u32 LE`; payload max 16 MiB.

| Kind | Name | Direction | Payload / client behavior | Verification mapping |
|---:|---|---|---|---|
| 0 | DATA | Bidirectional | Channel 0 JSON-RPC; other channels opaque stream bytes. Client sends input and receives output. | Channel-0 request and reply frames verified against pinned Core (`PinnedCoreSessionContractTest.pipelinedRequestIdsKeepTheirOwnReplies`); event channel DATA verified (`::framedSubscriberGetsEventsOnItsOwnChannel`); attach stream DATA verified: first paint before any client input, typed bytes reach the program, output returns on the same channel (`PinnedCoreAttachContractTest.attachStreamsFirstPaintThenLiveBytesAndTyping`). Codec vectors pending. |
| 1 | CREDIT | Bidirectional | `u32 LE` bytes consumed. Client grants credit after consuming output; tracks received credit as needed. | Verified against pinned Core: an unacknowledged stream stops at the 256 KiB starting window while channel 0 keeps answering, and one credit resumes delivery under 6 MiB, not the whole 8 MB backlog (`PinnedCoreAttachContractTest.stalledViewerStaysWithinItsCreditWindow`). On a negotiated framed SDK session, consumed DATA bytes produce equal CREDIT on that stream, allowing delivery beyond the starting window while a second, unconsumed stream remains at its window (`PinnedCoreCreditAccountingProofTest.consumedBytesCreditOnlyTheirChannelAndUnblockCore`). See the slow-consumer transition below for the separate 4 MiB pending limit. |
| 2 | CLOSE | Bidirectional | Client closes with empty payload. Core answers a detach with empty CLOSE; for terminal termination, Core sends a JSON reason. | Verified against pinned Core: a viewer CLOSE detaches and is answered with an empty CLOSE (`PinnedCoreAttachContractTest.detachAnswersWithAnEmptyClose`); a program that exits sends a JSON reason with `exit_code`, `signal`, and `finished_ms` (`::viewerLearnsWhenTheProgramEnds`); a kill sends `killed` with `signal: 1` and `exit_code: null` (`::killedProgramClosesWithItsSignal`); a `server stop` sends `server_stop` with `exit_code: null` (`::serverStopClosesViewersWithServerStop`), and the next connection's core keeps that finished record with `reason: server_stop` and `exit_code: null` while the next run gets `t3` (`PinnedCoreSessionContractTest.finishedTerminalsAndIdsSurviveServerStop`). The fixture resets SIGHUP to its default in every core it spawns (in `PinnedCoreFixture.connect()`), because a JVM launcher can inherit `SIG_IGN` and Core would then escalate to TERM and report `signal: 15`. The dedicated raw-frame tests listed here do not cover `host_shutdown`, `signaled`, or `holder_lost`; see the typed `signaled` witness below. |
| 3 | RESIZE | Viewer→core and core→observer | `u16 LE cols`, `u16 LE rows`; observers apply before subsequent DATA when negotiated. | Verified against pinned Core: a viewer RESIZE changes the terminal size, and an opted-in observer receives RESIZE before the repaint DATA for both an active attach and a viewer resize (`PinnedCoreAttachContractTest.activeViewerTakesSizeAndObserverSeesTheResize`); typing on a stream is what makes that viewer lead the size (`::focusAndTypingDecideWhichViewerLeads`). Pending: an observer that did not opt in. |
| 4 | FOCUS | Viewer→core | One byte: 1 gained, 0 lost focus. | `PinnedCoreFocusInteropTest.twoViewersReportFocusLossAndReacquireSizeIndependently` checks the exact channel, kind, length, and bytes 0 and 1 written by the SDK on two framed connections to pinned Core. See [typed focus transitions](#typed-focus-transitions). |
| 5 | FACTS | Viewer→core | JSON `Display` facts. | Verified against pinned Core: `bg`, `fg`, and `cell` facts from a stream that lost leadership never change the size or state, while FOCUS 1 on that same stream does; the same FACTS bytes never reach a `cat` program as input, while the same bytes over DATA do, so the payload is not forwarded as stream input (`PinnedCoreAttachContractTest.displayFactsNeverTakeSizeLeadership`). Whether Core stores those bytes as display state, and what they do to program query answers and DEC 2031 notifications, stays pending. |
| 6 | AUTOMATIC_INPUT | Viewer→core | Terminal-generated response bytes, not human input; requires both hello and attach capability confirmation. Fallback to DATA if absent/false. | A typed SDK attach confirms the feature and delivers exact automatic-input bytes to a raw child on pinned Core (`AutomaticInputCoreInteropTest.confirmedAutomaticInputReachesRawTerminalUnchanged`). `TerminalAutomaticInputTest` separately checks kind 6 and DATA fallback using a scripted transport. [Fallback evidence](../conformance/automatic-input-fallback.md) checks one DATA delivery to the pinned Core PTY with a masked hello; it does not establish native downgrade or multi-viewer duplicate behavior. |

## Events

Every notification is JSON-RPC without an ID. Sequence increments once per event. `heartbeat` carries current sequence; `missed` carries fresh snapshot and sequence. Take a new snapshot after reconnect; sequence restarts with the Core process.

Verified against pinned Core: the subscription snapshot shape, notification-without-ID, strictly rising `seq`, and `heartbeat` sequence at or above the last delivered event sequence, with the configured interval honored (`PinnedCoreSessionContractTest.eventsArriveInOrderAfterTheSnapshot` and `::heartbeatCarriesTheCurrentSequence`). `PinnedCoreEventsContractTest.slowSubscriberGetsMissedAndAFreshSnapshot` verifies plain recovery after a flood of 6000 status reports. The first `missed` sequence must be above Core's 1024-event queue bound, and each recovery snapshot must cover preceding events. The terminal can reach `done` in a status event that follows an earlier recovery snapshot or in a recovery snapshot itself. The next heartbeat must carry a sequence at or above the one that showed `done`. The framed `missed` path stays pending.

| Type | Data | Client state transition | Verification mapping |
|---|---|---|---|
| `created` | full Terminal | Add record | Core wire verified: delivery shape and order; record `address` and `state` checked, remaining Terminal fields pending (`eventsArriveInOrderAfterTheSnapshot`). |
| `lost` | reason, exit_code, signal, finished_ms | Keep live record, clear pid and foreground | Partial: [local kept-shell loss](#local-kept-shell-loss-and-reattach) checks typed delivery and all four fields for SIGTERM, not the intermediate record or a client-side reducer. |
| `restarted` | full Terminal | Replace record; reattach | [Local kept-shell restart](#local-kept-shell-loss-and-reattach) decodes the replacement record at the same address and verifies a fresh attach with live I/O. |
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

The framed lifecycle and status checks use S05, [`schema/README.md`][s05-events], and the dedicated
stream case [`crates/herdr-core/tests/m3.rs::framed_subscribers_get_events_on_their_own_channel`][m3-framed]
at the same pin. The case's file SHA-256 is `688e8159969d4445b67597afe91d07d0c0c6e14eaf26b3495ef05ed69b64e1f2`.
Neither witness covers every event type or concurrent RPC schedule.

[s05-events]: https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/schema/README.md#events
[m3-framed]: https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/tests/m3.rs#L155

## Capabilities and negotiation

| Flag | Advertised / confirmed at | Client rule | Verification mapping |
|---|---|---|---|
| `automatic_input` | `hello.features` and per-attach `automatic_input` | Send kind 6 only if both are true; otherwise send DATA. | Partial: `AutomaticInputCoreInteropTest.confirmedAutomaticInputReachesRawTerminalUnchanged` checks hello advertisement, typed attach confirmation, and byte delivery to pinned Core. [Fallback evidence](../conformance/automatic-input-fallback.md) covers masked hello with a real Core PTY, and scripted hello omission and false or absent attach flags. A native downgrade remains unverified. |
| `resize_notifications` | hello request/reply and per-attach confirmation | For confirmed observer, apply server RESIZE before following paint DATA; otherwise rely on size events. | Partial: an observer attach with the flag replies `true` and receives RESIZE before the repaint; an active attach replies `false` (`PinnedCoreAttachContractTest.observerKeepsTheSizeTheTerminalStartedWith`, `::activeViewerTakesSizeAndObserverSeesTheResize`). |

The pinned Core advertises both hello features as established by `.audit/upstream-01/hello-plain.jsonl` and
`hello-framed.jsonl`. Per-attach confirmation and the observer RESIZE order are verified at the wire
level for the tests above. The pinned local Core path cannot produce a non-negotiated active attach
without a test intervention; the capability-loss transition below remains pending.

## Stream lifecycle and state transitions

| State / transition | Contract | Verification mapping |
|---|---|---|
| Plain → framed | Start newline-delimited JSON-RPC. Switch only after successful `hello` with `framed:true`; reply precedes frames. | Raw wire behavior verified against pinned Core (`framedHelloSwitchesChannelZeroToDataFrames`, `connectKeepsTheProtocolOverStdio`). The SDK connects in plain and framed modes and performs RPCs against pinned Core (`HerdrSessionCoreInteropTest.discoversThePinnedCoreOverPlainMode`, `::negotiatesAndCallsThePinnedCoreOverFramedMode`). The SDK tests do not independently inspect raw frame ordering or assert the framed hello value. See [assertion-level limits and reproduction](README.md#plain-and-framed-sessions). |
| Attach pending → active | `terminal.attach` returns channel; reply precedes stream frames, including first paint/data. | Verified against pinned Core: the reply carries the channel and terminal record, then the stream sends RESIZE (observer) and the grid paint (`PinnedCoreAttachContractTest.attachStreamsFirstPaintThenLiveBytesAndTyping`, `::observerKeepsTheSizeTheTerminalStartedWith`). On the local active path, `PinnedCoreActiveAttachFallbackTest.activeAttachFitsFirstPaintWithoutSizeControl` matches the wire reply to the typed request and checks that it precedes first-paint DATA. See [active attach without `size_control`](#active-attach-without-size_control). |
| Attach request `history` | Scrollback lines to show above the screen in the first paint; main screen only. | Verified against pinned Core: `history: N` prepends exactly the N scrollback lines below the no-history paint and no other line, and `history: 300` reaches line 1 (`PinnedCoreAttachContractTest.historyPrependsScrollbackToTheFirstPaint`). Alternate-screen history and the reconnect paint stay pending. |
| Attach request `resumed` | A viewer rejoining after a dropped connection only takes size when it becomes active. | `PinnedCoreAttachContractTest.resumedViewerRejoinsWithoutSizeLeadership` checks the wire behavior with an existing active viewer. `PinnedCoreActiveAttachFallbackTest.activeAttachFitsFirstPaintWithoutSizeControl` contrasts a typed resumed attach with a typed active attach while another viewer owns the grid. Input leadership by a resumed viewer stays pending. |
| Active → output consumption | Core starts with 256 KiB credit. Client consumes output and sends CREDIT for consumed bytes. | Partial: the starting window holds and a credit resumes delivery (`PinnedCoreAttachContractTest.stalledViewerStaysWithinItsCreditWindow`); the typed SDK sends byte-matched credit only for the consumed stream across the frames observed in `PinnedCoreCreditAccountingProofTest.consumedBytesCreditOnlyTheirChannelAndUnblockCore`. |
| Slow consumer | If queued DATA would exceed 4 MiB, Core drops it and queues a fresh repaint for that viewer. Delivery still requires credit. | `PinnedCoreRepaintOverflowTest.stalledViewerRepaintsOnlyAfterCrossingThePendingLimit` consumes the initial paint, then leaves one typed stream unread at its 256 KiB window. A distinct typed stream on the same terminal receives every burst intact, and `server.status` answers on the same session before the stalled stream resumes. Exactly 4 MiB pending replays DATA. One more byte replaces that backlog with a CAN-prefixed repaint containing the updated grid, then live DATA resumes. This checks the wire transition, not Core heap usage or repaint coalescing. |
| Viewer focus loss → gain | Loss does not count as size activity; gain does. Core forwards focus reports to a program that requested them. | Partial: [typed focus transitions](#typed-focus-transitions) verify independent reports and size ownership for two active local viewers. This does not check observers or programs that did not enable focus reporting. |
| Active → detached | Viewer sends CLOSE; core answers empty CLOSE. | Raw frames are verified against pinned Core (`PinnedCoreAttachContractTest.detachAnswersWithAnEmptyClose`). The typed SDK exposes the response as `Closed` with a null reason (`ChannelCoreInteropTest.attachesReadsTheFirstPaintAndDetachesOnThePinnedCore`). The typed test does not independently inspect the outgoing frame. |
| Active → terminal ended | Core sends CLOSE JSON reason (`exited`, `killed`, `server_stop`, etc.). | Raw Core evidence covers `exited`, `killed`, and `server_stop` as listed in the CLOSE frame row. The typed SDK exposes `killed`, null exit code, signal 1, and a positive finish time after a terminal kill (`ChannelCoreInteropTest.endsTheChannelWithCoresCloseReasonOnThePinnedCore`). A program exiting 7 yields `exited`, exit code 7, null signal, a positive finish time, and the corresponding JSON payload fields (`ChannelCoreInteropTest.exposesNormalExitMetadataOnThePinnedCore`). After receiving program output, a typed viewer observes `server_stop` with null exit code, SIGHUP (signal 1), and a positive finish time when the fixture stops Core over a separate control connection; another receive still yields `Closed`, not a session failure (`ChannelCoreInteropTest.exposesServerStopCloseOnThePinnedCore`). A kept fixture shell that sends SIGTERM to itself after a ready marker yields `signaled`, signal 15, and null exit code and finish time (`ChannelCoreInteropTest.exposesSignaledCloseOnThePinnedCore`), as described in [pinned S05](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/schema/README.md#L150-L157). Other typed lifecycle reasons remain unverified. |
| Capable path → capability lost | Close stream after reconnect; reattach and negotiate fallback. | Pending |
| Observer resize | With confirmed opt-in, RESIZE precedes authoritative repaint. A resize supersedes unsent DATA and coalesces unsent grids. | `PinnedCoreObserverResizeContractTest.negotiatedObserverReceivesGridBeforeEachPaint` verifies typed RESIZE before the first paint and the repaint after one active resize. On a separate, credit-stalled observer connection, `PinnedCoreObserverResizeBacklogTest.stalledObserverReceivesOnlyLatestGridAndRepaintInsteadOfBacklog` distinguishes unsent DATA from charged DATA and checks that Core sends only the final RESIZE. See [the local observer backlog witness](#local-observer-resize-backlog). |
| Framed subscription → active | `events.subscribe` returns a snapshot and a dedicated channel. Notifications arrive as DATA on that channel while channel 0 remains available for RPCs. | `PinnedCoreFramedEventDeliveryTest.deliversTypedLifecycleEventsAroundAStatusCall` receives typed `CreatedEvent` and `FinishedEvent` for one terminal in sequence, with a typed `server.status` result between them on the same session. The SDK does not expose the event channel ID. `PinnedCoreSessionContractTest.framedSubscriberGetsEventsOnItsOwnChannel` separately checks the nonzero channel allocation, lifecycle notifications on that channel, and matching reply ID on channel 0. |
| Events connected → gap | `missed` replaces terminal snapshot; ignore stale/equal sequence events and refetch documents as applicable. | Partial: the [local plain witness](../conformance/m3-slow-subscriber.md#label-filtered-recovery) checks that a real typed `missed` replaces the snapshot and preserves label scope. The raw witness above checks plain recovery ordering. `EventSubscriptionTest.missedReplacesTheSnapshotAndRaisesTheFloor` checks rejection of stale and equal events with a scripted peer. Framed recovery and document refetch are not covered by these witnesses. |
| Disconnect → reconnect | New session, fresh channel/capabilities/credits; snapshot required; do not replay state blindly. | Partial: `PinnedCoreStreamReconnectTest.reconnectsToFreshSnapshotAndPaintOfLiveTerminal` verifies local framed reconnection to the same Core. It checks that the old stream and subscription end, and that the new attach starts with its own observed DATA window and credits consumed bytes. See [local reconnect evidence](#local-reconnect). |

For the slow-consumer boundary, pinned Core [`Outbox::data`][pending-limit] drops queued bytes when the next append would exceed 4 MiB. [`Core::output`][overflow-paint] feeds the screen before queuing output and replaces the dropped bytes with `first_paint`. With no resize, attach, or reconnect during the flood, the CAN-prefixed paint after credit identifies this overflow path.

[pending-limit]: https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/wire.rs#L268-L283
[overflow-paint]: https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/viewers.rs#L195-L223

### Typed focus transitions

Pinned [S05 Framing and Attach streams](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/schema/README.md#L47-L78)
defines the one-byte FOCUS values and counts focus gain as size activity. The
[pinned Core viewer handler](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/viewers.rs#L351-L370)
forwards focus reports when the program enabled DEC mode 1004.

`PinnedCoreFocusInteropTest` uses two active attaches on separate framed SDK sessions to one disposable
Core. Each viewer sends gain, loss, and gain again. A raw child numbers the `CSI I`/`CSI O` reports it
reads, proving both viewers' reports arrive even when consecutive reports have the same value.
`terminal.get` observes B's grid through both losses (first by owner B, then by non-owner A), then A's
grid and B's grid after their respective gains. This is observable per-viewer behavior, not a claim
that Core stores a focus flag. The existing `PinnedCoreAttachContractTest.focusAndTypingDecideWhichViewerLeads`
raw witness separately checks a gain and typing-based size ownership.

### Local kept-shell loss and reattach

Pinned Core v0.1.23 [S05 Events](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/schema/README.md#L129-L165)
defines `lost` and `restarted` and tells callers to wait for `restarted` before attaching again.
The existing raw `PinnedCoreLifecycleEventsContractTest.keptProgramLossIsLostThenRestartedInPlace`
witnesses the wire transition, while `ChannelCoreInteropTest.exposesSignaledCloseOnThePinnedCore`
witnesses the old typed stream closing. Neither demonstrates a typed subscription followed by a usable new attach.

`ChannelCoreInteropTest.reattachesToFreshShellAfterTypedLostAndRestarted` subscribes on a local framed
connection before releasing a ready, disposable kept shell to send SIGTERM to itself. It receives
`LostEvent` for that address (`signaled`, signal 15, null exit code and finish time), then a higher-sequence
`RestartedEvent` with a live, kept `/bin/sh` record at the same address and a different PID. On that
same connection, a new attach returns the replacement PID, and the new stream delivers the output of
an input command. The output marker is not present verbatim in the input. The test does not assume
an order between the old stream's close and either event, inspect the intermediate lost record, or
check relay or reconnect behavior. The witness is for a fresh shell, not for rerunning the original
command or Pi.

### Local reconnect

Pinned [S05 attach streams][reconnect-attach] defines first paint and the 256 KiB starting DATA window. [S05 events][reconnect-events] requires a fresh snapshot after reconnecting. In pinned Core, [`Conn::new_channel`][reconnect-channel] allocates IDs per connection, and [`Outbox::open`][reconnect-credit] initializes credit per stream. The test does not require IDs to differ across connections.

- The first local framed connection subscribes and attaches to a live terminal. After the SDK consumes the first paint, the test leaves the stream unread and records a full 256 KiB of additional DATA with no additional CREDIT. It then closes the `hc connect` transport, not the Core. The old subscription reports `SessionEnded`, and the old stream rejects reads and writes.
- Between viewer connections, a separate control connection updates a label and sends input that makes the terminal print. The replacement connection negotiates hello and attach again. The new subscription snapshot includes the offline label, and the new attach's paint includes the offline output. The stream accepts input and delivers live output. The subscription receives the next label update above the snapshot sequence.
- The recorder observes 256 KiB of DATA, including the new paint, before the replacement connection sends any CREDIT. Consuming DATA then delivers the new flood's end marker beyond that window. The recorded CREDIT totals match the SDK-delivered bytes and name only the new attach's channel. This checks a fresh local starting window and accounting, not relay credit, capability loss, or restart recovery.

Run from the repository root with Nix JDK 17 and default SIGHUP:

```sh
env --default-signal=HUP nix develop --command bash -c 'set -e
  java -version
  python3 scripts/build-03/test_jvm_core_gate.py
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

The fresh checksum-pinned run passed `check`, `jvmCoreTest`, and the strict XML gate. Removing only `TEST-jp.ydog.herdr.kt.conformance.PinnedCoreStreamReconnectTest.xml` from a copy made the gate reject `reconnectsToFreshSnapshotAndPaintOfLiveTerminal` as the sole missing identity.

The stock `wire_report.py` and `junit.py` at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` read only the fresh Core XML. Using the base `44bf45b9` and current [wire ledgers](../../scripts/conformance/wire-evidence.json) against that same XML left `stream.reconnect.live-terminal-snapshot` at `partial`. The omission changed it to `incomplete` with missing evidence. All three diagnostics exited `1` and reported the same incomplete-inventory blockers.

[reconnect-attach]: https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/schema/README.md#L67-L109
[reconnect-events]: https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/schema/README.md#L175-L179
[reconnect-channel]: https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/wire.rs#L118-L142
[reconnect-credit]: https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/wire.rs#L193-L205

### Local observer resize backlog

[S05](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/schema/README.md#L86-L101) says that confirmed observers get RESIZE before a CAN-prefixed repaint. Unsent DATA is superseded and unsent grids coalesce while the stream has no DATA credit. In the pinned implementation, [`Core::apply_size`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/viewers.rs#L400-L417) updates the screen and flags each confirmed observer for a repaint. [`Outbox::resize`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/wire.rs#L233-L241) clears pending bytes and replaces unsent grids. The [writer](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/server.rs#L353-L360) prepares the latest repaint [when the stream has credit](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/viewers.rs#L419-L451). [`Outbox::next_frame`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/wire.rs#L309-L337) emits RESIZE before the repaint DATA without charging the grid bytes.

The test uses separate framed connections for the active viewer and the observer. The child prints a ready marker after it disables echo and output translation. The observer confirms opt-in and receives the initial grid and paint before the test stalls it. The active viewer sees a full 256 KiB window of output followed by a short marker. The observer does not consume DATA and its buffer reaches exactly the starting window, so the marker is pending below the 4 MiB overflow limit.

- **Pending DATA.** Without resizing, restoring credit delivers the charged window and then the queued marker. In the resize run, the same charged window is delivered, followed by the final grid, the CAN-prefixed repaint with the updated screen marker, and new live DATA. The queued marker does not replay.
- **Unsent grids.** The [Core frame reader](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/server.rs#L416-L434) applies active RESIZE inline. After each RESIZE, a typed `terminal.get` on that connection confirms the new grid before the observer grants credit. The test checks the observer's incoming wire bytes as well as its typed events. Only the initial and final RESIZE occur through the live-output check. This distinguishes Core coalescing from the SDK's own merging of adjacent grid events.

The witness covers two grid changes on a confirmed local path at Core `d21484342a1431b018f41e753b328ad049983649`. It does not cover a partially transmitted repaint, relay behavior, or fallback.

```sh
nix develop --command bash -c 'set -e
  java -version
  python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks
  python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest'
```

The fresh Nix JDK 17 run passed all three checks. The strict XML gate rejected the reports when the new test's XML was omitted. In a separate control run, granting credit between resizes exposed 92×30 on the wire and failed the grid-list assertion.

The unmodified PR #28 `wire_report.py` and `junit.py` at `07f6910a82fdcc70339d5f147a33f33d94d52cb3` read the fresh `jvmCoreTest` reports. With `--manifest scripts/conformance/wire-evidence.json --results build/test-results/jvmCoreTest`, the reporter marked `stream.resize.local-observer-backlog` as `passed`. Compared with the base manifest on the same XML, no existing obligation or blocker changed. Both reports exited `1` because the wider inventory remains incomplete.

### Active attach without `size_control`

Pinned [Core S05][s05-attach] does not define `size_control` or kind 7. The pinned OpenRPC does
accept `resumed` on `terminal.attach`. The pinned App's
[`an_older_relay_path_gets_an_active_attach_before_its_paint_is_drawn`][app-fallback] is motivation,
not an official test mapping for this evidence. Its scripted peer advertises `size_control` in
`hello`, then declines it on a resumed path. The App selects the active channel's paint and closes
the rejected channel. The pinned Core cannot offer that hello/attach capability pair.

The typed test uses an isolated official Core and a passive byte recorder. Core advertises
`resize_notifications`, not `size_control`. With an existing 80×24 active viewer, `resumed: true`
at the requested 120×40 preserves the old grid and yields a wrapped marker. The test consumes that
paint and detaches the resumed viewer. An explicit `resumed: false` request for 120×40 changes the
grid, and the first paint contains the marker unwrapped. Each matching channel-0 reply arrives
before its stream's first DATA. Both replies decline `resize_notifications` and omit `size_control`.
The typed stream delivers the same paint bytes captured on the wire.

This verifies the local active attach available to SDK callers at this pin. It does not exercise a
legacy relay, negotiate `size_control`, check the App's automatic retry or paint selection, or
verify the separate S05 capability-loss transitions for `resize_notifications` and `automatic_input`.

[s05-attach]: https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/schema/README.md#attach-streams
[app-fallback]: https://github.com/herdrdev/herdr-app/blob/4e6c8b3b3a146925aeae9069d4c06d328c2c44a1/src/hc.rs#L861-L897
