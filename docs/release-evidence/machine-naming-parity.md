# Machine naming parity evidence

Core revision `d21484342a1431b018f41e753b328ad049983649`, `crates/herdr-core/tests/machines.rs`, SHA-256 `6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3`.

The class B witness is `sdk:jvmCoreTest#PinnedCoreMachineNamingParityTest.longHostNamesAndRenameErrors`. It uses three isolated Core peers and an exact-target fake SSH command that runs only those peers. It does not run the supplied remote command or access SSH, credentials, or a network.

| Pinned case and assertion | Witnessed SDK behavior |
| --- | --- |
| `long_host_labels_get_short_names_and_numbered_collisions`: each derived name | Typed `machine.add` returns the three exact truncated and numbered names. |
| Same case: target and session | Each typed result retains the full target and `test` session. |
| Same case: machine count | Typed `machine.list` returns exactly the three expected names. |
| Same case: explicit collision | Typed `machine.add` returns error code `-32000` and kind `name_taken`. |

The same test exercises typed `machine.rename` with a colliding name, a missing machine, and an invalid name. It checks error codes and kinds and confirms the machine list is unchanged. This supplements, rather than duplicates, the successful rename, removal, unknown removal, and connection assertions in `PinnedCoreMachineReleaseTest.machineLifecycleAndUnknownNames`.

The pinned `schema/hc.openrpc.json` SHA-256 is `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`. For `machine.rename`, it specifies required string parameters `machine` and `new_name`, a `Machine` result, and `invalid_params` (`-32602`), `name_taken` (`-32000`), and `machine_unknown` (`-32000`) errors. The existing lifecycle test covers the successful typed result. The new witness covers those three error kinds for the inputs above. It does not establish every rename input or combined method acceptance.

The copied-identity case is not exercised. Its mapping remains partial. The shared inventory and method acceptance maps are unchanged; this evidence alone does not promote them.

The official Linux x86_64 v0.1.23 archive used for the run has SHA-256 `c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`. Its extracted `herdr-core` has SHA-256 `10efdba04b80f46be9c13a68fc28f9293084456f778f60c49f1ed0e4e6eedbee`.

For the Red check, the explicit-collision assertion expected `wrong_kind`. The real Core response produced `name_taken`, and the test failed with that exact comparison. Restoring the contract value made it pass. The final checks ran `./gradlew jvmTest --rerun-tasks`, `./gradlew detekt ktlintCheck`, and `./gradlew jvmCoreTest --tests '*PinnedCoreMachineNamingParityTest' --tests '*PinnedCoreMachineReleaseTest' --rerun-tasks` with `HERDR_CORE_BIN` set to the extracted pinned binary.
