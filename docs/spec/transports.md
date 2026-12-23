# Transport and SSH

## Transport contract

A transport provides a connected, bidirectional byte stream. Define its behavior for short reads, multiple messages received together, partial writes, EOF, connection errors, cancellation, and shutdown. Do not combine SSH handling and JSON-RPC in one class.

## SSH exec transport

Start `hc connect` on the remote host through an SSH exec channel. Do not allocate a PTY. Use standard output for the protocol, standard input for outgoing bytes, and standard error for diagnostics only ([S06](upstream.md#source-catalog), [S18](upstream.md#source-catalog)).

```bash
ssh -T user@host hc connect
```

Apply the SSH host-key and credential rules in [security.md](security.md).

## SSH StreamLocal transport

`openResolvedSshStreamLocal` opens an existing remote Unix domain socket through `direct-streamlocal@openssh.com` on JVM and Android. It returns a `ByteStreamTransport` without running a command, requesting a PTY, or opening a TCP listener. It uses the same host-key verification and bounded open as caller-resolved SSH exec. The caller supplies the absolute remote path and handles the application protocol above the byte stream.

This adapter does not replace SSH exec for `hc connect`. See the [StreamLocal usage guide](../../README.md#connect-to-a-remote-unix-domain-socket) for server requirements and the [verified cases](../progress/05-ssh-streamlocal.md) for its tested scope.

## Local process transport

Start `hc connect` as a child process and use the same protocol. Handle blocked standard error output, process exit, unexpected output during connection setup, and the case where `hc` is not on `PATH`. The initial SDK does not have to install Herdr-core on a remote host automatically.
