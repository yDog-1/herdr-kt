# CI fix for run 49169481981

Run: https://github.com/yDog-1/herdr-kt/actions/runs/49169481981 (head `895a02a`, JDK 17).
Result: 220 tests, 2 failed, 29 skipped.

- `ChannelRoutingTest.endsAStreamThatOutgrowsItsBuffer` failed with
  `SessionException: Channel 1 exceeded its 4-byte buffer` raised inside `session.call(...)`, so the
  expected assertion was never reached.
- `TerminalFrameRoutingTest.rejectsAResizeOfTheWrongLength` failed with
  `AssertionError: actual value is null` at the `messagesOf(failure)` check.

## Cause

Both failures were nondeterministic on this branch before the fix. The session reader runs on its
own dispatcher, so a test that scripted frames into the same read as an RPC reply raced that reader.

- The overflow test scripted `abc` and `def` straight after the attach reply, then called `stream.receive()`
  straight after `terminal.attach` returned. When the reader had already queued both frames, the
  overflow failed the session before the caller read anything, so the failure surfaced on the next
  call instead of on `receive()`.
- The RESIZE and CLOSE tests scripted a malformed frame after the attach reply for the same reason.
  When the reader failed the session before `session.stream(1)` ran, `channelZeroResult` completed the
  call with an error whose message was not the frame diagnostic the test asserts. Run 49128568034
  failed `rejectsAnUnreadableClosePayload` this way.

Measured on this host with the JDK 17 toolchain: `rejectsAResizeOfTheWrongLength` failed 1 run in 3 and
`endsAStreamThatOutgrowsItsBuffer` failed on the first run. Sixteen runs of the changed cases after the
fix passed.

## Change

Tests only. The malformed CLOSE and RESIZE frames, and the second overflow DATA frame, are now pushed
through `ScriptedTransport.respond` after the attach call returns. The overflow test waits for a
`server.status` reply scripted after both DATA frames, so the reader must queue both before the
session can fail.

## Verification

- `build/channels-ci-focused.log`: ten consecutive runs of the three changed cases, all exit 0. The
  CLOSE case also passed all ten, which is why one observed failure in three runs was enough to fix it.
- `build/channels-ci-repeat-1..6.log`: six consecutive runs of `ChannelRoutingTest` and
  `TerminalFrameRoutingTest`, all exit 0.
- `build/channels-ci-check.log`: `./gradlew check --rerun-tasks` under `nix develop` with
  `JAVA_HOME` set to the JDK 17 store path, 220 tests, 0 failed, 29 skipped (the pinned-Core cases),
  detekt, ktlint, and `verifyRpcContracts` clean.
