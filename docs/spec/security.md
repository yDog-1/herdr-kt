# Security and reliability

Herdr-core access grants authority comparable to the remote account's shell. Assume that the connection endpoint and user are trusted. Do not imply that the SDK provides its own authentication ([S07](upstream.md#source-catalog)).

- Always verify SSH host keys. Require explicit approval or a safe first-use registration for an unknown key. Reject changed keys by default. Do not make an unconditional trust mode the default.
- Do not write SSH keys, passphrases, passwords, or other credentials to logs, exceptions, or CI artifacts. Allow applications to use their own credential storage. Do not persist credentials unnecessarily in the SDK.
- Set reasonable limits for JSON line length, frame length, pending RPCs, and queues. Check limits before allocating data. Keep limits consistent with the upstream protocol. Expose and document the limits as public configuration.
- Make resource shutdown idempotent. On disconnect, timeout, or cancellation, release waiting RPCs and streams. Disable raw communication logs by default because they may contain secrets.
- Do not automatically retry operations unless the official contract allows it. Do not blindly retry a state-changing RPC after a timeout or disconnect. If communication fails mid-operation, distinguish an unknown outcome from a confirmed failure.
- Never execute transferred files automatically or write them outside the paths specified for the transfer.
- Isolate tests with temporary directories, a dedicated `HC_SESSION=test-*`, XDG-related directories, and, when needed, a dedicated OS user or container. Do not treat a session name alone as a security boundary. Do not reuse a live Herdr-core instance or real SSH keys in tests.

The transport and file-transfer specifications refer to these SSH, test-isolation, and path-safety requirements. See [transports.md](transports.md) and [protocol.md](protocol.md).
