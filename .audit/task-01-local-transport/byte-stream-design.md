# LOCAL-01 byte-stream contract design

## Pinned basis

Core v0.1.23 is pinned at `d21484342a1431b018f41e753b328ad049983649`. The wire contract in pinned `schema/README.md` (SHA-256 `fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b`) treats transport as a connected byte stream; it does not impose read/write call boundaries. SDK transport behavior is specified in `docs/spec/transports.md`, not by Core.

## Competing data shapes

1. `ByteStreamTransport` exposes `suspend read(destination, offset, length): Int`, `suspend write(source, offset, length): Int`, and `close()`. A read may return fewer bytes than requested; `-1` means EOF; zero-length reads/writes return zero; writes may be partial. The caller owns all buffers. Cancellation flows through suspending implementations. One object owns both directions and close.
2. Expose separate `ByteSource` and `ByteSink` interfaces, then aggregate them in a transport. This permits independently supplied directions but adds composition and lifecycle ambiguity before any current consumer requires it.

Choose shape 1 for the initial public contract. A single transport owns the bidirectional connection and close operation. Keep state out of the interface; each adapter owns its own lifecycle. The transport contract must not buffer unbounded data or take ownership of caller coroutine scope. Deadline enforcement is a caller/session responsibility unless an adapter has a documented startup deadline.

## Acceptance boundary and scope pivot

An interface-only change cannot prove behavior such as cancellation or cleanup through a production implementation. A test-only fake would prove only its own behavior, so this run does not accept that as TDD evidence. To keep the work behavior-testable, the implementation scope pivots to a JVM local process adapter that implements the single bidirectional interface. The adapter can be driven through an isolated child-process fixture; LOCAL-03's pinned Core communication remains separate unless a bounded integration test can be added without weakening fixture isolation.
