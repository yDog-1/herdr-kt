# Session shape before implementation

## Contract boundaries

Pinned Core v0.1.23 (`d21484342a1431b018f41e753b328ad049983649`), schema README SHA-256 `fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b`, specifies JSON-RPC line mode, a successful `hello` with `framed: true` transitioning after its line reply, and channel-0 DATA carrying JSON-RPC in framed mode. It explicitly allows channel-0 calls side by side. The pinned `m0.rs` tests `plain_mode_speaks_json_rpc_lines` and `hello_switches_to_framed_mode`; its `connect_carries_the_protocol_over_stdio` adds transport coverage. Existing codec/transport prerequisites are present at base `a823a38`.

## Two shapes considered

1. One suspend `call` method performs write, read, and response matching in the caller. Simple sequential behavior, but concurrent calls race to read one stream and cannot safely handle out-of-order replies or handshake read-ahead.
2. One session owns a single receive loop and decoder state; concurrent calls register bounded pending IDs and serialize writes. A session phase enum (`Plain`, `Framed`, `Closed`) owns the wire transition. The receiver reads exactly one plain line and retains the unread suffix to feed the frame decoder after successful hello. Cancellation/timeouts remove only the matching pending waiter; late/duplicate IDs are ignored.

## Chosen shape

Choose shape 2. It gives the shared transport one reader, one write mutex, and one owner for protocol state/read-ahead. Public API starts with a low-level JSON-RPC call and an explicit `connect`/`close`; hello negotiation is a `connect` operation, and framed mode begins only after validating the successful response. Use a bounded pending-request count and existing JSONL/frame payload limits. A reader failure transitions the session to `Closed`, closes the transport, and completes every pending call exceptionally. No retry is attempted after a timeout or disconnect.

Implementation must preserve caller cancellation and remove pending requests on every exit. Local tests observe request ID routing, plain/error/notification handling, hello switch with buffered frame bytes, timeout/cancellation cleanup, and close. An isolated real-Core test verifies hello and a framed request through the session API. Scope will be narrowed if the implementation cannot establish these safely in this task.
