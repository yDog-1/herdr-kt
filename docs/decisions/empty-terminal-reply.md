# Empty terminal replies

`ChannelStream.writeAutomaticInput` sends no frame for an empty reply on an open stream. It still checks that the stream is writable, so a closed channel rejects the call and a failed stream rethrows its stored failure. `ChannelStream.write` is unchanged, including its handling of empty DATA.

The [pinned App implementation](https://github.com/herdrdev/herdr-app/blob/4e6c8b3b3a146925aeae9069d4c06d328c2c44a1/src/hc.rs#L606-L612) checks for empty input before selecting a frame kind. Its [`replies_are_tagged_only_on_capable_attach_channels` test](https://github.com/herdrdev/herdr-app/blob/4e6c8b3b3a146925aeae9069d4c06d328c2c44a1/src/hc.rs#L900-L922) expects no frame for an empty reply. The [pinned Core wire specification](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/schema/README.md#attach-streams) defines capability negotiation and the kind-6 payload. The empty-reply rule is SDK sender behavior, not a requirement on Core to reject empty frames.

## Evidence

Before the fix, `TerminalAutomaticInputTest.sendsNoFrameForEmptyAutomaticInput` expected `[]` but observed `[(6, 0)]`, a kind-6 frame with zero payload bytes. `AutomaticInputCoreInteropTest.confirmedAutomaticInputReachesRawTerminalUnchanged` observed the same extra frame with a passive recorder on the real transport. Typed `terminal.attach` and hello confirmed `automatic_input` against pinned Core v0.1.23. The raw terminal still received all 18 expected bytes, so terminal output alone did not detect the extra frame.

After the fix, the same mandatory Core test observes exactly these frames on the attached channel, in order:

| Kind | Payload (hex) |
| --- | --- |
| 6, AUTOMATIC_INPUT | `1b` |
| 6, AUTOMATIC_INPUT | `5b34383b32343b383074` |
| 0, DATA | `78` |
| 6, AUTOMATIC_INPUT | `1b5b306e00ff` |

The test sends an empty automatic reply between the DATA and final AUTOMATIC_INPUT writes. The recorder compares the complete outgoing bytes for those writes without changing any bytes sent to or received from Core. The scripted tests verify that an empty automatic reply fails after channel close and rethrows the stored session failure after session shutdown. They also verify that a regular empty write still sends DATA.

## Verification

```sh
python3 scripts/build-03/with_pinned_core.py -- ./gradlew check jvmCoreTest --no-daemon --rerun-tasks
python3 scripts/build-03/jvm_core_gate.py build/test-results/jvmCoreTest
```

Both commands passed. The fresh `jvmCoreTest` XML contains 133 passing required cases with no skips. Run the wire reporter from `07f6910a` with the unchanged manifest and the fresh XML:

```sh
mkdir -p .audit/pr28-wire
git show 07f6910a:scripts/conformance/wire_report.py > .audit/pr28-wire/wire_report.py
git show 07f6910a:scripts/conformance/junit.py > .audit/pr28-wire/junit.py
python3 .audit/pr28-wire/wire_report.py \
  --manifest scripts/conformance/wire-evidence.json \
  --results build/test-results/jvmCoreTest
```

The report exited 1 with nine passed obligations, two partial obligations, and incomplete inventory flags. `frame.automatic.core-receipt` passed. This evidence covers the capable attach path. It does not establish fallback interoperability or map the complete App test.
