# Automatic input duplicate replies

Status: unresolved. Tracked in [issue #1](https://github.com/yDog-1/herdr-kt/issues/1). Do not treat either duplicate policy as the SDK contract until the pinned upstream sources agree.

## Pinned evidence

Core is pinned to `d21484342a1431b018f41e753b328ad049983649` in `upstream.lock`.

- `schema/README.md`, SHA-256 `fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b`, says automatic query answer bytes reach the program unchanged, including duplicates from multiple viewers.
- `crates/herdr-core/tests/viewer_activity.rs`, SHA-256 `26521a28ffc622f4f9cfb291634cdbff2a1259eab94732beec7778395f3c83f7`, asserts the opposite in two tests. `automatic_replies_do_not_take_the_size` has two attached viewers send responses for three queries, then expects three `;OK` replies. `two_viewers_reply_once_per_image_query_even_when_one_is_late_or_detaches` supplies answers from both viewers and expects one program reply for the query.
- `crates/herdr-core/src/relay.rs::animation_frame_replies_with_an_assigned_number_are_forwarded_once`, SHA-256 `aa15702b2fb872d19876def818bb29a2e66a2aa7a2431523568e4f0bdcad2891` (test at lines 464–479), supplies the same `i=31,r=2` reply to two viewers. It asserts `Answers::input` returns the first reply intact, and that the second call returns no forwarded bytes or answer IDs. The test also asserts the first answer releases DA1; it does not itself assert end-to-end PTY input.
- `crates/herdr-core/src/relay/graphics.rs`, SHA-256 `0492e75b3182c42cda2c5341fde8547dd79ba584414c3f203941213498d76cec` (lines 185–207), explains the suppression: `Answers::input` uses a shared `Query.replied` flag and omits a matched response after it has already been replied to. `crates/herdr-core/src/viewers.rs`, SHA-256 `1cd501b78dda6d10f7c3fcd969570adaedfa13c7fe9c28b5614c817d5decc622` (lines 301–322), passes the filtered bytes through the viewer input path. The pinned tests and implementation therefore suppress duplicates, contrary to S05; the policy conflict remains unresolved.

## Impact

The disputed behavior is public attach-stream input. It affects whether clients may forward every terminal-generated response independently or whether Core suppresses later answers for the same image query. The SDK transports these bytes and must not invent a policy that hides the conflict.

Verify capability negotiation, `AUTOMATIC_INPUT` framing, byte preservation, ordering, and fallback at the SDK boundary. Test interoperability with the pinned official Core binary where relevant. The SDK must not deduplicate replies. Core's duplicate-suppression algorithm is not an independent SDK guarantee. Reassess each test by assertion and retain class B only for SDK-relevant coverage.

## Resolution needed

Ask upstream to reconcile the wire specification and Core behavior. Record its answer and any version-specific limitation. Complete the SDK boundary and interoperability tests independently. The documentation discrepancy does not block unrelated SDK work or release claims that do not depend on it. Do not mark mandatory SDK checks as passed without their evidence.
