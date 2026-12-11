# Test policy

## Test-driven development

Humans and agents must use test-driven development for every feature, bug fix, and contract change. Include the implementation and its tests together. Do not commit, submit a PR, or close a task with implementation alone.

1. Identify the requirement and acceptance criteria. Record the evidence for the requirement. Cite the upstream path and SHA, along with the relevant test ID or specification.
2. **Red.** Write and run a test that exercises the target behavior before changing the implementation. Confirm that the missing behavior or the defect causes the failure. An environment failure is not Red evidence.
3. **Green.** Make the smallest implementation change that passes the test. Run the targeted test again.
4. **Refactor.** Improve the design and keep both the targeted test and the existing suite passing.
5. **Complete.** Include implementation, tests, documentation, traceability, and test results in the same PR. Keep the Red and Green evidence in the history or PR.

Apply this workflow to generators, generated code, transports, error paths, and executable build logic. For a behavior-preserving refactor, rely on existing tests only when they cover the affected behavior. Add tests first if coverage is missing. Documentation-only edits with no executable behavior change are exempt.

Do not disable tests, add `@Ignore`, use empty tests or assertions that always pass, or change expected values without evidence. Mock-only tests do not establish real-server conformance. A skipped mandatory test does not pass. Use the [inventory classification](#official-test-inventory) to document cases that are outside SDK responsibility.

Fix failing tests by addressing the cause. Record a blocker if you cannot run a required test. Do not report it as passing. Complete the implementation, execution, repair, and rerun in the same unit of work. A plan or generated code alone is not completion.

## Official test inventory

At the start of development, inventory the pinned Core test directories, inline tests in each Core crate, App `hc.rs` and related communication tests, and upstream CI configuration. Include `#[test]`, asynchronous tests, conditionally compiled tests, and ignored tests.

Use these examples as research leads. Confirm the names and behavior against the pinned revision before using them.

| Upstream example | SDK verification |
| --- | --- |
| S08 `plain_mode_speaks_json_rpc_lines` | Basic SDK RPC and comparison of the capabilities and discovery results |
| S08 `hello_switches_to_framed_mode` | Mode switch and framed RPC |
| S08 `connect_carries_the_protocol_over_stdio` | Local process transport integration |
| S08 `the_schema_is_openrpc_and_the_committed_file_matches_the_code` | Pinned schema matches the real binary |
| S11 `replies_are_tagged_only_on_capable_attach_channels` | Terminal response capability negotiation and fallback |
| S11 `two_app_viewers_answer_queries_without_idle_size_theft` | Control and terminal replies with multiple viewers. The upstream test requires isolation. |

Record the upstream test ID, SHA, file, function, behavior, classification, Kotlin test ID, result, and exclusion reason in `docs/upstream-tests.md` or a machine-readable manifest.

| Class | Required action |
| --- | --- |
| A | Port the SDK-relevant assertions to a test that exercises the Kotlin SDK. |
| B | Add a black-box test for the SDK-relevant assertions needed to establish SDK behavior or interoperability. |
| C | Record an individual reason that the assertions are outside SDK responsibility, such as Core-only invariants or GUI drawing. |

Review each upstream test by assertion. For a mixed test, cover its SDK-relevant assertions and record which Core-only assertions are excluded. An observable RPC or stream result alone does not make a Core invariant an SDK acceptance requirement. Do not exclude groups without reviewing their cases. Verify every applicable A and B assertion; do not weaken SDK checks to bypass a defect.

Running official Rust tests is useful diagnostic evidence, but is not a universal prerequisite or a substitute for SDK verification. A separate upstream baseline job may run the Rust tests. For example, run the following if the pinned release has that crate and test target:

```bash
cargo test -p herdr-core --test m0
```

Running upstream Rust tests does not add a Rust dependency to the SDK. If upstream releases an external suite, evaluate it and add it if it can exercise the SDK as the system under test.

## Test layers

| Layer | Required checks |
| --- | --- |
| Unit | Codecs, JSON conversion, errors, state transitions, code generation, and boundaries |
| Protocol conformance | Independent reference vectors, split input, consecutive frames, malformed input, and capability negotiation |
| RPC coverage | All methods, public types, serialization, results, and real-server behavior |
| Upstream tests | All applicable upstream cases |
| Integration | The SDK and pinned official `hc` binary, events, multiple channels, and transfers |
| E2E | Dedicated SSH server and real Core, key authentication, host keys, and disconnection |
| Android | Public SDK and SSH connections on a device or emulator, beyond compilation |
| Failure and load | EOF, delays, cancellation, concurrent RPCs, flow control, cleanup, and invalid lengths |

Use `runTest` or an equivalent tool to control time and cancellation in unit tests. For real processes and networks, set explicit deadlines, readiness conditions, and cleanup. Do not use arbitrary long sleeps or unbounded retries. Apply the [test isolation rules](security.md).

For binary codecs, verify independent expected bytes from the official specification or implementation. Round-trip tests alone can pass when the encoder and decoder share the same error. Apply the [conformance requirements](conformance.md) to release verification.
