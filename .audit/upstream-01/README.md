# UPSTREAM-01 verification evidence

Retrieved 2026-12-10 UTC. All Core runtime checks used a unique `HC_SESSION` and temporary HOME and XDG directories. The official Linux x86_64 archive matched the official v0.1.23 manifest and reported `hc 0.1.23`.

## Official Core distribution

- Manifest: `core-release-manifest.json`, SHA-256 `01c2465db2f58efc7fe0d7c338c9865c7bfa097599cbe5b4112219ff53a14da3`.
- Binary archive URL: `https://releases.herdr.dev/core/0.1.23/herdr-core-linux-x86_64.tar.gz`.
- Archive SHA-256: `c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`.
- GitHub's Releases API returned an empty list. The Core installer and tagged release workflow use `releases.herdr.dev`, which serves the official binary assets.

## Herdr App compatibility

- `app-hc.rs` is `src/hc.rs` from App commit `4e6c8b3b3a146925aeae9069d4c06d328c2c44a1`, SHA-256 `fb4ec4c2986c93e47838cfc5d366ee6cb7bbb87d16c33e12c85a358371b09e1d`.
- `app-core-version.txt` contains `0.1.11` from that App commit, SHA-256 `66d60356172ccafdd334fca9bf33243c8409216a733dcde0d66a24fd70ee8132`.
- App source declares protocol generation 1. Its compatibility check requires Core 0.1.11 or later and nine RPC methods. The official Core hello reports generation 1 and version 0.1.23. Its 36-method list contains all nine required methods.
- App v0.1.21 does not pin one exact Core commit or tag. These observed hello values satisfy the App's source-level acceptance criteria. The App and its Rust compatibility predicate were not run against Core v0.1.23. This is not end-to-end App verification.

## Runtime hello test

Run the verification script from the repository root:

```sh
.audit/upstream-01/verify-official-core.sh
```

The script fetches the official manifest and binary, checks the manifest digest against `upstream.lock`, checks the archive digest before extraction, runs plain and framed `hello` against isolated state, checks both replies, verifies `app-required-methods.txt` exactly matches the `USES` declaration in pinned `app-hc.rs`, stops Core, and removes its temporary root. These runtime checks use explicit failures rather than Python `assert`, so `PYTHONOPTIMIZE=1` cannot disable them. Both normal and optimized runs passed. The raw JSON-RPC replies are in `hello-plain.jsonl` and `hello-framed.jsonl`.

The replies report generation 1, version 0.1.23, and the `automatic_input` and `resize_notifications` features. The plain request returned `framed: false`; the framed request returned `framed: true`. This test does not verify `terminal.attach` per-path capability confirmation, framed stream operations, or event delivery.

A first exploratory run with a source-built executable issued `server status` after `server stop`, which auto-started that isolated Core. I killed that process by PID. The final official-asset test stopped Core and removed its temporary root. A separate check confirmed that root was absent.

The `decisions.tsv` runtime row's original timestamp was wrong. Its final correction row points to the transcript timestamp for the actual run, 11:25:33Z. The transcript is `/home/ydog-1/.pi/agent/pstack/01a25f99-22f8-74cf-9ae2-a375faeb904a/agents/2026-12-10T11-22-29-004Z_b01fcd36-23c7-497b-89a4-4b6651636e1f.jsonl`.
