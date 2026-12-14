# Machine RPC conformance

This evidence uses the [pinned Core source](https://github.com/herdrdev/herdr-core/tree/d21484342a1431b018f41e753b328ad049983649) and the checksum-verified official Core 0.1.23 Linux x86_64 binary. The [pinned OpenRPC document](../../schema/hc.openrpc.json) has SHA-256 `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`.

| Method | Pinned schema and implementation | Behavior verified through the public binding |
| --- | --- | --- |
| `machine.add` | `api/types.rs::MachineAddParams` has four optional nullable strings and an optional non-null `temporary` that defaults to false. `machines.rs::Machine` requires name, target, ID, host, and version. | `api.rs::machine_add` requires exactly one of `target` and `via`, validates names and sessions, probes the peer, rejects duplicate aliases and Core IDs, and persists the profile. The tests cover both routes, host-derived names, settings, and unreachable, missing-Core, incompatible, and login-required peers. Failed adds leave the list unchanged. |
| `machine.connect` | `MachineParams` requires `machine`. `remote.rs::MachineView` adds required string `state` and nullable `since_ms` and `why` to the profile. | `api.rs::machine_connect` rejects unknown aliases. It reports failures to dial as line states for known aliases. The test forces an unreachable line, then a login-required line. It reopens the pipe and verifies that an explicit connect restores routing during Core's login retry delay. |
| `machine.exec` | `ExecParams` permits omitted argv, env, cwd, input, line, on, and timeout. The env and argv collections reject explicit null. `ExecResult` carries base64 stdout and stderr, unsigned `ms`, two booleans, and nullable signed 32-bit code and signal. | `api.rs::machine_exec`, `exec.rs::run`, and `remote.rs::line` distinguish argv from shell execution, local cwd from peer home, and process results from RPC failures. The tests verify binary input and output, environment, exit and signal results, timeout, wrong kinds of program and cwd, unknown and unavailable peers, and `needs_update`. They cover the 8 MiB stdin boundary, 8 MiB stdout and 1 MiB stderr caps, and program cleanup after exit, timeout, and disconnect. |
| `machine.list` | No params. `MachineListResult` requires an array of `MachineView`. | `api.rs::machine_list` and `remote.rs::view` return empty and populated lists, preserve the profile, and distinguish a connected peer from a peer that needs login. The tests verify timestamp and reason fields and observe removal. |
| `machine.rename` | `MachineRenameParams` requires `machine` and `new_name`. The result is `Machine`. | `api.rs::machine_rename` accepts a same-name rename and rejects unknown, invalid, and taken names. The test moves the mirrored terminal address, rejects the old route, preserves the peer, and verifies persistence across restart. |
| `machine.rm` | `MachineParams` requires `machine`. `RemoveResult` requires the removed alias. | `api.rs::machine_rm` and `remote.rs::forget` remove the route and terminal mirror but leave the peer terminal running. The test checks repeated removal, old-route failure, and absence after restart. |
| `server.status` | No params. `StatusResult` requires `CoreInfo`, the version, the PID, uptime, holder array, and live and finished counts. The selected holder, package manager, and logout fields are optional and nullable. | `api.rs::server_status` reports the daemon's identity and PID. The test observes both status counters and the current holder's terminal count as a terminal starts and finishes. A second isolated session retains its own identity and counts. |

The live tests cross-check `crates/herdr-core/tests/machines.rs::a_machine_is_added_renamed_kept_and_forgotten`, `a_machine_reached_through_any_command_works_like_one_over_ssh`, and `adding_says_what_went_wrong_and_saves_nothing`, and the exec result, capture, and cleanup cases in `crates/herdr-core/tests/exec.rs`. Each machine test uses a fixture-owned local Core or an isolated Core pair. The `HC_SSH` shim accepts one fixture target and passes bytes over process pipes. The address is a lookup key, not a TCP endpoint. The `via` script also runs the pinned peer locally, with separate home, state, runtime, and config directories. For the generation mismatch, the script sends a different `hello` generation to the real peer and forwards its error. No test uses external SSH, credentials, or ADB.

## Payload fixtures and IDs

The [machine and status fixture](../../src/jvmTest/resources/contracts/machine-rpc.json) has SHA-256 `1c995a6db51d275ccb72335ab8fcfde981850b7115adeb88d5a00664a9ef7182`. The Draft 7 validator resolves the pinned schemas and checks their integer formats. The compiled test matches complete emitted request envelopes and compares decoded results with independently written Kotlin values. The fixture distinguishes omissions, explicit nulls, and default values. It also tests malformed results and unknown fields. `MachineView.state` is a string, not a schema enum, so the fixtures also check an unfamiliar state. Core enforces semantic limits such as exactly one exec program form and a timeout greater than zero and at most 600 seconds. Draft 7 does not reject those cases when the schema describes the limits only in prose.

Payload class: `jp.ydog.herdr.kt.session.MachinePayloadContractTest`. Core class: `jp.ydog.herdr.kt.conformance.PinnedCoreMachineRpcContractTest`, except where noted.

| Method | Payload status and test ID | Core status and test ID |
| --- | --- | --- |
| `machine.add` | Passed, `machineAddPayload[jvm]` | Passed, `machineAddProbesAndPersistsPeer` |
| `machine.connect` | Passed, `machineConnectPayload[jvm]` | Passed, `machineConnectReportsOutageAndRedials` |
| `machine.exec` | Passed, `machineExecPayload[jvm]` | Passed, `machineExecRoutesCapturesAndReportsErrors`, `machineExecEnforcesInputAndOutputLimits`, `machineExecEndsProgramsOnExitTimeoutAndDisconnect` |
| `machine.list` | Passed, `machineListPayload[jvm]` | Passed, `machineListShowsProfilesAndLineState` |
| `machine.rename` | Passed, `machineRenamePayload[jvm]` | Passed, `machineRenameMovesRoutingAndPersistsAlias` |
| `machine.rm` | Passed, `machineRmPayload[jvm]` | Passed, `machineRmForgetsRoutesButKeepsPeerTerminal` |
| `server.status` | Passed, `serverStatusPayload[jvm]` | Passed, `serverStatusTracksCoreAndHolderCounts` |
| `rpc.discover` | Unmapped, no independent fixture | Partial, `jp.ydog.herdr.kt.conformance.PinnedCoreMachineReleaseTest.discoverReturnsThePinnedSchema` |

`rpc.discover` still has its real-Core comparison with the pinned document. Its result schema points to the external `https://meta.open-rpc.org/` reference. This change does not import or pin that metaschema and does not claim independent validation for discovery.

## Behavioral mutations

Each mutation changed the SDK result before the live assertion. The inputs, official binary, and expected values were unchanged. Each row used a separate run with the single listed Core test. All mutations were restored before the final verification.

| Method | Mutation in `src/commonMain/kotlin/jp/ydog/herdr/kt/rpc/generated/TemplatesRpc.kt` | Observed difference |
| --- | --- | --- |
| `machine.add` | Replace the returned profile's target with `mutated-target`. | Expected `ssh://fixture@127.0.0.1:2222`, got `mutated-target`. |
| `machine.connect` | Replace the returned line state with `mutated-state`. | Expected `connected`, got `mutated-state`. |
| `machine.exec` | Decode stdout as base64 `bXV0YXRlZA==` instead of reading the result. | Expected the isolated Core's working directory and newline, got `mutated`. |
| `machine.list` | Replace the nested machine target with `mutated-list-target`. | Expected the fixture route path, got `mutated-list-target`. |
| `machine.rename` | Return the old name instead of decoding the new alias. | Expected the 32-character new alias, got `machine-peer`. |
| `machine.rm` | Append `!` to the decoded `removed` field. | Expected `machine-peer`, got `machine-peer!`. |
| `server.status` | Add one to the decoded live terminal count. | Expected `0`, got `1`. |

## Verification

Run these commands in the Nix development shell. Both reporters exit `1` while other methods are partial or unmapped. Check the seven promoted rows for `passed` in each JSON report. The 13 MiB plain-mode line limit in the live fixture fits both captured streams after base64 encoding.

```sh
./gradlew cleanJvmTest check
python3 scripts/build-03/with_pinned_core.py -- ./gradlew cleanJvmCoreTest jvmCoreTest
python3 scripts/conformance/payload_report.py --results build/test-results/jvmTest > payload-report.json
python3 scripts/conformance/report.py --results build/test-results/jvmCoreTest > rpc-report.json
```
