# TERMINAL-02 evidence

Scope: terminal-generated responses and size control at the SDK boundary — capability negotiation,
the non-negotiated fallback, multiple viewers, and the applicable official tests. TERMINAL-01
covered attach, raw input and output, resize, focus, display facts, and detach.

Pins: Core v0.1.23 at `d21484342a1431b018f41e753b328ad049983649`; wire spec `schema/README.md`
SHA-256 `fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b`; OpenRPC
`schema/hc.openrpc.json` SHA-256 `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`.
Client reference: App v0.1.21 `src/hc.rs` at `4e6c8b3b…`, SHA-256 `fb4ec4c2…`. The interop runs used
the official binary that `scripts/build-03/lifecycle.py` downloads and checksum-verifies from
`releases.herdr.dev`; the local record `/tmp/herdr-core-official-0123.V2SilE/herdr-core` has SHA-256
`10efdba04b80f46be9c13a68fc28f9293084456f778f60c49f1ed0e4e6eedbee` and reports `hc 0.1.23`.

## The wire facts this work is built on

The pinned spec (`schema/README.md`, "Attach streams") states the rule this item implements:

> Automatic query answers (including mode 2048 reports, kitty graphics and XTGETTCAP replies) use
> AUTOMATIC_INPUT, not DATA. Their bytes reach the program unchanged, including duplicates from
> multiple viewers, but do not take size/display ownership or reset the human quiet period. They
> follow the same input serialization as DATA. Tag replies at their source, never by inspecting
> their bytes. Arbitrary splits are valid. Cores advertise `automatic_input` in `hello.features`;
> `terminal.attach` confirms `automatic_input: true` only for a supporting path. Clients must
> require both before sending kind 6; absent/false means send DATA (legacy activity behavior). Old
> cores ignore unknown local frame kinds, so sending kind 6 without negotiation loses input.

Matched in the pinned sources and the App client:

- `crates/herdr-core/src/api.rs::terminal_attach` replies `automatic_input: true` for every path this
  Core supports, alongside `resize_notifications: p.observe && p.resize_notifications`.
- `crates/herdr-core/src/server.rs` dispatches kind 6 to `viewer_input(conn, ch, payload, true)` and
  ignores every unknown kind.
- `crates/herdr-core/src/viewers.rs::viewer_input` skips `touch` for an automatic reply, so it never
  takes size or display ownership and never counts as activity, and drops it entirely for an
  observing viewer; `crates/herdr-core/src/input.rs` `Gate::viewer_from` sets `last_human` and
  `held_human` only for human bytes.
- `crates/herdr-core/src/viewers.rs::apply_size` keeps the grid when either dimension is zero while
  the viewer has already been made active, and applies the leading active viewer's display before
  that size check; `viewer_facts` applies a display only for the leading active, non-observing
  viewer.
- App v0.1.21 `src/hc.rs::attach` records the channel only when `hello.features` contains
  `automatic_input` **and** the reply says `true`; `automatic_input()` picks `AUTOMATIC_INPUT` for a
  recorded channel and `DATA` otherwise. Its S11 tests
  `replies_are_tagged_only_on_capable_attach_channels` and
  `two_app_viewers_answer_queries_without_idle_size_theft` assert exactly that mapping and the
  no-idle-size-theft outcome.

The pinned wire spec has no kind 7 and the pinned OpenRPC has no `size_control` parameter, though
`docs/spec/protocol.md` lists a kind 7 `SIZE_CONTROL` and the App speaks it as a newer optional
capability. The SDK follows the pin, as `docs/spec/upstream.md` requires, and sends neither. Recorded
in [the size-control decision](../../docs/decisions/size-control-vocabulary.md).

## Red and Green

- `terminal-02-red.log` — the Red is the missing capability: `TerminalAutomaticInputTest` does not
  compile, `Unresolved reference 'writeAutomaticInput' on receiver of type 'ChannelStream'`.
- `terminal-02-green.log` — `TerminalAutomaticInputTest` (6 tests) passes once the capability is
  implemented. It covers the confirmed path (kind 6, exact payload, exact channel), both fallbacks
  (hello without the feature, attach reply false or absent), ordinary input staying DATA on a
  capable channel, duplicate replies forwarded unchanged, and a refused write after the channel
  ends.
- `terminal-02-mutations-unit.log` — five mutants of the new code, each killed by the test that
  states the rule: always-tag fails both fallback cases, never-tag fails the kind-6 and duplicate
  cases, skipping the hello check fails the hello fallback, ignoring the attach confirmation fails
  the attach fallback, and deduplicating replies fails the duplicate case.
