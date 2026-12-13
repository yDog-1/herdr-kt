# SSH-01 design

## Pinned basis

- Core v0.1.23, commit `d21484342a1431b018f41e753b328ad049983649` (`upstream.lock`).
- S06 `docs/machines.md`: `ssh box hc connect` carries the protocol over stdin/stdout, and "if the connection
  closes at once, check that the remote login prints no extra text to stdout. The connection carries a byte
  protocol, not a terminal session." A custom command "must carry stdin and stdout unchanged and ask no
  questions", and must not request a remote PTY.
- S18 (dependency candidates): `com.github.mwiede:jsch` is the SSH library the architecture specification names.
- SDK requirements: `docs/spec/transports.md` (exec, no PTY, stdout/stdin protocol, stderr diagnostics) and
  `docs/spec/security.md` (host keys verified, unknown needs explicit approval or safe first use, changed rejected,
  credentials never logged).

## Data shapes

| Concern | Shape | Why |
| --- | --- | --- |
| Byte stream | existing `ByteStreamTransport` | SSH adds no new protocol API; it is one more adapter. |
| Target | `SshExecConfig(host, user, port, remoteCommand)` | One immutable value, validated at the boundary. `remoteCommand` is a list, so the remote line is quoted by the transport and no caller builds a shell string. |
| Credentials | sealed `SshCredentials` with `KeyFiles(paths, passphrase supplier)` and `Password(supplier)` | Illegal states (a password and a key file in one object) are unrepresentable, and suppliers keep the secret out of stored config. |
| Host key policy | `SshHostKeyVerification(store, unknownKeyPolicy)` | Two independent settings: where trust is stored, and what an unknown key does. A changed key is a separate verdict that no policy can allow. |
| Host key | `SshHostKey(algorithm, blob)` with `SHA256:` fingerprint | The store key and the error payload are the same type; the fingerprint is derived, never supplied. |
| Trust store | `SshHostKeyStore.keys(host, port)` / `record(host, port, key)` | An interface admits in-memory tests, files, and application-owned storage. `known_hosts` is one implementation, not the model. |
| Errors | sealed `SshTransportException` with `HostKeyRejected(reason, fingerprint)`, `AuthenticationFailed`, `ConnectionFailed`, `SessionClosed`, `LimitExceeded`, `RemoteExitTimeout` | Callers branch on typed causes. No message carries a credential. |
| Diagnostics | bounded `stderrTail` only | Standard error is diagnostics by contract; it never joins the read stream. |

Lifecycle: `SshExecTransport.open(config)` returns only after key exchange, authentication, and the exec request
succeed, so an instance is always usable. States are OPEN and CLOSED; `close()` is idempotent, and cancelling
`read`, `write`, or `awaitExit` closes the transport.

## Library and test choices

| Option | Client | Server for tests | Verdict |
| --- | --- | --- | --- |
| A | `com.github.mwiede:jsch` | Apache MINA SSHD | **Chosen.** JSch is the dependency S18 names, is Java 8 target (Android-friendly), logs nothing by itself, and exposes a `HostKeyRepository` for a policy bridge. MINA SSHD provides an ephemeral in-process server, so tests are cross-implementation: a verifier bug cannot be masked by the same library on both ends. |
| B | Apache MINA SSHD client | Apache MINA SSHD server | Rejected: one implementation on both ends weakens host-key and auth tests, and the architecture names JSch. |
| C | `com.hierynomus:sshj` | Apache MINA SSHD server | Rejected: adds BouncyCastle and slf4j to the runtime for no requirement JSch misses at this scope. |

## Known limitations at this pin

- Keyboard-interactive authentication, SSH agent authentication, proxies, and jump hosts are not implemented.
  The scenario spec asks for authentication; key files (with passphrase) and password cover it.
- `KnownHostsFile` reads `@cert-authority` and `@revoked` lines but ignores them; certificate and revocation policy
  is outside this SDK. It never writes hashed host names, so entries it records are readable by other tools and
  vice versa; every other line is copied through verbatim when `record` rewrites the file. Two writers of one file
  are not coordinated.
- The transport lives in the existing module's `jvmMain` source set rather than a separate `transport-ssh` module.
  The architecture document proposes module boundaries but allows them to change; a split is deferred until the
  Android module and publication layout exist, and it does not change any required scope.
- `awaitExit()` polls the channel every 10 ms. JSch exposes no completion callback for an exec channel.

## Test isolation

Every test creates its own temporary root, generates its own RSA user key and host key, and starts its own MINA
SSHD instance on `127.0.0.1` with an ephemeral port. No test reads a real SSH key, a real `known_hosts` file, or a
shared system sshd. Remote commands run as child processes of the test server, never a real Herdr-core.
