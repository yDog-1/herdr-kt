# Transport and SSH

## Transport contract

A transport provides a connected, bidirectional byte stream. Define its behavior for short reads, multiple messages received together, partial writes, EOF, connection errors, cancellation, and shutdown. Do not combine SSH handling and JSON-RPC in one class.

## SSH exec transport

Start `hc connect` on the remote host through an SSH exec channel. Do not allocate a PTY. Use standard output for the protocol, standard input for outgoing bytes, and standard error for diagnostics only ([S06](upstream.md#source-catalog), [S18](upstream.md#source-catalog)).

```bash
ssh -T user@host hc connect
```

Apply the SSH host-key and credential rules in [security.md](security.md).

## Local process transport

Start `hc connect` as a child process and use the same protocol. Handle blocked standard error output, process exit, unexpected output during connection setup, and the case where `hc` is not on `PATH`. The initial SDK does not have to install Herdr-core on a remote host automatically.
