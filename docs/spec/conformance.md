# RPC and protocol conformance

These checks are mandatory for release. Derive the SDK-facing contract from the pinned official schema and specification, cross-checked against the pinned implementation, tests, and official binary. Do not substitute an SDK-maintained selection of supported methods. Conformance is version-scoped SDK correctness and interoperability, not a certification of Core internals. Record discrepancies and version-specific limitations as described in the [upstream source policy](upstream.md). An unresolved discrepancy blocks only the affected contract or release claim, not independent work. Mandatory checks that remain unresolved do not pass.

## Public typed RPC bindings

Extract the official RPC method set `E` from the pinned OpenRPC document. Independently derive `A` from the public typed RPC bindings clients can call. Inspect public symbols, callable bindings, and routing. Do not derive `A` solely from generated method-name constants.

Require `E - A` and `A - E` to be empty, reject duplicate names in either source, and fail on an empty or corrupt schema. Put SDK convenience APIs in a separate namespace. The following illustrates the set check. Choose the extraction method during implementation.

```kotlin
@Test
fun everyOfficialRpcHasATypedBinding() {
    val official = readPinnedOpenRpc().methods.map { it.name }
    val actual = inspectCallableTypedBindings().map { it.rpcName }
    assertTrue(official.isNotEmpty())
    assertEquals(official.size, official.toSet().size)
    assertEquals(actual.size, actual.toSet().size)
    assertEquals(official.toSet(), actual.toSet())
}
```

Call every binding against a recording transport or test server. Verify the emitted method name, parameter structure, and typed result decoding. Empty functions and exception-only stubs do not count.

## Parameter and result contracts

Walk each method's `params`, `result`, and referenced schemas. Verify required and optional fields, explicit nulls, defaults, enums, types, nested values, composition, and boundaries. Validate the OpenRPC document against its metaschema separately from JSON Schema validation of individual RPCs.

For every method, validate outgoing JSON with an independent schema validator. Test result decoding against the official schema and known valid and invalid fixtures. Verify JSON-RPC envelopes and official error information. Preserve the meaning of supported types and constraints.

Use independent extraction or validators so the generator and tests cannot pass on the same mistake. Use fixtures whose expected values do not come from the generator under test. Prove that the coverage check fails on a newly added schema method, a missing generated API, an incorrect method name, and an incorrect type.

## Real-server RPC behavior

Exercise every RPC through its public SDK binding against the pinned official Core binary in at least one integration test. Include successful and relevant failure cases as a rule. Verify results, required side effects, and state changes needed to prove SDK behavior and interoperability. The existence of a response or absence of an exception is not sufficient. Do not require a test to independently prove a Core-only invariant merely because an RPC exposes it.

Prepare any prerequisite sessions, terminals, files, or channels. For a method gated by an OS or capability, test success in a supported environment and the error separately in an unsupported one. An unavailable environment leaves the supported case unverified. An explicit unsupported error is not the same as an unimplemented SDK method.

Run destructive operations such as `server.stop` in a dedicated isolated session. Control ordering and cleanup so the operation cannot affect other tests. Follow the [security rules](security.md). Add integration tests with each RPC, not in a later conformance sweep.

Record expected and passing method names. Exclude failed, unrun, skipped, and mock-only cases from the real-server pass set.

## Frame, event, and capability contracts

Maintain a separate inventory under `conformance/` for client-applicable frame kinds by direction, event types, capability flags, and stream state transitions. Derive it from pinned S05, related types, and official implementation. Keep it separate from the OpenRPC method inventory.

Map every entry to tests for direction, payload format, bounds, negotiation, state transitions, backward compatibility, and unsupported behavior. Update the inventory using specification, code, and test diffs when changing the pin. Do not compare hard-coded totals instead of checking the entries.

For [issue #1](https://github.com/yDog-1/herdr-kt/issues/1), verify capability negotiation, `AUTOMATIC_INPUT` framing, byte preservation, ordering, and fallback at the SDK boundary. Test interoperability with the pinned official Core binary where relevant. The SDK must not deduplicate replies. Core's duplicate-suppression algorithm is not an SDK guarantee. Track the upstream documentation discrepancy separately.

For [issue #2](https://github.com/yDog-1/herdr-kt/issues/2), decode `CoreInfo.id` faithfully as an opaque string without assumptions about clone or reset triggers. If the SDK implements identity-dependent caching or reconnection, test its response to a changed ID. Core's machine-ID detection, state cleanup, and ID generation are not SDK acceptance criteria. Neither issue blocks unrelated SDK work.

## Coverage and reporting

Derive denominators from the pinned schema or audited inventory. Do not hard-code counts.

| Metric | Gate |
| --- | --- |
| Public typed RPC implementation coverage | 100% |
| RPC parameter and result contract test coverage | 100% |
| Real-server RPC behavior test coverage | 100% |
| Client-applicable frame contract coverage | 100% |
| Event type support and verification | 100% |
| Client-applicable capability contract coverage | 100% |
| SDK-relevant assertions in applicable official tests, classes A and B | 100% pass |
| Failed, unrun, or skipped mandatory tests | 0 |

For example, real-server RPC coverage is the number of unique official methods that passed their required real-server checks divided by the total number of official methods, multiplied by 100. Record whether each method passed its required checks, including required failure cases.

Generate CI reports in Markdown and a machine-readable format such as JSON. Include missing IDs, failed IDs, results, and the upstream SHA. Collect line and branch coverage as separate supporting metrics. Review untested communication paths. Do not add tests solely to raise line or branch coverage numbers.
