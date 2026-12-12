# SESSION-01/02 focused session evidence

## Pinned evidence

- Core tag `v0.1.23`, commit `d21484342a1431b018f41e753b328ad049983649`, as recorded in `upstream.lock`.
- `schema/README.md` SHA-256 `fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b`: plain JSON-RPC lines; successful `hello` with `framed:true` switches after its reply; channel 0 DATA carries framed RPC; channel-0 calls may run side by side.
- `crates/herdr-core/tests/m0.rs` at the same Core commit, SHA-256 `823aac74e7c69ba119c97a2585dc4f58ea7fe2ccf32caf9e435af1cbe957df86`: `plain_mode_speaks_json_rpc_lines`, `hello_switches_to_framed_mode`, and `connect_carries_the_protocol_over_stdio` are applicable basic-communication cases.
- Precondition: codec and byte-stream work is present at task base `a823a38` (`task/01-local-transport`).

## TDD record

- Red: with tests added before the session implementation, `nix develop --command ./gradlew jvmTest --tests dev.herdr.sdk.session.HerdrSessionTest --no-daemon` failed compilation with `Unresolved reference 'HerdrSession'` and `Unresolved reference 'RpcException'`. A non-Nix run failed earlier because JDK 17 was unavailable; that was environment setup, not Red evidence.
- Green: the same focused suite passes after implementation. It covers correlated concurrent plain replies, Core JSON-RPC errors without closing the session, framed hello transition, a framed notification in the same read as the hello line, and timeout/cancellation slot release with a late reply ignored.
- Review-fix Red: before repairs, the focused session suite failed because it accepted generation 2, sent connection-managed methods, left a caller hanging after read cancellation, and reused a partial-write connection. The targeted run reported failures in `rejectsUnsupportedProtocolGenerationBeforeUsingReadAheadFrames`, `rejectsConnectionStateChangingMethodsBeforeSendingThem`, `disconnectDuringCallFailsTheWaiter`, and `aPartialWriteFailureClosesTheConnection`. After repair, the targeted suite passed all 9 session tests.
- Previous full-gate run: `.audit/task-02-session/full-check-final.log` passed before the final Core interop test assertion edit. The latest current-head run is `.audit/task-02-session/full-check-current-fail.log`. Its test tasks pass; it then fails ktlint with two “Expected newline before '.'” errors at `HerdrSessionCoreInteropTest.kt:48`. Current test XML totals are 50 JVM tests, 4 skipped, 0 failures, and 0 errors. The skipped tests require a Core fixture and were not counted as Core evidence.
- Current pinned-Core check: `.audit/task-02-session/pinned-core-final.log` records the isolated lifecycle invocation and successful SDK session handshake in framed mode plus `terminal.list`. The matching XML report records exactly 1 test, 0 skips, 0 failures, and 0 errors. The lifecycle runner verifies official Core v0.1.23 archive SHA-256 `c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`, checks exact private HOME/XDG/Gradle paths and a unique `HC_SESSION`, then verifies the observed Core server PID exits.

## Still unverified

- Plain-mode notification delivery is not separately tested; read-ahead notification coverage exercises a framed notification after the switch.
- SESSION-03's full acceptance remains open: fresh reconnect state, remote cancellation behavior, and state-changing unknown-outcome behavior are not established here.

## Review remediation evidence

- **Integer syntax RED:** `nix develop --command ./gradlew jvmTest --tests dev.herdr.sdk.session.HerdrSessionTest.rejectsNonIntegerJsonNumberTokensForIdsErrorsAndGeneration --no-daemon` failed before the parser change. The XML failure said the call "was completed successfully with the result: <{}>" for a malformed integer token. The test sends malformed response IDs (`01` and `+<id>`), an error code (`01`), and malformed hello generations (`01` and `+1`).
- **Integer syntax GREEN:** the focused session suite passes after the parser checks each token against JSON integer syntax and its target range.
- **Hello marker RED:** the test runs `connect` on a queued dispatcher while the reader consumes the hello line and framed duplicate response. With the old response-routing implementation restored, the focused run failed at `assertFalse(closedBeforeReadAheadWasConsumed)`, proving the duplicate caused the session to close before the read completed. The repaired implementation consumes the marker under the session locks. The same test passes and a subsequent framed RPC succeeds.
- **Deadline RED:** the test holds the session registration mutex, starts a 30 ms RPC call undispatched, and asserts it times out before any request beyond `hello` reaches the transport. With the old implementation restored, the focused run failed with `TimeoutCancellationException` at the test's 500 ms outer bound because the call remained blocked outside its timeout. The repaired implementation puts registration, encoding, writing, and response wait inside the caller timeout. It takes the mode snapshot under `stateLock`, encodes after releasing that lock, and validates the mode before writing.
- **Close ordering:** the inherited test sampled `transport.closed` immediately after waiter failure. The assertion now awaits a `CompletableDeferred` close signal with a one-second bound. This removes the timing race from the assertion.
- **Formatting:** the previous full check failed ktlint in `HerdrSessionCoreInteropTest.kt`. `ktlintFormat` corrected the chained access, and the final `nix develop --command ./gradlew check --no-daemon` passed.
- **Full isolated Core:** `scripts/build-03/lifecycle.py --ready-timeout 15 --command-timeout 180 --workload-command nix develop --command ./gradlew jvmTest --tests dev.herdr.sdk.session.HerdrSessionCoreInteropTest --no-daemon` passed. It exercised Core v0.1.23 framed `hello` and `terminal.list`; the runner reported `server.status PID exited after server stop`.
