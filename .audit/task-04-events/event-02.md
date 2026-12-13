# EVENT-02 evidence

Status: green at the head this file describes. Full `./gradlew check`, the isolated pinned-Core
interop run, and the mutation check all pass. Two independent reviews ran on another model each, the
first on the initial head and the second on the first fixed head. Every finding from both is fixed
here, and the runs below were retaken at this final head. Nothing was committed by this work. The
change sits as the worktree diff on `task/04-events`.

Scope: what a caller observes when an `events.subscribe` subscription ends, how lost events are
resynchronized, what a fresh connection does after the old one ended, and how a plain connection and
a framed connection each carry calls beside a subscription.

Pins: Core v0.1.23 at `d21484342a1431b018f41e753b328ad049983649`; wire spec `schema/README.md`
SHA-256 `fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b`; official Linux x86_64
binary `10efdba04b80f46be9c13a68fc28f9293084456f778f60c49f1ed0e4e6eedbee` at
`/tmp/herdr-core-official-0123.V2SilE/herdr-core`. Pinned sources read at
`/tmp/herdr-core-inventory-task00` (`git log -1` = `d214843 chore: release 0.1.23`).

## The contract this item encodes

From `schema/README.md`:

- "`events.subscribe` replies with a snapshot … and, in framed mode, a channel; in plain mode the
  connection then carries only notifications."
- "A subscriber that falls behind gets `missed` with a fresh snapshot: drop events whose `seq` is not
  above it. `seq` restarts with each core process; take a fresh snapshot after reconnecting."
- "Subscribe before reading. Read documents after subscribing or reconnecting, a `missed`
  notification, or a remote machine reconnect: snapshots contain terminals only, not documents, and
  changes while disconnected are not replayed."

From `docs/spec/protocol.md`: "Define initial state and deltas, ordering, heartbeats, subscription
termination, resynchronization after reconnect, and handling of unknown events. Do not report a fully
synchronized state if events were lost." and "Do not treat a plain-mode connection dedicated to event
subscriptions as a normal RPC connection."

From the pinned Core source:

- `server.rs` `plain_events`: after a plain `events.subscribe`, the connection's further lines are
  read and discarded (`n = read.read_line(&mut ignored)` then `continue`), while notifications and a
  `heartbeat` every `HC_HEARTBEAT_MS` keep flowing.
- `server.rs` read loop: a client CLOSE on any channel runs `core.detach(conn, Some(ch))` and answers
  `out.close(ch, b"")`, an empty CLOSE. Core sends no other CLOSE on an event channel. A connection
  end removes the subscription with `core.detach(&conn, None)` and no frame.
- `server.rs` awaits each ordinary plain call and writes its reply before reading the next line, so a
  request still pending when the subscribe reply routes was written after the subscribe line.
- `events.rs` `Sink::Plain` and `PLAIN_QUEUE = 1024`: a plain subscriber that fills Core's queue gets
  `missed` instead of a backlog, and Core drops a client whose write blocks for 30 s.
- `events.rs` `Events { seq }` lives in the in-memory `State`, so a new process starts at `seq` 0.

## Wire facts, observed before the SDK test was written

`wire-probe-02.py` drives the pinned binary with an isolated `HC_SESSION`, `HOME`, and XDG tree under
`/tmp`, a 1 s `HC_HEARTBEAT_MS`, and plain and framed connections side by side. `wire-probe-02.log`
records the run:

| Fact | Observed |
| --- | --- |
| Plain subscribe reply | `{"channel": null, "seq": 0, "terminals": []}` and no channel to route |
| A call sent after the plain subscribe reply | `plain reply to the call sent after subscribe False`, while `plain notifications after the call ['event', 'heartbeat']` kept arriving |
| Framed subscribe | `{"channel": 1, "seq": 2, …}` and `terminal.list` answered on channel 0 beside it |
| The client's CLOSE on the event channel | `event channel close echo b''` |
| `server restart` | `old connection after restart core closed the connection` |
| The new process's snapshot | `seq restarted with the process True before 2 after 0`, and the terminal survived: `['t1']` |
| Cleanup | `server stop` returned `{"stopped":true}`, `server pid … exited True`, probe tree removed |

The probe started and stopped its own Core. It did not touch any other session's socket.

## Design

The data shape is a sealed ending plus a typed exception, so a caller can tell "this subscription is
over, and why" from "this read failed", and can decide to reconnect:

```kotlin
public sealed interface SubscriptionEnd {
    public class ClosedByCore(public val reason: ChannelCloseReason?) : SubscriptionEnd
    public class SessionEnded(public val cause: Throwable) : SubscriptionEnd
}
public class SubscriptionEndedException(public val end: SubscriptionEnd, cause: Throwable? = null) : SessionException
```

- `ChannelNotificationSource` (framed) turns `ChannelEvent.Closed(reason)` into
  `ClosedByCore(reason)`, keeping Core's payload, and translates the session's own failure into
  `SessionEnded` through `endedIfSessionOver`.
- `SessionNotificationSource` (plain) does the same translation for the session queue, so a dropped
  connection and a filled queue both surface as an ending carrying the failure that caused it.
- A decoder failure on this subscription's own read stays a plain `SessionException` and leaves the
  session open. A malformed JSON-RPC envelope, or a plain-mode over-limit line, goes through the
  session reader and ends the session, so the subscription reports `SessionEnded` for it. Tests pin
  both halves, and M11 proves the second one is not quietly produced.
- `HerdrSession` records `plainSubscriptionOwnsConnection` where its channel policy already knows the
  method and the mode (`openChannel`, `WHEN_PRESENT`, plain). `registerRequest` refuses every later
  call with `PlainSubscriptionOwnsConnectionException` before writing it. When the flag flips, every
  request still pending except the subscribe reply itself is failed at once with the same type,
  because Core reads plain lines one at a time, so those requests were queued behind the subscribe
  line and can never be answered. `outcomeFailure` reports that failure as itself instead of wrapping
  it in `RpcOutcomeUnknownException`, because the outcome is known. A call Core answered before the
  subscribe reply keeps its result, and the session's own late-reply recovery covers it even if the
  flag flip reached it first.
- `close()` returns once the session has ended, before it touches the close action, because a framed
  stream this session ended rethrows its failure when closed. While the session is live, a plain
  subscription throws `PlainSubscriptionOwnsConnectionException`, since plain mode has no
  unsubscribe.
- `SessionLimits.maxQueuedNotifications` publishes how many notifications the session buffers for a
  caller that has not read them, accepted from 1 to 65536 and defaulting to 64. A plain subscription
  reads through that queue, so a caller that reaches the bound ends its subscription and
  resynchronizes by reconnecting. The overflow message names the configured limit. The setting only
  decides how much this SDK buffers. Core's own 1024-line plain backlog is a separate queue, and its
  `missed` notification arrives when Core falls behind, which this bound neither causes nor prevents.
  The SDK never fabricates a snapshot from a partial event stream.

Alternatives rejected:

| Shape | Why not |
| --- | --- |
| Return `null` from `receive()` at the end | Cannot carry Core's close reason or the failure that ended the session, and every caller must branch on a sentinel |
| Add `suspend fun awaitEnd()` beside a throwing `receive()` | Two observation APIs for one fact. The exception already delivers the end and its cause |
| Raise the SDK queue to a value chosen to sit above Core's 1024 | The two queues are not coupled by the contract. Core's `missed` depends on Core's own queue filling behind a blocked socket write, so a larger SDK limit would not make it arrive. The limit is published instead, with what it does and does not control |
| Refuse plain `events.subscribe` altogether | The contract offers plain subscriptions and EVENT-01 implements them. The item is to make the connection's one-way state explicit, not to remove the mode |

## Red and Green