- `terminal-02-mutation-interop.log`, `terminal-02-mutation-interop.xml` — the same fallback mutant
  (every automatic reply sent as DATA) run against the pinned Core: `automaticRepliesReachTheProgram
  UnchangedAndKeepTheLeaderSize` fails with `java.lang.AssertionError: expected:<80> but was:<100>`,
  because as DATA the reply counts as typing and steals size ownership. That is the pinned Core's
  own proof that kind 6 is what stops idle size theft.
- `terminal-02-interop-r1.log`, `-r2.log`, `-r3.log` — three consecutive isolated runs. `r1` ran
  `TerminalViewerControlInteropTest` alone (10 tests); `r2` and `r3` ran it with
  `TerminalCoreInteropTest` (4) and `ChannelCoreInteropTest` (2). Every run: 0 skipped, 0 failures,
  server PID observed and gone after `server stop`.

## Interop coverage

`TerminalViewerControlInteropTest` against the pinned Core, 10 tests:

- `automaticRepliesReachTheProgramUnchangedAndKeepTheLeaderSize`: a 100x30 leader and an 80x24 second
  viewer; the leader sends one in-band report twice; the program reads exactly both copies; the grid
  stays 80x24; the leader's display facts change nothing; its human DATA then moves the grid to
  100x30.
- `splitAutomaticRepliesKeepEveryByteAndLeaveTheSize`: one frame per byte, the leading ESC alone
  included, for an XTGETTCAP reply followed by a wide in-band report; the program reads every byte
  once in order; the 100x30 leader keeps the size; typing from the same viewer then takes it.
- `anObserverNeverSizesTheTerminalAndAViewerOwnsTheGrid`: a 73x19 terminal keeps its size with an
  observing viewer attached, ignores that observer's RESIZE, keeps 73x19 after the observer
  detaches, gives ownership to an active viewer at 90x20, keeps 90x20 on a 0x0 RESIZE, and follows
  the next real RESIZE to 120x40.
- `aZeroCellResizeTakesActivityWithoutChangingTheGrid`: a control query shows the default background
  while a non-leader viewer's facts are stored but not applied; after that viewer sends a 0x0 RESIZE
  the grid stays at the leader's and the program reads the new leader's background. That is both
  halves of the documented zero-cell rule.
- `inBandResizeReportsStayWithTheViewer`: the program enables DEC mode 2048; a viewer RESIZE moves
  the grid to 90x20 and the program reads nothing from Core; the viewer then sends its own report
  `ESC[8;21;90t`, which differs from the `ESC[8;20;90t` Core would inject for this grid, and that
  exact value is the only thing the program reads.
- `imageAnswersArriveBeforeTheCoreReplyAsAutomaticInputAndAsData`: in two rounds, the program sends
  a Kitty image query and DA1; the viewer answers the query, once as automatic input and once as
  DATA; the program's input log is exactly the answer followed by Core's DA1 both times. The pinned
  Core's DA1 wait after the query is 100 ms by default, and the answer leaves within it.
- `aViewerThatAnswersNoImageStillLetsTheProgramContinue`: the same program, no viewer answer; the
  program's input log is exactly Core's DA1, with no synthetic image answer.
- `aStalledViewerBlocksNobodyAndCatchesUpWithARepaint`: a viewer that never reads buffers no more
  than Core's 256 KiB window while an observer reads the 8 MB flood and its `|DONE|`; a
  `server.status` call on the same connection answers in under 1.5 s; the stalled viewer then
  reaches `|DONE|` with fewer than 6 MiB received.
- `viewersLearnWhenTheProgramEnds`: a program that exits 7 closes the viewer stream with
  `reason: exited`, `exit_code: 7`, and a later attach fails with error kind `finished`.
- `twoViewersReplyHalvesArriveInOrder`: two viewers each send one half of an OSC reply string as
  automatic input; the program reads the bytes in order, concatenated and unchanged, and neither
  reply takes size ownership.

`TerminalAutomaticInputTest` adds six scripted-transport cases and `TerminalFrameRoutingTest` gained
`ignoresViewerToCoreKindsOnAStreamChannel`: a kind-6 or unknown kind arriving from Core on a stream
channel is dropped and the next paint still arrives.

## Official test mapping

