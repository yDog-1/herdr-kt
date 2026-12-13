# CHANNEL-01 task checklist

Scope: logical channel routing, attach response followed by immediate data, channel closure.
CHANNEL-02 (credit, flow control, slow consumers) is out of scope.

- [x] Trace the affected subsystem (HerdrSession, BinaryFrameCodec, generated RPC, pinned wire spec).
- [x] Probe the pinned Core wire behaviour with a throwaway script (attach reply, paint, CLOSE echo).
- [x] Red: unit tests for channel routing, attach reply plus first paint in one read, channel closure.
- [x] Red: record the failing run in `.audit/task-04-channels/`.
- [x] Green: implement channel registry, frame routing, and channel close in the session.
- [x] Green: bind `terminal.attach` typed and retire its refusal.
- [x] Real Core interop test: attach, first paint, channel-0 liveness, detach echo.
- [x] Full `./gradlew check` green with JDK 17 toolchain.
- [x] Independent review by a subagent that did not write the change (9 findings, all fixed or dispositioned).
- [x] Evidence logs and CHANNEL-01 checklist update.
- [ ] skip: commit (the kickoff forbids committing).
