# BUILD-03 audit artifacts

The runner under `scripts/build-03/` downloads Core v0.1.23 only after verifying its pinned archive hash, starts it with a private HOME/XDG environment and unique `HC_SESSION`, verifies readiness with `hello`, runs a deadline-bounded workload, and checks shutdown with a pidfd. It never scans or signals arbitrary processes.

## Root cause and fix

The failed run in `pidfd-real-run.log` used `HC_SESSION=build03-…` to start and stop the Core, but used a different `b03o-…` session for `server.status`. Pinned Core v0.1.23 at `d21484342a1431b018f41e753b328ad049983649` defines `HC_SESSION` as the isolated Core selector (`crates/herdr-core/src/paths.rs`, `Paths::from_env`), and `client::connect_or_start` starts that session's Core when absent (`crates/herdr-core/src/client.rs`). The status query therefore started a second daemon in the observer session and returned its PID; the later stop targeted only the original build03 session. `server stop` behaved correctly. The runner now makes independent status RPCs through the already-running build03 session, so the PID observed is the one the stop command terminates.

The exact PID 1887891 from the failed run was checked through `/proc`: its executable, `serve` command, `HC_SESSION=b03o-7dec6373`, HOME, and XDG paths tied it to the invocation's observer Core. Its own-session `server stop` returned `{"stopped":true}` and the pidfd confirmed exit. Only then was its private diagnostics directory removed. No other process was signalled or removed.

## Evidence

- `pidfd-real-run.log` preserves the original failure.
- `root-cause-red.log` shows the regression assertion fail before the fix because status used `b03o-…` instead of the started session.
- `current-green.log` records all 13 fake lifecycle tests passing after the fix.
- `pidfd-real-run-fixed.log` records the pinned real-Core rerun. `hello` readiness and bounded `hc --version` passed, and the observed server PID exited after stop.

Run from the repository root:

```sh
python3 scripts/build-03/test_lifecycle.py
python3 scripts/build-03/lifecycle.py --ready-timeout 15 --command-timeout 60 -- --version
```