| Behavior | Red | Green |
| --- | --- | --- |
| Termination is a typed end that keeps Core's close reason | compile Red: `event-02-compile-red.log` shows the unresolved `SubscriptionEnd` type this test file is written against | `event-02-termination-green.log` (`EventSubscriptionTerminationTest`, 16 tests, 0 failures) |
| `close()` returns after the session ended, and a plain live one throws | `mutation-event-02.log` M5 | `event-02-termination-green.log` |
| Later calls on a plain subscribed connection are refused, unwritten | `mutation-event-02.log` M1 and M2 | `event-02-termination-green.log`, with only `hello` and `events.subscribe` written |
| A call already written when the subscribe reply arrives fails at once | `mutation-event-02.log` M10, where the call waits out the 20 s request timeout instead | `event-02-termination-green.log` |
| A call answered before the subscribe reply keeps its result | a lock on the pinned ordering, and the session's late-reply recovery also covers a flag flip that reached it | `event-02-termination-green.log` |
| The queue limit is the caller's limit | `mutation-event-02.log` M6 | `event-02-termination-green.log` |
| A session end carries its cause and is reported again on the next read | `mutation-event-02.log` M3 | `event-02-termination-green.log` |
| An empty CLOSE is a close, not an unreadable reason | `mutation-event-02.log` M8 | `event-02-termination-green.log` |
| Buffered notifications stay readable before the end is reported | `mutation-event-02.log` M9 | `event-02-termination-green.log` |
| Framed mode keeps calls working beside the subscription | `mutation-event-02.log` M7, where the plain refusal overreaches into framed mode | `event-02-termination-green.log` |
| A decoder failure is a failed read, not an ending, and the session stays open | `mutation-event-02.log` M11, which reports it as an ending | `event-02-termination-green.log` |
| A malformed plain envelope ends the session with its cause | `mutation-event-02.log` M3 and M11 | `event-02-termination-green.log` |
| A new session starts from its own snapshot and the old floor does not leak | the scripted case has the ended subscription apply 41 and the new one accept 1, so a carried floor would drop that event | `event-02-termination-green.log` |

- `event-02-compile-red.log` — the first Red. The test file names types that did not exist yet, so
  `:compileTestKotlinJvm` fails with `Unresolved reference 'SubscriptionEnd'`. The log reproduces it
  without touching this worktree: a throwaway copy at `/tmp/event-02-red-copy` held the finished test
  file and the `HEAD` sources (`git show HEAD:…`), where the same unresolved references appear. The
  original first run printed the same failure before any implementation existed.
- The behavioral Red is `mutation-event-02.log`. It removes one behavior at a time from the finished
  code, which is stronger evidence than removing all of them at once.

## Mutation check

`mutate-event-02.py` applies one textual mutation at a time to the two edited sources, runs
`EventSubscriptionTerminationTest`, reads the failing test names from JUnit XML, restores the file,
and finally proves both files are byte-identical to their originals. `mutation-event-02.log`:

| Mutation | Effect | Failing tests |
| --- | --- | --- |
| M1 | a plain subscription no longer marks the connection | `aPlainSubscriptionRefusesLaterCallsWithoutWritingThem` |
| M2 | later calls are sent on a plain subscribed connection | `aPlainSubscriptionRefusesLaterCallsWithoutWritingThem` |
| M3 | a session end is reported as a plain failure | six cases, the two `close()`-after-end cases and the malformed-envelope case among them |
| M4 | Core's close reason is dropped | `coreCloseCarriesItsReason` |
| M5 | `close()` rethrows after the session ended, in both modes | `framedCloseAfterTheSessionEndedReturns`, `plainCloseAfterTheSessionEndedReturns` |
| M6 | the public notification limit is ignored | `thePlainBacklogLimitIsTheSessionsPublicLimit` |
| M7 | framed subscriptions also take the plain refusal | eight cases, `aFramedSubscriptionLeavesTheConnectionFreeForCalls` among them |
| M8 | an empty CLOSE is treated as unreadable instead of a close | `anEmptyCoreCloseStillEndsTheSubscription`, `detachingReportsTheEchoedCloseAndEndsTheSubscription` |
| M9 | notifications buffered before the end are dropped | `thePlainBacklogLimitIsTheSessionsPublicLimit` |
| M10 | a call written before the plain subscribe reply is left to time out | `aCallWrittenBeforeThePlainSubscribeReplyFailsAtOnce` |
| M11 | a decoder failure is reported as an ending | six cases, `aKnownEventMissingAPinnedFieldFailsTheReadWithoutEndingTheSession` among them |

11 mutations, 11 killed, 0 survived, sources restored byte-identical.

One mutation was tried and removed: failing the subscribe reply along with the discarded calls. It
survives because the session's own late-reply recovery returns the routed reply even when its waiter
was completed early, so it is not a gap in the tests.

## Independent reviews

Two reviews ran, each on another model with no rights to write.

Round one (`openai/gpt-6.2-sol`, on the initial head) reported six findings. All six were fixed, and
round two checked the fixes.

Round two (`openai/gpt-6.2-astra`, on the first fixed head) confirmed F2, F3, F5 (except a residue),
and F6 fixed, and reported:

