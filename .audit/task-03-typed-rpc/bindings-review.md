# Independent review dispositions

## Comment review (pstack:comment-sicko, read-only)

Accepted, deleted or rewritten:
- `rpc_codegen.py` narration comments around `UNBOUND_METHODS`, `REFUSED_RAW_CALLS`, `PARAM_KOTLIN_NAMES`: deleted. The refusing reason is already a shipped string, and the collision is visible in every binding's `session: HerdrSession` parameter.
- The false claim that session-result schema parameters are "validated but never sent": replaced with the fact that connect sends only `framed`, so the other pinned `hello` parameters get no typed path, and the generated `HelloRpc` KDoc now says so.
- `render_kdoc` and `assert_complete_coverage` docstrings: deleted; the names and each `raise` carry the contract.
- `HelloFixtures`, `IsolatedCore`, and `awaitReplacement` test docstrings: deleted; the assertions state the behavior.
- `UnsupportedRpcMethodException` KDoc: rewritten to "refuses before anything is sent", which the session test proves; the previous text implied the pinned contract supplied the reason, but the generator tables do.
- `HerdrSession.hello` KDoc: "Every handshake validates it" because the framed re-hello path validates too.

Accepted as the reviewer's one must-kill: `hello`'s five pinned parameters had no visible omission. The generated KDoc and `docs/progress/03-typed-rpc.md` now state it, and the design note says the generator parses them while connect sends only `framed`.

Also changed a generator test that searched for the word `framed` in the whole `HelloRpc` block; the KDoc now mentions it, so the test asserts no `framed:` parameter and that the omission sentence is present.

Kept: generated banner and schema-derived method KDoc as provenance; `UnsupportedRpcMethods` KDoc as the refusal-source invariant; the `lifecycle.py` `assumeTrue` messages, which name the only route to the Core tests.

## Correctness review (general-purpose, read-only)

The reviewer found no wire-contract or binding defect, checked every emitted method against the pinned schema mechanically, and audited that no line inside the 23 previously bound methods changed. Findings and dispositions:

- Abort proof could pass for the wrong reason: fixed. `assertAbortedPutLeavesNoFile` now requires the aborted path's directory to match the landed file's directory and the `file.read` error to be `kind = not_found`.
- Restart cleanup ran only on success: fixed with `try/finally`.
- `IsolatedCore` leaked its temp tree: fixed. `close()` stops the session, waits for the session socket to disappear, retries the stop once, asserts the socket is gone, and only then deletes the tree. The first version asserted process death with `ProcessHandle`, which is unreliable inside the workload PID namespace; the socket is the observable. A follow-up run exposed a second leak: the `--via` script unset `HC_SESSION`, so the peer dialed its default session and Core started a second daemon. The script now exports the peer's own session, and the final run leaves no directory, no daemon, and no socket.
- Framed typed-hello mismatch surfaced as `RpcOutcomeUnknownException`: fixed. Typed validation now happens once, in `connectHello` after `callInternal` returns, so the caller gets the handshake `SessionException`. The framed switch keeps only the structural `parseHello`. A new unit test proves the framed path reports the pinned-contract message and not the unknown-outcome wrapper.
- Published `hello` before validation: fixed. `HelloRpc.decode(element)` is public, and `adoptHello` validates the parsed value before assigning.
- Put-test cleanup removed a live terminal: fixed with `terminal.kill` then `terminal.rm`.
- Machine cleanup left the renamed profile: fixed by removing both names.
- `assertEquals("true", ...)` compared content, not type: fixed to compare `JsonPrimitive(true)`.
- Coverage check gated on `--kotlin-output`: now applied whenever the pinned schema file is the input, in both manifest-only and Kotlin modes. Synthetic fixture schemas are deliberately exempt, since the tables describe the pinned contract; `assert_complete_coverage` also has a direct unit test.
- `render_session_result_method` accepted any name in `SESSION_RESULT_METHODS`: now raises unless the method is `hello`, and a test proves the guard.
- Progress log numbers: the final log now records `summary: total=72 skipped=0 failed=0 core_interop_executed=15`.

Reviewer's note that its checks ran before the last edits is addressed by the final `check` and Core runs recorded after them.
