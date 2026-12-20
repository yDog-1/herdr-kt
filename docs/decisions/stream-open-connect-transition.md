# `hc connect` and the `stream.open` mode switch

Status: unresolved for Core commit `87897769d249586853732804463d7932d8b5fcde`. The evidence is a source inspection and a Rust test of the extracted stdin forwarder. It does not include a run of a live candidate `hc` binary.

## Where the parsers disagree

- [`server.rs`, `connection`](https://github.com/herdrdev/herdr-core/blob/87897769d249586853732804463d7932d8b5fcde/crates/herdr-core/src/server.rs#L204-L279) accepts `stream.open` or `stream.check` as the next request after a successful plain `hello` on a fresh connection. It hands the socket and its buffered reader to the stream handler.
- [`stream/bridge.rs`, `local`](https://github.com/herdrdev/herdr-core/blob/87897769d249586853732804463d7932d8b5fcde/crates/herdr-core/src/stream/bridge.rs#L85-L140) writes a newline-terminated JSON success response with `ready: true` before reading and writing binary frames for `stream.open`. `stream.check` returns readiness and session information. It does not enter the binary bridge.
- [`cli.rs`, `connect`, `forward`, and `plain_line`](https://github.com/herdrdev/herdr-core/blob/87897769d249586853732804463d7932d8b5fcde/crates/herdr-core/src/cli.rs#L772-L869) keeps reading stdin with `read_until(b'\n', ...)` until `plain_line` recognizes a framed `hello` or `events.subscribe`. It then switches to the byte copy loop. `stream.open` does not trigger that switch. The line reader can hold input without LF until EOF. If EOF leaves a partial line, the forwarder appends LF before writing it.

Core's dedicated [stream command](https://github.com/herdrdev/herdr-core/blob/87897769d249586853732804463d7932d8b5fcde/crates/herdr-core/src/cli/streams.rs#L49-L81) upgrades a socket directly. Success through that command would not establish success through `hc connect`.

## Reproduce the stdin byte change

Run this from a local Core repository that contains the candidate commit and the v0.1.23 commit. The test copies `Owed`, `forward`, `plain_line`, and `pump` from the candidate into a scratch Rust crate. It uses v0.1.23's lockfile to retain the probe's Rust dependencies, including the now-yanked `serde` version. It starts no server.

```sh
(
	set -eu
	scratch=$(mktemp -d)
	trap 'rm -rf "$scratch"' EXIT
	mkdir "$scratch/src"
	git show 87897769d249586853732804463d7932d8b5fcde:crates/herdr-core/src/cli.rs > "$scratch/cli.rs"
	git show d21484342a1431b018f41e753b328ad049983649:Cargo.lock > "$scratch/Cargo.lock"
	cat > "$scratch/Cargo.toml" <<'EOF'
[package]
name = "connect-stream-probe"
version = "0.0.0"
edition = "2021"

[dependencies]
serde_json = "=1.0.154"
EOF
	{
		printf '%s\n' 'use serde_json::Value;' 'use std::io::{Cursor, Read};'
		awk '
			/^struct Owed \{/ { print "#[derive(Default)]"; copy = 1 }
			copy { print }
			/^fn pump\(/ { pump = 1 }
			pump && /^}$/ { exit }
		' "$scratch/cli.rs"
		cat <<'EOF'
fn main() {
    let hello = br#"{"jsonrpc":"2.0","method":"hello","id":1,"params":{}}"#;
    let open = br#"{"jsonrpc":"2.0","method":"stream.open","id":2,"params":{"on":"test","kind":"tcp","port":1234}}"#;
    let framed = br#"{"jsonrpc":"2.0","method":"hello","id":1,"params":{"framed":true}}"#;
    let frame = [1, 0, 0, 0, 0, 1, 0, 0, 0, 0xff];

    assert_eq!(plain_line(open), (true, false));
    assert_eq!(plain_line(framed), (true, true));

    let mut input = hello.to_vec();
    input.push(b'\n');
    input.extend_from_slice(open);
    input.push(b'\n');
    input.extend_from_slice(&frame);

    let mut output = Vec::new();
    forward(&mut Cursor::new(&input), &mut output, &Default::default());
    assert_eq!(output, [input.as_slice(), b"\n"].concat());
    println!("Output ends in ff 0a; input ends in ff.");

    let control = [framed.as_slice(), b"\n", &frame].concat();
    output.clear();
    forward(&mut Cursor::new(&control), &mut output, &Default::default());
    assert_eq!(output, control);
}
EOF
	} > "$scratch/src/main.rs"
	cargo run --quiet --manifest-path "$scratch/Cargo.toml"
)
```

The extracted forwarder passes a final input byte of `0xff` as `0xff 0x0a` at EOF in the `stream.open` case. The framed `hello` control preserves the input bytes. The probe does not establish when a live peer receives a partial write or how the bridge handles the extra LF.

## Decision

Do not treat a successful `stream.open` JSON result as proof that `hc connect` carries binary frames unchanged. Leave the current SDK behavior in place. Before claiming support through `hc connect`, compare byte delivery through the candidate CLI with direct local IPC using the same isolated Core and peer. Wait for the success response, send a complete frame without LF while stdin remains open, and test EOF separately. Record the exact binary identity and the bytes observed at the Core end. This discrepancy applies to the dedicated stream path and does not block evaluation of ordinary management RPCs.
