# SSH-02 todo (worktree herdr-kt.task-05-ssh, base 45bf1b1)

Goal: prove the SDK transport and session end to end through a dedicated real OpenSSH server to the pinned
Core v0.1.23, covering key authentication, host key policy, cancellation, and disconnection.

Feature playbook steps:

1. Trace the affected subsystem.
   - [x] SshExecTransport/SshExecConfig, HerdrSession, pinned-Core test gating, specs transports/testing/security.
   - [x] Prototype a real sshd as a non-root user against the pinned binary outside the repo, to prove the mechanics.
2. architect: name data shape and organizing structure before code.
   - [x] Record `.audit/task-05-ssh/ssh-02-design.md`: one harness object per test (root, port, keys, wrapper,
     sshd process, isolated Core environment), typed run result, independent fingerprint from `ssh-keygen`.
3. Throughput checkpoint.
   - [x] Blocking first steps: harness + gating (binary SHA, tools) before any assertion.
   - [x] Independent workstreams: n/a: one harness and one test class, one owner, no parallel writers.
   - [x] Shared mutable state: each test owns its temp root, port, keys, sshd process, and HC_SESSION; no sharing.
   - [x] Smallest safe decomposition: single owner (this worker); the harness and its cleanup are the invariant.
4. Implement SSH-02 E2E tests (harness, then tests).
   - [x] Harness: temp root, generated host/client keys, sshd_config (StrictModes no, PermitUserEnvironment,
     SetEnv, publickey only), wrapper that isolates HC_SESSION/XDG/HOME, readiness, cleanup, no leftovers.
   - [x] Tests: hello + rpc.discover + stderr diagnostic, framed hello, unknown host key, first use + persistence,
     changed key under REGISTER_ON_FIRST_USE with unchanged known_hosts, key auth failure without credential
     disclosure, cancellation (blocked read, pending RPC with a time budget), disconnection with a pending RPC.
5. Verify on the matching surface.
   - [x] Targeted E2E run with the pinned binary and dev-shell OpenSSH, repeated.
   - [x] `./gradlew check --rerun-tasks --no-daemon` (full, twice at the final state; logs ssh-02-check-1/2.log,
     302 tests, 0 failures, 42 pre-existing skips).
   - [x] Mutation runs after the review fixes: five mutations each failed their E2E test; earlier ineffective
     attempts and the test bugs they exposed are recorded (ssh-02-mutations.txt).
6. Sequence commits.
   - skip: kickoff says do not commit; leave the assigned branch uncommitted.
7. Independent review (fresh reviewer on another model).
   - [x] thermo-nuclear-review-subagent (opus, separate from the author).
   - [x] Fixed: pending RPC in flight at disconnect, cancel-time budget, close-masked failures (`use`), asserted
     temp-root removal, removed tautological socket check, log-based "no session started" evidence, changed key
     under REGISTER_ON_FIRST_USE with byte-identical known_hosts, orphaned remote-command leak detection, real
     stderr diagnostic, port-race retry, exact SetEnv marker comparison.
   - [x] Recorded, not changed: no CI job in this worktree (README documents the command), no per-test watchdog,
     `/tmp` hardcoded, older sshd fails instead of skipping, plain-mode Core serialization after a cancelled RPC.
8. Update `docs/progress/05-ssh.md` SSH-02 and `.audit/task-05-ssh/evidence.txt` with logs and limitations.

Out of scope (kickoff): commits, other worktrees, Android.
