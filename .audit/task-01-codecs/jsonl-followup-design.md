# JSONL interoperability review follow-up

## Evidence and contract

The pinned Core v0.1.23 run is documented in `core-interoperability-final.log`. Review confirmed that the fixture is real and isolated but found that the SDK request LF was not asserted, JSON primitive coercions/error coexistence were not rejected, and workload descendants can escape the runner's process group. The new timeout regression makes a child call `setsid` (`start_new_session=True`) and fail if it survives cleanup. Its pre-fix red is recorded in `external-timeout-session-red.log`.

The request shape is an encoded byte array; the result shape is a JSON-RPC success envelope; the cleanup shape is a unique per-workload process identity carried in the environment. No SDK API or Core contract changes.

## Cleanup shape options

1. Assign every workload a random environment identity, kill its owned process group, then scan `/proc` and signal only processes carrying that exact identity via pidfd. This covers ordinary descendants and descendants that create a new session, without matching or stopping unrelated processes. It works for arbitrary workload tools and keeps cleanup ownership inside BUILD-03.
2. Special-case Gradle/Kotlin daemon configuration, such as an isolated Gradle home plus in-process Kotlin compilation, and stop daemons through Gradle. This narrows the cleanup mechanism to one current workload, does not cover any other escaped child, and couples BUILD-03 to implementation details.

Chosen: option 1. One unique identity owns the complete bounded workload regardless of tool. Pidfd signaling avoids PID-reuse races after the environment identity is verified. The existing process group remains the fast first cleanup; the identity scan covers detached sessions after timeout and normal completion. Workload output goes to temporary files so detached children cannot keep a pipe open. The regression checks externally observable child exit.

## Verification

- `core-interoperability-final.log` records one pinned-Core test with zero skips, failures, or errors. The request assertion requires exactly one final LF. The response helper checks JSON primitive types and canonical token values and rejects any `error` member. `json-envelope-final.log` records the synthetic rejection test, while `interop-request-red-final.log` records failure when the LF is removed.
- `external-timeout-final-green.log` records cleanup of a tagged child in a separate session and bounded return when a child strips its workload identity but retains output handles. The tests open pidfds and verify fixture identity before signaling. `pidfd-identity-red.log` and `pidfd-identity-green.log` record the wrong-identity regression.
- `successful-workload-child-green.log` confirms normal workload completion stops tagged children before Core shutdown. `successful-workload-child-red.log` records the pre-fix failure.
- `invoke-timeout-final.log` confirms a test-helper timeout lets the lifecycle runner complete Core cleanup.
- `gradle-timeout-final.log` records a real 7.5-second Gradle timeout after observing a daemon with the workload identity, Core shutdown, and no remaining process with that identity. `timeout-daemon-observation.log` records the observed daemon type.
- `lifecycle-final.log` records 20 passing lifecycle tests. `interop-report-tests-final.log` records 3 passing result-report tests. `full-check-final.log` and `precommit-final.log` pass.
- No commit was made. Keep CODEC-01 open pending the independent correctness review of the latest fixes.

## Independent-review follow-up

The review of head `868975360c4b5b9ab1d252f96237ced8d37eee22` confirmed the LF and JSON assertions. It found that a child can remove `HERDR_BUILD03_WORKLOAD_ID`, call `setsid`, and outlive cleanup. It also found that Gradle can use the operator's `~/.gradle` when only `HOME` is overridden.

### Containment options

1. Run every external workload as PID 1 in a private Linux PID namespace created with `unshare --user --map-root-user --pid --fork --mount-proc`. When that namespace's init exits, the kernel terminates the remaining namespace processes, including detached children that removed environment tags. Fail closed if `unshare` or user namespaces are unavailable. This makes the workload's process tree an OS-owned boundary.
2. Keep process-group and environment-tag cleanup, but narrow the supported workload contract to forbid detached children and configure this specific Gradle invocation to avoid both Gradle and Kotlin daemons. This depends on Gradle behavior and cannot contain an arbitrary workload that violates the contract.

Choose option 1. BUILD-03 runs on Linux and the environment supports an unprivileged PID namespace. Add a regression child that starts a new session and strips its workload identity; require the runner to kill it without help from test cleanup. This replaces the earlier tag-scan cleanup choice. The per-workload identity remains only as test diagnostics; namespace exit owns process cleanup.

### Namespace teardown options

The final review confirmed that killing the `unshare` supervisor's process group can return before detached namespace children finish exiting. The test helper's `/proc/*/environ` scan also reads unrelated same-user process environments.

1. Keep the `unshare` supervisor alive to reap its direct namespace init. On timeout, signal the namespace init through a pidfd. Hold an fd for its PID namespace and poll only `/proc/*/ns/pid` metadata until no process belongs to that namespace. Give fixture children a pidfd through a private Unix socket, so tests do not inspect unrelated environments. If cleanup cannot be confirmed by a deadline, preserve the isolated Core tree and defer Core shutdown.
2. Use a delegated cgroup v2 with `cgroup.kill` and wait for `cgroup.events` to report `populated 0`. This gives kernel-managed process ownership, but requires writable cgroup delegation that the runner does not guarantee.

Choose option 1. The user namespace is available in the pinned Linux test environment. A private socket handshake transfers the namespace init pidfd and namespace fd to the host before the workload command starts. On teardown, the runner signals init through the pidfd, waits for the `unshare` supervisor to reap it, and polls PID-namespace inode metadata until the namespace is empty. The fixture child passes its pidfd through a private Unix socket; no test helper scans process environments.

### Gradle state options

1. Add `GRADLE_USER_HOME` to the isolated lifecycle environment and point it at a new directory below the runner's private temporary root. Kotlin's `user.home` does not change when only shell `HOME` changes, but Gradle honors `GRADLE_USER_HOME` explicitly.
2. Wrap the run with a JVM property override for `user.home` and leave Gradle's normal home selection unchanged.

Choose option 1. It keeps Gradle distributions, caches, init scripts, and daemon state inside the fixture root. Validate the fixture path before the runner launches Gradle, retain the Kotlin environment guard, and test both boundaries.
