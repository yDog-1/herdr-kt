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
`sdk:jvmCoreTest#PinnedCoreWireContractTest.helloAndDiscoveryMatchThePinnedContract`.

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

- `src/jvmTest/kotlin/jp/ydog/herdr/kt/conformance/PinnedCoreFixture.kt`
- `src/jvmTest/kotlin/jp/ydog/herdr/kt/conformance/PinnedCoreWireContractTest.kt`

The fixture takes the binary path from `HERDR_CORE_BIN`. It creates a private temporary root with a
unique `test-*` `HC_SESSION`, isolated `HOME`, `XDG_RUNTIME_DIR`, `XDG_STATE_HOME`, and
`XDG_CONFIG_HOME`, and a sanitized environment with `HC_TERMINAL_ID`, `HC_SOCKET`, and `SSH_*`
removed. Each `connect()` call runs `herdr-core connect` as one connection that speaks plain JSON
lines and, after a framed `hello`, framed channel/kind/length bytes. Reads have a deadline, tests can
add environment entries such as a heartbeat interval, and on close the fixture runs
`herdr-core server stop` with the same session, requires `{"stopped":true}`, and removes the tree.
Checking the stopped daemon pid against the reply does not exist yet.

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

## Unit progress

Measured against the pinned official Linux x86_64 binary, SHA-256
`10efdba04b80f46be9c13a68fc28f9293084456f778f60c49f1ed0e4e6eedbee`, in an isolated `test-*`
session. Each Kotlin ID below resolves to a test method in
`src/jvmTest/kotlin/jp/ydog/herdr/kt/conformance/`.

| Unit | State | Kotlin test ID |
| --- | --- | --- |
| 1. Fixture | Done for multi-connection, framed reads, extra environment, and an isolated tree, witnessed by the session tests below. | `sdk:jvmCoreTest#PinnedCoreSessionContractTest.eventsArriveInOrderAfterTheSnapshot`, `::framedSubscriberGetsEventsOnItsOwnChannel`, `::heartbeatCarriesTheCurrentSequence` |
| 2. Wire contract | Wire assertions cover the hello identity, discovery, schema equality, method list equality, per-method description/params/result shape, and the three error rows. Row closure still needs the SDK session. | `sdk:jvmCoreTest#PinnedCoreWireContractTest.helloAndDiscoveryMatchThePinnedContract`, `sdk:jvmCoreTest#PinnedCoreSessionContractTest.discoverableErrorsUseTheirWireCodes`, `sdk:jvmCoreTest#PinnedCoreSessionContractTest.terminalListAlwaysCarriesMachines` |
| 3. Session | Wire half done: framed switch, channel-0 DATA, pipelined ID matching, notifications without IDs, and finished records plus ids across a `server stop`. SDK half blocked on `task/02-session`. | `sdk:jvmCoreTest#PinnedCoreSessionContractTest.framedHelloSwitchesChannelZeroToDataFrames`, `::connectKeepsTheProtocolOverStdio`, `::pipelinedRequestIdsKeepTheirOwnReplies`, `::finishedTerminalsAndIdsSurviveServerStop` |
| 5. Terminal RPCs | Attach stream half done: reply shape, first paint before typing, typed bytes, end CLOSE reason, detach CLOSE, observer size, viewer RESIZE, and the credit window. FACTS, FOCUS, `history`, `resumed`, the `killed` and `server_stop` reasons, and the `terminal.run`/`get`/`kill`/`rm`/`label`/`list`/`read` wire results are now wire-verified too. The `terminal.wait` surface (`tests/m5.rs`), `terminal.interrupt`, and `terminal.keys` are now wire-verified too, with the intervals they depend on pinned in the test source. SDK half blocked on `task/03-typed-rpc`. | `sdk:jvmCoreTest#PinnedCoreAttachContractTest.attachStreamsFirstPaintThenLiveBytesAndTyping`, `::viewerLearnsWhenTheProgramEnds`, `::detachAnswersWithAnEmptyClose`, `::observerKeepsTheSizeTheTerminalStartedWith`, `::activeViewerTakesSizeAndObserverSeesTheResize`, `::stalledViewerStaysWithinItsCreditWindow`, `::plainAttachNeedsFramedMode`, `::focusAndTypingDecideWhichViewerLeads`, `::displayFactsNeverTakeSizeLeadership`, `::resumedViewerRejoinsWithoutSizeLeadership`, `::historyPrependsScrollbackToTheFirstPaint`, `::killedProgramClosesWithItsSignal`, `::serverStopClosesViewersWithServerStop`, `::spawnFailureLeavesNoTerminalBehind`, `sdk:jvmCoreTest#PinnedCoreTerminalRpcContractTest.finishedRunKeepsItsResult`, `::killHangsUpThenEscalates`, `::rmRemovesOnlyFinishedTerminals`, `::namesAndLabelsFollowTheRpcContract`, `::readSaysWhenHistoryIsMissing`, `sdk:jvmCoreTest#PinnedCoreWaitContractTest.waitEndsWhenWorkStopsAndSaysTheExactWord`, `::waitOnWhatIsNotWorkingReturnsAtOnceAndATimeoutIsACheckIn`, `::anErrorEndsAnOutputWaitToo`, `::aQuickFlickerIsNotMissed`, `::aProgramThatNeverReportsStatusIsWorkingUntilItExits`, `::aWorkingProgramThatExitsEndsTheWaitWithExit`, `::exitsAndOutputEndWaits`, `::aWaitAfterSendCatchesTheTurnEvenIfItAlreadyEnded`, `::aRetryAfterATimeoutStillWaitsForTheSentTurn`, `::aSendThatDidNotStartWorkIsNeverReportedFinished`, `::interruptReportsWhatItObserved`, `::keysFollowTheProgramsKeyboardModes`, `::waitRefusesWhatItCannotWatch` |
| 6. Files | Wire half done: the `file.write` reply path and byte count with folder creation, the `file.read` text and `first`/`last`/`lines` counts with whole-line offset and limit, `file.edit` all-or-none with `edit_failed` and matching against the original, the whole-file swap through links with its mode kept and no temp entry, `not_text`, the 8 MB write cap, and the whole-line cut at the 8 MB reply cap. The `--on` machine half needs a fake SSH target, the FIFO and 64 MB read guards stay outside the SDK contract, and the SDK half is blocked on `task/03-typed-rpc`. | `sdk:jvmCoreTest#PinnedCoreFileContractTest.filesAreWrittenReadAndEditedThroughTheRpc`, `::writeSwapsTheFileInWholeAndKeepsWhatItWas`, `::editRulesMatchOnceInTheOriginalAndNeverOverlap`, `::editRefusalsLeaveTheFileUntouched`, `::readsGiveWholeLinesFromAnOffsetWithinTheByteCap` |
| 7. Events | Snapshot, sequence order, framed event channel, not-found kind, heartbeat, status/turn record semantics, the exit reset, `missed` recovery, the `events.subscribe` filters (address, labels, `children_of`, documents), and the `lost`, `restarted`, `keep`, `size`, `foreground`, and `title` events verified. The title witness uses typed SDK calls. The remaining raw witnesses still need SDK coverage, and the `lost`/`restarted` holder and dropped-ack paths stay open. | `sdk:jvmCoreTest#PinnedCoreSessionContractTest.eventsArriveInOrderAfterTheSnapshot`, `::framedSubscriberGetsEventsOnItsOwnChannel`, `::unknownTerminalSubscriptionIsNotFound`, `::heartbeatCarriesTheCurrentSequence`, `sdk:jvmCoreTest#PinnedCoreEventsContractTest.statusWordsAndTurnsAreKeptExactlyAndResetOnExit`, `::slowSubscriberGetsMissedAndAFreshSnapshot`, `::documentSubscriberHearsTheNamesItNamed`, `::documentsAreHeardUnlessATerminalIsSelected`, `::namingDocumentsAsksForDocumentsAlone`, `::filtersPickTerminalsByAddressOrLabel`, `::childrenOfFiltersTerminalsAndNewlyMatchingRecordsArrive`, `sdk:jvmCoreTest#PinnedCoreLifecycleEventsContractTest.keptProgramLossIsLostThenRestartedInPlace`, `::unkeptSignalDeathFinishesWithoutALoss`, `::keepEventsFollowTheRecord`, `::keepOffFinishesALostTerminal`, `::sizeEventsFollowTheActiveViewer`, `::foregroundEventsMatchTheRecord`, `::titleEventsFollowTheProgramTitle` |

