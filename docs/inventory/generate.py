#!/usr/bin/env python3
"""Extract individually named Rust tests from pinned Core/App source trees."""
import argparse, hashlib, pathlib, re

p = argparse.ArgumentParser()
p.add_argument('--core', type=pathlib.Path, required=True)
p.add_argument('--app', type=pathlib.Path, required=True)
p.add_argument('--output', type=pathlib.Path, required=True)
a = p.parse_args()
rows = []
APP_HC_RS_SHA256 = 'fb4ec4c2986c93e47838cfc5d366ee6cb7bbb87d16c33e12c85a358371b09e1d'
pattern = re.compile(r'(?P<attrs>(?:\s*#\[[^\]]+\]\s*)+)\s*(?:pub\s+)?(?:async\s+)?fn\s+(?P<name>[A-Za-z_][A-Za-z0-9_]*)\s*\(')

def classify(path, name, file_sha256):
    audited_core_tests = {
        'crates/herdr-core/src/cli/machine.rs::logout_warning_is_human_only_and_requires_observed_false': (
            '2ce302588b3873766dc2589a4e8ca0b7ab05e9a8a535f89bb69b902f120e5e3b',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/cli/machine.rs: with keeps_running_after_logout false, true, and absent, the test checks that hc machine add prints a human warning and the loginctl enable-linger command only for false, then checks hc machine ls adds the human-only stops-at-logout label only for false. The mocked RPC closure returns the same JSON value; the assertions do not verify RPC method names, parameters, or wire behavior. These are Core CLI presentation rules, outside the SDK API and wire contract (docs/spec/scope.md).',
        ),
        'crates/ghostty-vt/src/tests.rs::display_changes_report_to_subscribers_and_queries_use_the_latest_facts': (
            'f772410c1c7a069fb784ba2652017e24eb4962d089746bd3d1da6bd92618e2bd',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/ghostty-vt/src/tests.rs: assertions enable DEC 2031 reporting, discard any enable-time report, expect dark-to-light and light-to-dark notifications, expect same-scheme foreground and cursor changes to notify, and require repeated foreground/background/cursor values plus cell-size-only changes to remain silent. It then queries foreground, background, cursor color, background scheme, and cell size and checks exact replies reflect the latest viewer facts (including doubled RGB bytes and 20x10 cell pixels). Core implements report generation in ghostty-vt Terminal.set_display and applies caller facts via herdr-core viewers::Display.apply (crates/ghostty-vt/src/lib.rs and crates/herdr-core/src/viewers.rs); OpenRPC terminal.attach accepts viewer Display facts (pinned schema/hc.openrpc.json, method terminal.attach). The SDK must preserve the public display-facts input and raw terminal response stream, but this test asserts Ghostty\'s DEC mode, notification policy, and VT query encoding, not an SDK-owned emulator contract (docs/spec/scope.md and docs/spec/protocol.md).',
        ),
        'crates/ghostty-vt/src/tests.rs::display_changes_do_not_report_without_a_subscription': (
            'f772410c1c7a069fb784ba2652017e24eb4962d089746bd3d1da6bd92618e2bd',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/ghostty-vt/src/tests.rs: asserts viewer color changes stay silent until DEC mode 2031 is enabled and stay silent after it is disabled. Core implements this terminal-emulator subscription gate in ghostty-vt Terminal.set_display (crates/ghostty-vt/src/lib.rs), called with Viewer facts from herdr-core viewers::Display.apply (crates/herdr-core/src/viewers.rs). The SDK exposes display facts and transports externally generated terminal replies; it does not emulate VT modes or synthesize these reports (docs/spec/scope.md and docs/spec/protocol.md).',
        ),
        'crates/ghostty-vt/src/tests.rs::parses_reads_and_round_trips_a_snapshot': (
            'f772410c1c7a069fb784ba2652017e24eb4962d089746bd3d1da6bd92618e2bd',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/ghostty-vt/src/tests.rs: assertions write ten lines into a 20x3 terminal and require plain_text to retain line 0 and line 9; snapshot while CSI `3` is incomplete, restore, append `1mred` and reset, then require restored size (20,3), both retained text and red text, and no literal `1mred`; finally complete the pending escape, enter alternate screen and require that state, while rejecting the corrupt bytes `garbage`. These exercise Ghostty\'s private binary snapshot format, history retention, parser continuation, alternate-screen restoration, and malformed-snapshot rejection. Core uses private snapshots for its own persisted screen state (crates/herdr-core/src/runtime.rs); the SDK neither creates/restores them nor implements a VT emulator, and no client RPC exposes this encoding (docs/spec/scope.md and pinned schema/hc.openrpc.json).',
        ),
        'crates/ghostty-vt/src/tests.rs::a_painted_terminal_looks_the_same_on_a_fresh_one': (
            'f772410c1c7a069fb784ba2652017e24eb4962d089746bd3d1da6bd92618e2bd',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/ghostty-vt/src/tests.rs: verifies paint output restores screen contents, history, title, alternate-screen state, and selected modes on a fresh terminal. Core sends this paint on the public terminal.attach channel (crates/ghostty-vt/src/lib.rs Terminal.paint; crates/herdr-core/src/viewers.rs first_paint; schema/README.md attach stream contract, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b). Class B: add a black-box SDK test that receives and preserves the initial paint from pinned Core; do not decode or emulate it in the SDK.',
        ),
        'crates/ghostty-vt/src/tests.rs::a_repaint_into_a_dirty_viewer_turns_off_modes_the_screen_no_longer_has': (
            'f772410c1c7a069fb784ba2652017e24eb4962d089746bd3d1da6bd92618e2bd',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/ghostty-vt/src/tests.rs: verifies an authoritative paint removes stale mouse, focus, and paste modes from a viewer while restoring modes actually active on the Core screen. Core uses authoritative paints after a viewer falls behind (crates/herdr-core/src/viewers.rs::queue_resize_paints and first_paint); this repaint behavior is observable on terminal.attach streams (schema/README.md attach contract, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b). Class B: verify SDK stream delivery and ordering with pinned Core; do not implement VT mode parsing in the SDK.',
        ),
        'crates/ghostty-vt/src/tests.rs::attaching_on_alternate_screen_preserves_primary_when_the_program_exits': (
            'f772410c1c7a069fb784ba2652017e24eb4962d089746bd3d1da6bd92618e2bd',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/ghostty-vt/src/tests.rs: checks that terminal.attach paint while the program is on an alternate screen preserves the primary screen and optional history when the program exits, including an unfinished output sequence. Core sends this paint and continuation to viewers without mutating the live screen (crates/herdr-core/src/viewers.rs::first_paint; pinned S05 attach stream contract in schema/README.md, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b). Class B: exercise initial paint and following raw stream through the SDK against pinned Core.',
        ),
        'crates/ghostty-vt/src/tests.rs::continuation_restores_split_sequences_and_long_strings_resume_at_ground': (
            'f772410c1c7a069fb784ba2652017e24eb4962d089746bd3d1da6bd92618e2bd',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/ghostty-vt/src/tests.rs: every assertion inspects Ghostty Terminal internals: continuation() returns incomplete APC/OSC/DCS/CSI/UTF-8 prefixes, an APC at CONTINUATION_MAX_BYTES has no continuation, write_until_ground returns parser offsets, and an empty continuation marks ground state. These test Core parser bookkeeping and its 64 KiB implementation threshold, neither of which S05 or OpenRPC promises to clients. Core separately uses this machinery for slow-viewer recovery (crates/herdr-core/src/relay.rs::feed_to_ground and viewers.rs); the public terminal.attach contract promises raw stream bytes and repaint delivery (schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b), but not this parser API, threshold, or algorithm. Exclude this internal Ghostty unit test; verify the public attach behavior through a separate SDK black-box test.',
        ),
        'crates/ghostty-vt/src/tests.rs::the_primary_screens_pen_margins_and_charset_stay_out_of_the_alternate_replay': (
            'f772410c1c7a069fb784ba2652017e24eb4962d089746bd3d1da6bd92618e2bd',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/ghostty-vt/src/tests.rs: checks that a public repaint preserves the primary screen when leaving alternate-screen mode despite changed pen, scroll margins, and charset state. Core uses this paint/replay path for attach streams (crates/ghostty-vt/src/lib.rs Terminal.paint; crates/herdr-core/src/viewers.rs first_paint; schema/README.md attach contract, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b). Class B: add a pinned-Core SDK black-box test that receives the initial paint unchanged; the SDK should not emulate VT state.',
        ),
        'crates/ghostty-vt/src/tests.rs::repaint_uses_the_active_screen_not_stale_alternate_screen_modes': (
            'f772410c1c7a069fb784ba2652017e24eb4962d089746bd3d1da6bd92618e2bd',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/ghostty-vt/src/tests.rs: checks that a paint after entering and exiting alternate-screen modes replays the actual active screen and does not leave stale alternate modes on viewers. Herdr Core emits these repaints on terminal.attach streams (crates/ghostty-vt/src/lib.rs Terminal.paint; crates/herdr-core/src/viewers.rs first_paint and queue_resize_paints; schema/README.md attach contract, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b). Class B: verify the SDK receives the authoritative paint over pinned Core and preserves it as raw bytes; VT mode interpretation remains outside the SDK.',
        ),
        'crates/ghostty-vt/src/tests.rs::program_status_reports_and_title_changes_reach_us': (
            'f772410c1c7a069fb784ba2652017e24eb4962d089746bd3d1da6bd92618e2bd',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/ghostty-vt/src/tests.rs: all assertions write OSC 7501 reports for working (progress 40, app claude-code), blocked (permission kind, id a/b, base64-decoded message Apply?), clear, and bogus; require exactly the three valid reports and check their fields, require a protocol-support query to return an OSC 7501 response, and verify the title-change flag is initially false then true after OSC 2 sets `hi`. Core consumes parser status reports into terminal status facts and title changes into the public title event (crates/herdr-core/src/viewers.rs, status.rs; schema/README.md status/title event contract, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b). This test directly asserts Ghostty\'s OSC parsing and internal response/change flags; the SDK should instead verify caller-visible status and title via the pinned Core event stream and raw terminal-response delivery, not implement OSC parsing itself.'
        ),
        'crates/ghostty-vt/src/tests.rs::wheel_notches_follow_the_programs_mouse_mode_and_rows_keep_their_width': (
            'f772410c1c7a069fb784ba2652017e24eb4962d089746bd3d1da6bd92618e2bd',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/ghostty-vt/src/tests.rs: checks that Core encodes a synthetic wheel notch according to the emulated program mouse modes and that its internal screen rows have fixed width. These are Ghostty VT input encoding and renderer invariants (crates/ghostty-vt/src/lib.rs Terminal.wheel and screen_rows), not SDK transport behavior. The SDK transports caller-provided terminal bytes and does not implement a GUI, mouse encoder, screen grid, or VT emulator (docs/spec/scope.md and docs/spec/protocol.md).',
        ),
        'crates/ghostty-vt/src/tests.rs::answers_queries_like_ghostty_with_viewer_facts': (
            'f772410c1c7a069fb784ba2652017e24eb4962d089746bd3d1da6bd92618e2bd',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/ghostty-vt/src/tests.rs: checks Ghostty VT-generated DA, cursor, color, cell-size, and mode query replies to a program using the Core emulator and viewer display facts. These replies are produced inside the Core PTY emulator (crates/ghostty-vt/src/lib.rs Terminal.write, set_display, and take_responses); SDK scope is to transport raw terminal bytes and externally generated replies, not emulate Ghostty query semantics (docs/spec/scope.md and docs/spec/protocol.md).',
        ),
        'crates/ghostty-vt/src/tests.rs::grapheme_clustering_is_on_like_ghostty': (
            'f772410c1c7a069fb784ba2652017e24eb4962d089746bd3d1da6bd92618e2bd',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/ghostty-vt/src/tests.rs: its assertions query private DEC mode 2027 state, inspect Terminal.plain_text() after writing a combining sequence, and inspect the mode after a terminal reset; this is a Ghostty unit test, not an SDK-facing test. Only the resulting screen text has a public equivalent: terminal.read returns the screen as text (crates/herdr-core/src/api.rs::terminal_read and runtime.rs::screen_text; pinned OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8). Class B applies only to a black-box SDK test of that returned text against pinned Core; DEC mode 2027 and Ghostty grapheme implementation are not separate SDK contracts.',
        ),
        'crates/ghostty-vt/src/tests.rs::a_replay_carries_the_text_and_colors_but_not_the_programs_modes_or_title': (
            'f772410c1c7a069fb784ba2652017e24eb4962d089746bd3d1da6bd92618e2bd',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/ghostty-vt/src/tests.rs: its assertions inspect private replay bytes for an RGB SGR sequence, parse them with a fresh Ghostty Terminal, check internal plain_text() for restored lines/red text, and check that private DEC input modes and title were not replayed. Replay serialization, color retention, and mode/title resets are not specified as client-facing guarantees. The text portion has a public equivalent only: after Core restores a kept terminal, terminal.read exposes screen text (crates/herdr-core/src/kept.rs, api.rs::terminal_read, runtime.rs::screen_text; pinned OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8). Class B is for testing the returned text through the SDK against pinned Core; do not assert internal replay bytes, colors, DEC modes, or title behavior as this test\'s public contract.',
        ),
        'crates/ghostty-vt/src/tests.rs::a_replay_of_a_full_screen_program_keeps_what_it_hid_then_its_last_frame': (
            'f772410c1c7a069fb784ba2652017e24eb4962d089746bd3d1da6bd92618e2bd',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/ghostty-vt/src/tests.rs: its assertions invoke Terminal.replay(), parse into a fresh Ghostty Terminal, and check internal alt_screen/plain_text state, including ordering of retained primary and alternate-screen text. The replay routine and screen-state mechanics are internal; the related public contract is only the text returned by terminal.read after a kept terminal is restored (crates/herdr-core/src/kept.rs, api.rs::terminal_read, runtime.rs::screen_text; pinned OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8). Class B is for a black-box SDK test of returned text, not a requirement to reproduce private replay state transitions.',
        ),
        'crates/herdr-core/tests/run.rs::initial_size_is_optional_and_applies_before_the_program_starts': (
            '4dbcbee6f9851a287b55c6619261ada491254cbe64c3952066e4ce9df27b70c7',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/run.rs: omitting size uses the configured headless 120x200 dimensions; explicit cols=73, rows=19 reach the program before it starts; zero columns, zero rows, and missing rows return invalid_params. These are public terminal.run inputs and errors (pinned schema/hc.openrpc.json, method terminal.run, SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8); add SDK black-box coverage for defaults, initial size, and invalid size values.',
        ),
        'crates/herdr-core/tests/run.rs::initial_display_answers_the_programs_first_color_query': (
            '4dbcbee6f9851a287b55c6619261ada491254cbe64c3952066e4ce9df27b70c7',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/run.rs: terminal.run passes the caller display background #fbfcfb into the PTY emulator before the program starts; the program receives the OSC 11 response with doubled RGB components fbfb/fcfc/fbfb. The display parameter and raw terminal response stream are public contract behavior (pinned schema/hc.openrpc.json, method terminal.run, SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8); add an SDK black-box test for the initial display and returned terminal bytes without implementing OSC parsing.',
        ),
        'crates/herdr-core/tests/run.rs::xtversion_matches_the_programs_terminal_identity': (
            '4dbcbee6f9851a287b55c6619261ada491254cbe64c3952066e4ce9df27b70c7',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/run.rs: a terminal.run child queries XTVERSION and observes the Core-assigned Ghostty identity by default, a client identity with an empty version when TERM_PROGRAM=client, and the explicit custom version when supplied. The test checks response bytes through terminal.run output, a public RPC result (pinned schema/hc.openrpc.json, method terminal.run, SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8); add SDK black-box coverage for these returned bytes, not a client-side terminal emulator.',
        ),
        'crates/herdr-core/tests/run.rs::callers_use_the_cores_terminal_identity': (
            '4dbcbee6f9851a287b55c6619261ada491254cbe64c3952066e4ce9df27b70c7',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/run.rs: the first two assertions exercise CLI hc run identity defaults and are outside the SDK; the final terminal.run RPC assertion verifies explicit TERM, COLORTERM, TERM_PROGRAM, and TERM_PROGRAM_VERSION env values reach the child unchanged. Preserve those explicit RPC environment overrides through the public terminal.run API (pinned schema/hc.openrpc.json, method terminal.run, SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8); add SDK black-box coverage for the explicit RPC overrides only.',
        ),
        'crates/herdr-core/tests/run.rs::a_program_that_says_it_stopped_working_returns_and_a_slow_one_keeps_running': (
            '4dbcbee6f9851a287b55c6619261ada491254cbe64c3952066e4ce9df27b70c7',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/run.rs: the CLI assertions include output after a working-to-idle transition, timeout exit status and still-live state, a JSON waited-run result with exit code and output, and a background launch returning an address and live state; terminal.run wait result, timeout, and public terminal state are SDK-facing behavior (pinned schema/hc.openrpc.json, method terminal.run, SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8). Add SDK black-box coverage for wait result, timeout while the terminal remains live, and observed state; CLI --bg syntax and shell command parsing are not SDK requirements.',
        ),
        'crates/herdr-core/src/cli/tests.rs::the_picker_orders_by_last_change_by_what_needs_you_and_by_name': (
            '2791e5cb85c10cc84c23bf3900567d3d0e8ff09471349d41cc1d30083211929e',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/cli/tests.rs: asserts Core CLI picker ordering by recency, status urgency, and display name. The behavior is implemented by CLI-only orders in crates/herdr-core/src/cli/output.rs; callers receive terminal records through RPC and the SDK does not choose a human-facing picker order (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/cli/tests.rs::picker_rows_narrower_than_the_headings_list_without_a_header': (
            '2791e5cb85c10cc84c23bf3900567d3d0e8ff09471349d41cc1d30083211929e',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/cli/tests.rs: asserts the Core CLI picker renders a narrow result as one row without forcing header widths. This is CLI output layout in crates/herdr-core/src/cli/output.rs::items, not an SDK API or wire behavior; the SDK has no UI/CLI responsibility (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/cli/tests.rs::rows_say_where_a_terminal_lives_else_its_folder_and_no_other_labels': (
            '2791e5cb85c10cc84c23bf3900567d3d0e8ff09471349d41cc1d30083211929e',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/cli/tests.rs: asserts Core CLI picker labels prefer the human-facing where/name values and otherwise use the folder, omitting internal labels. This presentation rule lives in crates/herdr-core/src/cli/output.rs::items and picker::plain; it is not part of the SDK wire or typed RPC contract (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/addr.rs::names_need_no_quoting_anywhere': (
            '76e30ebe26b6da08080efcdaf6759820a4a55f3f881122930f3d2408132b301d',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/addr.rs: check_name enforces accepted name characters, length, and terminal-ID exclusions, while clean_name normalizes machine names. These rules gate names supplied to public document and terminal APIs; add SDK black-box validation coverage.',
        ),
        'crates/herdr-core/src/addr.rs::local_remote_and_self_addresses': (
            '76e30ebe26b6da08080efcdaf6759820a4a55f3f881122930f3d2408132b301d',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/addr.rs: local resolves bare terminal names and this Core ID/name prefixes, rejects malformed paths, and returns machine_unknown for another Core. api.rs and remote/run.rs use this to route caller-visible public RPC addresses; cover the behavior through SDK RPCs.',
        ),
        'crates/herdr-core/src/api/run.rs::child_env_replaces_herdr_and_preserves_an_explicit_empty_ghostty_version': (
            'f398f02304ee6bed9a301fcfc838b4aa20576798128a4af51b4c941168c777bc',
            'C-reviewed',
            "Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/api/run.rs: child_env turns TERM_PROGRAM=herdr into ghostty with Ghostty's version, but preserves an explicitly empty Ghostty version. This is Core child-process environment policy, not an SDK API contract.",
        ),
        'crates/herdr-core/src/api/run.rs::client_environment_cannot_override_the_resume_token': (
            'f398f02304ee6bed9a301fcfc838b4aa20576798128a4af51b4c941168c777bc',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/api/run.rs: child_env removes the reserved resume token even when the caller supplies it, including the Windows case-insensitive spelling. The SDK does not spawn Core-managed child processes or own this server trust-boundary policy.',
        ),
        'crates/herdr-core/src/api/run.rs::a_long_output_keeps_whole_lines_from_its_end_even_mid_character': (
            'f398f02304ee6bed9a301fcfc838b4aa20576798128a4af51b4c941168c777bc',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/api/run.rs: terminal.run keeps a tail of at most 50,000 bytes, aligned to UTF-8 and line boundaries, then adds an hc read continuation hint. Callers observe this RPC result, so add a black-box SDK test against pinned Core.',
        ),
    }
    test_id = f'{path.as_posix()}::{name}'
    if test_id in audited_core_tests:
        audited_sha, classification, reason = audited_core_tests[test_id]
        if file_sha256 != audited_sha:
            return ('C-unreviewed', 'Audited decision not applied: source SHA-256 changed; individual assertion review required.')
        return classification, reason
    text = (path.as_posix() + ' ' + name).lower()
    if path.parts[-1] == 'hc.rs':
        if file_sha256 != APP_HC_RS_SHA256:
            return ('C-unreviewed', 'Audited decision not applied: source SHA-256 changed; individual assertion review required.')
        app_tests = {
            'startup_errors_keep_the_cores_message_and_recovery_hint': ('C-reviewed', 'Reviewed: parsing `hc connect` startup stderr is App process-launch diagnostic behavior, not the SDK wire contract.'),
            'the_event_stream_keeps_the_terminals_as_the_core_has_them': ('A', 'Reviewed: applies public sequenced events and missed-event snapshots; port the observable event behavior to the SDK.'),
            'agent_times_follow_state_words_and_support_older_cores': ('C-reviewed', 'Reviewed: derives App presentation timestamps from Core status data; the SDK exposes protocol values and need not infer UI timing.'),
            'a_seen_write_stays_known_under_a_later_lower_one': ('C-reviewed', 'Reviewed: App-specific label-read tracking; it does not define SDK wire behavior.'),
            'parent_addresses_match_the_viewing_cores_terminal_addresses': ('C-reviewed', 'Reviewed: App machine-name normalization for display/model consumers, not SDK transport behavior.'),
            'document_and_missed_events_survive_arbitrary_frame_boundaries': ('B', 'Reviewed: line-framed event delivery and recovery are public client protocol behavior; add an SDK black-box equivalent.'),
            'calls_after_disconnect_fail_without_waiting_for_a_reply': ('A', 'Reviewed: promptly failing calls after connection loss is observable SDK behavior; add an equivalent test.'),
            'run_sends_initial_size_and_display_together': ('A', 'Reviewed: terminal.run size and display parameters are public RPC behavior; port to the typed SDK API.'),
            'an_older_relay_path_gets_an_active_attach_before_its_paint_is_drawn': ('A', 'Reviewed: attach capability fallback affects observable stream attachment; cover it in SDK tests.'),
            'replies_are_tagged_only_on_capable_attach_channels': ('A', 'Reviewed: capability-dependent terminal response frame kind is public wire behavior; cover it in SDK tests.'),
            'two_app_viewers_answer_queries_without_idle_size_theft': ('B-ignored', 'Reviewed: ignored integration scenario covers public multi-viewer terminal response and size-control behavior; add a black-box SDK equivalent.'),
            'a_core_serves_the_app_by_generation_version_and_methods': ('C-reviewed', 'Reviewed: App-specific compatibility gate; SDK pin/version policy is separate and no SDK API promise is asserted.'),
            'cores_without_the_new_child_lifetime_default_can_still_serve_the_app': ('C-reviewed', 'Reviewed: App compatibility policy for legacy child lifetime defaults; not an SDK wire contract.'),
        }
        return app_tests.get(name, ('C-unreviewed', 'App case not individually reviewed; classification pending.'))
    if any(k in text for k in ('wire', 'm0', 'm1', 'm2', 'm3', 'm4', 'm5', 'm6', 'm7', 'resize', 'event', 'attach', 'put', 'connect', 'schema', 'compat')):
        return ('B', 'Public RPC/wire/compatibility contract; add black-box SDK test against pinned Core')
    return ('C-unreviewed', 'Mechanical C candidate only; individual assertion review pending. Do not treat as an approved exclusion.')

sources = []
for base, label in ((a.core, 'Core'), (a.app, 'App')):
    if label == 'Core':
        candidates = list((base/'crates').glob('*/tests/**/*.rs')) + list((base/'crates').glob('*/src/**/*.rs'))
        candidates = [f for f in candidates if '/tests/' in f.as_posix() or '/src/' in f.as_posix()]
        candidates += list((base/'crates').glob('*/src/*.rs'))
    else:
        candidates = [base/'src/hc.rs']
    for f in sorted(set(candidates)):
        if not f.is_file(): continue
        rel = f.relative_to(base).as_posix()
        for m in pattern.finditer(f.read_text(errors='replace')):
            if not re.search(r'#\[(?:tokio::)?test\]', m.group('attrs')): continue
            name = m.group('name')
            ignored = re.search(r'#\[ignore(?:\s*=\s*"([^"]*)")?\]', m.group('attrs'))
            cfg = re.findall(r'#\[cfg\(([^]]+)\)\]', m.group('attrs'))
            file_sha256 = hashlib.sha256(f.read_bytes()).hexdigest()
            cls, reason = classify(pathlib.PurePosixPath(rel), name, file_sha256)
            if ignored:
                ignored_reason = 'Ignored upstream test: ' + (ignored.group(1) or 'no reason stated')
                if cls == 'C-unreviewed' and 'source SHA-256 changed' in reason:
                    reason = ignored_reason + '; ' + reason
                else:
                    reason = ignored_reason
            rows.append((label, f'{label}:{rel}::{name}', rel, name, file_sha256, cls, reason, ';'.join(cfg) or 'none', 'ignored' if ignored else 'not ignored', 'not run; inventory only', 'not yet implemented'))

a.output.parent.mkdir(parents=True, exist_ok=True)
with a.output.open('w') as out:
    out.write('source\ttest_id\tfile\tfunction\tfile_sha256\tclass\texclusion_or_action_reason\tcfg\tignored\tupstream_result\tkotlin_test_id\n')
    for row in rows:
        out.write('\t'.join(x.replace('\t',' ').replace('\n',' ') for x in row) + '\n')
print(f'wrote {len(rows)} individually identified tests to {a.output}')
