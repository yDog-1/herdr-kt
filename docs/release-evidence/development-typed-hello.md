# Development evidence: typed hello generator

This is a bounded audit, not a release acceptance result. The release requirement in `docs/spec/release.md` covers every functional change. This audit covers one generator assertion in commit `1b8d2049a9846921d87048660fd28490c45c6c86` only. The rest of that commit and all other changes remain open in this audit.

## Accepted history to audit

The candidate audited here is `638af91af4b2519b86bb4e5bfa557dc18f6235b8`. List its accepted first-parent history, including documentation and test changes that still need individual classification, with:

```sh
git log --first-parent --reverse --format='%H %s' 638af91af4b2519b86bb4e5bfa557dc18f6235b8
```

Do not filter by commit subject or path to establish the denominator. Executable changes can appear in a documentation or test commit. The first-parent merge `ad178a4676ff3810c8a11edca2d4be80e287d30e` incorporates a non-linear development history. Audit its second-parent commits and their changes, not just the merge subject. Use `git log --reverse ad178a4676ff3810c8a11edca2d4be80e287d30e^1..ad178a4676ff3810c8a11edca2d4be80e287d30e^2` and inspect the merge diff. Classify each change as functional or exempt with a reason, and link exact test results for each functional behavior. No complete classification or release-wide denominator has been established by this document.

## Typed hello

The accepted commit's parent is `d4047b70a7c6ef632df1bdfc93299797151a7626`. The commit changes `scripts/rpc_codegen.py`, generated Kotlin, session code, and tests. Its generator test changes an existing assertion that prohibited a typed hello opening into an assertion that requires one. The specific test is `RpcCodegenTest.test_hello_binding_reads_the_negotiated_result_without_calling_hello` in `scripts/test_rpc_codegen.py` at the accepted commit.

The pinned requirement is the hello method in `schema/hc.openrpc.json`, sourced from Core commit `d21484342a1431b018f41e753b328ad049983649`. The test checks that generated `HelloRpc` has `connect` and an optional `framed` argument, while retaining result decoding without another hello call. It does not execute the generated Kotlin or cover the entire session change.

On this audit, Python with PyYAML 6.0.4 produced the following results using the same accepted test and all other accepted files in both runs. Only `scripts/rpc_codegen.py` was switched between the parent and accepted commit.

- Red: exit 1, one assertion failure. The failure was `'public suspend fun connect(' not found`, rather than an environment error.
- Green: exit 0, one test ran and passed.

This is a retrospective before-and-after reproduction, not a recovered historical Red log. It proves the stated generator assertion, not that the original development followed test-first ordering. The test was changed alongside implementation, so this comparison deliberately uses the accepted test against the parent generator.

Run the comparison from a clean clone with Python and PyYAML installed. It creates a temporary directory and does not modify the checkout.

```sh
repo=$(git rev-parse --show-toplevel)
commit=1b8d2049a9846921d87048660fd28490c45c6c86
d=$(mktemp -d)
git archive "$commit" | tar -x -C "$d"
git show "$commit^:scripts/rpc_codegen.py" > "$d/scripts/rpc_codegen.py"
(cd "$d" && python3 -m unittest scripts.test_rpc_codegen.RpcCodegenTest.test_hello_binding_reads_the_negotiated_result_without_calling_hello)
git -C "$repo" show "$commit:scripts/rpc_codegen.py" > "$d/scripts/rpc_codegen.py"
(cd "$d" && python3 -m unittest scripts.test_rpc_codegen.RpcCodegenTest.test_hello_binding_reads_the_negotiated_result_without_calling_hello)
```

The first test must fail specifically because `connect` is absent. The second must pass. Inspect both exit statuses and failure output; an import or environment failure is not Red evidence. Remove the temporary directory after inspection.

## Other evidence and open work

[PR #14](https://github.com/yDog-1/herdr-kt/pull/14) reports a generator failure before implementation and a passing `./gradlew check --no-daemon --rerun-tasks`. Its summary does not identify the exact generator test or preserve its output. It is a report, not independently recovered output. The [independent review](https://github.com/yDog-1/herdr-kt/pull/14#issuecomment-7686920983) identifies the tested PR head `b37d873c6c7a5269f112946e76ada3c10043bbd0` and reports passing `HelloOpeningTest`, `RpcSurfaceContractTest`, and the pinned Core framed hello case. Those targeted Green results do not prove Red for the session behavior or every part of the accepted commit.

The progress record at `docs/progress/03-typed-rpc.md` names `.audit/typed-hello/red.log` and `.audit/typed-hello/check.log` as local evidence. Those ignored paths are not durable release evidence. Recover the original logs if available, or reproduce the other behavior changes against the appropriate pre-change code with exact tests. Classify them open until their own Red and Green evidence is established. Policy text, a test name, a PR approval, and a Green-only run do not substitute for Red and Green results.

To integrate this tranche into a release gate, first classify the complete accepted history and define change-level records that cite immutable revisions, exact tests, and independently inspectable results. A validator must reject missing revisions, records outside the candidate history, missing behavior decisions, and summary-only claims. It must leave unresolved records open. Do not treat the reproduction above as proof for the complete commit or build a passing gate from an incomplete hand-selected manifest.