No B row closes in this unit. The table below records which assertions a Kotlin test now exercises
and which stay unverified, so a row is never counted from partial coverage.

| Pinned row | Kotlin test ID | Assertions covered | Assertions still open |
| --- | --- | --- | --- |
| `tests/m0.rs::hello_switches_to_framed_mode` | `sdk:jvmCoreTest#PinnedCoreSessionContractTest.framedHelloSwitchesChannelZeroToDataFrames` | Framed hello replies `framed: true`; the following channel-0 DATA frame reads as channel 0, kind 0; the reply keeps ID 2 and carries a numeric `pid`. | Same assertions through the SDK session. |
| `tests/m0.rs::connect_carries_the_protocol_over_stdio` | `sdk:jvmCoreTest#PinnedCoreSessionContractTest.connectKeepsTheProtocolOverStdio` | Framed `server.status` over stdio returns the same `core` object as `hello`; closing stdin exits the process with status 0. | Same assertions through the SDK session. |
| `tests/m0.rs::discoverable_errors_use_their_wire_codes` | `sdk:jvmCoreTest#PinnedCoreSessionContractTest.discoverableErrorsUseTheirWireCodes` | `rpc.discover` declares `terminal.send` `-32000`/`cancelled`, `server.restart` `-32602`/`invalid_params`, and the three `terminal.put_*` methods `-32603`/`internal`. | Same declarations through the SDK's own error model. |
| `tests/m0.rs::a_list_without_machines_still_has_them` | `sdk:jvmCoreTest#PinnedCoreSessionContractTest.terminalListAlwaysCarriesMachines` | `terminal.list` returns `machines: []`, an empty `terminals` list, and `hidden_finished: 0`. | CLI `hc ls` omission of `machines` is not SDK behavior. Typed `ListResult` mapping stays open. |
| `tests/m3.rs::events_arrive_in_order_after_a_snapshot` | `sdk:jvmCoreTest#PinnedCoreSessionContractTest.eventsArriveInOrderAfterTheSnapshot` | Empty snapshot with `channel: null` and a sequence base; `event` notifications carry no ID, name the terminal, and raise `seq`; `created`, `labels`, `finished`, and `removed` arrive in that order; `created` carries the live record address; `finished` carries reason `killed`. | A snapshot holding an existing terminal; `status`, `turn`, and exit-reset events and their exact order; `finished` fields `exit_code`, `signal`, `finished_ms`; foreground suppression timing. |
| `tests/m3.rs::framed_subscribers_get_events_on_their_own_channel` | `sdk:jvmCoreTest#PinnedCoreSessionContractTest.framedSubscriberGetsEventsOnItsOwnChannel`, `sdk:jvmCoreTest#PinnedCoreFramedEventDeliveryTest.deliversTypedLifecycleEventsAroundAStatusCall` | The raw test checks the nonzero subscription channel, lifecycle notifications as DATA on that channel, and a matching status reply on channel 0. The SDK test receives typed `CreatedEvent` and `FinishedEvent` for the same terminal and reads typed status counts between them on the same framed session. | The SDK subscription does not expose its channel ID. The raw test verifies channel allocation separately. |
| `crates/herdr-core/src/events.rs::a_document_subscriber_hears_the_names_it_named` | `sdk:jvmCoreTest#PinnedCoreEventsContractTest.documentSubscriberHearsTheNamesItNamed`, `::typedDocumentSubscriberHearsExactNamesAndPrefixes` | `docs: ["app","job.*"]` delivers `app` with its version; `app2` is not heard, so an exact name is not a prefix; `job.7` and the empty tail `job.` are heard, so a trailing star is a prefix; `jobs` is not heard, so the prefix keeps its dot. Each silent name still raised the sequence between delivered events, so the filter dropped it rather than the event being absent. A doc event carries `data.name`, `data.version`, and `seq`, and no `terminal`; a plain subscription returns `channel: null`. The typed SDK subscription also checks the exact-name and prefix deliveries and exclusions. | A `missed` snapshot for a document-only subscriber; the raw event fields and plain channel through the SDK. |
| `crates/herdr-core/src/events.rs::no_names_means_every_document_unless_a_terminal_is_selected` | `sdk:jvmCoreTest#PinnedCoreEventsContractTest.documentsAreHeardUnlessATerminalIsSelected`, `::namingDocumentsAsksForDocumentsAlone` | A subscription with no filter hears a document and snapshots exactly the live terminal; a `terminal`-only filter does not hear the next document, which still raised the sequence, so the following `labels` event at base+2 is the first one delivered; a filter naming a document beside the terminal hears that document by name and then the terminal fact. The typed SDK filter test also covers the default, terminal-only, and combined cases. | A label or `children_of` selection in place of a terminal (their document exclusion is exercised as extra wire evidence below, not as this row). |
| `crates/herdr-core/src/events.rs::naming_documents_alone_asks_for_documents_alone` | `sdk:jvmCoreTest#PinnedCoreEventsContractTest.namingDocumentsAsksForDocumentsAlone`, `sdk:jvmCoreTest#PinnedCoreEventsContractTest.documentsAreHeardUnlessATerminalIsSelected` | A document-only subscription snapshots no terminal although one is live, and hears no terminal fact: the label fact raised the sequence, so the following document at base+2 is the first one delivered. A subscription naming both documents and a terminal snapshots that terminal and hears both kinds in order. The `terminals_only` half is the `.documentsAreHeardUnlessATerminalIsSelected` selected subscriber, which hears a terminal fact. The typed SDK test covers the document-only, combined, terminal-only, and default filters. | Every `missed` snapshot of a document-only subscriber staying empty remains open. |
| `tests/m3.rs::filters_pick_terminals_by_address_or_label` | `sdk:jvmCoreTest#PinnedCoreEventsContractTest.filtersPickTerminalsByAddressOrLabel`, `sdk:jvmCoreTest#PinnedCoreSessionContractTest.unknownTerminalSubscriptionIsNotFound` | An address filter snapshots exactly its terminal and hears its `labels` fact at base+2 while the other terminal's fact at base+1 was filtered; a `team=red` label filter snapshots exactly the labelled terminal and hears its `labels` fact at base+1 while the unlabelled terminal's later `labels` fact at base+3 was filtered; every named label must match, so `team=red,role=web` snapshots that terminal and `team=blue` snapshots none; an unknown terminal returns `-32000` with kind `not_found`. | The same assertions through the SDK subscribe model; grandchild exclusion; `children_of` combined with labels; label filters across machines. |
| `tests/m3.rs::a_subscriber_that_falls_behind_gets_missed_and_a_snapshot` | `sdk:jvmCoreTest#PinnedCoreM3SlowSubscriberTest.plainSubscriberRecoversFromCoreMissedAndReceivesHeartbeat` | A typed local plain subscriber receives and applies Core's `missed` snapshot. The first `missed` sequence exceeds `PLAIN_QUEUE`, the target reaches `done` through a status event or a recovery snapshot, and the next heartbeat sequence is at least the `done` sequence. See the [pinned assertions and verification](../conformance/m3-slow-subscriber.md). | None for this case. The framed path and SDK-local queue overflow are separate contracts. |
| `tests/m2.rs::first_paint_then_live_bytes_and_typing` | `sdk:jvmCoreTest#PinnedCoreAttachContractTest.attachStreamsFirstPaintThenLiveBytesAndTyping` | Attach returns a channel above 0, `automatic_input: true`, `resize_notifications: false`, and the terminal record with the requested `cols`; the first frame is the grid paint and arrives before any client input; bytes typed on the stream channel reach the program and its output returns as DATA on that channel. | The SDK stream reader; a `sh` program that is not echoed; terminal grid rendering. |
| `tests/m2.rs::viewers_learn_when_the_program_ends` | `sdk:jvmCoreTest#PinnedCoreAttachContractTest.viewerLearnsWhenTheProgramEnds`, `::plainAttachNeedsFramedMode` | A finished program sends CLOSE with a JSON reason `exited`, `exit_code: 7`, `signal: null`, and a positive `finished_ms`; attaching to a finished terminal returns `-32000`/`finished`; a plain connection gets `-32000`/`needs_framed`. | The same assertions through the SDK stream; reasons `killed` and `server_stop` (their payloads are covered below as schema-promised wire behavior); the process exit code seen by a caller. |
| `tests/m2.rs::an_observer_keeps_the_size_a_terminal_started_with` | `sdk:jvmCoreTest#PinnedCoreAttachContractTest.observerKeepsTheSizeTheTerminalStartedWith` | An observer attach returns `resize_notifications: true` and keeps the terminal record's size; the observer receives RESIZE before the grid paint; the size stays after the observer detaches. | The SDK stream; observer FACTS and display replies. |
| `tests/m2.rs::observers_receive_the_terminal_grid_and_a_repaint_when_it_changes` | `sdk:jvmCoreTest#PinnedCoreAttachContractTest.activeViewerTakesSizeAndObserverSeesTheResize` | An active viewer attach and a viewer RESIZE both change the terminal size; an opted-in observer receives RESIZE before the repaint DATA in both cases. | The exact grid content, repaint coalescing, the repaint an observer gets when the last active viewer detaches, and the legacy observer that did not opt in. |
| `tests/m2.rs::size_follows_the_last_active_typing_viewer` | `sdk:jvmCoreTest#PinnedCoreAttachContractTest.activeViewerTakesSizeAndObserverSeesTheResize`, `::detachAnswersWithAnEmptyClose`, `::focusAndTypingDecideWhichViewerLeads` | An active viewer leads the terminal size and a viewer RESIZE applies; detaching that viewer returns the size to the headless default and channel 0 answers again; a FOCUS frame with byte 1 returns leadership to that viewer, typing on another stream moves it there, an observer never leads, detaching the leading viewer hands the size to the remaining active viewer, and detaching all returns the 200x120 headless size. | Typing-based leadership and FOCUS through the SDK; the last-viewer rule with more than two viewers; leadership after reconnect. |
| `tests/m2.rs::a_stalled_viewer_blocks_nobody_and_catches_up_with_a_repaint` | `PinnedCoreAttachContractTest.stalledViewerStaysWithinItsCreditWindow`, `PinnedCoreRepaintOverflowTest.stalledViewerRepaintsOnlyAfterCrossingThePendingLimit`, `PinnedCoreObserverResizeBacklogTest.stalledObserverReceivesOnlyLatestGridAndRepaintInsteadOfBacklog` | Partial. The first checks raw credit, status timing, and received bytes with the flood started before either attach. The second checks typed active-stream progress and overflow repaint on one session. The third checks a typed observer on a separate session after resize-driven replacement. | The official flood gated until both viewers attach; the exact flood, observer, and one-second status assertion together through typed SDK streams; Ghostty rendering. See [the assertion mapping](../conformance/m2-stalled-viewer.md). |
| `tests/m2.rs::display_facts_do_not_take_size_leadership_from_an_active_viewer` | `sdk:jvmCoreTest#PinnedCoreAttachContractTest.displayFactsNeverTakeSizeLeadership` | A FACTS `Display` payload with `bg`, `fg`, and `cell` from a stream that lost leadership never changes the terminal size or state, while a FOCUS byte 1 on that same stream does return leadership, so the FACTS frame is ignored rather than the stream being dead; the same FACTS bytes never reach the program as input on another terminal, while the same bytes sent as DATA do, which separates kind 5 from kind 6. | The program-side effect of those facts: display query answers and the DEC 2031 notifications on the PTY. |
| `crates/ghostty-vt/src/tests.rs::a_painted_terminal_looks_the_same_on_a_fresh_one` | `sdk:jvmCoreTest#PinnedCoreAttachContractTest.historyPrependsScrollbackToTheFirstPaint` | `terminal.attach` with `history: 8` prepends exactly the eight scrollback lines below the no-history paint and adds no other line, a paint without `history` stops above line 1, and `history: 300` reaches line 1. This is the pinned paint(history) row (`history beyond 3 lines`) observed through the attach request. | The title, status, and `CSI ?9001` mode replay; the alternate-screen paint; the 64 KiB continuation threshold; terminal grid rendering. |
| `tests/m1.rs::runs_a_program_and_keeps_its_result_after_exit` | `sdk:jvmCoreTest#PinnedCoreTerminalRpcContractTest.finishedRunKeepsItsResult` | A fresh session's first run is `t1`; a run that exits 3 reports `state: finished`, `reason: exited`, `exit_code: 3`, and its `argv`; its output stays readable; `terminal.list` hides it and reports `hidden_finished: 1`; `terminal.list` with `all: true` lists it with the same exit code and reason. | The SDK `RunResult` and `ListResult` mapping; the CLI's short piped row is CLI presentation, not RPC behavior. |
| `tests/m1.rs::kill_hangs_up_then_escalates` | `sdk:jvmCoreTest#PinnedCoreTerminalRpcContractTest.killHangsUpThenEscalates` | Typed `terminal.kill` returns `finished` and `killed` for both local runs. It reports signal 1 with default HUP behavior and signal 9 when the program ignores HUP and TERM. See the [pinned assertion audit](../conformance/m1-kill-escalation.md). | No SDK-facing assertions remain for this case. CLI behavior and OS signal delivery, order, and timing are outside the witness. |
| `tests/m1.rs::rm_removes_only_finished_terminals` | `sdk:jvmCoreTest#PinnedCoreTerminalRpcContractTest.rmRemovesOnlyFinishedTerminals` | `terminal.rm` on a live terminal returns `-32000`/`live`; after a kill it returns `removed` naming the address; `terminal.get` then returns `-32000`/`not_found`. | The SDK result and error mapping. |
| `tests/m1.rs::names_are_unique_among_live_terminals` | `sdk:jvmCoreTest#PinnedCoreTerminalRpcContractTest.namesAndLabelsFollowTheRpcContract` | A duplicate live name returns `-32000`/`name_taken`; `a/b`, `t9`, and an empty name return `-32602`/`invalid_params`; after a kill the name is reusable and the finished record keeps it. | The SDK mapping; CLI exit codes. |
| `tests/m1.rs::labels_are_stored_filtered_and_removed` | `sdk:jvmCoreTest#PinnedCoreTerminalRpcContractTest.namesAndLabelsFollowTheRpcContract` | `terminal.label` with `key=` drops that key, a set label appears on the record, `terminal.run` labels appear, `terminal.list` with a label map returns exactly the matching terminal, and an empty value removes the label. | The SDK mapping; multi-label match rules beyond one pair. |
| `tests/files.rs::files_are_written_read_and_edited_here_and_on_a_machine` | `sdk:jvmCoreTest#PinnedCoreFileContractTest.filesAreWrittenReadAndEditedThroughTheRpc` | `file.write` returns the absolute file and its byte count, makes the missing folder, and keeps the content; `file.read` returns the file as written with `first` 1 and `last` and `lines` 18000; `offset` 4 with `limit` 3 gives exactly the three whole lines with `first` 4 and `last` 6; two edits are applied and the reply gives the new byte count and path; an ambiguous second batch returns `-32000`/`edit_failed` naming "6001 times" and leaves the file untouched. | The `--on rohan` half over the fake SSH target; the CLI's stderr `lines 4-6 of 18000` presentation and its exit codes; the SDK `FileReadResult` and `FileResult` mapping. |
| `tests/files.rs::a_write_swaps_the_file_in_whole_and_keeps_what_it_was` | `sdk:jvmCoreTest#PinnedCoreFileContractTest.writeSwapsTheFileInWholeAndKeepsWhatItWas` | A write through a symlink names the target in `path`, writes the target, keeps the link a link, keeps mode `0750`, and leaves no temp entry; a dangling link is made where it points and stays a link; non-UTF-8 is `-32000`/`not_text`; a write over 8 MB is `-32602`/`invalid_params`; a relative `cwd` starts at the core's cwd, as the schema says. Extra wire evidence, not a pinned assertion: a missing read is `-32000`/`not_found`, and a FIFO or a file over 64 MB is `-32602`/`invalid_params`. | The CLI's `--cwd`-relative-to-`hc` rule, its exit status 3 for a missing read, and its JSON `invalid_params` line; the FIFO and 64 MB guards are Core resource limits that the inventory note marks as not SDK contracts, so they stay out of the closing SDK test; a reader never seeing half a file; the SDK result mapping. |
| `src/files.rs::edits_each_match_once_in_the_original_and_never_overlap` | `sdk:jvmCoreTest#PinnedCoreFileContractTest.editRulesMatchOnceInTheOriginalAndNeverOverlap`, `::editRefusalsLeaveTheFileUntouched` | The as-was case turns `a b c\nd b e\n` into `b x\nd b e\n`; the pinned case alone cannot separate original matching from sequential application, so an extra case where a later old exists only in an earlier edit's new text is refused with `edit 2 is not in the file`, which proves matching against the original; the pinned `a`→`A` and `e\n`→`E\n` pair gives `A b c\nd b E\n`; a duplicate (` b ` twice) is `edit_failed` with `edit 2 is in the file 2 times` and leaves the file untouched; overlapping olds are `edit_failed` with `edits 1 and 2 overlap`; `aa` twice in `aaa` counts overlapping finds and reports `the old text is in the file 2 times`; a missing old reports `the old text is not in the file`; an empty old is `invalid_params`. Extra wire evidence: an empty edit list is `invalid_params`. | The private `apply` return values and Rust error strings as an API; the empty-edit-list guard; the SDK error mapping. |
| `src/files.rs::reads_give_whole_lines_from_an_offset_within_a_byte_cap` | `sdk:jvmCoreTest#PinnedCoreFileContractTest.readsGiveWholeLinesFromAnOffsetWithinTheByteCap` | `offset` 2 with `limit` 2 over `1\n2\n3\n4` gives `2\n3\n` with `first` 2, `last` 3, and `lines` 4; an empty file gives `first` 1, `last` 0, and `lines` 0; an offset past the end is `invalid_params` naming the line count; a 9 MB many-line file returns whole lines only, ends at a newline within 8 MB, and reports `last` below `lines`; one 9 MB line is `invalid_params` as it is over 8 MB. | The helper's `max` values other than the RPC's fixed 8 MB, including its JSON-escape size accounting; the SDK `FileReadResult` mapping. |
| `tests/m3.rs::status_words_and_turns_are_kept_exactly_and_reset_on_exit` | `sdk:jvmCoreTest#PinnedCoreEventsContractTest.statusWordsAndTurnsAreKeptExactlyAndResetOnExit` | An `idle` report keeps turn 0 and sets `reported`; a `working` report carries `app` and `progress`; a `done` report's base64 `msg` is stored decoded as `All done`, starts turn 1, and replaces the record completely; exit resets `status` to null, keeps turn 2, and reports `exit_code` 3. | The `status` and `turn` event payloads and their order; a kept terminal's status across a restart; the App-side status rendering. |
| `tests/m1.rs::finished_terminals_and_ids_survive_server_stop` | `sdk:jvmCoreTest#PinnedCoreServerRpcContractTest.stopAcknowledgesCallerAndClosesBothConnections`, `::readsFinishedOutputAndGetsNextTerminalIdAfterStop` | Typed stop acknowledges the caller. After reconnect, typed get returns `finished` with reason `server_stop`, typed read returns the previously finished terminal's output, and the next typed run returns `t3`. | CLI exit status and stdout formatting, and OS process liveness. See the [finished terminal stop audit](../conformance/m1-finished-ids.md). |
| `tests/m1.rs::a_read_missing_history_says_so` | `sdk:jvmCoreTest#PinnedCoreTerminalRpcContractTest.readSaysWhenHistoryIsMissing` | Typed `terminal.read` reports `complete: true` for 10 lines. For 30,000 lines, the live read omits line 1 and reports `complete: false`. The finished read still reports `complete: false`. | None for the SDK assertions in this case. The CLI exit status and JSON stdout are out of scope. Other `terminal.read` behavior, including `how` and `why`, is outside this case. |
| `tests/m1.rs::spawn_failure_is_reported_and_leaves_nothing_running` | `sdk:jvmCoreTest#PinnedCoreTerminalOperationsTest.spawnFailureLeavesNoTerminalBehind` | Typed `terminal.run` with a missing program reports `-32000` and `spawn_failed`. Typed `terminal.list` with `all: true` returns no terminals. | CLI exit statuses and JSON on stderr and stdout. Other `terminal.run` outcomes are outside this case. See the [spawn failure audit](../conformance/m1-spawn-failure.md). |
| `tests/keep.rs::signal_death_is_lost_only_when_kept` | `sdk:jvmCoreTest#PinnedCoreLifecycleEventsContractTest.keptProgramLossIsLostThenRestartedInPlace`, `sdk:jvmCoreTest#PinnedCoreLifecycleEventsContractTest.unkeptSignalDeathFinishesWithoutALoss` | A kept `sleep` killed by SIGTERM is `lost` with reason `signaled`, and the terminal that was not kept is `finished` with reason `exited`. Extra, promised by the schema rather than this row: the `lost` payload's null `exit_code`, `signal` 15, and null `finished_ms`, the `finished` payload's signal 15 and positive `finished_ms`, and the lost record's `live` state with a null `pid`, which the row never reads on a healthy replacement and the test reads only where a broken shell forces that window (`sdk:jvmCoreTest#PinnedCoreLifecycleEventsContractTest.keepOffFinishesALostTerminal`). | The SDK event model; the pending-input refusal the row also asserts; the holder-loss path. |
| `tests/keep.rs::lost_kept_terminal_restarts_in_place_in_its_last_folder` | `sdk:jvmCoreTest#PinnedCoreLifecycleEventsContractTest.keptProgramLossIsLostThenRestartedInPlace` | The row asserts the `restarted` event's `data.address` and then the record's `cwd`, `name`, `identity`, `cols`, `rows`, and `pid`; the test asserts the event's address and the record's new pid. Extra, promised by the schema rather than this row: the event carries the whole record, so the test also asserts its new pid, null `reason`, `keep` true, kept name, and 91x29 size. | The holder-kill path the row uses; the recorded `cwd`, `identity`, and kept environment; the SDK event model. |
| `tests/reconnect.rs::reconnect_completes_a_kept_replacement_whose_acknowledgement_was_lost` | `sdk:jvmCoreTest#PinnedCoreLifecycleEventsContractTest.keptProgramLossIsLostThenRestartedInPlace` | A `lost` for the terminal is followed by a `restarted` whose `data.pid` is the replacement and whose `data.reason` is null. | The dropped-acknowledgement fault, the 5 s adoption loop, and the holder cleanup the row uses; the SDK event model. |
| `tests/keep.rs::kept_terminals_close_only_on_exit_or_kill` | `sdk:jvmCoreTest#ChannelCoreInteropTest.keptProgramExitFinishesItsRecordAndClosesItsChannel`, `::keepTogglesLeaveTheChannelUsableUntilExplicitKill`, `::keptRunWithoutArgvStartsALiveShell` | The typed kept program finishes with reason `exited`. The keep replies toggle on, off, and on before typed kill reports `killed`. A kept run without a command starts a live shell with a positive PID. Separate assertions cover default and all-terminal listing and the attached channel's CLOSE transitions. `PinnedCoreLifecycleEventsContractTest.keepEventsFollowTheRecord` remains raw event evidence only. | CLI flag parsing, exit status, and JSON stdout. Neither keep recovery nor restart is part of this row. See the [keep lifecycle audit](../conformance/keep-lifecycle.md). |
| `tests/keep.rs::keep_off_on_a_lost_terminal_reports_it_finished` | `sdk:jvmCoreTest#PinnedCoreLifecycleEventsContractTest.keepOffFinishesALostTerminal` | A kept terminal lost with its holder reports `finished`/`holder_lost` when keep is turned off, in the reply, the `keep` event, the following `finished` event, and the record. | The SDK event model. |
| `tests/m2.rs::size_follows_the_last_active_typing_viewer` | `sdk:jvmCoreTest#PinnedCoreLifecycleEventsContractTest.sizeEventsFollowTheActiveViewer` | An active viewer attach at 100x30 and a viewer RESIZE to 90x20 each raise a `size` event with those columns and rows, and the record ends at 90x20. The `size` event payload is the schema's, not this row's assertion. | Typing and FOCUS leadership, the observer, the detach default, and the SDK event model. |
| `tests/foreground.rs::what_runs_in_a_terminal_and_where_is_on_its_record_and_evented` | `sdk:jvmCoreTest#PinnedCoreLifecycleEventsContractTest.foregroundEventsMatchTheRecord` | With the row's own `HC_FOREGROUND_MS=50` pin, a program that `exec`s `sleep 100` in a subfolder raises a `foreground` event whose `argv` is `["sleep", "100"]` and whose `cwd` is that folder, the record's `foreground` equals the event data, and the event has a positive pid and a non-empty name. | The row's shell-in-front assertions (`argv[0]` is `sh` and that record's `cwd` is the launch folder); the shell-root status rules in the other `foreground.rs` rows; the SDK event model. |
| `tests/m1.rs::title_changes_are_saved_shortly_after_not_right_away` | `sdk:jvmCoreTest#PinnedCoreLifecycleEventsContractTest.titleEventsFollowTheProgramTitle` | Typed `terminal.get` returns `spin 9` after the OSC 2 burst. The typed title event and the title after a graceful stop and reconnect are additional SDK evidence, not upstream assertions. | Partial. Neither the initial empty title in the private registry file nor its delayed update to `spin 9` is observed. A graceful stop flushes the registry independently. This witness does not close the `ghostty-vt` row. |
| `tests/m5.rs::wait_ends_when_work_stops_and_says_the_exact_word` | `sdk:jvmCoreTest#PinnedCoreWaitContractTest.waitEndsWhenWorkStopsAndSaysTheExactWord` | A wait started while the program reports `working` ends on the `done` report: `ended: true`, `reason: "status"`, `status: "done"`, and `turn: 1`. | The SDK `WaitResult` mapping. |
| `tests/m5.rs::a_wait_on_what_is_not_working_returns_at_once_and_a_timeout_is_a_check_in` | `sdk:jvmCoreTest#PinnedCoreWaitContractTest.waitOnWhatIsNotWorkingReturnsAtOnceAndATimeoutIsACheckIn` | A program that already reported `done` answers `ended: true`, `reason: "status"`, `status: "done"` without waiting for the 5 s timeout it was given; once `working`, `timeout: 0.5` is a check-in with `ended: false`, `reason: "timeout"`, and the current word `working`. | The row's 2 s bound is a wall-clock threshold and is not asserted; the SDK mapping stays open. |
| `tests/m5.rs::an_error_ends_an_output_wait_too` | `sdk:jvmCoreTest#PinnedCoreWaitContractTest.anErrorEndsAnOutputWaitToo` | With `output: "never printed"`, an `error` report ends the wait with `reason: "status"` and `status: "error"`. | The SDK mapping. |
| `tests/m5.rs::a_quick_flicker_is_not_missed` | `sdk:jvmCoreTest#PinnedCoreWaitContractTest.aQuickFlickerIsNotMissed` | A `blocked` word replaced by `working` in the same burst is the word delivered, so the reply carries `blocked` with `reason: "status"`. | The report's `kind` field and the SDK mapping. |
| `tests/m5.rs::a_program_that_never_reports_status_is_working_until_it_exits` | `sdk:jvmCoreTest#PinnedCoreWaitContractTest.aProgramThatNeverReportsStatusIsWorkingUntilItExits` | A program that never reports is not "not working": a `timeout: 0.5` check-in returns `ended: false`, `reason: "timeout"`, and a null `status`; after it exits the wait returns `reason: "exit"` and `exit_code: 4`. | The row's 500 ms non-completion sleep is replaced by the check-in, which needs no clock; the SDK mapping. |
| `tests/m5.rs::a_working_program_that_exits_ends_the_wait_with_exit` | `sdk:jvmCoreTest#PinnedCoreWaitContractTest.aWorkingProgramThatExitsEndsTheWaitWithExit` | A working program's exit ends the wait with `reason: "exit"`, `exit_code: 4`, and `turn: 1`. | The row's still-working non-completion check (no wall-clock threshold is asserted) and the SDK mapping. |
| `tests/m5.rs::exits_and_output_end_waits` | `sdk:jvmCoreTest#PinnedCoreWaitContractTest.exitsAndOutputEndWaits` | Text printed before the wait does not match it (a `timeout: 0.75` check-in says `timeout` and `working`); `idle` does not end an output wait; text printed after it ends the wait with `reason: "output"`, `status: "idle"`, and `turn: 1`; a later exit ends an output wait with `reason: "exit"` and `exit_code: 4`, and a wait on the finished terminal answers the same at once. | The CLI's `--output` presentation and the SDK mapping; the `status` and `turn` on an output end are the schema's promised current word and record, not this row's assertion; the at-once reply for a finished terminal is not timed. |
| `tests/m5.rs::a_wait_after_send_catches_the_turn_even_if_it_already_ended` | `sdk:jvmCoreTest#PinnedCoreWaitContractTest.aWaitAfterSendCatchesTheTurnEvenIfItAlreadyEnded` | After a send from one caller, a bare wait follows that send's turn: `ended: true`, `status: "done"`, `turn: 1`; asking again answers the same at once; `terminal.send` with `wait` returns that turn's end as `wait.status: "done"` and `wait.turn: 2`. | The row's 2 s bound and the at-once half of the repeat are not timed; the SDK `SendResult`/`WaitResult` mapping. |
| `tests/m5.rs::a_retry_after_a_timeout_still_waits_for_the_sent_turn` | `sdk:jvmCoreTest#PinnedCoreWaitContractTest.aRetryAfterATimeoutStillWaitsForTheSentTurn` | A wait during the sent turn with `timeout: 0.05` returns `reason: "timeout"`; the retry still ends on the sent turn (`ended: true`, `turn: 1`) although a newer turn is running by then. | The SDK mapping and the bookkeeping that clears a caller's send after a wait ends. |
| `tests/m5.rs::a_send_that_did_not_start_work_is_never_reported_finished` | `sdk:jvmCoreTest#PinnedCoreWaitContractTest.aSendThatDidNotStartWorkIsNeverReportedFinished` | `terminal.send` with `wait` on a program that reads the text but stays idle returns `started: false` and a wait with `ended: false`, `reason: "not_started"`, `status: "idle"`; a plain wait after it follows the sent turn to `done` and `turn: 1`. | The row's 500 ms observation and the SDK mapping. |
| `tests/m4.rs::interrupt_reports_what_it_observed` | `sdk:jvmCoreTest#PinnedCoreWaitContractTest.interruptReportsWhatItObserved` | A reporting program is pressed with `esc` and reports `stopped`, `still_working` when it never stops, and `exited` when it exits; a silent shell that gets its terminal back reports `stopped` with `ctrl+c`; a program that ignores INT reports `unknown` with `ctrl+c`; `terminal.send` to an exited terminal is `-32000`/`finished`. | The SDK mapping, the CLI exit code 11 that presents this refusal, and the shell-root status rules in the other `foreground.rs` rows. |
| `tests/m4.rs::keys_follow_the_programs_keyboard_modes` | `sdk:jvmCoreTest#PinnedCoreWaitContractTest.keysFollowTheProgramsKeyboardModes` | With application cursor keys on, `terminal.keys` writes `1b 4f 41 03 61` for `up`, `ctrl+c`, `a`; an unknown key name is `-32602`/`invalid_params`. | Kitty and legacy modifier modes beyond DECCKM, the CLI exit code 6 that presents this refusal, and the SDK `KeysResult` mapping. |

