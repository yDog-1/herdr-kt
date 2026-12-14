# S03 payload evidence gate

`payload_report.py` checks compiled typed routes and independent JSON validation. It does not read `jvmCoreTest` results or replace the real-Core report. Check `payload-evidence.json` for the reviewed methods. Passing those methods alone does not close RPC-02 or establish release conformance.

Supply fresh `jvmTest` XML from the same checkout. The gate reads test outcomes from the XML. It does not verify who ran Gradle or when.

```sh
nix develop --command ./gradlew jvmTest --rerun-tasks --no-daemon
nix develop --command python3 scripts/conformance/payload_report.py --results build/test-results/jvmTest > payload-report.json
```

The report reads the method set and SHA-256 pin for Core `schema/hc.openrpc.json` at `d21484342a1431b018f41e753b328ad049983649` from the checked-in schema and `upstream.lock`. `payload-evidence.json` binds each reviewed scope to that schema SHA-256, a fixture SHA-256, and exact JUnit class and test names. A method can pass only if all listed tests pass and the producer validates the reviewed fixture. The gate hashes and validates the same bytes in the same invocation. It does not accept a saved validation report or a pass marker in the mapping.

- `passed`: Full reviewed scope, passing tests, and successful independent validation.
- `partial`: Partial reviewed scope with passing evidence. It does not count as covered.
- `incomplete`: Missing, skipped, or failed tests, or failed fixture proof. The row lists each test outcome and the contract result.
- `unmapped`: No reviewed payload evidence for the method.

The gate writes JSON to stdout. Exit `0` means every pinned method passed. Exit `1` means that at least one method did not pass, even if the methods you tested passed. Exit `2` means the pin, mapping, or XML input was invalid. If the schema cannot be verified, the report cannot enumerate its methods.

## Terminal query contracts

The terminal query fixtures are in `src/jvmTest/resources/contracts/terminal-query.json`. Both reports use Core commit `d21484342a1431b018f41e753b328ad049983649`.

| Method | Pinned schema and handler | Behavior on Core |
| --- | --- | --- |
| `terminal.get` | `TerminalParams` in `crates/herdr-core/src/api/types.rs` requires a string `terminal` and accepts an omitted, null, or string `caller`. `api.rs::terminal_get` returns the `Terminal` schema from `terminals.rs::Public`. | The public binding resolves names, addresses, and machine-qualified addresses. An unknown terminal or machine yields `not_found` or `machine_unknown`. Only the parent acknowledges its child's news, as observed by `terminal.wait` and specified in `notes.rs::saw`. |
| `terminal.list` | `ListParams` defaults to `all: false` and an empty string map `labels`. Neither parameter accepts explicit null. `api.rs::terminal_list` returns `ListResult`, with `Terminal` entries and `remote.rs::MachineView` entries. | A terminal must match all requested labels. `hidden_finished` counts finished matches omitted because `all` is false. The binding decodes remote addresses and distinguishes an unreachable machine from its omitted terminals. |

The Draft 7 validator checks the pinned schemas and the integer widths named by their OpenRPC formats. The compiled tests compare emitted parameters with the fixtures and compare decoded results with literal expectations. `state`, `screen`, and `reason` describe values in prose but are strings, not JSON Schema enums. The fixtures include unfamiliar values where the schema permits them. Core parses invalid parameter types as `invalid_params`. The Kotlin bindings cannot express those types, so the live tests send those cases through `HerdrSession.call`. Neither handler rejects terminals based on their live or finished state.
