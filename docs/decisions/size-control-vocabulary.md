# Size-control vocabulary and automatic input at the pinned Core

Status: resolved for this pin by following the pinned specification. Reassess if the pin moves to a
Core that speaks the newer vocabulary.

## Pinned evidence

Core is pinned to `d21484342a1431b018f41e753b328ad049983649` (v0.1.23) in `upstream.lock`. The App is
pinned to v0.1.21, commit `4e6c8b3b3a146925aeae9069d4c06d328c2c44a1`.

- `schema/README.md`, SHA-256 `fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b`:
  the framed kind table lists 0 DATA, 1 CREDIT, 2 CLOSE, 3 RESIZE, 4 FOCUS, 5 FACTS, and 6
  AUTOMATIC_INPUT. There is no kind 7. The attach stream section says "the last active viewer sets
  the size (active: it attached, typed, resized or gained focus)" and gives the kind 6 negotiation
  rule: `hello.features` plus a per-attach `automatic_input: true`, otherwise DATA.
- `schema/hc.openrpc.json`, SHA-256 `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`:
  `terminal.attach` has no `size_control` parameter, and its result has `resize_notifications` and
  `automatic_input` only.
- `crates/herdr-core/src/server.rs` at the pin: the frame dispatch handles DATA, AUTOMATIC_INPUT,
  CREDIT, RESIZE, FOCUS, FACTS, and CLOSE; every other kind falls through `_ => {}`. So a viewer
  that sends kind 7 or 6 to a Core that does not know it loses those bytes silently.
- App v0.1.21 `src/hc.rs`, SHA-256 `fb4ec4c2986c93e47838cfc5d366ee6cb7bbb87d16c33e12c85a358371b09e1d`:
  `attach` sends `"size_control": true` and `resumed` only when `supports_size_control()` sees the
  hello feature, and when the reply says `size_control: false` on a resumed attach it reattaches
  with `resumed: false, size_control: false`. Its `Stream::SizeControl` variant consumes a kind-7
  frame. The App therefore speaks a vocabulary newer than the pinned Core and has a fallback for
  Cores without it.

`docs/spec/protocol.md` lists kind 7 `SIZE_CONTROL` among the client validation targets, which
matches that survey but not the pinned S05 table.

## Interpretation

For this pin the SDK follows S05 and the pinned OpenRPC, as `docs/spec/upstream.md` requires: it
sends and expects no kind 7, no attach `size_control` parameter, and no hello `size_control` feature.
Size control at this pin means RESIZE and FOCUS ownership plus the observer rules S05 states, and
automatic input means kind 6 under the two-confirmation rule with DATA as the fallback.

Sending kind 7 at this pin would be silently dropped by Core, so claiming it would be a false
support claim. The `docs/spec/protocol.md` line stays a survey note until the pin changes.

## Impact

No SDK contract is withheld at this pin. A future pin whose Core advertises `size_control` must
re-evaluate this file and add the kind-7 handling and its fallback, which the App source models.

Verified by `TerminalAutomaticInputTest` and `TerminalViewerControlInteropTest`, recorded in
`.audit/task-04-terminals/terminal-02.md`.