The event tests pin the intervals they depend on. Every event test that does not need foreground
facts sets `HC_FOREGROUND_MS` to 60 s, because the poll otherwise sends `foreground` facts that arrive
ahead of the fact a test reads; `foregroundEventsMatchTheRecord` pins it to the row's own 50 ms so its
fact arrives. Both pins are in the test source, not the environment. Nothing asserts a wall-clock
threshold. The title test waits for `spin 9` without requiring all intermediate titles. Its 20 s
deadline bounds the event read, not the registry save. A kept restart is awaited through the
fixture's 20 s reply deadline rather than timed. The 1.5 s retry interval at this pin is not asserted.

The [official evidence mapping](../../scripts/conformance/official-evidence.json) records the title
case as partial at Core `d21484342a1431b018f41e753b328ad049983649`. In `src/viewers.rs`, Core assigns
the live title, schedules a save, and emits the event. In `src/runtime.rs`, a graceful shutdown
saves and flushes the registry independently. A passing reconnect check therefore says nothing
about whether the background write was immediate or delayed. The official Rust test was not run.

The filter tests pin `HC_FOREGROUND_MS` to 60 s, and they have to. The foreground poll writes a
`foreground` event for every live terminal about twice a second, and `deliver_event` raises the
global `seq` before any filter runs, so a poll tick during a test moves the sequence gap a
subscriber sees even when its filter excludes that event. Measured on the pinned binary
(`.audit/kotlin-b-filters/probes/probe4.py`): with the poll at 100 ms and 150 ms of body time, the
document this unit expects at base+2 arrives at base+3 and the assertion fails; with the poll at
60 s it arrives at base+2. Pinning it keeps a loaded machine from making four passing tests pass
for the wrong reason. Filtering `foreground` out of the reads would not fix the sequence gap,
because the gap is global.

