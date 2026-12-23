# Phase 5. SSH forwarding to a remote Unix domain socket (#212)

[Issue #212](https://github.com/yDog-1/herdr-kt/issues/212) uses the existing byte-stream extension point for an application-supplied socket. It does not change the Core RPC contract or the version pinned in `upstream.lock`.

- [OpenSSH portable `PROTOCOL` §2.4 at `d449e662`](https://github.com/openssh/openssh-portable/blob/d449e662b6b8b8cb20e852d8084c269af1c5e8f1/PROTOCOL) defines the `direct-streamlocal@openssh.com` channel fields. This is the `V_10_6_P2` revision.
- [OpenSSH portable `serverloop.c` at `d449e662`](https://github.com/openssh/openssh-portable/blob/d449e662b6b8b8cb20e852d8084c269af1c5e8f1/serverloop.c) checks local StreamLocal forwarding permission, the key's forwarding permission, and `DisableForwarding` before connecting to the path. [`session.c` at the same revision](https://github.com/openssh/openssh-portable/blob/d449e662b6b8b8cb20e852d8084c269af1c5e8f1/session.c) initializes the shared local forwarding permission table.
- [mwiede JSch `ChannelDirectStreamLocal.java` at `1f1070c5`](https://github.com/mwiede/jsch/blob/1f1070c5fa44503d6a127be0191e022804a5e9d1/src/main/java/com/jcraft/jsch/ChannelDirectStreamLocal.java) implements the channel used by the SDK. The dependency pin remains `jsch-2.28.9`.

- [x] **SSH-212-01** Open an existing remote absolute socket directly. Preserve host-key verification, authentication, caller-resolved routing, bounded open, and temporary credential cleanup. Do not run an exec command or request a PTY.
  - Before implementation, the transport tests could not resolve `openResolvedSshStreamLocal`. The config regression failed when the new constructor accepted a relative path. The final build rejects relative, NUL-containing, and malformed Unicode paths. The SDK does not normalize the remote path.
- [x] **SSH-212-02** Verify binary traffic, EOF, denied forwarding, unavailable paths, cancellation, timeout, and repeated close with dedicated OpenSSH on JVM. Verify no regression in SSH exec.
  - `SshStreamLocalInteropTest` passed all six cases on Linux x86-64 with OpenSSH 10.6p2 and JDK 17.0.21.1. The tests use a configured host distinct from the dial address and include a socket path with spaces and multibyte UTF-8 characters.
  - `./gradlew check --no-daemon` passed with the StreamLocal tests enabled and `HERDR_SSH_E2E_CORE` set to the checksum-verified Core v0.1.23 executable. The strict SSH exec report contained all nine required cases with no skips. The full JVM test task had 380 passes and 55 skips outside the two SSH E2E classes. The separate `jvmCoreTest` task passed `scripts/build-03/jvm_core_gate.py` with the same pinned executable. These checks do not complete the release evidence in #32.
  - JSch 2.28.9 can fail to encode long multibyte paths that fit the remote OS limit. The open returns `ConnectionFailed` rather than retrying a different path or transport.
- [x] **SSH-212-03** Verify the transport against OpenSSH on an Android emulator. Document the tested environment, forwarding requirements, and the `SO_PEERCRED` limitation.
  - The API 36 x86-64 emulator (emulator 37.3.9) printed `ANDROID_SSH_STREAMLOCAL_SDK_PASS` against OpenSSH 10.6p2. Running the same script without the StreamLocal flag produced `ANDROID_SSH_CORE_PASS` against the pinned Core. This covers the source test APK, not a published AAR.

## Write and shutdown regression tests

- `SshByteStreamCloseRaceTest` forces EOF followed by a full channel close before the write worker returns from flush. Before the fix the write threw `SessionClosed`. After the fix the caller reads the complete reply without resending. A new write on the closed channel still fails. A successful local flush does not guarantee delivery to the peer.
- In `SshStreamLocalInteropTest`, the Unix peer reads a request, replies, and immediately closes its socket. The SDK reads the complete reply and EOF over OpenSSH. This real-server case does not force the post-flush interleaving.
- Both `SshStreamLocalBlockedWriteTest` cases use a Unix peer that stops reading. They confirm the JSch write worker is blocked after the SSH window fills, then verify bounded shutdown, repeated close, and release of the worker and the SSH session. The cases pass both with and without socket-first shutdown in an isolated comparison, so they do not establish that the order is necessary for every blocked write.

## Channel-open errors

OpenSSH 10.6p2 can send the same `SSH2_OPEN_CONNECT_FAILED` reason and `open failed` text for denied StreamLocal forwarding and a missing socket. The StreamLocal handler does not set a more specific reason in [`server_input_channel_open`](https://github.com/openssh/openssh-portable/blob/d449e662b6b8b8cb20e852d8084c269af1c5e8f1/serverloop.c). [JSch 2.28.9](https://github.com/mwiede/jsch/blob/1f1070c5fa44503d6a127be0191e022804a5e9d1/src/main/java/com/jcraft/jsch/Session.java) also discards the failure text. The SDK keeps `ConnectionFailed` for both cases. It does not infer that the client needs a host helper.

## Reproduce

Run the JVM tests on Linux with JDK 17, `sshd`, and `ssh-keygen`:

```sh
HERDR_SSH_STREAMLOCAL_E2E=true ./gradlew jvmTest --no-daemon \
    --tests '*SshStreamLocalInteropTest' --tests '*SshStreamLocalBlockedWriteTest' --tests '*SshByteStreamCloseRaceTest'
```

The required `ssh-e2e` CI job runs these cases and rejects incomplete reports. The fixtures use temporary keys and a loopback SSH server with `MaxSessions 0`. They use the invoking account without reading its SSH keys or connecting to its existing sockets.

Run the Android device check locally with the [isolated API 36 emulator setup](../../README.md#use-the-android-tools):

```sh
nix develop .#android -c env HERDR_ANDROID_STREAMLOCAL_SMOKE=true bash scripts/android-device-e2e.sh
```

This check does not run in hosted CI. It uses the SDK to reject a missing path, exchange 4,096 bytes in each direction, read EOF, and close twice.