| Upstream test | Class | Kotlin coverage | Result |
| --- | --- | --- | --- |
| `crates/herdr-core/tests/m2.rs::size_follows_the_last_active_typing_viewer` | B | `automaticRepliesReachTheProgramUnchangedAndKeepTheLeaderSize`, `anObserverNeverSizesTheTerminalAndAViewerOwnsTheGrid` | pass |
| `m2.rs::an_observer_keeps_the_size_a_terminal_started_with` | B | `anObserverNeverSizesTheTerminalAndAViewerOwnsTheGrid` | pass |
| `m2.rs::in_band_resize_reports_belong_to_the_viewer_not_the_core` | B | `inBandResizeReportsStayWithTheViewer` | pass |
| `m2.rs::display_facts_do_not_take_size_leadership_from_an_active_viewer` | B | `automaticRepliesReachTheProgramUnchangedAndKeepTheLeaderSize` (FACTS step) | pass |
| `m2.rs::a_stalled_viewer_blocks_nobody_and_catches_up_with_a_repaint` | B | `aStalledViewerBlocksNobodyAndCatchesUpWithARepaint` | pass |
| `m2.rs::viewers_learn_when_the_program_ends` | B | `viewersLearnWhenTheProgramEnds` | pass |
| `crates/herdr-core/tests/viewer_activity.rs::automatic_replies_do_not_take_the_size` | B | `automaticRepliesReachTheProgramUnchangedAndKeepTheLeaderSize`, `splitAutomaticRepliesKeepEveryByteAndLeaveTheSize`, `twoViewersReplyHalvesArriveInOrder` | pass; the duplicate half is not adopted, see below |
| `viewer_activity.rs::image_answers_arrive_before_the_replies_after_them` | B | `imageAnswersArriveBeforeTheCoreReplyAsAutomaticInputAndAsData` | pass |
| `viewer_activity.rs::two_viewers_reply_once_per_image_query_even_when_one_is_late_or_detaches` | B | not implemented | blocked: the duplicate policy is unresolved in `docs/decisions/automatic-input-duplicate-replies.md` on the inventory checklist, which says to add coverage only after upstream clarification. The SDK side it states is covered: no deduplication, duplicates forwarded unchanged. |
| `viewer_activity.rs::a_viewer_that_shows_no_images_delays_replies_only_briefly` | B | `aViewerThatAnswersNoImageStillLetsTheProgramContinue` | pass; the 100 ms and 2 s bounds stay Core's, and the SDK imposes no timer |
| `crates/herdr-core/src/input.rs::a_different_viewer_cannot_finish_a_reply_string` | B | `twoViewersReplyHalvesArriveInOrder` | pass |
| `crates/herdr-core/src/input.rs::automatic_replies_preserve_the_human_quiet_gate` | C | `automaticRepliesReachTheProgramUnchangedAndKeepTheLeaderSize` proves the not-human half through size and display ownership | excluded with reason, see below |
| `crates/herdr-core/src/remote/tests.rs::automatic_input_requires_support_at_every_hop` | C for the relay hop | `TerminalAutomaticInputTest::fallsBackToDataWhenHelloDoesNotAdvertiseTheFeature`, `::fallsBackToDataWhenTheAttachReplyDoesNotConfirm`, which are the AND rule each hop applies | excluded with reason, see below |
| `crates/herdr-core/src/remote/tests.rs::automatic_input_survives_relays_but_not_a_capability_downgrade` | C for the relay hop | same two cases | excluded with reason, see below |
| `crates/herdr-core/src/viewers/tests.rs::resize_drags_serialize_nothing_without_observers_and_only_latest_when_stalled` | C | none | excluded with reason, see below |
| App v0.1.21 `src/hc.rs::replies_are_tagged_only_on_capable_attach_channels` | B | all six `TerminalAutomaticInputTest` cases | pass |
| App v0.1.21 `src/hc.rs::two_app_viewers_answer_queries_without_idle_size_theft` | B | `automaticRepliesReachTheProgramUnchangedAndKeepTheLeaderSize`, `twoViewersReplyHalvesArriveInOrder` | pass |

Exclusions, each with its reason:

- `automatic_replies_preserve_the_human_quiet_gate`, quiet-period half. The timer is Core's
  (`Gate::wait`, `quiet()` from `HC_QUIET_MS`, default 3 s). A black-box assertion would time
  `terminal.send`, and the isolated runner starts the Core server before the workload with a fixed
  environment, so the only way to shorten or lengthen that window is a `server.restart`, which the
  runner's `server.status` PID check forbids. The SDK-relevant half, that Core does not treat an
  automatic reply as human, is proven without timing: the same bytes take and do not take size and
  display ownership depending on the kind. `terminal_reply_strings_sent_as_typing_leave_no_draft`
  is also a Gate-internal test.
- The two relay-hop tests. They exercise a second Core through a relay. The SDK owns the per-hop
  rule they check, which is the AND of hello and attach confirmations, and a second machine is not
  available in the isolated runner.
