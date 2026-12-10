# Phase 1. Codecs

Read the [wire protocol](../spec/protocol.md) and [test policy](../spec/testing.md#test-layers).

- [ ] **CODEC-01** Verify the JSONL codec against plain messages, split and combined reads, invalid input, EOF, and length limits.
- [ ] **CODEC-02** Verify the binary codec against independent byte vectors, partial and consecutive frames, malformed headers and payloads, and size limits.