One pinned row in this unit stays open with no witness.
`crates/herdr-core/src/events.rs::a_document_reader_cares_about_a_lost_stream` asserts which
subscribers are told when a remote machine's stream is lost. That path
(`Core::documents_missed`) runs only for a machine connection, so covering it needs a fake SSH
target and stays in the transport layer.

The `children_of` filter and the record a newly matching `labels` event carries appear in no single
pinned row. `schema/README.md` promises both ("Only children of this terminal", and the `labels`
row's "plus `record` (the whole `Terminal`) when it newly matches your filter"), so
`sdk:jvmCoreTest#PinnedCoreEventsContractTest.childrenOfFiltersTerminalsAndNewlyMatchingRecordsArrive`
asserts them as extra wire evidence: only a terminal whose `parent` is the named one is snapshotted
and announced while the parent's own fact is filtered, a label filter excludes documents that still
raise the sequence, a terminal that newly matches arrives with its whole record, and a terminal that
leaves the filter still announces it without a record.

Wire behavior with no single upstream test row covers the attach `resumed` request and the CLOSE
reasons `killed` and `server_stop`. Two pinned documents promise it: the OpenRPC schema
`schema/hc.openrpc.json` (SHA-256
`bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`) describes `resumed` as "Back
after a dropped line: sets the size only once active again", and `schema/README.md` (SHA-256
`fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b`) says the CLOSE reason is
"as in the terminal record: exited, killed, server_stop, ...". The behavior is read in
`crates/herdr-core/src/viewers.rs`. Their Kotlin evidence is
`sdk:jvmCoreTest#PinnedCoreAttachContractTest.resumedViewerRejoinsWithoutSizeLeadership` (a `resumed`
attach gets a first paint and never leads, and a later plain attach does lead),
`::killedProgramClosesWithItsSignal` (`killed`, `signal: 1`, `exit_code: null`, positive
`finished_ms`), and `::serverStopClosesViewersWithServerStop` (`server_stop`, `exit_code: null`).
Every one stays open for the SDK mapping. The record-level `killed` assertions belong to
`tests/m1.rs::kill_hangs_up_then_escalates`, and the record-level `server_stop` assertions to
`tests/m1.rs::finished_terminals_and_ids_survive_server_stop`. The raw
`PinnedCoreSessionContractTest.finishedTerminalsAndIdsSurviveServerStop` remains a separate witness
for the wire results and process exit. The table above lists the typed SDK witnesses.

