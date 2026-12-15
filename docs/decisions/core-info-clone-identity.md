# Core identity after a machine clone

Status: unresolved. Tracked in [issue #2](https://github.com/yDog-1/herdr-kt/issues/2). The SDK treats `CoreInfo.id` as an opaque value and makes no clone-reset promise until upstream reconciles the schema and implementation.

## Pinned evidence

Core is pinned to `d21484342a1431b018f41e753b328ad049983649` in `upstream.lock`.

- `schema/hc.openrpc.json`, SHA-256 `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`, describes `CoreInfo.id` as a “Permanent random id, reset only when state is wiped.” `hello` returns `HelloResult` and `server.status` returns `StatusResult`; both contain `CoreInfo`.
- S05 `schema/README.md`, SHA-256 `fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b`, says documents persist in `docs.json` in core state and “disappear when that state is wiped.”
- `crates/herdr-core/src/server.rs`, SHA-256 `79d46f30ddf530ca956909b70adcf74a495026cb041f5476829bea778822155a`, resets the ID when the saved and current OS machine IDs differ. That branch removes `terminals.json`, `peers.json`, `screens`, `files`, and `execs`, but retains `machines.json` and `docs.json`. Its comment lists state wipe and a different machine ID as separate reset triggers.
- `crates/herdr-core/src/server.rs::a_disk_under_another_machine_id_is_a_new_machine_without_the_old_ones_life` directly calls private `load_identity` with injected machine IDs. It checks same-machine and missing-ID retention, clone reset and stability, deletion and retention of state files, and legacy `core.json` migration. It does not call an RPC.
- `crates/herdr-core/tests/m0.rs::autostarts_and_keeps_its_identity_across_restarts`, SHA-256 `823aac74e7c69ba119c97a2585dc4f58ea7fe2ccf32caf9e435af1cbe957df86`, verifies that `server.status` returns the same Core ID across an ordinary stop and restart. The [SDK witness](../conformance/m0-core-identity.md) checks ordinary stop and replacement with an isolated fixture. It does not exercise implicit startup through CLI status.

## Conflict and impact

OpenRPC says `CoreInfo.id` resets only when state is wiped. S05 defines documents as part of core state and says they disappear when that state is wiped. The clone test asserts that `docs.json` survives the clone reset, while `load_identity` resets the ID for that clone. Under S05's description, the clone reset is not a state wipe. Core therefore adds a second ID-reset condition that conflicts with the OpenRPC description. The test's settings assertion directly establishes that the documents remain.

The clone-specific trigger and file operations are Core-private. The inventory classifies the `load_identity` unit test as `C-reviewed`; it does not make clone detection or private file cleanup an SDK requirement. Public ID persistence across ordinary restarts remains a separate SDK black-box test target.

## Reproduction and current interpretation

The pinned unit test sets the saved machine ID to `a`, then supplies `b` and asserts a new ID. It also checks file cleanup, retained settings, and the legacy-file path. An attempt to run that Core unit test with `cargo test -p herdr-core --lib server::tests::a_disk_under_another_machine_id_is_a_new_machine_without_the_old_ones_life -- --exact` stopped in the `ghostty-vt` build script because Zig 0.16 was unavailable; see `.audit/task-00-inventory.server-identity.upstream-test.log`. No Rust test pass is claimed.

The SDK must decode `CoreInfo.id` faithfully as an opaque string, without assumptions about clone or reset triggers. If the SDK implements identity-dependent caching or reconnection, test how it handles a changed ID. Core's machine-ID detection, internal cleanup, and ID generation are not SDK acceptance criteria.

Ask upstream to reconcile the OpenRPC description and clone behavior. Record its answer and any version-specific limitation. This upstream question does not block unrelated SDK work or release claims that do not depend on it. The clone-specific discrepancy remains open.
