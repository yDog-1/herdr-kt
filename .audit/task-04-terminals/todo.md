# TERMINAL-01 task checklist

Goal: verify terminal attach, raw input and output, resize, focus, display facts, and detach
against the pinned Core (Core v0.1.23 at `d2148434`, runtime binary `10efdba0…`).
TERMINAL-02 (automatic input replies, size control) and CHANNEL-02 (credit) stay out of scope.

- [x] Trace the affected subsystem (HerdrSession routing, ChannelStream, BinaryFrameCodec, pinned wire spec).
- [x] Probe the pinned Core with a throwaway script: RESIZE out/observer-in, FOCUS, FACTS, ordering.
- [x] Red: unit tests for RESIZE routing/order, RESIZE/FOCUS/FACTS encoding, attach opt-in acceptance.
- [x] Red: record the failing run in `.audit/task-04-terminals/`.
- [x] Green: implement RESIZE/FOCUS/FACTS in ChannelStream and HerdrSession.
- [x] Green: retire the `resize_notifications` refusal.
- [x] Real Core interop test: attach, paint, typing, resize, observer order, focus, facts, detach.
- [x] Full `./gradlew check` green with the JDK 17 toolchain.
- [x] Independent review by a subagent that did not write the change (12 findings, all fixed or reported).
- [x] Evidence logs and TERMINAL-01 checklist update.
- [ ] skip: commit (the kickoff forbids committing).
