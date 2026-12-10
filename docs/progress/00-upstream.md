# Phase 0. Upstream pin

Read the [upstream source policy](../spec/upstream.md) and [licensing requirements](../spec/release.md#licensing).

- [x] **UPSTREAM-01** Select the Core target and verify the matching Herdr App reference commit. Record the sources, retrieval dates, checksums, and verified wire capabilities in `upstream.lock`.
  - Pinned Core v0.1.23 at `d21484342a1431b018f41e753b328ad049983649` and App v0.1.21 at `4e6c8b3b3a146925aeae9069d4c06d328c2c44a1`. The App does not require an exact Core tag. Its compatibility check requires generation 1, Core 0.1.11 or later, and nine methods. The official v0.1.23 hello reports generation 1 and all nine methods.
  - Verified the official Linux x86_64 distribution manifest and binary checksum, then ran the official binary under a unique `HC_SESSION` and temporary XDG and HOME directories. Plain and framed `hello` both succeeded. The plain reply reports `framed: false`; the framed request reports `framed: true`. Both report `automatic_input` and `resize_notifications`.
  - Raw replies, release manifest, pinned App source, App minimum-version file, and required-method list are in [UPSTREAM-01 evidence](../../.audit/upstream-01/). `upstream.lock` records source hashes and the remaining limits. `terminal.attach` path negotiation and event delivery were not tested here.
- [ ] **UPSTREAM-02** Check in the complete pinned official OpenRPC file. Confirm the real binary's schema as specified in [schema and code generation](../spec/rpc-codegen.md).
- [ ] **UPSTREAM-03** Audit the pinned upstream licenses and NOTICE files. Record required attribution and obtain project owner approval for the SDK license.
