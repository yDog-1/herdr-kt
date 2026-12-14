# Phase 5. Android

Requires the [SSH transport](05-ssh.md) for the connection test. Read the [scope](../spec/scope.md) and [Android test requirements](../spec/testing.md#test-layers).

- [x] **ANDROID-01** Build the public SDK for Android and record the tested target and minSdk.
  `nix develop .#android --command ./gradlew -Pandroid=true check assembleAndroidMain` passed on Linux x86-64 with compileSdk 36 and minSdk 26. The AAR manifest reports minSdk 26; its classes include SSH and exclude the JVM-only local process transport. Shared SSH host tests passed. `nix develop --command env -u ANDROID_HOME -u ANDROID_SDK_ROOT ./gradlew check` passed without an Android SDK.
- [ ] **ANDROID-02** Run the public SDK on a device or emulator. Verify an SSH connection and protocol operation against the pinned Core.
