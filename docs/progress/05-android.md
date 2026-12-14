# Phase 5. Android

Requires the [SSH transport](05-ssh.md) for the connection test. Read the [scope](../spec/scope.md) and [Android test requirements](../spec/testing.md#test-layers).

- [x] **ANDROID-01** Build the public SDK for Android and record the tested target and minSdk.
  `nix develop .#android --command ./gradlew -Pandroid=true check assembleAndroidMain` passed on Linux x86-64 with compileSdk 36 and minSdk 26. The AAR manifest reports minSdk 26; its classes include SSH and exclude the JVM-only local process transport. Shared SSH host tests passed. `nix develop --command env -u ANDROID_HOME -u ANDROID_SDK_ROOT ./gradlew check` passed without an Android SDK.
- [x] **ANDROID-02** Run the public SDK on a device or emulator. Verify an SSH connection and protocol operation against the pinned Core.
  On Linux x86-64, `nix develop .#android --command bash scripts/android-device-e2e.sh` rebuilt the APK and passed on an API 36 x86-64 emulator. The test used RSA-SHA2 keys, strict host-key verification, and a framed `server.status` RPC against checksum-verified Core 0.1.23. The runner isolates SSH, emulator, ADB, and Core state. The SSH key forces the fixture command and disallows forwarding and PTY. This verifies one emulator and key algorithm, not other Android versions or SSH algorithms. The SDK-facing protocol operation corresponds to `crates/herdr-core/tests/m0.rs` at Core commit `d21484342a1431b018f41e753b328ad049983649`.

  The device gate passed with a live unrelated ADB endpoint in inherited `ADB_SERVER_SOCKET` and `ANDROID_ADB_SERVER_PORT` and a bogus `ANDROID_SERIAL`. The unrelated daemon stayed up and the private fixture left no process or listener. `nix develop .#android --command python3 scripts/test_android_adb_cleanup.py -v` checks that implicit ADB cannot start a daemon, cleanup stops a detached replacement owned by the fixture, and cleanup leaves an unrelated daemon on the same port alone.
