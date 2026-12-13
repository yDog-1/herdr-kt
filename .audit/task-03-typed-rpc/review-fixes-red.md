# Independent-review regressions, red

Review findings came from a read-only review of the diff at base `86702f9`.

## Result decoding

Before changing the decoder, `nix develop --command ./gradlew jvmTest --tests dev.herdr.sdk.session.ServerStatusRpcTest --no-daemon -PrpcPython=python3` ran the added tests and failed in the predicted cases:

- `statusDecodesUnsignedCountersBeyondUIntRange` threw `IllegalArgumentException` for a valid 64-bit counter above `UInt.MAX_VALUE`.
- `statusRejectsQuotedBooleanFields` failed because a quoted JSON boolean was accepted.
- `statusAcceptsIntegralJsonNumberSpellings` rejected integral values encoded as `3e0` and `7.0`.

## Generator strictness

Before adding the guards, `nix develop --command ./gradlew rpcCodegenTest --no-daemon -PrpcPython=python3` failed because these modified-schema fixtures were accepted by code generation:

- `StatusResult.uptime_ms.minimum = false` compared equal to numeric zero in Python.
- `server.status.paramStructure = "by-position"` did not block a generated named-parameter call.
