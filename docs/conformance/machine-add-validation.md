# Machine add name validation

At Core `d21484342a1431b018f41e753b328ad049983649`, the pinned `machine.add` schema has no non-probing or offline-save option. `machineAddProbesAndPersistsPeer` already exercises successful probes, duplicate errors, several invalid parameters, and failed probes that leave the list empty.

`machineAddRejectsInvalidNamesWithoutChangingExistingProfile` adds a fixture-owned peer and then submits an empty name and an option-shaped name through the typed binding. Each returns `-32602 invalid_params`, and the existing profile remains the only listed profile. The route belongs to the fixture. This differs from #127's kept-profile removal and restart persistence witness; it tests rejected additions against an existing profile, not removal.

The RPC ledger remains partial. This witness does not cover every name rule, save failure, concurrent addition, or probe and transport outcome.

With Nix JDK 17 and default SIGHUP, the checksum-pinned Core archive (`c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`) passed fresh `./gradlew check jvmCoreTest --no-daemon --rerun-tasks`, both gate and reporter self-tests, and the strict JUnit gate. Removing only the new test identity from copied XML made the gate reject that exact missing identity. The Core-only RPC report exited 1 and listed `machine.add` as partial with both mapped witnesses passed. The root `pre-commit run --all-files` passed.