| Finding | Disposition |
| --- | --- |
| R1: framed `close()` after a session end rethrows the session failure, because the close action runs before the session check. F1 was only half fixed | Fixed. `close()` checks the session before any action, and both `plainCloseAfterTheSessionEndedReturns` and `framedCloseAfterTheSessionEndedReturns` pin it. M5 kills both |
| R2: "raising the limit above 1024 lets Core's `missed` arrive" is false. Core's `missed` depends on its own queue filling behind a blocked socket write, which the SDK's always-draining reader does not cause or prevent | Fixed in the KDoc, the checklist, and the design table. The text now says the limit only decides how much this SDK buffers, and that Core's backlog is separate |
| R3: the corrected decoder-versus-ending distinction was not falsifiable, because `SubscriptionEndedException` is a `SessionException` | Fixed. The over-limit test now asserts the failure is not an ending and the session is open, and new cases cover a known event missing a pinned field and a malformed plain envelope. M11 proves the distinction |
| R4: nothing covered a call Core answered before the subscribe reply, which must still return its value | Fixed with `aCallAnsweredBeforeThePlainSubscribeReplyStillReturns`. The code also recovers through the session's late-reply path if the flag flip reached the waiter first |
| R5: `assertEquals(41uL, lastSeq)` compared a local to the literal asserted just above | Fixed. The assertion is gone. The two subscriptions' own numbers carry the case |
| R6: the 252-test count was not in the check log | Fixed. `event-02-test-tally.txt` records the per-class counts from the check run, and `tally-event-02.py` regenerates it from the JUnit XML |

Round one also reported no defect in the termination model and no defect in the flag's placement for
methods other than `events.subscribe`. Round two found no contract risk beyond R1 and no wrong
failure, lost reply, or leak in the in-flight path.

## Pinned-Core interop

`EventsTerminationCoreInteropTest`, 3 tests, run through `scripts/build-03/lifecycle.py` with
`TMPDIR=/tmp` and the runner's isolated `HC_SESSION` and XDG tree.
`events-termination-core-interop.log` and `events-termination-core-interop.xml`:

- `aFramedSubscriptionLeavesChannelZeroAnsweringCalls` — `server.status` and a second `terminal.run`
  are answered beside a live subscription, and the subscription still delivers both `created`
  events.
- `aPlainSubscriptionCarriesOnlyNotificationsAndRefusesCalls` — a plain subscription sees `created`
  from a terminal started on another connection, refuses `terminal.list` locally without sending it,
  and reports `SessionEnded` once the session closes.
- `aNewSessionResynchronizesAfterTheOldConnectionEnded` — the old subscription ends with
  `SessionEnded`. The new session's fresh snapshot carries the terminal that outlived it and orders
  the next event above the new snapshot.

`EventsCoreInteropTest` (3 tests) ran in the same JVM and stayed green. The runner printed
`observing server.status PID 911888` and `server.status PID exited after server stop`, so the interop
Core was stopped and verified rather than leaked.

## Full check

`event-02-check.log`: `./gradlew check --rerun-tasks` under `nix develop` (JDK 17 toolchain),
including `rpcCodegenTest`, `verifyRpcContracts`, `detekt`, and `ktlintCheck`, exited 0 with `BUILD
SUCCESSFUL`. `event-02-test-tally.txt` reads the JUnit XML from that run: 256 jvm tests, 0 failures,
0 errors, 42 skipped. The 42 skipped include the pinned-Core classes, which `check` cannot run
without an isolated Core. The interop run above is their evidence. `event-02-lint.log` records
`ktlintCheck detekt` green at the same head.

## Limits recorded, not claimed

- A plain subscriber that reaches the SDK bound ends its subscription. Core's `missed` snapshot for
  a plain subscriber that falls behind Core's own queue is handled when it arrives, and EVENT-01
  tests that with a scripted transport. A slow-consumer load test and the repaint thresholds remain
  CHANNEL-02.
- A subscription does not reconnect or resubscribe by itself. The spec says every reconnect is a new
  session with fresh channel numbers, capabilities, and credits, and SESSION-03 owns the no-retry
  rule. Resynchronization is the caller's new session plus `Events.subscribe`.
- `server.restart` was exercised on the wire probe only, against its own isolated Core, so the Gradle
  interop run keeps the runner's server-stop check meaningful.
- A plain connection's later lines are discarded by Core, so no SDK test can observe a request that
  Core swallowed before this change. The in-flight rule is proved against the SDK boundary and the
  wire probe, not by watching Core drop a line.
