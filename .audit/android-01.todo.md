# ANDROID-01 (05-android) todo

Goal: build the public SDK for Android, record the tested target and minSdk, prove SSH/JSch and
kotlinx work under the Android build. ANDROID-02 stays out of scope; only KVM/emulator
availability is probed and recorded. No commits.

## Feature playbook

1. Trace the affected subsystem.
   - `jvmMain` holds `TransportInternals.kt` and `transport/ssh/**`, shared with Android; `LocalProcessTransport.kt`
     stays JVM-only by scope. `commonMain` holds codecs, session, RPC.
2. `architect` for the shape.
   - skip: the shape was settled by a throwaway prototype in `/tmp/android-proto` (measured: KMP axis
     `androidLibrary` vs `android` block, manual `dependsOn` vs `applyDefaultHierarchyTemplate`, conditional vs
     always-on Android target).
3. Throughput checkpoint.
   - Blocking first steps: Gradle wiring must produce the AAR and run `testAndroidHostTest` before shared code moves.
   - Independent workstreams: n/a: docs and evidence depend on the finished build result, one owner writes all.
   - Shared mutable state: `build.gradle.kts`, `settings.gradle.kts`, `gradle/libs.versions.toml`,
     `docs/progress/05-android.md` are one-writer files; this delegate holds them exclusively.
   - Smallest safe decomposition: one owner, because the Gradle wiring, the source moves, and the single
     `check bundleAndroidMainAar` verification are one coupled unit.
4. Delegate code-writing to a subagent.
5. Verify on the matching surface.
6. Rebase into small, ordered commits.
   - skip: the kickoff forbids commits in this task worktree.
7. If the design is contested, `interrogate` before shipping.
   - skip: the prototype fixed the wiring; no contested fork remains.
8. Run **Opening a PR**.
   - skip: the kickoff forbids committing and opening a PR.

## TDD units

- Red 1: `bundleAndroidMainAar` does not exist on the base build.
- Red 2: with the Android target added but SSH code still in `jvmMain`, `testAndroidHostTest` fails to compile
  (`SshExecTransport` unreachable from the shared Android/JVM test set).
- Green: SSH and transport internals move to `src/jvmAndroidMain`; `check bundleAndroidMainAar` passes in the
  Android shell, running the JVM suite and the Android host suite.
- Evidence: `.audit/android-01/` logs referenced from `docs/progress/05-android.md`.

## Done bar

Independent review of the diff, `./gradlew check` green in the Android shell, AAR contents checked, minSdk
rationale recorded as a proposal, ANDROID-02 left unchecked with a KVM/emulator probe note.
