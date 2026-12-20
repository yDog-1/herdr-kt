# Phase 0. Upstream RPC alignment

This checklist plans an update to the Core pin. The SDK still targets Core v0.1.23 at `d21484342a1431b018f41e753b328ad049983649`. The comparison commit `87897769d249586853732804463d7932d8b5fcde` is a later descendant, not the v0.1.23 tag. Both OpenRPC files declare `info.version: 0.1.23`. No candidate binary was observed live. Candidate integration is unrun, and the public SDK contract is unchanged.

## Compare the source revisions

| Source | Pinned Core v0.1.23 | Candidate commit |
| --- | --- | --- |
| S03 `schema/hc.openrpc.json` | [36 methods](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/schema/hc.openrpc.json) | [49 methods](https://github.com/herdrdev/herdr-core/blob/87897769d249586853732804463d7932d8b5fcde/schema/hc.openrpc.json) |
| S05 `schema/README.md` | [Pinned wire specification](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/schema/README.md) | [Candidate wire specification](https://github.com/herdrdev/herdr-core/blob/87897769d249586853732804463d7932d8b5fcde/schema/README.md) |

The candidate adds 13 methods and removes none. Keep the additions in two groups:

| Group | Added methods |
| --- | --- |
| Management, 11 ordinary RPCs | `machine.access`, `machine.block`, `network.invite.cancel`, `network.invite.create`, `network.invite.list`, `network.leave`, `network.login.cancel`, `network.login.start`, `network.login.wait`, `network.relays`, `network.status` |
| Dedicated stream connections, 2 RPCs | `stream.check`, `stream.open` |

Existing contracts also change. Review the new `denied` errors, `machine.rm.ssh_only`, `MachineView` fields, `terminal.list.on`, and `terminal.attach.size_control`. The candidate requires `size_control` in `AttachResult`; Core v0.1.23 omits it. A method-name match does not establish compatibility.

To reproduce the counts and method-name diff, run this in Bash in a local Core repository with both commits. Run the final command to inspect parameter, result, error, and wire changes.

```bash
pinned=d21484342a1431b018f41e753b328ad049983649
candidate=87897769d249586853732804463d7932d8b5fcde
methods() {
	git show "$1:schema/hc.openrpc.json" | jq -r '.methods[].name' | LC_ALL=C sort
}
methods "$pinned" | wc -l
methods "$candidate" | wc -l
LC_ALL=C comm -13 <(methods "$pinned") <(methods "$candidate")
LC_ALL=C comm -23 <(methods "$pinned") <(methods "$candidate")
git diff "$pinned" "$candidate" -- schema/hc.openrpc.json schema/README.md
```

## Management RPC preview

The 0.x SDK source exposes the 11 management bindings in the opt-in
`jp.ydog.herdr.kt.rpc.preview` package. The [preview schema record](../../schema/preview/source.lock)
is separate from `upstream.lock`. `./gradlew check` verifies the generated
preview inventory, the unchanged pinned artifacts, and scripted JVM behavior.
The scripted test checks refusal before sending an unadvertised method and
decodes a typed reply for an advertised method. `./gradlew -Pandroid=true check jvmJar assembleAndroidMain`
built both archives. Archive inspection found the 11 preview entry points and the updated `NOTICE` in each.
No candidate binary was run. The preview leaves the live compatibility tests and the Core pin update open.

## Verify before moving the pin

- [ ] **ALIGN-01** Select a released Core revision and verify the official asset for that revision. Record the tag, commit, checksums, and retrieval dates. In an isolated session, compare the release's committed OpenRPC file with `hc schema` and `rpc.discover`. Check that `hello.methods` matches the schema and record the negotiated features. Check the App reference against the same Core target. If the selected release differs from the comparison commit, repeat the source comparison before using this inventory.
- [ ] **ALIGN-02** With the selected schema as a test input, write failing generator and SDK contract tests before changing code. Regenerate the bindings and verify every added and changed contract against the independent inventory. Keep the 11 management RPCs in the ordinary RPC suite. Use isolated Core instances and a test relay for real-server tests of those methods. Cover structured errors, permission denials, and login wait cancellation. Review applicable assertions in Core's `crates/herdr-core/tests/network/`, including `app_plumbing.rs`.
  - Started: the [generator regression](../../scripts/test_rpc_codegen.py) reproduces the `stream.open` name collision from the candidate schema. Kotlin now uses `checkedSession` for the optional nullable parameter and emits `session` in JSON. Run `./gradlew rpcCodegenTest verifyRpcContracts`. The pinned artifacts are unchanged. When the method enters the pin, validate its alias against the pinned schema alongside the other published aliases. Candidate rendering is not a callable stream implementation.
- [ ] **ALIGN-03** Verify the two stream RPCs separately against a live Core. Check readiness and session handling for `stream.check`. For `stream.open`, verify the JSON response boundary and byte-exact TCP and exec traffic, including split frames, half-close, exit status, setup errors, and disconnect cleanup. Review Core's `crates/herdr-core/tests/network/streams.rs` and test the SDK's actual transport path. Resolve or record the scope of the [`hc connect` discrepancy](../decisions/stream-open-connect-transition.md) before claiming stream support.
- [ ] **ALIGN-04** Test `terminal.attach` on the new Core, on Core v0.1.23, and across mixed-version relay paths. Request `size_control: true` only if `hello.features` advertises it. Require `size_control: true` in the attach result before using kind 7. Without both confirmations, keep the legacy RESIZE and observer behavior. Do not assume legacy peers honor `FACTS.size` or the candidate's passive `resumed` rules. Do not suppress viewer-generated mode 2048 replies on the legacy path. Check that the first SIZE_CONTROL precedes paint, that later notices precede the affected DATA, and that notices do not consume DATA credit. Test passive `resumed` attach, control handoff, and reattach in legacy mode after `size_control_lost`. Recheck `automatic_input` independently. Use the [pinned vocabulary decision](../decisions/size-control-vocabulary.md) and candidate Core's `crates/herdr-core/tests/m2.rs` and `resize_compat.rs` as evidence.
- [ ] **ALIGN-05** Submit the re-pin as one update. Replace `upstream.lock` and the vendored schema together with the generated bindings, implementation, tests, inventory, and compatibility evidence. Review the generated public API for source and binary breaks. Run the [mandatory CI checks](../spec/ci.md) on the update, including real-server conformance against the new pin and regression checks against any older version still supported. Do not merge the re-pin or publish new support claims until the required checks pass.
