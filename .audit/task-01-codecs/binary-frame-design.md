# CODEC-02 binary frame design

## Pinned evidence

Core `d21484342a1431b018f41e753b328ad049983649`, `schema/README.md` SHA-256 `fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b`, specifies `[channel u32 LE][kind u8][len u32 LE][payload]` with payload at most 16 MiB. `crates/herdr-core/src/wire.rs` at the same commit sets a 9-byte header, rejects only lengths above 16 MiB when decoding the header, and reads a fully sized payload. It does not reject unknown kind bytes or impose kind-specific payload shape in this codec. Therefore this codec will validate framing/length/completeness only; kind-specific payload and direction validation stays out of scope.

## Competing shapes

1. Hold a growable byte queue, append every input chunk, repeatedly parse complete frames, then compact remaining bytes. This is straightforward but copies payloads and makes the retained suffix harder to bound and reason about.
2. Use a two-state decoder: collect exactly 9 header bytes, validate the unsigned length before allocation, then collect exactly that payload into a bounded array. Return every completed frame for a feed call while retaining only one incomplete frame. The caller owns the input array and may feed a JSONL read-ahead suffix unchanged.

Choose shape 2. It has one owner for the incomplete frame, validates before payload allocation, and preserves all frame bytes without interpreting frame kind or payload content. Public values use `UInt` for channel and `UByte` for kind, matching their wire widths. A configurable decoder limit may lower, but never raise, the pinned 16 MiB maximum.

## Acceptance

Independent expected byte vectors; split header and payload; consecutive frames; preserved JSONL-to-frame read-ahead; malformed/truncated payload and oversized length rejection; exact and configured size boundaries; decode rejects impossible configured limits; no implementation restriction on unknown kinds beyond wire value width. TDD Red and Green logs, full Gradle gate, review, and any real Core observation are attached to the checklist without claiming kind/payload validation absent from pinned Core.
