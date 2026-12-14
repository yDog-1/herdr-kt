# Official-test observability gaps

The following pinned Core tests remain unmapped. Their SDK-observable assertions are not exclusions.

- `Core:crates/herdr-core/src/relay.rs::recovery_finds_ground_between_images_even_when_every_read_ends_mid_image`: Stream recovery is observable through an attached viewer. `continuation`, recovered offset and paint internals are Core-internal at 374-388.
- `Core:crates/herdr-core/src/relay.rs::coalesced_queries_need_each_answer_but_skipped_feature_probes_do_not`: Multiple image answers and DA1 release are observable through a viewer; no proof added. The wait token is internal. Lines 451-461.
- `Core:crates/herdr-core/src/relay.rs::animation_frame_replies_with_an_assigned_number_are_forwarded_once`: Forwarding and duplicate suppression are externally observable. Direct `Answers`/`Relay` return values at 473-479 are internal. Lines 464-480.
- `Core:crates/herdr-core/src/relay.rs::payload_free_commands_wait_regardless_of_parameter_order`: Both parameter orders and subsequent DA1 release are feasible with an attached viewer. Internal wait-token presence at 493 is excluded. Lines 483-496.
- `Core:crates/herdr-core/src/runtime/tests.rs::handover_carries_held_replies_and_answers_including_final_holder_output`: Ordered, exactly-once delivery across the specified handover remains unproven. Fake holder and direct registry/gate inspection are Core-internal. Lines 133-225.
- `Core:crates/herdr-core/src/runtime/tests.rs::label_and_kill_reply_with_the_record_observed_before_flushing`: Both returned pre-flush turns under the specified race remain unproven. Injected writer, private registry mutation and barrier are Core-internal. Lines 369-406.
- `Core:crates/herdr-core/src/runtime/tests.rs::a_link_whose_reading_fails_reconnects_but_not_twice_in_a_row`: Requires a holder that sends a valid welcome followed by malformed frames twice, then records whether a third connection sends hello. No fake holder was added. Lines 534-622.
- `Core:crates/herdr-core/src/runtime/tests.rs::a_reconnect_the_holder_never_answers_gives_up_and_frees_holder_start`: Unanswered holder handshake and subsequent startup availability remain unproven. Private `holder_start` lock inspection is Core-internal. Lines 626-638.
- `Core:crates/herdr-core/src/runtime/tests.rs::a_reconnect_whose_handshake_is_done_is_not_cut_however_slow_the_rest`: Completed handshake followed by deliberately slow adoption remains unproven. Held Core lock and holder collection are Core-internal. Lines 642-660.
- `Core:crates/herdr-core/src/runtime/tests.rs::a_reconnect_that_fails_leaves_the_holders_terminals_live`: Requires a fake holder answering welcome plus malformed output, then malformed output on reconnect while its terminal stays live. No fake holder was added. Lines 664-672.
- `Core:crates/herdr-core/src/runtime/tests.rs::adopting_a_holder_announces_a_status_its_tail_changed`: Final `idle` event and timestamp after crash-tail adoption remain unproven. Direct fake welcome and adoption are Core-internal; the event assertion is SDK-observable if a causal adoption fixture is built. Lines 725-786.
- `Core:crates/herdr-core/src/runtime/tests.rs::adopting_a_holder_whose_tail_repeats_the_status_announces_nothing`: Duplicate suppression after crash-tail adoption needs a positive-controlled event test. Lines 725-792.

The four reconnect rows and the two crash-tail adoption rows are unmapped because their exact sequences need the upstream fake-holder protocol, which was deliberately not added. Record that as an observability limitation, not as an exclusion.
