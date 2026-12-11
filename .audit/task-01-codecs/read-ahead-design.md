# JSONL read-ahead API sketch

Goal: let a caller switch from plain JSONL to framed bytes after a successful `hello`, without interpreting or losing bytes already present after the reply.

Option A returns `JsonLineRead(message, bytesConsumed)` from `feed`. The decoder stops at the first LF. The caller owns the unconsumed suffix and can pass it to the next plain-message decode or directly to the frame decoder. Incomplete lines are held in the codec and report all supplied bytes consumed. EOF reports a final partial message separately.

Option B stores all supplied bytes in an internal queue, exposes one decoded line at a time, and adds a `takeReadAheadBytes` operation for protocol handoff. This hides transport input ownership inside the codec and requires callers to coordinate between queued messages and the binary handoff.

Choose Option A. The codec owns only the partial JSONL line. The caller owns read-ahead bytes and gets an exact byte boundary without an additional queue or a second ownership path. It also lets tests prove that arbitrary binary bytes after a `hello` response remain untouched.

Chosen by the implementer on 2026-12-11 to meet the user's explicit read-ahead requirement. No separate user approval was sought for this reversible API choice. Tests must prove exact suffix preservation, multiple JSONL messages in one read when the caller iterates by `bytesConsumed`, strict UTF-8 at both delimiter and EOF, and size limits in encoded bytes at exact boundaries.
