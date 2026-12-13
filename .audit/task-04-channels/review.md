# Independent review of CHANNEL-01

Reviewer: a fresh `pstack:poteto-agent` that did not write the change, model `openai/gpt-6.2-sol`,
read-only. It read the diff, the pinned wire spec, the pinned Core sources, and ran the unit suite plus
its own scratch harness in a `/tmp` copy.

## Findings and disposition

| # | Finding | Disposition |
| --- | --- | --- |
| 1 | The per-stream bound was 32 frames, so a fast reader lost bytes: 35 one-byte frames in one read delivered 32 and failed the stream. The frame count has no relation to Core's byte limits. | Fixed. The buffer is bounded by bytes (`SessionLimits.maxBufferedStreamBytes`, default 4 MiB, Core's own backlog threshold) and always accepts one frame, so a legal single frame larger than the budget still arrives. Regression test `keepsEverySmallFrameThatArrivesInOneRead` sends 200 one-byte frames in one read and `endsAStreamThatOutgrowsItsBuffer` proves the byte bound with a 4-byte limit. |
| 2 | `deliverClose` overwrote a real reason with a later empty close. | Fixed. The first reason wins. `ignoresDataThatArrivesAfterCoreClosedTheChannel` covers a close followed by late data. |
| 3 | `ended` conflated "Core closed" with "failed", so `close()` reported success on a dead session. | Fixed. A terminal failure is kept and rethrown by `close()` and `write()`. `failsOpenStreamsWhenTheSessionCloses` now requires `close()` to fail. |
| 4 | An incoming RESIZE is dropped, yet `terminal.attach` accepted `resize_notifications: true` and Core confirmed it, so a caller got paints with no grid updates and no diagnostic. | Fixed for this phase. The session refuses the opt-in before sending, with `UnsupportedRpcFeatureException` naming the method and feature; routing RESIZE onto a stream is TERMINAL-02's work. `refusesAnOptInThisSessionCannotHonour` checks the error and that nothing was sent. |
| 5 | The detach deadline reuses `requestTimeoutMillis` without saying so. | Documented on `ChannelStream.close`. |
| 6 | Nothing tied the session's channel table to the schema, so binding `events.subscribe` later would kill the session on its first DATA frame. | Fixed. `RpcSurfaceContractTest.theSessionRoutesExactlyTheBoundMethodsThatNameAChannel` derives the channel-naming methods from the pinned schema and requires the table to equal them minus the refused methods. A mutation of the table to `emptySet()` made it fail (`channel-table-mutation.log`). |
| 7 | Untested claims: reused channel number, close on an unregistered channel, malformed close payload, close on channel 0, late data after close, buffer overflow, write after close. | Fixed. Each has a test. |
| 8 | `assertNotNull(failure.message)` always passed. | Fixed. The test now asserts the failure message text. |
| 9 | The evidence README cited JUnit XMLs that did not exist yet. | Fixed. The XMLs are in this folder from the final runs. |

## What the reviewer verified by running

The 7 original unit tests at the pre-fix head, and, in a `/tmp` copy, the overflow, the null-reason
overwrite, the silent RESIZE drop, and that late DATA after a close is ignored. It also confirmed the
lock order (`writeLock -> stateLock`, `transportCloseLock -> stateLock`), that no critical section
suspends, and that channel delivery never suspends in a way that could block unrelated RPCs.

## What the reviewer accepted

A malformed close payload failing the session matches how the file treats every other Core contract
violation. The reused-channel guard is unreachable against the pinned Core because channel allocation is
monotonic per connection, but it is still checked.