Mutation evidence for the covered assertions is in `.audit/kotlin-b-session/mutations/`: a
big-endian frame header and an ignored frame channel fail the framed test, and an ID on a
notification, a reordered event list, a numeric plain-mode channel, an event naming another
terminal, and a heartbeat with the default interval each fail their test.

The shared fixture now strips every inherited `HC_*` name and the SSH client/session names before it sets its own session and tree, so a developer's `HC_HEARTBEAT_MS`, `HC_FOREGROUND_MS`, `HC_SPAWN_MS`, or `HC_SESSION` cannot change a conformance run; a test that needs a timing pin passes it after the strip. `PinnedCoreFixtureEnvironmentTest` covers both rules.

Mutation evidence for the event, status, and server-stop assertions is in
`.audit/kotlin-b-events/mutations/` with its runner script and `run.log`: the idle turn, the
`reported` flag, a report's `progress`, the base64 `msg`, the replaced status record, the exit reset,
the second turn, the exit code, a flood too small to overflow the queue, the queue bound, an ID on a
notification, the final state arriving as an event or in a later snapshot, its sequence, and the
heartbeat sequence each fail their named test, and removing the `server stop` call fails the stopped-record test at the pid `check` in
`awaitGone`; the stopped record's state, reason, and null exit code, the surviving output, and both
terminal ids each fail theirs. All 21 fail their named test at an assertion or a `check`, not at
compile or setup, at the reviewed head.