- `resize_drags_serialize_nothing_without_observers_and_only_latest_when_stalled`. It asserts
  `prepare_repaints` coalescing of grids Core has not sent. Stalling the SDK caller does not stall
  those RESIZE writes, because RESIZE consumes no credit and the SDK keeps reading the socket, so
  the assertion is not observable through the SDK. The duty it implies — each grid before the paint
  that follows it — is TERMINAL-01's ordered-RESIZE test.
- `two_viewers_reply_once_per_image_query…`, as the blocked row above.
- `m2.rs::queries_are_answered_once_by_the_core_with_the_viewers_colors`,
  `m2.rs::a_late_viewer_gets_the_win32_input_request_the_program_made_at_start`,
  `m2.rs::a_stalled_viewer_never_prints_the_tail_of_dropped_image_data`, and
  `m2.rs::a_late_reply_from_the_viewers_terminal_never_reaches_the_program` assert Core-side query
  answering and stripping, first-paint continuation, image recovery, and the `hc attach` client's
  raw-mode cleanup. TERMINAL-01 covers display-facts and first-paint delivery; the others are not
  SDK wire contracts.

## The change

- `FrameKind.AUTOMATIC_INPUT = 6`. `HerdrSession.routeFrame` already ignores viewer-to-Core kinds
  arriving from Core; the comment now says an unknown kind is ignored, as the pinned Core ignores
  one from a viewer.
- `ChannelStream` records, per stream, whether kind 6 is negotiated, and
  `ChannelStream.writeAutomaticInput(bytes)` sends kind 6 when it is and DATA when it is not. It
  shares the DATA write guard, so a write after the channel ends fails like a write does. It neither
  inspects, buffers, nor deduplicates bytes, and the KDoc states what Core does with them, that
  Core drops automatic input from an observing viewer, that any non-attach stream takes the DATA
  path, and that it throws after the channel ends.
- `HerdrSession.openChannel` computes the negotiation for an attach stream as `hello.features`
  contains `automatic_input` **and** the reply's `automatic_input` is boolean `true`. Anything else
  is the legacy DATA path.
- `HelloFixtures.helloResult` gained a `features` parameter so a scripted hello can advertise the
  feature.

## Two test races the combined runs exposed

Both predate this change; the extra work in `openChannel` changed the timing that hid them.

- `TerminalCoreInteropTest::resizesTheGridAndTellsAnOptedInObserverFirst` attached the observer
  before reading the program's `|ready|` marker, so live output could arrive on the observer as DATA
  ahead of the RESIZE it expected. The first combined isolated run failed with
  `java.lang.AssertionError: Expected value to be of type <dev.herdr.sdk.session.ChannelEvent.Resize>,
  actual <class dev.herdr.sdk.session.ChannelEvent$Data>` at `TerminalCoreInteropTest.kt:103`
  (`terminal-02-interop.log` records the run's `12 tests completed, 1 failed`; the JUnit XML was
  replaced by the following green run). The pre-fix test does not reproduce that failure in
  isolation (`terminal-02-race-observer.log`) or in a later combined run
  (`terminal-02-race-observer-combined.log`), which is consistent with a timing race. The fix reads
  the viewer's marker before the observer attaches, so that output is in the paint; three combined
  runs pass.
- `ChannelRoutingTest::endsAStreamThatOutgrowsItsBuffer` raced the caller's read against the reader
  loop between two DATA frames, so the same bytes could either be read before the overflow or lost
  with it. At this head the pre-fix test failed in four of five isolated runs and again in the run kept as
  `terminal-02-race-overflow.log` / `.xml` (`SessionException: Channel 1 exceeded its 4-byte buffer`) because the accepted frame is unreachable once the stream fails. The
  test now lets a later RPC reply on the same connection prove both frames were routed first, then
  asserts the documented outcome, the stream ending with the buffer `SessionException`, and that
  the accepted three bytes stay queued behind it (`bufferedByteCount == 3`). The "one frame is
  always accepted" claim also stays with
  `TerminalFrameRoutingTest::acceptsOneFrameLargerThanTheBudgetBehindAQueuedResize`. This test is
  outside TERMINAL-02's subject; it is here because this item's timing change exposed it.

## Full check

`terminal-02-full-check.log`: `nix develop -c ./gradlew check` — 237 tests, 39 skipped (the
pinned-Core cases, which need the isolated runner), 0 failed, with `detekt`, `ktlintCheck`,
`rpcCodegenTest`, and `verifyRpcContracts`. JUnit XML: `TerminalAutomaticInputTest` 6/0,
`TerminalFrameRoutingTest` 13/0, `ChannelRoutingTest` 15/0, `TerminalViewerControlInteropTest` 10
skipped outside the runner.

## Review

`terminal-02-review.md` records the independent review, its findings, and the disposition of each.
