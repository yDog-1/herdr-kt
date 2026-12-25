# Phase 5. SSH host-key probe (#224)

[Issue #224](https://github.com/yDog-1/herdr-kt/issues/224) adds an observation step before the application decides whether to pin a host key. It does not change the pinned Core RPC contract or the SDK's SSH trust policy.

- [x] **SSH-224-01** Return the untrusted SSH public-key blob, algorithm, and SHA-256 fingerprint without accessing credentials or a trust store, requesting user authentication, or opening a channel.
  - `SshHostKeyProbeTest` compared the result with an independently encoded Apache MINA SSHD host key. The server observed no `ssh-userauth` service request, auth request, or exec. The subsequent normal open exercised those observers.
- [x] **SSH-224-02** Apply one deadline to the probe. Verify socket cleanup on success, failure, expiry, and cancellation.
  - The embedded SSH server released the probe session after success. Loopback fixtures observed TCP EOF after a malformed banner, a stalled-handshake timeout, and cancellation during a stalled handshake. The platform DNS lookup can outlive cancellation. The SDK limits concurrent probe workers to four.
- [x] **SSH-224-03** Verify that a later strict open accepts the observed key after approval and rejects a different key before authentication. Verify the probe on an Android emulator against OpenSSH.
  - The JVM test pinned the observed key, opened successfully, then kept the pin while restarting the fixture on the same port with a different key. Strict open rejected the change before user authentication.
  - The API 36 x86-64 emulator with OpenSSH 10.6p2 reported `ANDROID_SSH_HOST_KEY_PROBE_PASS` and `ANDROID_SSH_CORE_PASS` in the same run. The test compared the observed key to the fixture key before pinning it. The wrong-key, authentication, invalid-port, and Core RPC negative controls also passed. This verifies the source test APK, not a published AAR.

The probe uses the initial key check in [JSch 2.28.9 `Session.java` at `1f1070c5`](https://github.com/mwiede/jsch/blob/1f1070c5fa44503d6a127be0191e022804a5e9d1/src/main/java/com/jcraft/jsch/Session.java#L350-L426). This check runs before `UserAuthNone` can request the `ssh-userauth` service. The probe only offers raw host-key algorithms and never performs `hc connect`.

## Reproduce

Before implementation, the JVM probe tests and Android device APK failed to compile with `Unresolved reference 'probeSshHostKey'`. After implementation, all four probe tests passed:

```sh
./gradlew jvmTest --tests '*SshHostKeyProbeTest'
```

Run the source device test with the [isolated Android emulator setup](../../README.md#use-the-android-tools):

```sh
nix develop .#android -c env HERDR_ANDROID_SSH_FAILURE_CONTROLS=true bash scripts/android-device-e2e.sh
```
