# Automatic input duplicate replies

Status: unresolved. Tracked in [issue #1](https://github.com/yDog-1/herdr-kt/issues/1). Do not treat either duplicate policy as the SDK contract until the pinned upstream sources agree.

## Pinned evidence

Core is pinned to `d21484342a1431b018f41e753b328ad049983649` in `upstream.lock`.

- `schema/README.md`, SHA-256 `fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b`, says automatic query answer bytes reach the program unchanged, including duplicates from multiple viewers.
- `crates/herdr-core/tests/viewer_activity.rs`, SHA-256 `26521a28ffc622f4f9cfb291634cdbff2a1259eab94732beec7778395f3c83f7`, asserts the opposite in two tests. `automatic_replies_do_not_take_the_size` has two attached viewers send responses for three queries, then expects three `;OK` replies. `two_viewers_reply_once_per_image_query_even_when_one_is_late_or_detaches` supplies answers from both viewers and expects one program reply for the query.
- `crates/herdr-core/src/viewers.rs`, SHA-256 `1cd501b78dda6d10f7c3fcd969570adaedfa13c7fe9c28b5614c817d5decc622`, correlates complete viewer answers with query IDs before forwarding them. `crates/herdr-core/src/relay.rs`, SHA-256 `aa15702b2fb872d19876def818bb29a2e66a2aa7a2431523568e4f0bdcad2891`, removes answered query IDs from the outstanding set. This implementation matches the test assertions, not the wire text.

## Impact

The disputed behavior is public attach-stream input. It affects whether clients may forward every terminal-generated response independently or whether Core suppresses later answers for the same image query. The SDK transports these bytes and must not invent a policy that hides the conflict.

The two official tests remain class B because they exercise public attach behavior. Their duplicate assertions are not approved as SDK expectations yet. Add black-box coverage for reply ordering, framing, and size ownership separately. Hold duplicate-specific assertions until upstream clarifies whether S05 or the tests define the contract.

## Resolution needed

Update the pinned wire specification or the official tests so they state one duplicate policy. Then rerun the affected pinned Core tests, update this record with the chosen evidence, and add the matching SDK black-box test. INVENTORY-01 remains open meanwhile.