Mutation evidence for the FACTS, FOCUS, history, `resumed`, reason, and terminal RPC assertions is in
`.audit/kotlin-b-terminal/mutations/` with its runner script and `run.sh` output: leadership after
FOCUS and after typing, the observer size, the FOCUS payload byte, the FACTS expectation, dropping
`resumed` and the fresh attach that does lead, the history base line, its count, its parameter, and
the no-history paint, the killed reason, signal, and null exit code, the server_stop reason, the stop
`stopped:true` reply, the idempotent second stop, the spawn kind and count, the exit code, hidden
count, address, kill signals, rm kind and address, name kinds, the invalid-name code, the dropped
empty label, the label filter count, and both read `complete` values each fail their named test,
switching the fixture's FACTS kind to AUTOMATIC_INPUT makes the facts payload reach a `cat`
program as input and fails the FACTS test, and sending a different payload as DATA stops the
positive control from finding it. The set was rerun at the final reviewed head; all 34 fail
their named test at an assertion, a `check`, or a comparison, not at compile or setup.

Mutation evidence for the file RPC assertions is in `.audit/kotlin-b-files/mutations/` with its `run.sh`
and one `m*.log` per mutation: the reply path, write byte count, `last` line, part offset, part text,
edit byte count, edit count, all-or-none, link target path, kept mode, link identity, temp entry,
dangling target, `not_found` kind, `not_text` kind, FIFO kind, 64 MB code, 8 MB code, relative cwd,
as-was output, duplicate count, overlap message, overlapping-find count, missing-old message,
empty-old code, empty-list code, four-line part text, empty-file first line, offset-past code,
reply-cap direction, over-cap kind, original-text matching, and the pinned two-edit pair each fail
their named test at an assertion, not at compile or setup. All 33 fail at the final reviewed head.

