# Non-negotiated automatic input

For #249 (part of #32), pinned Core v0.1.23 [S05](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/schema/README.md#L72-L85) requires both hello advertisement and attach confirmation before a viewer sends kind 6. Without both, it sends kind 0 (DATA), with legacy input activity semantics. The fixture uses one active viewer; it does not test size or display ownership, observer suppression, or duplicates from multiple intentional sends.

| Assertion | Evidence |
|---|---|
| The SDK does not negotiate kind 6 from attach `true` alone. | `AutomaticInputCoreInteropTest.fallbackDataReachesRawTerminalOnceWithHelloFeatureMasked`: the test transport verifies Core advertised `automatic_input` in its original hello and removes only that feature before passing the line to the SDK. The SDK sees no feature, and the untouched typed attach result is `true`. |
| One synthetic automatic reply emits exactly one fallback DATA frame, on the returned attach channel, preserving the payload. | The same test compares the complete bytes written after readiness: channel as `u32 LE`, kind `00`, length `06000000`, payload `1b5b306e00ff`, then only the ordinary DATA delimiter frame (kind `00`, length `01000000`, payload `0a`). An empty automatic write contributes no frame. |
| The raw child receives the synthetic reply once in the bounded exchange. | Real Core consumes those unmodified outgoing frames. The raw Python child reports its complete input through the DATA delimiter as `1b5b306e00ff0a`, so missing, changed, or repeated bytes before the delimiter fail. A second ordinary DATA turn returns exactly `6f6b0a`, checking for extra bytes carried into the next line. This is not a claim about arbitrary future input. |
| False or missing attach confirmation also selects DATA. | `TerminalAutomaticInputTest.fallsBackToDataWhenTheAttachReplyDoesNotConfirm` checks exact outgoing channel, kind, payload, and count with a scripted transport for each case. `fallsBackToDataWhenHelloDoesNotAdvertiseTheFeature` provides the analogous scripted control for hello omission. Neither script demonstrates Core receipt. |

The pinned local fixture cannot generate a native downgrade: [`api.rs`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/api.rs) puts `automatic_input` in the fixed hello feature list and returns `automatic_input: true` for a local attach. The pin's [relay path](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/remote/viewers.rs#L123-L155) can return false for an unsupported downstream hop. No such hop, older Core, or reconnect-induced downgrade is exercised here. The masked hello is test input, not an observed negotiation result from Core; only DATA delivery and raw-child receipt are real pinned-Core evidence. The wire obligation stays partial.

Run against the checksum-verified distribution in a disposable session:

```sh
python3 scripts/build-03/with_pinned_core.py -- ./gradlew jvmCoreTest --tests '*AutomaticInputCoreInteropTest' jvmTest --tests '*TerminalAutomaticInputTest' --no-daemon
```
