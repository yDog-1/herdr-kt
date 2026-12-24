# Project roadmap and progress

The linked checklists record project progress. The [specifications](../../AGENTS.md#start-a-task) define what each checklist must verify. No SDK work is counted as complete just because the specifications exist.

## Phases

Select the initial upstream target before other development. Work on independent checklists after their actual prerequisites are met, even when an unrelated checklist or upstream-only discrepancy remains open. A phase may have work in progress while an earlier phase remains incomplete. Do not close a phase or claim release conformance until its required checks and prerequisites pass. An unresolved upstream discrepancy blocks only the affected SDK contract or release claim. Record it without marking mandatory checks as passing. Add real-server integration tests as you implement each RPC.

Before closing phase 4, verify every entry in the [wire contract inventory](../spec/conformance.md#frame-event-and-capability-contracts). The SDK tests for applicable upstream stream and event assertions and the load tests must pass. Phase 6 audits these results as part of full conformance.

| Phase | Checklists |
| --- | --- |
| 0. Foundation | [Upstream pin](00-upstream.md), [upstream RPC alignment](00-upstream-rpc-alignment.md), [test and protocol inventory](00-inventory.md), [build and isolation](00-build.md) |
| 1. Codecs and transports | [Codecs](01-codecs.md), [stream and local process transports](01-local-transport.md) |
| 2. Sessions and RPC | [Session and handshake](02-session.md) |
| 3. Typed RPC | [Schema and code generation](03-typed-rpc.md) |
| 4. Streams and events | [Channels](04-channels.md), [terminals](04-terminals.md), [events](04-events.md), [file transfer](04-file-transfer.md) |
| 5. SSH and Android | [SSH](05-ssh.md), [Android](05-android.md) |
| 6. Conformance | [Full verification](06-conformance.md) |
| 7. Distribution | [Release](07-release.md), [proposed 0.x and 1.0 release roadmap](07-release-roadmap.md) |

The [Herdr App layout reader](herdr-app-layout.md) has a separate checklist because it extends the SDK without changing Core conformance.

To list checklist items in the current checkout, run these commands from the repository root:

```sh
git grep --untracked -nE '^- \[[ x]\] ' -- docs/progress/
git worktree list
```

For merged progress, run `git grep -nE '^- \[[ x]\] ' main -- docs/progress/`. The `main` view excludes unmerged work. Use the active branch or PR for work in progress. `git worktree list` shows local worktrees only.

## One writer per checklist

1. Before creating a task worktree, agree on the checklist file and affected code paths with the coordinator. Check active worktrees and PRs for overlap. Use a branch named `task/<checklist-stem>`, such as `task/04-events`. Resume an existing assignment instead of starting a second worktree for the same checklist.
2. If two tasks in one checklist need to run in parallel, split the checklist into separate files **before** branching. Keep the item IDs and link the new files from the original checklist. Each file has at most one active writer. Do not have concurrent worktrees edit separate lines in one checklist.
3. Change only your assigned checklist. For shared files such as `upstream.lock`, the build configuration, or an inventory, agree on one writer or use separate files. If the inventory uses separate files, derive the report from them instead of having each task edit the report.
4. Keep status out of this index, `AGENTS.md`, and the specifications. Report a dependency on another task in your own checklist or PR. Use one file per upstream discrepancy under `docs/decisions/`. For a change to the contract, coordinate a separate edit with the project owner. Audit material under `.audit/` is task-workspace evidence: it is git-ignored and deleted after the task merges. A `.audit/` path in a checklist note therefore names a file that no longer exists; the note must state the verified behavior and the command that reproduces it.

Leave an item unchecked while it is open, in progress, or blocked. Record blockers beneath the item and remove the blocker note when resolved. Check an item only after its acceptance tests pass or its required evidence exists. Link that evidence beneath the item. Include the checklist update in the same PR as the work. A failed, skipped, unavailable, or unrun required check must not be marked complete.