Attach evidence is in `.audit/kotlin-b-attach/mutations/`: a channel forced to 0,
`automatic_input` forced false, an exit code and a close reason read wrongly, a detach asserted to
carry a reason, an observer asserted to get DATA before RESIZE, swapped resize fields, a halved
window, a tightened no-replay bound, typing sent on the wrong channel, a big-endian credit, a
big-endian RESIZE, a flipped order assertion, and a changed paint marker each fail their named test.

Mutation evidence for the `lost`, `restarted`, `keep`, `size`, `foreground`, and `title` assertions is
in `.audit/kotlin-b-lifecycle/mutations/` with its `mutate.py`, one `m*.log` per mutation, and
`.audit/kotlin-b-lifecycle.mutations.log`: the lost kind, reason, null code, signal, and null finish
time, the restarted kind, address, new pid, null reason, keep, name, width, and height, the record's
pid, the unkept finish kind, reason, signal, finish time, state, and reason, the kept exit kind,
reason, and exit code, the keep reply, kind, payload, and record on and off, the lost kind and reason
after a holder kill, the lost record's live state and cleared pid, keep off's state, reason, event,
and record, the attach and resize size kinds, columns, and rows, the foreground argv, folder, pid,
name, and record, and the delivered and recorded title each fail their named test at an assertion.
All 53 fail at the final reviewed head, none at compile or setup.

