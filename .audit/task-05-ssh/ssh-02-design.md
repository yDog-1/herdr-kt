# SSH-02 design: dedicated-server E2E

## Requirement

`docs/spec/testing.md` names the E2E layer: "Dedicated SSH server and real Core, key authentication, host keys,
and disconnection". `docs/spec/transports.md` fixes the shape (exec, no PTY, stdout/stdin protocol, stderr
diagnostics) and `docs/spec/security.md` fixes host key, credential, and test-isolation rules. `docs/spec/ci.md`
lists the "SSH E2E" job. SSH-01 covers the transport against an embedded server; SSH-02 must exercise the same
transport against a real OpenSSH server and the pinned Core, so the login shell, sshd's environment handling, and
real key files are in the loop.

## Structure

`DedicatedSshd` (jvmTest only) owns everything one test needs:

| Field | Purpose |
| --- | --- |
| temp `root` (0700) | all keys, config, log, wrapper, and the isolated Core tree |
| `sshdProcess` | `sshd -D -e -f <root>/sshd_config`, absolute path, output to `root/sshd.log` |
| `port` | free port on 127.0.0.1, picked by a probe socket |
| `hostKey` / `hostKeyFingerprint` | SDK-parsed key and `ssh-keygen -l -E sha256` value, cross-checked |
| `clientKey` / `unauthorizedClientKey` | generated ed25519 keys; only the first is in `authorized_keys` |
| `wrapper` | an absolute-path script that checks the sshd `SetEnv` marker, writes a stderr diagnostic, sets the isolated environment, then `exec <core> connect` |
| `isolatedEnvironment` | `HC_SESSION=test-<32 hex>`, HOME and the five XDG directories under `root/remote` |

The test class drives it through `SshExecTransport.open(config)` and `HerdrSession.connect(transport)`.
`config()` builds an `SshExecConfig` whose remote command is the wrapper, so the protocol runs through a real
login shell, real sshd, and real file permissions. A lost probe-port race is retried up to three times; sshd
startup for any other reason fails the test.

The cancellation test cancels a pending `terminal.wait` against a 250 s server-side wait and checks the elapsed
time, so an SDK that ignores cancellation cannot pass. The disconnection test starts the same wait, lets it
reach Core, then kills the sshd session; the test requires that in-flight call to fail within 10 s. Plain mode
serializes Core calls, so a cancelled call still occupies Core until it ends; the test asserts the prompt cancel
and an open session, not that another RPC runs during the abandoned call.

sshd configuration: `ListenAddress 127.0.0.1`, ed25519 `HostKey` and `PubkeyAcceptedAlgorithms`,
`AuthorizedKeysFile` absolute, `StrictModes no` (temp home), `UsePAM no`, publickey only, `PermitUserEnvironment
yes`, `SetEnv HERDR_SSH_E2E_SETENV=<marker>`, `MaxAuthTries 2`, `LogLevel VERBOSE`. The wrapper exits 96 if the
marker is missing, so a lost sshd `SetEnv` fails the test instead of passing silently.

## Isolation and cleanup

Every test gets its own root, port, keys, Core session, and sshd. The wrapper sets `HC_SESSION`, `HOME`, and the
XDG directories, never touching the developer's real Core state. `close()` runs in `finally` (through `use`, so a cleanup failure is suppressed onto the test failure): stop the
Core server with the isolated environment, wait until no process carries the session's `HC_SESSION` (from
`/proc/<pid>/environ`; `hc server status` is not used because it starts a server), kill any sshd session child,
terminate sshd, assert the process is dead and the port refuses connections, assert the temp root was deleted.
`awaitNoSessions()` covers sshd descendants plus remote `hc connect` bridges, so a remote command orphaned by a
killed session still fails the test. Core servers and Core-kept terminals are excluded because they outlive a
connection by design and the Core stop ends them.

## Gating

`HERDR_SSH_E2E_CORE` names the pinned executable. The test skips when the variable is unset or `sshd`/
`ssh-keygen` are not on PATH, and fails (never skips) when the binary's SHA-256 is not
`10efdba0…` or the tools are unusable. The fingerprint expectation comes from `ssh-keygen`, not from SDK code.
`README.md` documents the run command. A reused Gradle daemon keeps the environment it started with, so the
documented run uses `--no-daemon` or a fresh `GRADLE_USER_HOME`.