Mutation evidence for the subscribe-filter and document assertions is in
`.audit/kotlin-b-filters/mutations/` with `mutate.py`, one `m*.log` per mutation, and
`.audit/kotlin-b-filters.mutations.log`: the exact-name silence, the absence of `terminal` on a doc
event, the doc version, the `jobs` silence, the empty-tail name, the plain channel (a missing key and
a JSON null are told apart), the document-only snapshot, the unfiltered snapshot's terminal,
document delivery to a terminal selection and its sequence gap, the document beside a terminal, the
second terminal fact, the document-only terminal count, that count's sequence, the both-kind
snapshot and its order, the address snapshot and delivery, the label snapshot, its first and second
sequence, the all-label rule, the error code and kind, the address and label event kinds, the later
event kind, the named document's name, the child snapshot, child delivery, its sequence, the
label-filter document gap, the leaving sequence, the newly matching record, and the leaving record
each fail their named test at an assertion. All 37 fail at the final reviewed head, none at compile
or setup.

The three ways `terminal.wait` refuses a request appear in no single pinned row. The committed
`terminal.wait` schema lists them, so `sdk:jvmCoreTest#PinnedCoreWaitContractTest.waitRefusesWhatItCannotWatch`
asserts them as extra wire evidence: an unknown terminal is `-32000`/`not_found`, and a negative
timeout or a wait with no target at all is `-32602`/`invalid_params`.

The wait, interrupt, and keys tests pin every interval they depend on, in the test source rather than
the environment. `HC_SETTLE_MS=0` and `HC_QUIET_MS=0` so an agent's send is delivered at once,
`HC_STARTED_MS=1500` is the window a send watches for the turn to start, and
`HC_FOREGROUND_MS=60000` keeps the foreground poll out of every read; the interrupt test pins it to
50 ms instead, because its shell case needs a foreground sample to gate on. Each timeout a test
passes (`0.05`, `0.5`, `0.75`, `1`, `2`, `5`, `10`) is the request's own parameter, and no assertion
is a wall-clock threshold. A wait that must end on a later fact runs on its own connection, because
two concurrent readers of one `connect` stream misroute their replies, and it is joined only after
the program is released. The 300 ms registration grace those tests use mirrors the pinned
`tests/m5.rs` helper's own pause. It is a grace, not an assertion, but two waits depend on it: a
flicker watched by a wait that subscribed too late is two `working` reports, and an output match
looked for after the text was printed never comes. Those are exactly the states the pinned rows
arrange with the same pause; the status, exit, and not-started waits return the same facts either
way. Two more assertions needed care: the rows' `elapsed < 2 s` bounds are replaced by the reply
itself, and the silent-program row's 500 ms non-completion check is replaced by a `timeout: 0.5`
check-in.

Mutation evidence for the wait, interrupt, and keys assertions is in `.audit/kotlin-b-wait/mutations/`
with its `mutate.py`, one `m*.log` per mutation, and `.audit/kotlin-b-wait.mutations.log`: the ended
flag, reason, exact word, turn, and terminal of a status end; the same-not-working answer, its word,
the check-in flag, reason, and word; the error word and its reason; the flicker word; the silent
program's ended flag, null word, exit code, and reason; the exit reason, code, and turn; the
pre-wait output's ended flag and word; the output reason, word, turn, exit reason, exit code, and the
finished reply; the send-turn word and turn, the repeat answer, and the send's own wait word and
turn; the retry's timeout reason, ended flag, and turn; `started`, `not_started`, its word, and the
plain wait that follows; each interrupt outcome and key, including the shell's `ctrl+c`, the deaf
program's `unknown`, and the finished-send code and kind; the key encoding, the unknown key's code
and kind; and the three wait refusals' codes and kinds, plus the flicker's reason, the plain wait's
turn, and the no-target kind that sit after the last mutation of their test. All 60 fail their named
test at an assertion, not at compile or setup, at the reviewed head.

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
