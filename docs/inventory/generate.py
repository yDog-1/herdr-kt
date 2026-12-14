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
M2_CLI_NOT_APPLICABLE = {
    'without_a_target_pipes_get_candidates_and_terminals_get_a_picker',
    'a_terminal_cannot_attach_to_itself',
    'a_late_reply_from_the_viewers_terminal_never_reaches_the_program',
}
SDK_EVIDENCE = {
    'crates/herdr-core/src/events.rs::naming_documents_alone_asks_for_documents_alone': (
        '585fa7d4cb2429da55f4f9cd0e7db17b9a80383d96365d21924994fe105b9abc',
        'Pinned d21484342a1431b018f41e753b328ad049983649: document-only filters include named documents and exclude terminals; a combined filter includes both, terminal-only excludes documents, and the default includes both. SDK evidence covers delivery of a named document event and an empty snapshot; terminal exclusion and the other filter combinations remain open.',
        'sdk:jvmTest#EventsCoreInteropTest.documentSubscriptionHasAnEmptySnapshotAndHearsDocumentChanges (partial)',
    ),
}
pattern = re.compile(r'(?P<attrs>(?:\s*#\[[^\]]+\]\s*)+)\s*(?:pub\s+)?(?:async\s+)?fn\s+(?P<name>[A-Za-z_][A-Za-z0-9_]*)\s*\(')


def file_cfgs(text):
    prefix = re.match(r'(?:\s|//[^\n]*\n|/\*.*?\*/)*', text, re.S)
    attrs = re.match(r'(?P<attrs>(?:#!\[[^]]+\]\s*)*)', text[prefix.end():]) if prefix else None
    return re.findall(r'#!\[cfg\(([^]]+)\)\]', attrs.group('attrs')) if attrs else []


def inline_module_cfgs(text, test_start):
    cfgs = []
    declaration = re.compile(
        r'(?P<attrs>(?:\s*#\[[^\]]+\]\s*)*)\bmod\s+[A-Za-z_][A-Za-z0-9_]*\s*\{'
    )
    for match in declaration.finditer(text, 0, test_start):
        depth = 1
        for char in text[match.end():test_start]:
            if char == '{':
                depth += 1
            elif char == '}':
                depth -= 1
                if depth == 0:
                    break
        if depth:
            cfgs.extend(re.findall(r'#\[cfg\(([^]]+)\)\]', match.group('attrs')))
    return cfgs


def module_cfgs(base, source):
    src = next((parent for parent in source.parents if parent.name == 'src'), None)
    if src is None:
        return []
    relative = source.relative_to(src)
    modules = list(relative.parts[:-1])
    if relative.name != 'mod.rs':
        modules.append(source.stem)
    cfgs = []
    for index, name in enumerate(modules):
        parents = modules[:index]
        if parents:
            parent = src.joinpath(*parents)
            parent_name = parents[-1]
            parent_dir = parent.parent
            candidates = (parent_dir / f'{parent_name}.rs', parent / 'mod.rs')
        else:
            candidates = (src / 'lib.rs', src / 'main.rs')
        declaration = re.compile(
            rf'(?P<attrs>(?:\s*#\[[^\]]+\]\s*)*)\b(?:pub(?:\([^)]*\))?\s+)?mod\s+{re.escape(name)}\s*;'
        )
        for candidate in candidates:
            if not candidate.is_file():
                continue
            match = declaration.search(candidate.read_text(errors='replace'))
            if match:
                cfgs.extend(re.findall(r'#\[cfg\(([^]]+)\)\]', match.group('attrs')))
                break
    return cfgs

def classify(path, name, file_sha256):
    assertion_level_core_tests = {
        'crates/herdr-core/src/attach.rs::a_sequence_cut_off_at_the_end_of_a_read_is_held_back': (
            '21788dc19f17fa8f8c7dc0df4653b3c3029fa42e7b40434fd50c85b05647c66f',
            [('C-reviewed', 'CLI `incomplete_tail` parser, lines 355-363.', 'Pinned source assertions are CLI or Core-internal; SDK-observable behavior remains separately scoped.')],
        ),
        'crates/herdr-core/src/attach.rs::detach_leaves_no_key_mode_behind_on_either_screen': (
            '21788dc19f17fa8f8c7dc0df4653b3c3029fa42e7b40434fd50c85b05647c66f',
            [('C-reviewed', 'CLI `RESET` and emulator behavior, lines 367-374. The separate Wire detach proof does not prove this reset.', 'Pinned source assertions are CLI or Core-internal; SDK-observable behavior remains separately scoped.')],
        ),
        'crates/herdr-core/src/attach.rs::after_detach_the_next_text_follows_the_last_line_not_the_top': (
            '21788dc19f17fa8f8c7dc0df4653b3c3029fa42e7b40434fd50c85b05647c66f',
            [('C-reviewed', 'CLI reset and emulator cursor placement, lines 378-389.', 'Pinned source assertions are CLI or Core-internal; SDK-observable behavior remains separately scoped.')],
        ),
        'crates/herdr-core/src/attach.rs::conpty_never_switches_our_keys_to_win32_input_mode': (
            '21788dc19f17fa8f8c7dc0df4653b3c3029fa42e7b40434fd50c85b05647c66f',
            [('C-reviewed', 'CLI `shown` mode filtering, lines 417-418.', 'Pinned source assertions are CLI or Core-internal; SDK-observable behavior remains separately scoped.')],
        ),
        'crates/herdr-core/src/attach.rs::detach_chord_is_found_in_every_keyboard_encoding': (
            '21788dc19f17fa8f8c7dc0df4653b3c3029fa42e7b40434fd50c85b05647c66f',
            [('C-reviewed', 'CLI `find_detach` parser, lines 421-435.', 'Pinned source assertions are CLI or Core-internal; SDK-observable behavior remains separately scoped.')],
        ),
        'crates/herdr-core/src/wire.rs::replies_past_the_cap_drop_everything_and_take_nothing_more': (
            '25a63ee22a5797fcc46c4383a2b148e0e0c897a6b6426716db8145a60e731810',
            [('C-reviewed', 'Core control-outbox overflow state and queue clearing, lines 419-428.', 'Pinned source assertions are CLI or Core-internal; SDK-observable behavior remains separately scoped.')],
        ),
        'crates/herdr-core/tests/m3.rs::hc_events_prints_the_snapshot_then_one_line_per_event': (
            '688e8159969d4445b67597afe91d07d0c0c6e14eaf26b3495ef05ed69b64e1f2',
            [('C-reviewed', 'CLI stdout formatting, lines 137-151.', 'Pinned source assertions are CLI or Core-internal; SDK-observable behavior remains separately scoped.')],
        ),
        'crates/herdr-core/tests/m0.rs::invalid_utf8_arguments_are_usage_errors_not_panics': (
            '823aac74e7c69ba119c97a2585dc4f58ea7fe2ccf32caf9e435af1cbe957df86',
            [('C-reviewed', 'invalid UTF-8 argv exits 2 with a JSON usage error naming UTF-8', 'hc OS argument parsing and stderr presentation; SDK request encoding and RPC errors remain applicable')],
        ),
        'crates/herdr-core/tests/m0.rs::help_is_for_people_and_points_agents_to_their_own': (
            '823aac74e7c69ba119c97a2585dc4f58ea7fe2ccf32caf9e435af1cbe957df86',
            [('C-reviewed', 'help aliases, agent hint, manual length and command coverage, and run help', 'hc human help and embedded manual, not SDK discovery')],
        ),
        'crates/herdr-core/tests/m0.rs::hc_carries_the_license_of_everything_it_includes': (
            '823aac74e7c69ba119c97a2585dc4f58ea7fe2ccf32caf9e435af1cbe957df86',
            [('C-reviewed', 'hc licenses contain notices and every locked dependency version', 'upstream executable notices; SDK distribution attribution is separate')],
        ),
        'crates/herdr-core/tests/m0.rs::piped_errors_are_json_with_stable_exit_codes': (
            '823aac74e7c69ba119c97a2585dc4f58ea7fe2ccf32caf9e435af1cbe957df86',
            [('C-reviewed', 'unknown command and missing text produce CLI usage errors', 'hc argument diagnostics and exit codes, not JSON-RPC errors')],
        ),
        'crates/herdr-core/tests/m1.rs::ls_table_overrides_piped_output_without_changing_json_defaults': (
            '830d5befc04566417130d0b14b1a8953e510714c4d1807b9be4caf03f8027792',
            [('C-reviewed', 'table formatting, JSON defaults, and conflicting format flags', 'hc output mode and flag selection; terminal.list result decoding remains applicable')],
        ),
        'crates/herdr-core/tests/m1.rs::read_prints_plain_text_even_when_piped': (
            '830d5befc04566417130d0b14b1a8953e510714c4d1807b9be4caf03f8027792',
            [('C-reviewed', 'piped read prints unquoted plain text', 'hc stdout presentation; terminal.read text decoding remains applicable')],
        ),
        'crates/herdr-core/tests/m2.rs::rm_without_a_target_offers_what_can_be_removed': (
            '8679b0032f18222e91b94768c606292fc410f12356483a2fef3823f885d0cfe4',
            [('C-reviewed', 'missing rm target message includes finished and excludes live terminal', 'hc target-picker diagnostics; terminal.remove remains applicable')],
        ),
        'crates/herdr-core/tests/m2.rs::bare_hc_in_a_terminal_can_start_a_new_shell': (
            '8679b0032f18222e91b94768c606292fc410f12356483a2fef3823f885d0cfe4',
            [('C-reviewed', 'interactive new selection starts a shell and shows its echoed ID', 'hc picker and default-shell interaction; terminal.run and attach delivery remain applicable')],
        ),
        'crates/herdr-core/tests/m2.rs::the_detach_key_comes_from_the_config_file': (
            '8679b0032f18222e91b94768c606292fc410f12356483a2fef3823f885d0cfe4',
            [('C-reviewed', 'configured key detaches, former key is forwarded, invalid key reports config error', 'hc key policy and configuration; SDK raw attach bytes remain applicable')],
        ),
        'crates/herdr-core/tests/m2.rs::a_detach_key_split_across_reads_still_detaches': (
            '8679b0032f18222e91b94768c606292fc410f12356483a2fef3823f885d0cfe4',
            [('C-reviewed', 'split kitty detach key exits hc and prints detached', 'hc interactive key recognition; stream segmentation and closure remain applicable')],
        ),
        'crates/herdr-core/tests/m2.rs::a_terminated_attach_gives_the_terminal_back': (
            '8679b0032f18222e91b94768c606292fc410f12356483a2fef3823f885d0cfe4',
            [('C-reviewed', 'SIGTERM restores canonical mode and echo in the shell', 'hc local terminal mode restoration, not SDK stream cancellation')],
        ),
        'crates/herdr-core/tests/m2.rs::the_picker_takes_text_and_enter_in_one_read': (
            '8679b0032f18222e91b94768c606292fc410f12356483a2fef3823f885d0cfe4',
            [('C-reviewed', 'picker accepts beta and Enter together and prints the selected name', 'hc interactive picker input and presentation; terminal.get remains applicable')],
        ),
        'crates/herdr-core/tests/skill.rs::the_installable_stub_is_a_valid_skill': (
            'eef2aa8d9e96c8e96b0bb682a66dfe4bbb793c2cd20056df3845b98e6185fee3',
            [
                ('C-reviewed', 'stub front matter and manual pointer', 'documentation stub content, not an SDK RPC or wire behavior'),
            ],
        ),
        'crates/herdr-core/tests/macos_distribution.rs::calendar_and_reminder_descriptions_cover_macos_13_and_14': (
            '6f4fe8972eabed2a01036484dd0ba8b5d7f390a06fff2512611b1ce836c22187',
            [
                ('C-reviewed', 'Info.plist usage descriptions', 'macOS bundle metadata in Core release packaging, not SDK behavior'),
            ],
        ),
        'crates/herdr-core/tests/macos_distribution.rs::mac_sign_uses_runtime_and_entitlements_even_for_ad_hoc_builds': (
            '6f4fe8972eabed2a01036484dd0ba8b5d7f390a06fff2512611b1ce836c22187',
            [
                ('C-reviewed', 'ad-hoc signing command order and options', 'Core release signing script invocation, not SDK behavior'),
            ],
        ),
        'crates/herdr-core/tests/macos_distribution.rs::release_archive_binaries_verify_independently': (
            '6f4fe8972eabed2a01036484dd0ba8b5d7f390a06fff2512611b1ce836c22187',
            [
                ('C-reviewed', 'archive extraction and independent signature verification', 'Core release archive layout and codesign results, not SDK behavior'),
            ],
        ),
        'crates/herdr-core/tests/macos_distribution.rs::production_signing_covers_both_release_targets': (
            '6f4fe8972eabed2a01036484dd0ba8b5d7f390a06fff2512611b1ce836c22187',
            [
                ('C-reviewed', 'release workflow signing of both targets', 'Core release workflow text and signing script calls, not SDK behavior'),
            ],
        ),
        'crates/herdr-core/tests/macos_distribution.rs::advertised_personal_information_has_runtime_entitlements': (
            '6f4fe8972eabed2a01036484dd0ba8b5d7f390a06fff2512611b1ce836c22187',
            [
                ('C-reviewed', 'entitlement plist keys', 'Core bundle entitlement metadata, not SDK behavior'),
            ],
        ),
        'crates/herdr-core/tests/macos_distribution.rs::notarization_requires_acceptance_before_gatekeeper_assessment': (
            '6f4fe8972eabed2a01036484dd0ba8b5d7f390a06fff2512611b1ce836c22187',
            [
                ('C-reviewed', 'notarization acceptance gate', 'Core release notarization script control flow, not SDK behavior'),
            ],
        ),
        'crates/herdr-core/tests/macos_distribution.rs::gatekeeper_assessment_waits_for_a_fresh_ticket': (
            '6f4fe8972eabed2a01036484dd0ba8b5d7f390a06fff2512611b1ce836c22187',
            [
                ('C-reviewed', 'Gatekeeper ticket retry bound', 'Core release notarization retry count, not SDK behavior'),
            ],
        ),
        'crates/herdr-core/tests/macos.rs::executable_has_bound_core_identity_and_usage_descriptions': (
            '7e2303efd62ce046c4c9e9b40fce4aed2c9ebb46dd7de1a5086ebb58d046f28e',
            [
                ('C-reviewed', 'Mach-O embedded identity and usage strings', 'Core binary packaging and code identity, not SDK behavior'),
            ],
        ),
        'crates/herdr-core/tests/macos.rs::launchd_core_and_program_survive_the_launcher_and_leave_no_job': (
            '7e2303efd62ce046c4c9e9b40fce4aed2c9ebb46dd7de1a5086ebb58d046f28e',
            [
                ('C-reviewed', 'one-shot launchd job is removed', 'Core launchd registration detail, not SDK behavior'),
                ('C-reviewed', 'core log file is owned by the caller', 'Core log path and ownership after the launchd handoff, not SDK behavior'),
                ('C-reviewed', 'detached core and holder keep responsibility', 'Core process responsibility and coalition bookkeeping'),
                ('C-reviewed', 'program survives restart and stops with the server', 'Core and OS process lifetime across restart, not an SDK guarantee'),
            ],
        ),
        'crates/herdr-core/tests/macos.rs::launchd_core_registers_the_host_shutdown_watch': (
            '7e2303efd62ce046c4c9e9b40fce4aed2c9ebb46dd7de1a5086ebb58d046f28e',
            [
                ('C-reviewed', 'host shutdown watch registration', 'Core launchd host shutdown integration, not SDK behavior'),
            ],
        ),
        'crates/herdr-core/tests/macos.rs::a_direct_serve_from_an_old_launcher_relaunches_before_taking_the_lock': (
            '7e2303efd62ce046c4c9e9b40fce4aed2c9ebb46dd7de1a5086ebb58d046f28e',
            [
                ('C-reviewed', 'old launcher fallback marker does not skip relaunch', 'Core launcher fallback and lock arbitration, not SDK behavior'),
            ],
        ),
        'crates/herdr-core/tests/macos.rs::launchd_preserves_environment_bytes_and_hard_file_limit_without_its_own_variables': (
            '7e2303efd62ce046c4c9e9b40fce4aed2c9ebb46dd7de1a5086ebb58d046f28e',
            [
                ('C-reviewed', 'environment bytes and descriptor limits inherited through launchd', 'Core launchd environment handoff and OS limits, not SDK behavior'),
            ],
        ),
        'crates/herdr-core/tests/macos.rs::resource_limits_survive_launchd_except_the_raised_nofile_soft_limit': (
            '7e2303efd62ce046c4c9e9b40fce4aed2c9ebb46dd7de1a5086ebb58d046f28e',
            [
                ('C-reviewed', 'resource limits inherited except the raised NOFILE soft limit', 'Core launchd descriptor-limit policy, not SDK behavior'),
            ],
        ),
        'crates/herdr-core/tests/macos.rs::serve_help_does_not_start_a_core_and_leading_global_options_still_escape': (
            '7e2303efd62ce046c4c9e9b40fce4aed2c9ebb46dd7de1a5086ebb58d046f28e',
            [
                ('C-reviewed', 'help prints usage and neither help nor invalid flags start a core', 'Core CLI help text and side-effect-free parsing, not SDK behavior'),
                ('C-reviewed', 'leading global options still escape through launchd', 'Core launcher startup path and exit status, not SDK behavior'),
            ],
        ),
        'crates/herdr-core/tests/macos.rs::ssh_starts_directly_without_an_app_lifetime_warning': (
            '7e2303efd62ce046c4c9e9b40fce4aed2c9ebb46dd7de1a5086ebb58d046f28e',
            [
                ('C-reviewed', 'SSH sessions start directly rather than through launchd', 'Core startup path selection and diagnostic log, not SDK behavior'),
            ],
        ),
        'crates/herdr-core/tests/macos.rs::launchd_failure_logs_once_and_preserves_direct_start': (
            '7e2303efd62ce046c4c9e9b40fce4aed2c9ebb46dd7de1a5086ebb58d046f28e',
            [
                ('C-reviewed', 'launchd failure logs once and starts directly', 'Core launchd fallback diagnostic text and count, not SDK behavior'),
            ],
        ),
        'crates/herdr-core/tests/macos.rs::an_old_core_hands_over_to_an_independent_fixed_core': (
            '7e2303efd62ce046c4c9e9b40fce4aed2c9ebb46dd7de1a5086ebb58d046f28e',
            [
                ('B', 'retained terminal stays `live` and receives input after an updater handover', 'public terminal.get state and terminal.send input across a Core update'),
                ('C-reviewed', 'update replaces the installed binary and starts a fixed core', 'Core updater install mechanics, not an SDK operation'),
                ('C-reviewed', 'new holder and terminals share the fixed core coalition', 'Core process coalition bookkeeping, not an SDK guarantee'),
            ],
        ),
        'crates/herdr-core/tests/ghosts.rs::a_lost_holder_takes_its_programs_with_it': (
            '0a1d020d824c1a307dc00349eb701532ab2ca88122ce102e14d1d996b8a8b677',
            [
                ('B', 'terminal.get reports reason `holder_lost`', 'public Terminal.reason decoding after holder loss'),
                ('C-reviewed', 'log records one unexpected lost holder', 'Core-private diagnostic log count and text'),
                ('C-reviewed', 'leader and detached programs end', 'Core and OS process cleanup, not an SDK guarantee'),
            ],
        ),
        'crates/herdr-core/tests/ghosts.rs::a_stop_right_after_a_lost_holder_still_ends_its_programs': (
            '0a1d020d824c1a307dc00349eb701532ab2ca88122ce102e14d1d996b8a8b677',
            [
                ('C-reviewed', 'public server.status holders becomes empty', 'Core holder-lifecycle invariant observed through a required RPC field, used to arrange the CLI stop'),
                ('C-reviewed', 'leader and detached programs end before CLI stop returns', 'Core and OS process cleanup timing, not an SDK stop guarantee'),
            ],
        ),
        'crates/herdr-core/tests/ghosts.rs::a_holder_dying_during_stop_still_has_its_programs_ended_before_stop_returns': (
            '0a1d020d824c1a307dc00349eb701532ab2ca88122ce102e14d1d996b8a8b677',
            [
                ('C-reviewed', 'CLI stop exits successfully', 'Core CLI process exit status, not an SDK RPC assertion'),
                ('C-reviewed', 'detached program ends before CLI stop returns', 'Core and OS process cleanup timing, not an SDK stop guarantee'),
            ],
        ),
        'crates/herdr-core/tests/ghosts.rs::kill_wakes_stopped_foreground_job_after_foreground_poll': (
            '0a1d020d824c1a307dc00349eb701532ab2ca88122ce102e14d1d996b8a8b677',
            [
                ('C-reviewed', 'stopped foreground job ends after terminal kill', 'Core and OS process-group and signal behavior, not an SDK kill guarantee'),
            ],
        ),
        'crates/herdr-core/tests/ghosts.rs::kill_escalation_spares_former_foreground_job_ignoring_hangup': (
            '0a1d020d824c1a307dc00349eb701532ab2ca88122ce102e14d1d996b8a8b677',
            [
                ('C-reviewed', 'hangup-ignoring former foreground job survives escalation', 'Core and OS process-group and signal behavior, not an SDK kill guarantee'),
            ],
        ),
        'crates/herdr-core/tests/ghosts.rs::kept_recovery_does_not_sweep_after_a_normal_stop': (
            '0a1d020d824c1a307dc00349eb701532ab2ca88122ce102e14d1d996b8a8b677',
            [
                ('C-reviewed', 'detached program survives normal server stop', 'Core and OS process-lifetime behavior, not an SDK stop guarantee'),
                ('C-reviewed', 'detached program survives recovery and restart', 'Core and OS process-lifetime behavior, not an SDK recovery guarantee'),
            ],
        ),
        'crates/herdr-core/tests/ghosts.rs::kill_spares_programs_that_ignore_hangup': (
            '0a1d020d824c1a307dc00349eb701532ab2ca88122ce102e14d1d996b8a8b677',
            [
                ('C-reviewed', 'both hangup-ignoring processes survive terminal kill', 'Core and OS process-lifetime behavior, not an SDK kill guarantee'),
            ],
        ),
        'crates/herdr-core/tests/ghosts.rs::detached_programs_survive_a_normal_exit': (
            '0a1d020d824c1a307dc00349eb701532ab2ca88122ce102e14d1d996b8a8b677',
            [
                ('B', 'terminal.get reports state `finished`', 'public terminal state result after normal exit'),
                ('C-reviewed', 'both hangup-ignoring processes survive normal exit', 'Core and OS process-lifetime behavior, not an SDK guarantee'),
            ],
        ),
        'crates/herdr-core/src/resume/launch.rs::a_launch_file_can_only_be_claimed_once': (
            '82f78a57144382cd9edeb6d112cd827dd455ca75b413894948b8d0a93cfc55c9',
            [
                ('C-reviewed', 'claim(&path).unwrap().argv equals contents.argv', 'Core-private one-shot resume launch-file consumption'),
                ('C-reviewed', 'a second claim(&path) returns an error', 'Core-private one-shot resume launch-file consumption'),
            ],
        ),
        'crates/herdr-core/tests/stitch.rs::a_full_screen_agent_is_read_whole_and_left_where_it_was': (
            '99ccf50cc42cbf4e4af9b36ecea826e105664dc33f0e815b0940040f9fe305db',
            [
                ('C-reviewed', 'line 001 is off the initial screen', 'Core fake-TUI starting viewport'),
                ('B', 'ReadResult reports `how: stitched` and `complete: true`', 'typed decoding of public terminal.read fields'),
                ('B', 'ReadResult text contains all 50 transcript lines exactly once and in order', 'terminal.read text result for requested history'),
                ('C-reviewed', 'the viewer is restored to line 050 after the read', 'Core-owned TUI scroll-and-restore behavior'),
                ('B', 'a repeated read returns the same `text`', 'public terminal.read result'),
                ('C-reviewed', 'a repeated read does not send additional wheel input', 'Core stitch-cache and viewer-input mechanics'),
            ],
        ),
        'crates/herdr-core/tests/stitch.rs::after_a_full_screen_agent_exits_its_history_is_never_called_complete': (
            '99ccf50cc42cbf4e4af9b36ecea826e105664dc33f0e815b0940040f9fe305db',
            [
                ('B', 'ReadResult reports `complete: false`', 'public ReadResult completeness field'),
                ('C-reviewed', 'the ended app\'s private screen history is not reconstructed', 'Core-owned terminal history availability'),
            ],
        ),
        'crates/herdr-core/tests/stitch.rs::pinned_headers_scrollbars_loading_frames_and_synchronized_output': (
            '99ccf50cc42cbf4e4af9b36ecea826e105664dc33f0e815b0940040f9fe305db',
            [
                ('B', 'ReadResult reports `how: stitched` and `complete: true`', 'public terminal.read result fields'),
                ('B', 'ReadResult text contains all 40 transcript lines in order', 'public terminal.read text result'),
                ('C-reviewed', 'pinned header appears at most once and the loading prompt is absent', 'Core screen reconstruction and fake-TUI presentation'),
            ],
        ),
        'crates/herdr-core/tests/stitch.rs::repainting_blocked_and_error_prompts_are_read_without_scrolling': (
            '99ccf50cc42cbf4e4af9b36ecea826e105664dc33f0e815b0940040f9fe305db',
            [
                ('B', 'terminal.get status state matches blocked and error', 'typed public Terminal status result'),
                ('B', 'ReadResult reports `how: screen`, `complete: false`, and matching `why`', 'pinned ReadResult schema fields'),
                ('B', 'ReadResult text contains the ten screen lines', 'typed terminal.read text result'),
                ('C-reviewed', 'the CLI wording, sub-second latency, unchanged screen, and zero wheel input', 'Core CLI presentation and TUI behavior'),
            ],
        ),
        'crates/herdr-core/tests/stitch.rs::slow_redraws_still_stitch': (
            '99ccf50cc42cbf4e4af9b36ecea826e105664dc33f0e815b0940040f9fe305db',
            [
                ('B', 'ReadResult reports `complete: true` and the 30 ordered transcript lines', 'public terminal.read result decoding'),
                ('C-reviewed', 'the slow redraw fixture is handled by Core\'s stitch algorithm', 'Core-owned screen capture and scroll timing'),
            ],
        ),
        'crates/herdr-core/tests/stitch.rs::a_very_slow_app_is_never_called_complete_early_and_is_put_back': (
            '99ccf50cc42cbf4e4af9b36ecea826e105664dc33f0e815b0940040f9fe305db',
            [
                ('B', 'if ReadResult reports `complete: true`, its text contains all 20 transcript lines', 'public completeness and text fields agree'),
                ('C-reviewed', 'the screen returns to line 020 after the read', 'Core-owned TUI restore behavior'),
                ('C-reviewed', 'the test does not require an incomplete response before the final repaint', 'the conditional assertion cannot prove early completeness is never reported'),
            ],
        ),
        'crates/herdr-core/tests/stitch.rs::a_short_read_does_not_answer_a_longer_one': (
            '99ccf50cc42cbf4e4af9b36ecea826e105664dc33f0e815b0940040f9fe305db',
            [
                ('B', 'one-line and 50-line requests return their respective public `complete` and `text` values', 'terminal.read lines parameter and ReadResult decoding'),
                ('C-reviewed', 'the server\'s screen-history capture and reuse policy', 'Core-owned terminal.read implementation'),
            ],
        ),
        'crates/herdr-core/tests/stitch.rs::a_key_during_the_first_probe_still_puts_the_view_back': (
            '99ccf50cc42cbf4e4af9b36ecea826e105664dc33f0e815b0940040f9fe305db',
            [
                ('C-reviewed', 'a key pressed during the probe reaches the app and the view returns to lines 034 through 044', 'Core TUI input arbitration and scroll restoration; the `hc read` result is ignored, so the `put` substring in the test name is not SDK evidence'),
            ],
        ),
        'crates/herdr-core/tests/stitch.rs::any_doubt_returns_the_plain_screen_marked_incomplete': (
            '99ccf50cc42cbf4e4af9b36ecea826e105664dc33f0e815b0940040f9fe305db',
            [
                ('B', 'ReadResult reports `how: screen`, `complete: false`, bottom-line text, and the optional `why` value', 'public ReadResult fields and status-related reason'),
                ('C-reviewed', 'CLI fallback wording, scroll stability, and chatty/mouse/working heuristics', 'Core CLI and screen-capture policy'),
            ],
        ),
        'crates/herdr-core/tests/stitch.rs::a_view_someone_scrolled_up_is_left_alone': (
            '99ccf50cc42cbf4e4af9b36ecea826e105664dc33f0e815b0940040f9fe305db',
            [
                ('B', 'ReadResult reports `how: screen` and `complete: false`', 'public terminal.read result fields'),
                ('C-reviewed', 'preserving the attached person\'s scroll position and the four-second limit', 'Core-owned viewer interaction and scheduling'),
            ],
        ),
        'crates/herdr-core/tests/stitch.rs::viewers_never_see_the_scrolling_and_a_persons_key_wins': (
            '99ccf50cc42cbf4e4af9b36ecea826e105664dc33f0e815b0940040f9fe305db',
            [
                ('B', 'terminal.read returns `complete: true` for the full read and `complete: false` when interrupted', 'public ReadResult completeness field'),
                ('C-reviewed', 'the attached viewer\'s raw repaint, visibility, and key-versus-probe ordering', 'Core-owned TUI presentation and input arbitration'),
            ],
        ),
        'crates/herdr-core/tests/issue85.rs::a_retried_first_message_stays_pending_until_the_delivered_task_finishes': (
            '86df5c0e62ab9fc8ead4109ae108ff5a02d4a0551aac8a51fdfbb83e557ee196',
            [
                ('B', '`terminal.run` reports `first_message.sent: true`', 'public RunResult/FirstMessage result'),
                ('B', 'terminal output contains the delivered task exactly once', 'SDK black-box coverage of caller-visible terminal input/output'),
                ('B', '`terminal.wait` children results report `timeout`/`ended: false` while the sent task remains unfinished', 'public WaitResult and documented sent-launch-task completion semantics; no Core status sequence is required'),
                ('B', 'after release, `any` reports `children` and the child is `ended: true`', 'public child wait result'),
                ('B', 'after task completion, `all` reports `children`', 'public child wait result'),
                ('B', 'a subsequent `any` wait reports `timeout` after the child-completion news is consumed', 'public child wait result and one-time news consumption'),
                ('C-reviewed', 'the retry takes at least five seconds', 'test scheduling condition, not a client-visible timing promise'),
                ('C-reviewed', 'the child wait CLI command exits successfully', 'CLI process status, not the JSON-RPC result'),
            ],
        ),
        'crates/herdr-core/tests/issue85.rs::an_unsent_template_message_stays_visible_in_get': (
            '86df5c0e62ab9fc8ead4109ae108ff5a02d4a0551aac8a51fdfbb83e557ee196',
            [
                ('B', '`terminal.run` reports `first_message.sent: false`', 'public RunResult/FirstMessage result'),
                ('B', '`terminal.get` returns the same `first_message` object', 'public Terminal.first_message result'),
                ('B', 'the unsent task is absent from terminal output', 'SDK black-box coverage of caller-visible terminal input/output'),
                ('B', 'after `server.restart`, `terminal.get` still returns the saved `first_message`', 'public restart and terminal result behavior'),
                ('B', 'the public RunResult/Terminal fields and terminal output are SDK black-box targets; the timer duration and ticker output are fixture details, while the task\'s absence from terminal output is the observable result', 'the observable result is not excluded with test setup'),
            ],
        ),
        'crates/herdr-core/tests/issue85.rs::a_continuously_ticking_template_uses_sends_existing_startup_age_limit': (
            '86df5c0e62ab9fc8ead4109ae108ff5a02d4a0551aac8a51fdfbb83e557ee196',
            [
                ('B', '`terminal.run` reports `first_message.sent: true`', 'public RunResult/FirstMessage result'),
                ('B', 'terminal output contains the submitted task', 'SDK black-box coverage of caller-visible terminal input/output; do not require the test ticker fixture or a particular wait duration'),
                ('B', 'SDK coverage should verify delivery through the public RunResult and terminal output without requiring the test\'s ticker fixture or a particular wait duration; Core owns its configured startup-age policy', 'public result boundary separated from Core readiness timing'),
            ],
        ),
        'crates/herdr-core/tests/persistence.rs::the_registry_is_private_even_with_a_leftover_temp_file': (
            '717bfa5cb9dca0185bfbf841a3e0ef6e3e4eb2eb39800e427553f59ca6e6827f',
            [
                ('C-reviewed', 'initial registry mode is 0600', 'Core-owned state-file permissions'),
                ('C-reviewed', 'registry mode remains 0600 after a 0644 leftover temporary file and another save', 'Core-owned temporary-file handling'),
            ],
        ),
        'crates/herdr-core/tests/persistence.rs::a_linked_registry_temp_file_is_replaced_without_changing_its_target': (
            '717bfa5cb9dca0185bfbf841a3e0ef6e3e4eb2eb39800e427553f59ca6e6827f',
            [
                ('C-reviewed', 'hard-link and symlink target contents remain unchanged', 'Core-owned atomic state-file replacement'),
                ('C-reviewed', 'hard-link and symlink target mode remains 0640', 'Core-owned filesystem permissions'),
                ('C-reviewed', 'replacement registry is a regular file', 'Core-owned atomic state-file replacement'),
                ('C-reviewed', 'replacement registry mode is 0600', 'Core-owned filesystem permissions'),
            ],
        ),
        'crates/herdr-core/tests/persistence.rs::failed_registry_and_stderr_writes_do_not_stop_persistence': (
            '717bfa5cb9dca0185bfbf841a3e0ef6e3e4eb2eb39800e427553f59ca6e6827f',
            [
                ('B', 'CLI error kind is `unavailable`', '`terminal.run` declares this public RPC error kind; SDK black-box decoding coverage applies'),
                ('C-reviewed', 'CLI diagnostic mentions the run may already have completed', 'Core CLI diagnostic wording'),
                ('C-reviewed', 'registry retry persists a count of two terminals', 'Core persistence snapshot mechanics'),
                ('B', 'both public terminal records retain their PIDs across `server.restart`', 'SDK black-box coverage of caller-visible terminal state'),
            ],
        ),
        'crates/herdr-core/tests/persistence.rs::failed_environment_and_stderr_writes_do_not_block_restart': (
            '717bfa5cb9dca0185bfbf841a3e0ef6e3e4eb2eb39800e427553f59ca6e6827f',
            [
                ('B', '`server.status` reports the original Core PID before restart', 'public status result'),
                ('B', '`server.restart` reports a different Core PID', 'public restart result'),
                ('B', 'the running terminal retains its PID after restart', 'SDK black-box coverage of caller-visible terminal state'),
            ],
        ),
        'crates/herdr-core/tests/persistence.rs::server_stop_replies_when_its_registry_flush_times_out': (
            '717bfa5cb9dca0185bfbf841a3e0ef6e3e4eb2eb39800e427553f59ca6e6827f',
            [
                ('C-reviewed', 'FIFO creation succeeds', 'Linux test setup'),
                ('C-reviewed', 'the stop process is still blocked after 15 seconds', 'Core persistence timeout and process scheduling'),
                ('C-reviewed', 'public `server.stop` exits successfully', 'CLI process exit status is Core CLI behavior, not the SDK RPC result'),
                ('B', 'public `server.stop` result contains `stopped: true`', 'schema/hc.openrpc.json StopResult'),
            ],
        ),
        'crates/herdr-core/tests/ghosts.rs::a_program_that_starts_after_its_run_gave_up_is_ended': (
            '0a1d020d824c1a307dc00349eb701532ab2ca88122ce102e14d1d996b8a8b677',
            [
                ('B', 'terminal.run returns error kind `spawn_failed` when the holder misses the spawn window', 'public terminal.run error-kind decoding'),
                ('C-reviewed', 'a program that starts after the run gave up does not live on', 'Core and OS process cleanup after a refused run, conditional on the late program writing its pid file, not an SDK guarantee'),
            ],
        ),
        'crates/herdr-core/tests/ghosts.rs::a_replacement_whose_holder_was_lost_is_recovered_and_cleaned_up': (
            '0a1d020d824c1a307dc00349eb701532ab2ca88122ce102e14d1d996b8a8b677',
            [
                ('B', 'terminal.get reports a numeric pid for the kept replacement after holder-loss recovery', 'public terminal.get result decoding'),
                ('C-reviewed', 'the shell that wrote the abandoned scope record exits successfully', 'test fixture launch and CLI exit status, not an SDK assertion'),
                ('C-reviewed', 'the abandoned scope program is ended during recovery', 'Core orphan cleanup by scope token, not an SDK operation'),
            ],
        ),
        'crates/herdr-core/tests/ghosts.rs::a_run_while_stopping_is_refused': (
            '0a1d020d824c1a307dc00349eb701532ab2ca88122ce102e14d1d996b8a8b677',
            [
                ('B', 'terminal.run returns error kind `unavailable` while the server is stopping', 'public terminal.run error-kind decoding'),
                ('C-reviewed', 'CLI server stop exits successfully', 'Core CLI process exit status, not an SDK RPC result'),
            ],
        ),
        'crates/herdr-core/tests/ghosts.rs::a_terminal_that_started_another_hc_session_does_not_take_it_down': (
            '0a1d020d824c1a307dc00349eb701532ab2ca88122ce102e14d1d996b8a8b677',
            [
                ('C-reviewed', 'the inner session core is still running after its terminal is killed', 'Core and OS process lifetime across sessions, not an SDK kill guarantee'),
            ],
        ),
        'crates/herdr-core/tests/ghosts.rs::closing_detached_terminals_releases_the_holders_pty_masters': (
            '0a1d020d824c1a307dc00349eb701532ab2ca88122ce102e14d1d996b8a8b677',
            [
                ('C-reviewed', 'detached programs survive terminal kill', 'Core and OS process lifetime, not an SDK kill guarantee'),
                ('C-reviewed', 'the holder holds no PTY master after the warm terminal ends and after three detached terminals close', 'Core holder descriptor bookkeeping, not an SDK resource guarantee'),
            ],
        ),
        'crates/herdr-core/tests/keep.rs::a_kept_run_timeout_retains_the_claim_until_the_holder_answers': (
            '471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b',
            [
                ('B', 'terminal.get reports state `live` for a terminal whose spawn timed out', 'public terminal.get state decoding of a claimed record'),
                ('B', 'terminal.get reports pid null while the spawn is pending', 'public terminal.get pid decoding; pid is null until the holder answers'),
                ('B', 'terminal.get reports reason `spawn_pending` while the spawn is pending', 'public terminal.get reason decoding (schema/README.md spawn_pending)'),
                ('B', 'terminal.send, terminal.keys, terminal.interrupt, and terminal.attach fail with kind `unavailable` while the claim is pending (assert_pending_input, called at line 312, lines 222-223)', 'public error-kind decoding for four RPC methods while a spawn is claimed'),
                ('B', 'terminal.get reports a numeric pid once the holder answers the late spawn', 'public terminal.get pid decoding after reconciliation'),
            ],
        ),
        'crates/herdr-core/tests/keep.rs::a_kept_terminal_lost_to_a_reboot_or_its_holder_shows_what_its_program_left_above_the_new_shell': (
            '471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b',
            [
                ('B', 'terminal.read places the pre-loss output before the restored shell banner and the banner before new output (shows_what_was_left assert 451)', 'public terminal.read text ordering after screen restore'),
                ('B', 'terminal.read shows the pre-loss output exactly once (shows_what_was_left assert 455)', 'public terminal.read text content after screen restore'),
                ('B', 'terminal.read shows the restored shell banner exactly once (shows_what_was_left assert 456)', 'public terminal.read text content; the banner string itself is Core-generated, not an SDK string promise'),
            ],
        ),
        'crates/herdr-core/tests/keep.rs::a_saved_screen_comes_back_once_not_after_a_later_loss_that_saved_nothing': (
            '471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b',
            [
                ('B', 'terminal.read shows the program output before the planned restart', 'public terminal.read text as the pre-restart evidence'),
                ('B', 'terminal.get reports screen `exact` after server.restart restored a saved screen', 'public terminal.get screen decoding (exact or inexact)'),
                ('B', 'terminal.get reports a new pid, so a new shell started after the power cut', 'public terminal.get pid decoding after a core loss'),
                ('B', 'terminal.read no longer holds the pre-update output after a loss that saved nothing', 'public terminal.read text; a saved screen comes back at most once'),
            ],
        ),
        'crates/herdr-core/tests/keep.rs::children_waits_also_end_on_program_loss': (
            '471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b',
            [
                ('B', 'terminal.wait with children any and all reports ended true after the kept child is lost', 'public terminal.wait children result decoding (WaitResult.ended)'),
                ('B', 'each child entry reports reason `exit` for the lost kept child', 'public WaitResult.children reason decoding'),
            ],
        ),
        'crates/herdr-core/tests/keep.rs::disabling_keep_during_a_failed_spawn_finishes_the_record': (
            '471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b',
            [
                ('B', 'terminal.get reports state `finished` after keep is disabled on a failed spawn', 'public terminal.get state decoding of the finished record'),
            ],
        ),
        'crates/herdr-core/tests/keep.rs::failed_shell_restart_stays_live_and_retries': (
            '471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b',
            [
                ('B', 'terminal.get reports state `live` while the replacement shell cannot start', 'public terminal.get state decoding for a kept terminal between retries'),
                ('B', 'terminal.get reports finished_ms null while the kept terminal is live', 'public terminal.get finished_ms decoding'),
                ('B', 'terminal.get reports a numeric pid once the retry supplies a working shell', 'public terminal.get pid decoding after a successful retry'),
                ('B', 'terminal.list returns exactly one terminal across the failed restarts', 'public terminal.list result length; retries reuse one record'),
                ('B', 'terminal.get reports reason null for the live terminal', 'public terminal.get reason decoding'),
                ('B', 'terminal.get fails with error kind `not_found` after --rm removed the record', 'public terminal.get error-kind decoding'),
            ],
        ),
        'crates/herdr-core/tests/keep.rs::keep_off_on_a_lost_terminal_reports_it_finished': (
            '471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b',
            [
                ('B', 'terminal.get reports pid null while the terminal is lost without a holder', 'public terminal.get pid decoding after holder loss'),
                ('B', 'terminal.keep with --off reports state `finished` for a lost terminal', 'public terminal.keep result state decoding'),
                ('B', 'terminal.keep with --off reports reason `holder_lost`', 'public terminal.keep result reason decoding'),
            ],
        ),
        'crates/herdr-core/tests/keep.rs::kept_terminal_survives_core_crash_and_recovers_if_its_holder_is_also_lost': (
            '471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b',
            [
                ('B', 'terminal.get returns the same pid after the core is killed, so the surviving holder is adopted', 'public terminal.get pid decoding across a core crash'),
                ('B', 'terminal.get reports state `live` and a pid different from the lost one after core and holder loss', 'public terminal.get state and pid decoding after recovery'),
                ('B', 'terminal.read exposes the restored configured shell\'s output (configured-restore)', 'public terminal.read text after holder-loss recovery'),
                ('C-reviewed', 'the pre-recovery program pid is no longer alive', 'Core and OS process cleanup after recovery, not an SDK guarantee'),
            ],
        ),
        'crates/herdr-core/tests/keep.rs::kept_terminals_close_only_on_exit_or_kill': (
            '471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b',
            [
                ('B', 'terminal.get reports state `finished` and reason `exited` for a kept shell that exits 3', 'public terminal.get state and reason decoding for an ordinary exit'),
                ('B', 'terminal.keep reports keep true for a kept terminal', 'public terminal.keep result decoding (Terminal.keep)'),
                ('B', 'terminal.keep with --off reports keep false', 'public terminal.keep result decoding (Terminal.keep)'),
                ('B', 'terminal.kill reports reason `killed`', 'public terminal.kill result decoding (Terminal.reason)'),
                ('B', 'terminal.get reports keep true for a freshly kept shell', 'public terminal.get keep decoding'),
                ('B', 'terminal.get reports a numeric pid for a live shell', 'public terminal.get pid decoding'),
            ],
        ),
        'crates/herdr-core/tests/keep.rs::kill_intent_wins_over_holder_loss': (
            '471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b',
            [
                ('C-reviewed', 'the hc kill process exits successfully while the holder dies mid-call', 'Core CLI process exit status, not an SDK RPC result'),
                ('B', 'terminal.kill reports state `finished` when kill intent wins', 'public terminal.kill result state decoding'),
                ('B', 'terminal.kill reports reason `killed` when kill intent wins', 'public terminal.kill result reason decoding'),
            ],
        ),
        'crates/herdr-core/tests/keep.rs::late_initial_spawn_failure_is_handled_after_timeout_even_after_keep_off': (
            '471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b',
            [
                ('B', 'terminal.get reports a numeric pid when kept, or state `finished` when keep was disabled, after the late spawn failure is reconciled', 'public terminal.get pid and state decoding after the holder answers'),
                ('B', 'terminal.get reports keep false or true to match the case', 'public terminal.get keep decoding'),
            ],
        ),
        'crates/herdr-core/tests/keep.rs::lost_kept_terminal_restarts_in_place_in_its_last_folder': (
            '471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b',
            [
                ('B', 'events.subscribe replies with a JSON object snapshot', 'public events.subscribe result decoding'),
                ('B', 'terminal.get foreground.cwd reaches the folder the program moved into before the loss', 'public Terminal.foreground.cwd decoding'),
                ('B', 'the attach stream closes with reason `holder_lost` on holder loss', 'attach-stream CLOSE frame reason (schema/README.md attach streams)'),
                ('B', 'the `restarted` event data.address is the same terminal address', '`restarted` event payload; data is the whole Terminal record'),
                ('B', 'terminal.get returns the terminal\'s last folder as cwd after recovery', 'public terminal.get cwd decoding'),
                ('B', 'terminal.get returns the terminal name `kept` after recovery', 'public terminal.get name decoding'),
                ('B', 'terminal.get returns identity `ghostty <version>` after recovery', 'public terminal.get identity decoding'),
                ('B', 'terminal.get returns cols 91 and rows 29 after recovery', 'public terminal.get cols and rows decoding'),
                ('B', 'terminal.get reports state `live` with a pid different from the lost one after holder loss', 'public terminal.get state and pid decoding of a recovered kept terminal'),
                ('B', 'the attach stream carries the recovered kept terminal\'s preserved environment line `kept-env:xterm-256color:truecolor:ghostty:<version>:preserved`', 'public terminal.attach stream text after holder-loss recovery; the environment values are Core state, the stream delivery is SDK-observable'),
                ('B', 'terminal.list still returns exactly one terminal after recovery', 'public terminal.list result length; the replacement reuses the record'),
                ('C-reviewed', 'the replaced program\'s old pid is no longer alive', 'Core and OS process cleanup of the replaced program, not an SDK guarantee'),
            ],
        ),
        'crates/herdr-core/tests/keep.rs::ordinary_exit_stays_finished_across_a_core_restart_in_the_same_boot': (
            '471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b',
            [
                ('B', 'terminal.get reports state `finished` for an ordinary exit both before and after the server.stop handover', 'public terminal.get state decoding across a Core restart'),
                ('B', 'terminal.get reports exit_code 1 after the restart', 'public terminal.get exit_code decoding'),
            ],
        ),
        'crates/herdr-core/tests/keep.rs::recovery_saves_only_client_overrides_and_refreshes_the_core_environment': (
            '471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b',
            [
                ('C-reviewed', 'Core\'s private state/terminals.json holds no HC_KEEP_BASE value after the run', 'Core private registry persistence behind state/herdr-core/test/terminals.json, which no SDK client reads'),
                ('C-reviewed', 'restart_env holds exactly the client\'s env overrides {HC_KEEP_OVERRIDE: saved, TERM: vt100}', 'Core-private restart_env registry field, not an SDK-visible result'),
                ('B', 'terminal.get reports a numeric pid after recovery restarts the kept program', 'public terminal.get pid decoding after a core restart'),
                ('B', 'terminal.read shows the refreshed base value with the saved overrides (recovery:fresh:saved:vt100)', 'public terminal.read text after recovery with terminal.run env overrides'),
            ],
        ),
        'crates/herdr-core/tests/keep.rs::screen_restore_is_opt_in_and_enabling_it_later_does_not_replay_a_discarded_screen': (
            '471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b',
            [
                ('B', 'with restore unset and with restore false, terminal.read shows neither the pre-loss output nor the restored banner (shows_what_was_left assert 458)', 'public terminal.read text after holder loss with screen restore off'),
                ('B', 'after enabling restore later, a loss that saved nothing still replays neither text (shows_what_was_left assert 471)', 'public terminal.read text after a second loss with no saved screen'),
            ],
        ),
        'crates/herdr-core/tests/keep.rs::signal_death_is_lost_only_when_kept': (
            '471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b',
            [
                ('B', 'the `lost` event data.reason is `signaled` for a kept program killed by SIGTERM', '`lost` event payload; reason values per schema/README.md'),
                ('B', 'terminal.send, terminal.keys, terminal.interrupt, and terminal.attach fail with kind `unavailable` and message `lost, waiting for its new shell` before the new shell starts (assert_pending_input lines 222-223)', 'public error-kind and error-message decoding for four RPC methods during recovery'),
                ('B', 'terminal.get reports a numeric pid different from the killed one once the new shell starts', 'public terminal.get pid decoding after a signaled kept loss'),
                ('B', 'a non-kept signaled terminal reports state `finished` and reason `exited`', 'public terminal.get state and reason decoding for a non-kept program'),
            ],
        ),
        'crates/herdr-core/tests/keep.rs::stopped_kept_terminal_returns_at_next_start': (
            '471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b',
            [
                ('B', 'terminal.get reports state `live` after server.stop parked the kept terminal', 'public terminal.get state decoding across a Core stop'),
                ('B', 'terminal.get reports a numeric pid once the next start gives it a fresh shell', 'public terminal.get pid decoding after the next start'),
            ],
        ),
        'crates/herdr-core/tests/keep.rs::waits_end_when_a_kept_program_is_lost': (
            '471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b',
            [
                ('B', 'terminal.run wait result reports ended true for a kept program that dies by signal', 'public terminal.run wait result decoding (WaitResult.ended)'),
                ('B', 'terminal.run wait result reports reason `exit` as on finished for a lost program', 'public WaitResult.reason decoding; waits follow the program, not the kept record'),
                ('B', 'terminal.run wait result reports signal 9', 'public WaitResult.signal decoding'),
                ('B', 'a later terminal.wait reports ended true', 'public terminal.wait result decoding'),
                ('B', 'a later terminal.wait reports reason `exit`', 'public terminal.wait result reason decoding'),
            ],
        ),
        'crates/herdr-core/tests/distribution.rs::a_bare_development_core_never_downloads_or_migrates_on_startup': (
            '28e3a7d628ae147874815ab1a0d97ffca7994f9193cbac7000f883ed5db3d10e',
            [
                ('C-reviewed', 'server.status reports the same pid after a run on a bare core', 'Core startup policy that a bare build does not self-migrate; the SDK decodes StatusResult.pid elsewhere'),
                ('C-reviewed', 'the bare core is still not a symlink', 'Core startup migration policy'),
                ('C-reviewed', 'no Herdr Core.app is created under the data dir', 'Core startup migration policy'),
            ],
        ),
        'crates/herdr-core/tests/distribution.rs::a_bundle_install_preserves_an_unrelated_hc_symlink': (
            '28e3a7d628ae147874815ab1a0d97ffca7994f9193cbac7000f883ed5db3d10e',
            [
                ('C-reviewed', 'the install script succeeds where hc already links to /usr/bin/true', 'Core installer exit status'),
                ('C-reviewed', 'the unrelated hc symlink still points to /usr/bin/true', 'Core installer alias policy, excluding existing foreign links'),
            ],
        ),
        'crates/herdr-core/tests/distribution.rs::a_bundle_installer_never_replaces_a_host_application': (
            '28e3a7d628ae147874815ab1a0d97ffca7994f9193cbac7000f883ed5db3d10e',
            [
                ('C-reviewed', 'the bundle installer refuses a host application path with a non-zero exit', 'Core bundle installer refusal, not an SDK operation'),
                ('C-reviewed', 'stderr names `host application`', 'Core CLI diagnostic wording'),
                ('C-reviewed', 'the host binary bytes are unchanged', 'Core install atomicity'),
            ],
        ),
        'crates/herdr-core/tests/distribution.rs::a_bundle_update_preserves_read_only_aliases_to_the_active_executable': (
            '28e3a7d628ae147874815ab1a0d97ffca7994f9193cbac7000f883ed5db3d10e',
            [
                ('C-reviewed', 'the first bundle install into an empty dir succeeds', 'Core bundle installer exit status'),
                ('C-reviewed', 'reinstalling the already-installed bundle in a 0555 dir succeeds', 'Core alias policy for an already-correct link in a read-only dir'),
                ('C-reviewed', 'reinstalling with correct direct and chained PATH aliases in 0555 dirs succeeds', 'Core alias policy for chained links in read-only dirs'),
                ('C-reviewed', 'hc still links to the active executable', 'Core alias target preservation'),
                ('C-reviewed', 'the PATH alias still links to hc, keeping the chain', 'Core alias target preservation'),
                ('C-reviewed', 'the chained alias resolves to the active executable', 'Core alias chain resolution'),
            ],
        ),
        'crates/herdr-core/tests/distribution.rs::a_machine_of_another_cpu_gets_the_released_build_for_it': (
            '28e3a7d628ae147874815ab1a0d97ffca7994f9193cbac7000f883ed5db3d10e',
            [
                ('C-reviewed', 'the remote machine ends up with `.local/bin/herdr-core` after the copy answer', 'Core machine install over a fake ssh; the released build\'s identity is not asserted, only the default-path file'),
            ],
        ),
        'crates/herdr-core/tests/distribution.rs::a_root_remote_gets_the_independently_signed_standalone_release': (
            '28e3a7d628ae147874815ab1a0d97ffca7994f9193cbac7000f883ed5db3d10e',
            [
                ('C-reviewed', 'the root remote gets a standalone file, not a symlink', 'Core install layout chosen for a root remote'),
                ('C-reviewed', 'no current bundle dir is created on a root remote', 'Core bundle policy for a root remote'),
                ('C-reviewed', 'the remote hc alias resolves to the same standalone executable', 'Core alias policy on a root remote'),
                ('C-reviewed', 'codesign accepts the standalone release binary', 'macOS release signing and packaging, not an SDK behavior'),
            ],
        ),
        'crates/herdr-core/tests/distribution.rs::an_explicit_bundle_upgrade_restarts_before_its_first_new_holder': (
            '28e3a7d628ae147874815ab1a0d97ffca7994f9193cbac7000f883ed5db3d10e',
            [
                ('C-reviewed', '`update --from <bundle>` replaces the bare binary with a symlink', 'Core bundle install layout'),
                ('C-reviewed', 'the upgrade restarts the core, so server.status pid changes', 'Core updater restart policy; the SDK decodes StatusResult.pid elsewhere'),
                ('C-reviewed', 'the installed bundle has Contents/Info.plist at the fixed path', 'Core bundle layout'),
                ('B', 'a terminal created after migration still receives input after an explicit server.restart', 'public terminal.send input and terminal.read text result delivered across a Core update; Core holder adoption itself is not an SDK guarantee'),
            ],
        ),
        'crates/herdr-core/tests/distribution.rs::concurrent_bundle_installers_and_a_self_update_share_one_active_path': (
            '28e3a7d628ae147874815ab1a0d97ffca7994f9193cbac7000f883ed5db3d10e',
            [
                ('C-reviewed', 'the first concurrent bundle installer exits successfully', 'Core bundle install locking policy, not an SDK concurrency rule'),
                ('C-reviewed', 'the second concurrent bundle installer exits successfully', 'Core bundle install locking policy'),
                ('C-reviewed', 'the installed bin resolves into the active bundle', 'Core bundle layout with one active path'),
                ('C-reviewed', 'installing the active bundle onto itself succeeds', 'Core copy-then-swap policy when source and destination are the same bundle'),
                ('C-reviewed', 'the active path is unchanged after the self install', 'Core bundle layout'),
                ('C-reviewed', 'the resulting binary answers `--version` successfully', 'Core CLI exit status of the swapped binary'),
            ],
        ),
        'crates/herdr-core/tests/distribution.rs::hc_update_downloads_checks_and_swaps': (
            '28e3a7d628ae147874815ab1a0d97ffca7994f9193cbac7000f883ed5db3d10e',
            [
                ('C-reviewed', '`hc update` reports restarted true and the newer release', 'CLI updater result fields; `update` is not an OpenRPC method and these are not RPC result fields'),
                ('C-reviewed', 'the update restarts the core, so server.status pid changes', 'Core updater restart policy; the SDK decodes StatusResult.pid elsewhere'),
                ('C-reviewed', 'a damaged download is refused with kind `refused`', 'CLI updater error kind; `refused` is not an OpenRPC error kind'),
            ],
        ),
        'crates/herdr-core/tests/distribution.rs::hc_update_never_takes_a_release_of_another_generation': (
            '28e3a7d628ae147874815ab1a0d97ffca7994f9193cbac7000f883ed5db3d10e',
            [
                ('C-reviewed', 'a generation-2 latest list is refused with kind `refused`', 'Core updater generation gate and CLI error kind; `refused` is not an OpenRPC error kind'),
                ('C-reviewed', 'the error message names `generation`', 'Core CLI message wording'),
            ],
        ),
        'crates/herdr-core/tests/distribution.rs::hc_update_to_a_version_takes_at_least_that_one': (
            '28e3a7d628ae147874815ab1a0d97ffca7994f9193cbac7000f883ed5db3d10e',
            [
                ('C-reviewed', '`update --version NEWER` reports restarted true and the newer release', 'CLI updater result fields; `update` is not an OpenRPC method'),
                ('C-reviewed', '`update --version 0.0.1` reports updated false and release 0.0.1', 'Core updater version-selection policy, the no-downgrade rule'),
                ('C-reviewed', 'an unknown version is refused as `unavailable`', 'CLI updater error kind; not an OpenRPC error kind for an RPC method'),
                ('C-reviewed', 'a non-version argument is a `usage` error', 'Core CLI argument validation, not RPC invalid_params'),
            ],
        ),
        'crates/herdr-core/tests/distribution.rs::machine_installs_keep_the_complete_bundle_and_both_aliases': (
            '28e3a7d628ae147874815ab1a0d97ffca7994f9193cbac7000f883ed5db3d10e',
            [
                ('C-reviewed', 'the local `--hc-install-bundle` exits successfully', 'Core bundle installer exit status, not an SDK operation'),
                ('C-reviewed', 'the installed hc at the target is a symlink', 'Core bundle alias creation'),
                ('B', '`machine add --install` returns the requested `name` in its result', 'public machine.add result `name` field; the SDK must decode MachineAddResult (schema/hc.openrpc.json, method machine.add)'),
                ('C-reviewed', 'the remote gets `.local/share/herdr-core/current` containing Contents/Info.plist', 'Core bundle layout installed over a fake ssh, not an SDK transport claim'),
                ('C-reviewed', 'the remote hc resolves to the remote herdr-core, one bundle behind both aliases', 'Core alias policy on a remote machine'),
                ('C-reviewed', 'the alias pair still resolves together after `machine update`', 'Core update alias policy; `machine update` is not an RPC method'),
                ('C-reviewed', 'a local core without a complete bundle makes `machine update` fail with kind `install_failed`', 'CLI updater error kind from stderr JSON; `install_failed` is not an OpenRPC error kind and `machine update` is not an RPC method'),
                ('C-reviewed', 'the message names the missing `complete bundle`', 'Core CLI message wording'),
                ('C-reviewed', 'the remote binary link is unchanged after the refused update', 'Core install atomicity on a refusal'),
                ('C-reviewed', 'the remote hc alias is unchanged after the refused update', 'Core alias policy on a refusal'),
                ('C-reviewed', 'the remote binary bytes are unchanged after the refused update', 'Core install atomicity on a refusal'),
            ],
        ),
        'crates/herdr-core/tests/distribution.rs::the_install_script_installs_and_then_updates_without_stopping_anything': (
            '28e3a7d628ae147874815ab1a0d97ffca7994f9193cbac7000f883ed5db3d10e',
            [
                ('C-reviewed', 'the install script exits successfully for a fresh install', 'Core installer script exit status, not an SDK RPC result'),
                ('C-reviewed', 'the install script prints `installed`', 'installer stdout text, Core distribution output'),
                ('C-reviewed', 'the install dir gets a regular herdr-core and an hc symlink', 'Core installer layout and alias creation'),
                ('C-reviewed', 'a macOS install materializes active/Herdr Core.app with Contents/Info.plist', 'Core bundle layout, not an SDK operation'),
                ('C-reviewed', 'bin/herdr-core resolves to the active bundle executable', 'Core bundle alias target'),
                ('C-reviewed', '`hc update --from` a bare binary is refused with kind `refused`', 'CLI updater error kind from stderr JSON; `refused` is not an OpenRPC error kind and `update` is not an RPC method'),
                ('C-reviewed', 'the refusal hint names `Herdr Core.app`', 'Core CLI hint wording for the updater'),
                ('C-reviewed', '`update --from <bundle>` reports `now` as this build\'s version', 'CLI update result field `now`, not an RPC result'),
                ('C-reviewed', 'a second install prints `updated`', 'Core installer update path and stdout text'),
                ('C-reviewed', 'the update restarts the core, so server.status pid changes', 'Core updater restart policy; the SDK decodes StatusResult.pid elsewhere, and this CLI-driven test does not exercise an SDK reconnect or restart handover'),
                ('B', 'the terminal created before the update keeps running and receives `got-still`', 'public terminal.send input and terminal.read text result delivered across a Core update; Core holder adoption itself is not an SDK guarantee'),
                ('C-reviewed', 'the active bundle keeps one fixed physical path', 'Core bundle version-slot layout'),
                ('C-reviewed', 'the fixed path now holds the new image, since the inode differs', 'Core bundle swap mechanics'),
                ('C-reviewed', 'exactly one retained version slot still holds the original holder\'s bundle', 'Core versions retention policy'),
                ('C-reviewed', 'the original holder still runs from that retained slot', 'Core holder process identity and retained bundle'),
                ('C-reviewed', 'the holder\'s executable inode is the original image', 'Core holder process identity'),
                ('C-reviewed', 'a third install prints `updated`', 'Core installer update path and stdout text'),
                ('C-reviewed', 'the fixed physical path survives another update', 'Core bundle version-slot layout'),
                ('C-reviewed', 'the fixed path holds a new image again', 'Core bundle swap mechanics'),
                ('C-reviewed', 'retained slots for both earlier holders still exist', 'Core versions retention policy'),
                ('B', 'both pre-update terminals survive two further updates', 'public terminal.send input and terminal.read text result delivered across a Core update; Core holder adoption itself is not an SDK guarantee'),
                ('C-reviewed', 'a retained executable can restart the newest core, exiting 0', 'Core CLI restart through an archived executable, not an SDK restart call'),
                ('C-reviewed', 'the restarted core\'s pid runs the active holder path executable', 'Core holder process identity'),
                ('C-reviewed', 'a terminal created after the update runs under the newest core', 'Core holder selection for new terminals, not an SDK operation'),
            ],
        ),
        'crates/herdr-core/tests/distribution.rs::the_install_script_installs_when_the_temp_dir_cannot_execute': (
            '28e3a7d628ae147874815ab1a0d97ffca7994f9193cbac7000f883ed5db3d10e',
            [
                ('C-reviewed', 'the noexec TMPDIR is not misread as a wrong machine (no `does not run` diagnostic)', 'Core installer diagnostic wording on a noexec mount, not an SDK behavior'),
                ('C-reviewed', 'both install runs under the noexec mount succeed', 'Core installer exit status'),
                ('C-reviewed', 'the first run prints `installed`', 'Core installer stdout text'),
                ('C-reviewed', 'the second run prints `updated`', 'Core installer stdout text'),
                ('C-reviewed', 'herdr-core exists in the install dir', 'Core installer staging on the destination filesystem'),
                ('C-reviewed', 'the `.staged` file is cleaned up', 'Core installer staging cleanup'),
            ],
        ),
        'crates/herdr-core/tests/distribution.rs::the_install_script_marks_only_plain_release_downloads': (
            '28e3a7d628ae147874815ab1a0d97ffca7994f9193cbac7000f883ed5db3d10e',
            [
                ('C-reviewed', 'a plain release URL is fetched with `?src=install`', 'Core install script download-counter policy, not an SDK behavior'),
                ('C-reviewed', 'a plain release URL is fetched with `?src=update` when hc is installed', 'Core install script download-counter policy'),
                ('C-reviewed', 'signed, already-marked, fragment, mirror-host, and look-alike-host URLs are fetched exactly as the list gives them', 'Core install script URL policy for mirrors and signed URLs'),
            ],
        ),
        'crates/herdr-core/tests/machines.rs::a_box_that_asks_for_a_code_is_added_from_a_terminal': (
            '6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3',
            [
                ('C-reviewed', 'machine.add answers an un-promptable login with error kind `needs_login`, which the pinned schema does not declare', 'Core login-prompt policy and an undeclared error kind; the declared machine.list state `needs_login` is covered by the state marker'),
                ('B', 'machine.list reports the machine name Core assigned for an interactive add', 'public machine.list result field `name`'),
                ('B', 'machine.list `state` moves to connected for a live line and to needs_login once the login lapses', 'public machine.list result field `state` transitions the SDK must decode; who schedules the reconnect is Core'),
                ('C-reviewed', 'a lapsed login is not retried within 600 ms', 'Core reconnect backoff policy and the fake-SSH attempt log, not an SDK retry rule'),
            ],
        ),
        'crates/herdr-core/tests/machines.rs::a_box_without_hc_gets_this_one_when_you_say_yes': (
            '6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3',
            [
                ('B', 'machine.add returns error kind `hc_missing` when the target has no Core and stdin is not a terminal', 'public machine.add error-kind decoding'),
                ('C-reviewed', 'the hc_missing hint tells the user to run the command in a terminal', 'Core error-hint wording; the SDK decodes the hint field but does not own this text'),
                ('C-reviewed', 'the approved install leaves herdr-core and hc under .local/bin on the remote box', 'Core installer layout and fixture filesystem, not an SDK artifact'),
                ('B', 'machine.list reports state connected for the newly installed machine', 'public machine.list result field `state`'),
                ('C-reviewed', 'the CLI `machine update` prints a version string beginning `hc `', 'CLI command output; machine.update is absent from the pinned OpenRPC methods, so no SDK method carries it'),
                ('C-reviewed', 'the updated machine\'s core restarts on the new binary, changing server.status pid', 'Core update and restart policy; the pid field itself is already covered elsewhere'),
            ],
        ),
        'crates/herdr-core/tests/machines.rs::a_failed_windows_probe_keeps_the_original_posix_error': (
            '6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3',
            [
                ('B', 'machine.add returns error kind `unreachable` when the first line fails and the retry also fails', 'public machine.add error-kind decoding'),
                ('C-reviewed', 'the retained message is Core\'s own connection-closed wording', 'Core dial-failure wording, not an SDK decode guarantee; the SDK only carries the message it is given'),
                ('C-reviewed', 'the discarded Windows retry error never surfaces in the caller-visible error', 'Core probe-fallback policy; the assertion proves the retry error is dropped, not an SDK error-shape rule'),
            ],
        ),
        'crates/herdr-core/tests/machines.rs::a_login_banner_does_not_get_in_the_way': (
            '6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3',
            [
                ('B', 'machine.add returns a JSON result rather than an RPC error for a machine whose login prints a banner first', 'public machine.add result presence; parsing the banner out of the login output is Core behavior'),
            ],
        ),
        'crates/herdr-core/tests/machines.rs::a_machine_reached_through_any_command_works_like_one_over_ssh': (
            '6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3',
            [
                ('B', 'machine.add returns error kind `invalid_params` when --via is given without a name', 'public machine.add parameter validation and error-kind decoding'),
                ('B', 'machine.add echoes `target`, sets `via` true, and sets `temporary` true for a --via --temp add', 'public machine.add result fields `target`, `via`, `temporary`'),
                ('B', 'machine.exec returns the program stdout bytes unchanged, printed verbatim by `hc exec`', 'public machine.exec `ExecResult.stdout` bytes the SDK must deliver; reading them through the CLI relay follows the exec.rs precedent, while Core routing is excluded'),
                ('B', 'machine.list keeps state connected and the target/via/temporary values across a server restart', 'public machine.list result fields and the state transition; Core persistence is excluded'),
                ('B', 'machine.add returns error kind `hc_missing` through a wrapper that collapses remote failures to exit 1', 'public machine.add error-kind decoding'),
                ('C-reviewed', 'the approved --install copied a Core to .local/bin on the --via box', 'Core installer and fixture filesystem, not an SDK operation'),
            ],
        ),
        'crates/herdr-core/tests/machines.rs::a_machine_shows_the_version_its_line_last_saw': (
            '6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3',
            [
                ('B', 'machine.list item `version` carries Core\'s version string and is refreshed after a stale stored value', 'public machine.list result field `version` (OpenRPC method machine.list); the on-disk machines.json rewrite and the refresh trigger are Core storage behavior'),
            ],
        ),
        'crates/herdr-core/tests/machines.rs::a_missing_unix_core_does_not_try_the_windows_line': (
            '6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3',
            [
                ('B', 'machine.add returns error kind `hc_missing` when the target has no Core', 'public machine.add error-kind decoding (stable JSON-RPC error kind per schema/README.md); Core\'s probe policy is excluded'),
                ('C-reviewed', 'the missing-core probe dials the target exactly once and never tries the Windows line', 'Core SSH probe policy and the fake-SSH fixture\'s call log, not an SDK transport guarantee'),
            ],
        ),
        'crates/herdr-core/tests/machines.rs::a_windows_machine_with_git_sh_installs_the_native_build_when_missing': (
            '6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3',
            [
                ('B', 'machine.add returns error kind `hc_missing` before --install is approved', 'public machine.add error-kind decoding'),
                ('B', 'machine.add after --install returns the id of the core the copy actually starts', 'public machine.add result field `id` (OpenRPC method machine.add)'),
                ('C-reviewed', 'the native Windows installer ran and unpacked the archived build', 'Core installer, scp/zip packaging, and fixture filesystem markers; not an SDK responsibility'),
            ],
        ),
        'crates/herdr-core/tests/machines.rs::a_windows_probe_keeps_a_native_protocol_mismatch': (
            '6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3',
            [
                ('B', 'machine.add maps a native probe\'s unsupported_generation to error kind `incompatible` instead of the original Windows retry error', 'public machine.add error-kind decoding; which native error maps to which kind is Core probe policy and is not asserted separately'),
            ],
        ),
        'crates/herdr-core/tests/machines.rs::a_windows_probe_keeps_native_core_errors': (
            '6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3',
            [
                ('B', 'machine.add returns error kind `unavailable` from the native core\'s own error object', 'public machine.add error-kind decoding'),
                ('B', 'the machine.add error message is the native core\'s `native startup failed` unchanged', 'verbatim preservation of the JSON-RPC error `message` the SDK decodes and exposes; the fake core supplies this text, so this is passthrough, not Core wording'),
            ],
        ),
        'crates/herdr-core/tests/machines.rs::a_windows_shell_with_sh_on_path_retries_the_native_line': (
            '6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3',
            [
                ('B', 'machine.add returns the remote core\'s id as the machine id after Core falls back to the native Windows line', 'public machine.add result field `id` (OpenRPC method machine.add); the CLI drive and Core\'s sh/native retry policy are excluded'),
            ],
        ),
        'crates/herdr-core/tests/machines.rs::adding_says_what_went_wrong_and_saves_nothing': (
            '6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3',
            [
                ('B', 'machine.add returns error kind `hc_missing` for a box without Core', 'public machine.add error-kind decoding'),
                ('B', 'machine.add returns error kind `unreachable` for an unresolvable host', 'public machine.add error-kind decoding'),
                ('C-reviewed', 'the unresolvable-host message contains Core\'s `Could not resolve` wording', 'Core dial-failure wording, not an SDK decode guarantee'),
                ('B', 'machine.add returns error kind `invalid_params` when the target is this machine itself', 'public machine.add error-kind decoding'),
                ('B', 'machine.add returns error kind `already_added` for an already registered target', 'public machine.add error-kind decoding'),
                ('B', 'machine.add returns error kind `already_added` when the same target is added under a new name', 'public machine.add error-kind decoding'),
                ('C-reviewed', 'adding a copy of a known core reports that it looks like a copy of rohan', 'Core copy-detection policy and its wording; the kind is not asserted here'),
                ('B', 'machine.add returns error kind `invalid_params` for each invalid explicit name, including empty and option-shaped values', 'public machine.add name parameter validation error kind'),
                ('B', 'machine.rename returns error kind `machine_unknown` for an unknown machine', 'public machine.rename error-kind decoding'),
                ('B', 'machine.rm returns error kind `machine_unknown` for an unknown machine', 'public machine.rm error-kind decoding'),
                ('B', 'machine.list still holds exactly the one successfully added machine after every failed add, rename, and remove', 'public machine.list result length; that a failed add persists nothing is visible only through it'),
            ],
        ),
        'crates/herdr-core/tests/machines.rs::another_session_on_the_same_box_is_another_machine': (
            '6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3',
            [
                ('B', 'adding the same box with another session returns a different machine id', 'public machine.add result field `id`; the identity rule itself is Core'),
                ('B', 'machine.add returns the requested `session` value', 'public machine.add result field `session` (OpenRPC method machine.add)'),
            ],
        ),
        'crates/herdr-core/tests/machines.rs::interactive_add_uses_the_same_ssh_target_for_login_and_install': (
            '6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3',
            [
                ('C-reviewed', 'the interactive `machine add --install` exits 0 in a terminal', 'Core CLI interactive exit status; the SDK has no terminal UI'),
                ('B', 'machine.list reports the normalized target `ssh://can@bare:2222` for the machine added from a terminal', 'public machine.list result field `target`; target normalization wording is Core, the field is what the SDK must decode'),
                ('C-reviewed', 'the Core was installed at the normalized target\'s .local/bin path', 'Core installer and fixture filesystem, not an SDK operation'),
            ],
        ),
        'crates/herdr-core/tests/machines.rs::powershell_with_git_sh_retries_after_a_mangled_script': (
            '6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3',
            [
                ('B', 'machine.add returns the remote core\'s id when the first line fails with a mangled-script error and Core retries', 'public machine.add result field `id` (OpenRPC method machine.add); the mangled-script text and Core\'s retry decision are excluded'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::a_cmd_shim_gets_its_arguments_literally': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', 'the .cmd shim prints the three arguments verbatim, ampersand and percent signs included', 'Core\'s Windows argv quoting for a .cmd shim (platform/windows_exec.rs precedent); the SDK only passes argv strings through'),
                ('C-reviewed', 'no separate INJECTED command runs out of the argument text', 'the same Core argument-quoting boundary; Windows shell splitting is not an SDK rule'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::a_copied_disks_restart_environment_does_not_replace_the_new_machines': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', '`server start` succeeds over a copied-disk restart environment', 'CLI server start process result'),
                ('C-reviewed', 'the program run exits 0', 'CLI run exit status'),
                ('C-reviewed', 'the terminal\'s HC_SESSION_VALUE is the new machine\'s, not the snapshot\'s', 'Core\'s machine_id and boot_id validation of a saved restart environment'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::a_core_started_from_cmd_keeps_its_environment_across_restart': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', '`server start` from a cmd.exe wrapper succeeds', 'CLI server start process result'),
                ('C-reviewed', '`server restart` from another caller succeeds', 'CLI restart process result'),
                ('C-reviewed', 'the program run exits 0', 'CLI run exit status'),
                ('C-reviewed', 'the new terminal sees saved-from-cmd', 'Core\'s saved-environment handoff, including cmd.exe\'s hidden drive entry (platform/windows_env.rs precedent)'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::a_core_that_would_die_at_ssh_logout_is_refused_not_started': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', '`hc ls` fails under SSH_CONNECTION inside a kill-on-close job', 'Core\'s ssh startup policy and the CLI exit status'),
                ('C-reviewed', 'the failure message mentions logging out or a desktop session', 'Core CLI error copy'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::a_failed_environment_handoff_still_restarts_the_core': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', '`server restart` exits 0 when the environment handoff cannot be written', 'CLI restart process result'),
                ('B', 'server.status reports a different core pid after the restart', 'public server.status result decoding of StatusResult.pid across a restart'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::a_lost_kept_terminal_shows_what_its_program_left_above_the_new_shell': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('B', 'terminal.read text shows left-on-screen, then the new shell banner, then after-2 in that order', 'public terminal.read result decoding of ReadResult.text; the screen restoration that produces the order is Core\'s'),
                ('B', 'terminal.read text contains left-on-screen while the program runs', 'public terminal.read result decoding of ReadResult.text'),
                ('B', 'terminal.get reports a new pid for the kept terminal after holder loss', 'public terminal.get result decoding of Terminal.pid after holder loss'),
                ('B', 'terminal.read text contains after-2 once the replacement shell answers', 'public terminal.read result decoding of ReadResult.text'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::a_program_reporting_7501_has_a_status_and_send_wait_waits_for_its_turn': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('B', 'terminal.send --wait reports wait.status `done`', 'public terminal.send result decoding of SendResult.wait.status'),
                ('B', 'the send\'s wait turn is 1', 'public terminal.send result decoding of SendResult.wait.turn'),
                ('B', 'terminal.read text contains answer to: hi', 'public terminal.read result decoding of ReadResult.text'),
                ('B', 'terminal.get reports status.state `idle` once the program\'s 7501 status arrives', 'public terminal.get result decoding of Terminal.status.state'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::a_shell_line_runs_in_cmd_quotes_and_all_and_no_program_is_powershell': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('B', 'run stdout contains "hi  there" with the quotes kept', 'terminal.run output as the SDK sees it'),
                ('B', 'run reports exit code 3', 'terminal.run exit code'),
                ('B', 'machine.exec stdout is exactly `"a  b"\\r\\n`', 'public machine.exec result decoding of ExecResult.stdout bytes'),
                ('B', 'machine.exec stdout is `Windows_NT a^b C:\\dir\\ \\r\\n` under cmd\'s own rules', 'public machine.exec result decoding of ExecResult.stdout bytes'),
                ('B', 'terminal.run result argv[0] is powershell.exe or an absolute pwsh.exe that exists', 'public terminal.run result decoding of RunResult.argv for the default shell'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::a_terminal_started_from_inside_a_terminal_has_it_as_parent': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('B', 'terminal.get reports the spawning terminal\'s address as the new terminal\'s parent', 'public terminal.get result decoding of Terminal.parent'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::an_implicit_windows_start_uses_the_user_environment': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', '`hc ls` succeeds, starting the core implicitly', 'CLI implicit-start process result'),
                ('C-reviewed', 'the `hc exec` program exits 0', 'CLI exec exit status'),
                ('C-reviewed', 'the program\'s environment has neither HC_PROCESS_ONLY nor HC_STALE_PATH', 'Core\'s Windows user-environment refresh for an implicitly started core (platform/windows_env.rs precedent)'),
                ('C-reviewed', 'the program\'s environment carries HC_SESSION for its session', 'Core\'s session environment variables'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::an_ssh_client_uses_an_existing_core_instead_of_starting_another': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', '`hc ls` succeeds when SSH_CONNECTION is set and a core already runs', 'Core\'s ssh startup policy and the CLI process result'),
                ('C-reviewed', 'server.status reports the core that was already running', 'Core\'s ssh-client reuse policy; StatusResult.pid is only the observable'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::configured_shell_uses_argv_and_is_read_live_for_new_and_recovered_terminals': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', 'a terminal run with an explicit argv shows no output from the configured shell', 'Core\'s shell-config precedence; the SDK passes argv and decodes terminal.read text, neither altered here'),
                ('C-reviewed', '`run --bg` fails with an empty shell array and with a missing shell', 'CLI run exit status for a bad shell configuration'),
                ('B', 'the failure kind is `config` for an empty shell array and `spawn_failed` for a missing shell', 'public terminal.run error decoding; both `config` and `spawn_failed` are declared terminal.run error kinds'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::exec_returns_exact_bytes_and_ends_what_it_started_at_its_timeout': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('B', 'machine.exec stdout bytes are exactly `a\\tb\\r\\n` (`hc exec` prints the program bytes)', 'public machine.exec result decoding of `ExecResult.stdout` bytes; the CLI exit status asserted in the same statement is CLI process behavior'),
                ('C-reviewed', 'the CLI reports the timeout as process exit status 124; the partial output is ignored and not asserted', 'CLI-synthesized timeout status; the test never reads `ExecResult.timed_out` or `code`, and the discarded output is not an assertion (exec.rs precedent keeps 124 out of the RPC contract)'),
                ('C-reviewed', 'the powershell grandchild that exec started is gone at the timeout', 'Core process-tree cleanup at timeout; Windows process lifetime, not an SDK guarantee'),
                ('C-reviewed', 'the CLI exits with the program own status 3', 'CLI process exit status, not an ExecResult field'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::explicit_start_is_allowed_even_from_an_ssh_client': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', '`hc server start` succeeds with SSH_CLIENT set', 'Core\'s explicit-start policy and the CLI process result'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::fresh_restart_uses_the_callers_environment_and_keeps_running_programs': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', '`server start` succeeds with a dirty NO_COLOR and HC_SESSION_VALUE', 'CLI server start process result'),
                ('C-reviewed', '`server restart --fresh` succeeds', 'CLI restart process result'),
                ('B', 'terminal.get reports the same pid for the running terminal after a fresh restart', 'public terminal.get result decoding of Terminal.pid across a restart; the SDK must preserve this identity'),
                ('C-reviewed', 'the new program run exits 0', 'CLI run exit status'),
                ('C-reviewed', 'the new terminal\'s program sees `ENV:|fresh`', 'Core\'s caller-environment handoff on a fresh restart (platform/windows_env.rs precedent)'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::implicit_ssh_start_reports_desktop_conflict_or_starts_headless': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', 'server.status reports a numeric pid after a headless implicit start', 'Core\'s headless startup policy for an ssh-client start; only pid presence is asserted'),
                ('C-reviewed', 'the refusal error message names a desktop session', 'Core CLI error copy for the ssh start policy'),
                ('C-reviewed', 'the refusal hint names opening Herdr on that Windows machine', 'Core CLI hint copy'),
                ('C-reviewed', 'server.status fails after the refused start, so no core was left', 'Core startup policy plus CLI exit status'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::interrupt_is_ctrl_c_the_program_takes': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', 'the ping program ends after terminal.interrupt', 'Core\'s Windows console Ctrl+C delivery to a program started from a Ctrl+C-ignoring context; the outcome field is not asserted'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::kill_ends_what_the_program_started_too': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', 'the powershell grandchild pid is alive before the kill', 'Windows tasklist fixture check of a program Core started'),
                ('C-reviewed', 'terminal.kill ends the grandchild the program started', 'Core\'s job-object kill of the whole process tree on Windows'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::new_terminals_refresh_windows_settings_without_losing_runtime_variables': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', '`hc server start` succeeds with a stale PATH entry and a process-only variable', 'CLI server start process result'),
                ('C-reviewed', 'the program run exits 0', 'CLI run exit status for one program'),
                ('C-reviewed', 'the new terminal\'s PATH no longer contains HC_STALE_PATH', 'Core\'s Windows registry refresh of the user environment (platform/windows_env.rs precedent)'),
                ('C-reviewed', 'the process-only variable reaches the new terminal', 'Core\'s Windows process-environment construction'),
                ('C-reviewed', 'the new terminal\'s environment carries HC_SESSION for its session', 'Core\'s session environment variables; the SDK selects no variable name'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::only_this_account_may_open_the_cores_pipe': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', 'reading the named pipe\'s security info succeeds', 'Windows Named Pipe ACL read through Win32; the SDK ships no pipe transport adapter'),
                ('C-reviewed', 'the pipe DACL converts to SDDL text', 'the same Windows security-descriptor fixture'),
                ('C-reviewed', 'the DACL grants SYSTEM and exactly one account', 'Core\'s Named Pipe ACL construction on Windows'),
                ('C-reviewed', 'the granted account is not one of the well-known groups WD, AN, BA, BU, AU or IU', 'the same Core pipe ACL policy'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::pipe_shutdown_wakes_reads_even_when_none_was_pending': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', 'a byte written before the shutdown arrives intact', 'Core\'s platform Named Pipe read and write helpers; the test calls platform::listen and platform::connect directly, not the wire'),
                ('C-reviewed', 'after the client half-closes, a pending read returns 0 within two seconds', 'Core platform pipe shutdown semantics on Windows'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::planned_restarts_preserve_the_environment_for_new_terminals': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', '`server start` from the installed exe succeeds', 'CLI server start process result'),
                ('C-reviewed', '`server restart` and `update --from` both succeed', 'CLI restart and update process results'),
                ('B', 'server.status reports a different core pid after each restart path', 'public server.status result decoding of StatusResult.pid across restart and update'),
                ('C-reviewed', 'the new terminal\'s program exits 0', 'CLI run exit status'),
                ('C-reviewed', 'the new terminal\'s program sees the original saved environment', 'Core\'s saved-environment handoff; updater-only variables are filtered'),
                ('C-reviewed', 'the raw terminal.run env override reaches the new terminal\'s program as `ENV:1|override|`', 'Core environment handoff to the program; the test\'s other environment facts are C-reviewed'),
                ('C-reviewed', '`server start` after a stop succeeds', 'CLI server start process result'),
                ('C-reviewed', 'a fresh start gives the new terminal the caller\'s NO_COLOR', 'Core\'s caller-environment handoff on a fresh start (platform/windows_env.rs precedent)'),
                ('C-reviewed', '`server restart` succeeds', 'CLI restart process result'),
                ('C-reviewed', 'an intentional NO_COLOR survives a restart', 'Core\'s saved-environment filtering policy'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::programs_get_the_cores_answers_to_their_questions': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', 'the ConPTY fixture conpty.dll exists next to the test binary', 'test fixture presence for Core\'s ConPTY backend (scripts/fetch-conpty.ps1)'),
                ('C-reviewed', 'the program\'s output shows the answer it read, `GOT:ESC]7501;?:states=`', 'Core answers a program\'s OSC 7501 query through ConPTY; the bytes are program output, not an RPC field the SDK decodes'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::registry_changes_after_start_are_seen_by_each_new_terminal': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', 'the PowerShell fixture writes and deletes the registry value successfully', 'test fixture registry write reached through the assert inside the local `set` helper; not an SDK operation'),
                ('C-reviewed', 'the new terminal\'s program exits 0', 'CLI run exit status'),
                ('C-reviewed', 'the new terminal sees the value with SystemRoot expanded', 'Core\'s Windows registry refresh and REG_EXPAND_SZ expansion (platform/windows_env.rs precedent)'),
                ('C-reviewed', 'the value carries no literal %SystemRoot%', 'the same Core registry-expansion policy'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::restart_and_a_core_crash_keep_terminals_and_stop_leaves_nothing': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('B', 'terminal.get reports state live after a planned restart', 'public terminal.get result decoding of Terminal.state across a restart'),
                ('B', 'server.status reports the same holder pid after the core was killed', 'public server.status result decoding of StatusResult.holder across a core crash'),
                ('B', 'terminal.get still reports state live after the core crash', 'public terminal.get result decoding of Terminal.state across a crash'),
                ('C-reviewed', 'no program, holder or core process survives `server stop`', 'Core process lifetime on Windows; the SDK owns no process cleanup'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::resume_helper_checks_the_account_profile_and_keeps_the_pane_environment': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', 'the `hc __resume` helper exits successfully for a pane launch record', 'Core\'s private `__resume` CLI helper exit status; no OpenRPC method, frame, event or byte stream is involved (platform/windows_resume.rs precedent)'),
                ('C-reviewed', 'the resumed cmd.exe prints the launch record\'s USERPROFILE override, not the account default', 'Core resume-helper environment construction for the pane program; the SDK publishes no resume contract to cover'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::send_types_a_line_into_a_program_waiting_for_one': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('B', 'terminal.wait reports reason `exit` for the terminal', 'public terminal.wait result decoding of WaitResult.reason'),
                ('B', 'terminal.read text contains the answer got-bob', 'public terminal.read result decoding of ReadResult.text after terminal.send'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::sessions_select_distinct_pipes_even_with_the_same_state_home': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', '`hc server start` exits successfully for a session name', 'CLI server start process result, not a value the SDK decodes'),
                ('C-reviewed', 'two session names under one state home start cores with different pids', 'Windows Named Pipe naming per HC_SESSION; the pid is only the observable and the SDK chooses no pipe name'),
                ('C-reviewed', 'starting the same session again reports the first core\'s pid', 'same-session endpoint resolution and start idempotence in Core; StatusResult.pid is only the observable'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::ssh_auth_failure_points_to_keys_instead_of_repeating_login': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', '`hc machine add` reports error kind `needs_login` for a publickey failure', 'the pinned schema declares no needs_login error for machine.add; this kind is Core\'s CLI ssh-auth classification, not a typed SDK error'),
                ('C-reviewed', 'the error hint mentions keys or an agent and not `hc machine add`', 'Core CLI hint wording, a presentation rule outside the RPC contract'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::ssh_reaches_the_host_without_a_control_socket': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', '`hc machine add ssh://host:port` reaches the host over ssh', 'Core\'s ssh invocation for machine add; the listener, the target URL and the fake ssh environment are Core transport fixtures'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::ssh_transport_has_no_console_and_keeps_its_pipes': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', 'the ssh-transported program\'s hello error kind `probe` reaches machine.add', 'the probe\'s own error passed through machine.add; the pinned schema declares no such kind for machine.add'),
                ('C-reviewed', 'the ssh-transported program runs with no console window', 'Windows console attachment for Core\'s ssh child process (CreateProcess console and pipe setup)'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::status_does_not_start_a_core': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', '`hc server status` fails when no core runs', 'CLI server status process result'),
                ('C-reviewed', 'the failure names `hc server start`', 'CLI hint copy'),
                ('C-reviewed', 'no runtime state directory is created', 'Core filesystem side effect of a status query'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::the_exe_needs_no_visual_cpp_runtime_installed': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', 'herdr-core.exe contains none of the vcruntime140, msvcp140 or api-ms-win-crt- strings', 'release packaging and MSVC runtime linkage (docs/spec/release.md); not an SDK API'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::the_folder_a_shell_moves_to_is_seen_and_a_lost_kept_shell_returns_there': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('B', 'terminal.get reports the kept shell\'s cwd as the folder it moved to after holder-loss replacement', 'public terminal.get result decoding of Terminal.cwd'),
                ('B', 'terminal.get foreground.cwd reports the folder the cmd.exe shell changed to', 'public terminal.get result decoding of Terminal.foreground.cwd'),
                ('B', 'terminal.get foreground.cwd reports the folder the kept shell changed to', 'public terminal.get result decoding of Terminal.foreground.cwd'),
                ('B', 'the kept shell is live with a new pid after the holder is killed', 'public terminal.get result decoding of Terminal.state and Terminal.pid after holder loss'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::update_swaps_the_whole_release_while_its_terminals_run': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', '`hc update --from` exits successfully', 'Core CLI updater process result, not an RPC result'),
                ('C-reviewed', 'files that are not hc\'s survive the update', 'Core updater file-ownership scope (installer behaviour)'),
                ('C-reviewed', 'a previous update\'s .old-<build> leftover is removed', 'Core updater leftover-cleanup policy'),
                ('C-reviewed', 'herdr-core.exe is replaced with the new build', 'Core updater exe-swap mechanics'),
                ('C-reviewed', 'the hard-linked hc.exe follows the swapped exe', 'Core updater hard-link handling'),
                ('B', 'terminal.get reports state live for a terminal that ran through the update', 'public terminal.get result decoding of Terminal.state across an update (tests/upgrade.rs precedent)'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::via_runs_without_a_console_and_passes_the_remote_line_whole': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', '`hc machine add --via` surfaces the via probe\'s hello error kind `probe`', 'the kind is the remote probe\'s own error passed through machine.add; the pinned schema declares only invalid_params, name_taken, already_added, unreachable, hc_missing and incompatible for machine.add'),
                ('C-reviewed', 'the via command runs with no console window (GetConsoleWindow is 0)', 'Windows CreateProcess console and pipe setup inside Core\'s via launcher (platform/windows_exec.rs precedent)'),
                ('C-reviewed', 'the remote line reaches the probe as one argument, from `sh -c \'p=$(command -v herdr-core)` to `exec "$p" connect\'`', 'Core\'s Windows via command-line construction; the SDK owns local and SSH startup of hc connect, not this argv string'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::what_a_shell_runs_is_in_front_until_it_ends': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('B', 'terminal.interrupt reports outcome `stopped`', 'public terminal.interrupt result decoding of InterruptResult.outcome'),
                ('B', 'terminal.get foreground.name reports cmd.exe as the shell starts', 'public terminal.get result decoding of Terminal.foreground.name'),
                ('B', 'terminal.get foreground.name reports ping.exe while the shell runs it', 'public terminal.get result decoding of Terminal.foreground.name'),
                ('B', 'terminal.get foreground.name is cmd.exe again after the interrupt', 'public terminal.get result decoding of Terminal.foreground.name'),
            ],
        ),
        'crates/herdr-core/tests/keep.rs::pending_programs_refuse_input_and_attach_and_can_be_killed': (
            '471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b',
            [
                ('B', 'terminal.send, terminal.keys, terminal.interrupt, and terminal.attach fail with error kind `unavailable` while the replacement shell is still pending (assert_pending_input, called at line 230, asserts line 222)', 'public error-kind decoding for four RPC methods while a kept replacement is claimed'),
                ('C-reviewed', 'the same errors carry the message text `lost, waiting for its new shell` (assert_pending_input, called at line 230, asserts line 223)', 'Core diagnostic message text, not an SDK string promise'),
                ('B', 'terminal.kill reports state `finished`', 'public terminal.kill result state decoding'),
                ('B', 'terminal.kill reports reason `killed`', 'public terminal.kill result reason decoding'),
                ('B', 'terminal.get keeps reason `killed` after the queued replacement is resumed, so it does not revive the record', 'public terminal.get reason decoding after a kill'),
            ],
        ),
        'crates/herdr-core/tests/machines.rs::an_ssh_connection_failure_does_not_try_the_windows_line': (
            '6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3',
            [
                ('B', 'machine.add fails with public error kind `unreachable` when the SSH dial fails, for both the HC_SSH wrapper and `--via`', 'public machine.add error-kind decoding of the declared `unreachable` kind'),
                ('C-reviewed', 'the error message ends with the SSH `Connection timed out` text', 'Core diagnostic message text relayed from the SSH client, not an SDK string promise'),
                ('C-reviewed', 'the fake SSH wrapper is dialed exactly once, so Core does not retry the Windows line', 'Core SSH dial and retry policy plus test fixture file state'),
            ],
        ),
        'crates/herdr-core/tests/machines.rs::localized_windows_shells_connect_to_an_installed_core': (
            '6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3',
            [
                ('B', 'machine.add returns the remote Core public server.status core.id as the machine id for each of three localized `sh not found` messages', 'public machine.add result id and remote server.status core.id decoding'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::an_update_that_cannot_finish_puts_everything_back': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('C-reviewed', 'the CLI update exits unsuccessfully when a file is held open', 'Core CLI `hc update` process exit status'),
                ('C-reviewed', 'herdr-core.exe is rolled back to the old build', 'Core installer file rollback'),
                ('C-reviewed', 'hc.exe is rolled back to the old build', 'Core installer file rollback'),
                ('C-reviewed', 'the conpty bundle file is restored', 'Core installer bundle layout'),
                ('C-reviewed', 'hc --version still runs after the rollback', 'Core CLI executable integrity'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::attach_types_into_the_program_and_detaches_on_its_key': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('B', 'terminal.read of the inner terminal shows the line typed through the outer attach (wait_until condition at line 989)', 'public terminal.read text after terminal.keys into an attach terminal'),
                ('B', 'terminal.get reports the outer attach terminal state finished after ctrl+\\ (wait_until condition at line 991)', 'public terminal.get state decoding after the detach key'),
                ('B', 'terminal.read of the outer terminal contains the Core `detached` notice', 'public terminal.read text after detach; the word itself is Core-generated, not an SDK string promise'),
                ('C-reviewed', 'no terminal query reply (`[6;` or `^[`) reached the inner program', 'Core attach reply filtering and escape rendering, not an SDK guarantee'),
                ('B', 'terminal.get reports the inner terminal state live after the outer attach detaches', 'public terminal.get state decoding; detach does not end the program'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::attach_types_non_ascii_text_unchanged': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('B', 'terminal.wait on the inner terminal reports exit_code 0 after the non-ASCII line was typed through the outer attach', 'public terminal.wait result exit_code after terminal.send of non-ASCII text'),
                ('B', 'the inner program read the sent character unchanged, observed as code page 437 byte 233', 'public terminal.send text fidelity through attach'),
                ('C-reviewed', 'the exact value is 233 because the Windows console maps é in code page 437', 'Windows console code page conversion inside Core, not an SDK encoding promise'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::connect_answers_a_caller_that_is_done_sending': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('B', 'each request gets one reply with id 1 after the input ends', 'line-framed JSON-RPC request/reply discipline on the public session transport; the two stdin forms (pipe and file) are CLI plumbing'),
                ('B', 'the reply carries the public doc.get result version', 'public doc.get result field decoding'),
                ('B', 'no reply is written when the input ends before any request is read', 'public session behavior: no output without a request'),
                ('B', 'a notification, a blank line, and a malformed line produce ids [1, null, 2]: the notification and blank line get no reply, the malformed line gets the null-id JSON-RPC error, and the final request without a trailing newline still gets id 2', 'public JSON-RPC envelope: notification and blank-line suppression, parse error with null id, final line answered'),
                ('B', 'a subscription or a framed hello still gets its own id-3 reply', 'public JSON-RPC reply for events.subscribe and hello before the stream ends'),
                ('C-reviewed', 'the hc connect CLI process exits successfully in every case', 'Core CLI process exit status'),
            ],
        ),
        'crates/herdr-core/tests/windows.rs::run_waits_and_returns_the_output_and_exit_code': (
            '42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8',
            [
                ('B', 'the CLI run prints the program output containing `hello`', 'public terminal.run RunResult.output text, relayed on CLI stdout'),
                ('C-reviewed', 'the CLI run exits with the program\'s code 3', 'Core CLI process exit status, not the typed WaitResult.exit_code'),
            ],
        ),
    }
    audited_core_tests = {
        'crates/herdr-core/src/put.rs::a_put_sweep_skips_links_in_the_staging_path': (
            '4bac1f7f14a0ca6c078d0c39b040177f458f5cad00afd3a52843d6d491afabbb',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/put.rs:221-238: private staging sweep preserves an outside part when the files root is a link and when the terminal directory is a link. Both assertions exercise Core filesystem sweep internals, not SDK behavior (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/put.rs::pieces_grow_on_a_quick_link_and_shrink_on_a_slow_one': (
            '4bac1f7f14a0ca6c078d0c39b040177f458f5cad00afd3a52843d6d491afabbb',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/put.rs:278-288: private next_piece grows to its maximum, stays steady at the threshold, halves on a slower link, and never falls below its initial minimum. These are Core internal link-sizing algorithm assertions, not SDK chunking behavior (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/remote/tests.rs::frames_on_a_connection_that_never_relayed_do_not_wait_for_the_state_lock': (
            '699305f4f0cdb181fd2f5789b6f83d81d751bad1e0b3d01a64a622ce28856313',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/remote/tests.rs:511-521: while the Core state lock is held, a synthetic CREDIT on a never-relayed connection must complete within two seconds and private relay_in must return Ok(false). Both the mutex scheduling bound and private return classification are Core implementation assertions, not SDK wire-visible behavior (docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/m2.rs::without_a_target_pipes_get_candidates_and_terminals_get_a_picker': (
            '8679b0032f18222e91b94768c606292fc410f12356483a2fef3823f885d0cfe4',
            'C-reviewed',
            'm2.rs:386-415: targetless CLI error/list output, picker filtering and selection, nested attach detach and cancelled exit are CLI presentation; SDK terminal.list and terminal.get facts have separate B rows',
        ),
        'crates/herdr-core/tests/m2.rs::a_terminal_cannot_attach_to_itself': (
            '8679b0032f18222e91b94768c606292fc410f12356483a2fef3823f885d0cfe4',
            'C-reviewed',
            'm2.rs:474-482: nested hc attach reports a self-attach error and nonzero shell status; SDK attach stream behavior is covered by first_paint_then_live_bytes_and_typing and has no CLI controlling-terminal inference',
        ),
        'crates/herdr-core/tests/m2.rs::a_late_reply_from_the_viewers_terminal_never_reaches_the_program': (
            '8679b0032f18222e91b94768c606292fc410f12356483a2fef3823f885d0cfe4',
            'C-reviewed',
            'm2.rs:485-502: nested hc attach filters its local terminal reply and forwards typed input before CLI detach; SDK direct input/output is covered by first_paint_then_live_bytes_and_typing, not this CLI relay',
        ),
        'crates/herdr-core/tests/m4.rs::half_closed_callers_keep_their_sends': (
            '63e98543c5e63795689da7a308b6f5fd0e579b45ce786bdbca07b76fe6fd690f',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/m4.rs:303-334: direct and draft-held send replies and terminal input after a Unix socket write-half-close depend on closing only the sending half; ByteStreamTransport exposes whole-stream close, not half-close. This CLI/socket lifecycle scenario is not an SDK operation (docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/put.rs::a_put_piped_into_connect_answers_after_its_caller_is_done_sending': (
            'e14104f97d35ee0b53963e21e1c3aee28ebf0de8df7f80c793a581facd469b18',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/put.rs:178-201: local and routed put replies and file contents after hc connect stdin EOF depend on CLI write-half-close while stdout remains open. ByteStreamTransport does not expose write-half-close, so this is not an SDK operation (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/windows_resume.rs::powershell_resume_quotes_both_paths_as_literals': (
            '4c15b4838aea8d5512b261d08e4e972096f28c07721efde44c810fc10311f48a',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/windows_resume.rs: checks the `pwsh.exe -NoExit -Command` argv prefix and the exact `argv[3]` value after stripping `PROMPT_HOOK`. PowerShell `&` runs the executable at the helper path, passing private `__resume` and the state-file path as arguments; the straight apostrophe in `C:\\O\'Name\\hc.exe` and curly apostrophes in `C:\\‘folder’\\$x.json` are doubled in the PowerShell single-quoted literals, while `$x` remains literal. These assertions cover Core-owned Windows kept-terminal recovery command construction, not SDK RPC, frame, or transport behavior. Public terminal recovery and raw output handling remain separate SDK test targets (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/src/restart.rs::inherited_keys_that_cannot_be_unset_are_skipped': (
            '62798ce3b964189272e11294682ae8aaf17013395a58123331d80a9eb54ad1ff',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/restart.rs: `valid_key` rejects the empty key, `=C:`, `=::`, `BAD=KEY`, and `BAD\\0KEY`, and accepts `PATH`. This test calls the Core private environment-restoration filter; it does not exercise the separate public replacement-environment RPC behavior (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/tests/nofile.rs::low_nofile_startup_can_hold_one_hundred_terminals': (
            'b083b23277b9b1169e41f7456dea02a449de1c54492746be3ee34ef765ef0176',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/nofile.rs: starts Core with `RLIMIT_NOFILE` soft limit 256; parses successful `server status` JSON and a numeric Core PID; launches 100 background terminals; and requires successful `hc exec` output to parse as an unsigned soft limit of at least 1024. Diagnostic status calls also require a numeric holder PID; `/proc` descriptor counts are logged, not asserted. This test covers Core startup resource sizing and child limits, not SDK behavior under issue #3 (docs/spec/scope.md and docs/spec/security.md).',
        ),
        'crates/herdr-core/tests/resume.rs::a_shared_state_directory_disables_resume_without_changing_its_mode': (
            '6ac07ba725e430d74512296f2743c945f6818b29bc823e205bf94df7df522a4b',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/resume.rs: checks Core disables private OSC 7577 resume records when its state directory is shared, leaves the directory permissions unchanged, removes the resume field, omits the private token from a child environment, and logs one warning. These assertions establish Core security and state-directory policy, not an SDK RPC or stream guarantee; public terminal.run `keep` behavior under ordinary loss remains a separate SDK black-box target (OpenRPC schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).',
        ),
        'crates/herdr-core/tests/resume.rs::a_pane_discards_its_resume_record_when_state_becomes_shared': (
            '6ac07ba725e430d74512296f2743c945f6818b29bc823e205bf94df7df522a4b',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/resume.rs: changes the private state-directory mode while a kept pane is active, verifies its resume record is cleared, restores permissions, kills the holder, and observes a shell without the saved program or a replacement Core PID. The decision to discard OSC 7577 state after a permissions change is Core security policy; the private record and holder PID are not SDK contract. Public `terminal.run` keep/recovery behavior remains a distinct SDK target (OpenRPC schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).',
        ),
        'crates/herdr-core/tests/resume.rs::a_surviving_owner_is_not_started_a_second_time': (
            '6ac07ba725e430d74512296f2743c945f6818b29bc823e205bf94df7df522a4b',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/resume.rs: deliberately leaves the original process owner alive across holder loss and checks it exits after release, no resumed process proof appears, and the attached terminal has a shell. Whether Core detects and avoids duplicating a still-live owner is a private process-ownership invariant; the terminal stream result does not make owner detection an SDK responsibility (OpenRPC schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).',
        ),
        'crates/herdr-core/tests/resume.rs::a_first_process_resume_survives_shutdown_signals_only': (
            '6ac07ba725e430d74512296f2743c945f6818b29bc823e205bf94df7df522a4b',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/resume.rs: sends SIGKILL, SIGTERM, and SIGHUP to the kept terminal process; after each it waits for a replacement, then checks a usable shell for SIGKILL or fixture-reported recovery for SIGTERM/SIGHUP. Class B for SDK black-box checks of the public kept terminal state, cwd, and usable reattachment after loss, as promised by `terminal.run.keep`; the Rust test polls and attaches, but does not assert event ordering. Do not make the Core-specific signal-to-recovery choice an SDK guarantee. Exclude the signal-mask probe, PIDs, OSC 7577 token, and helper argv (schema/README.md and schema/hc.openrpc.json, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b and bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).' ,
        ),
        'crates/herdr-core/tests/resume.rs::shell_profiles_supply_path_and_the_helper_restores_cwd_and_exact_arguments': (
            '6ac07ba725e430d74512296f2743c945f6818b29bc823e205bf94df7df522a4b',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/resume.rs: across available shells, holder loss is followed by a recoverable terminal that accepts input and reports its public cwd. Class B for SDK black-box verification of the kept terminal state, cwd, reattachment, and I/O after recovery, as described by `terminal.run.keep` and S05; this Rust test polls and attaches rather than asserting the loss/restarted event sequence. Exclude shell-profile PATH lookup, physical-cwd bytes, OSC 7577 token, and exact helper argv as Core recovery mechanics (schema/README.md and schema/hc.openrpc.json, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b and bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).' ,
        ),
        'crates/herdr-core/tests/resume.rs::restart_preserves_the_program_and_stop_restores_a_first_process': (
            '6ac07ba725e430d74512296f2743c945f6818b29bc823e205bf94df7df522a4b',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/resume.rs: calls JSON-RPC `server.restart`, observes the kept terminal still live, then calls server.stop/server.start and verifies recovery, cwd, input, output, and ordinary-exit finality. Class B for SDK black-box coverage of `server.restart` success and kept-terminal continuity, including `terminal.get.cwd`; the unchanged PID is test evidence of continuity, not a numeric PID promise. The saved OSC token and `hc exec` output check Core token retention/isolation, not a private environment snapshot contract. The Rust test does not assert event ordering; SDK checks should verify public state/events and usable reattachment without requiring the exact Core recovery mechanism (OpenRPC schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; wire schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b; issue #3).' ,
        ),
        'crates/herdr-core/tests/resume.rs::explicit_clear_and_unseen_clear_on_adoption_remove_the_resume_command': (
            '6ac07ba725e430d74512296f2743c945f6818b29bc823e205bf94df7df522a4b',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/resume.rs: sends explicit and delayed OSC 7577 clear reports, kills/restarts the holder, and confirms Core starts a shell without replaying the cleared private resume command. The OSC report parser, persistence across a Core outage, and resume-command deletion are Core implementation invariants, not public SDK RPC behavior; they do not establish a separate promise about client framing or terminal decoding (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).',
        ),
        'crates/herdr-core/tests/resume.rs::owner_exit_grace_and_rapid_resume_loss': (
            '6ac07ba725e430d74512296f2743c945f6818b29bc823e205bf94df7df522a4b',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/resume.rs: after a foreground child exits, the test causes holder loss, waits for the fixture-reported OSC process to rearm, then causes another holder loss and verifies an attachable shell with no stale proof. Class B for black-box checks that the kept terminal remains usable after loss and reattachment, including its public cwd and I/O; `verify_resume` checks `terminal.get.cwd`. This test polls and attaches rather than asserting event order. Do not require the SDK to reproduce Core owner-grace, OSC rearm, or signal choices. The OSC-reported foreground command is distinct from the original `terminal.run` argv, which S05 says is not rerun; do not require the SDK to reproduce that Core recovery mechanism. The proof file and recovery scheduling are fixture/Core internals, not SDK contracts (schema/README.md and schema/hc.openrpc.json, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b and bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).' ,
        ),
        'crates/herdr-core/tests/resume.rs::long_gone_owner_missing_cwd_missing_executable_and_kill': (
            '6ac07ba725e430d74512296f2743c945f6818b29bc823e205bf94df7df522a4b',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/resume.rs: the long-gone owner, missing-cwd, and missing-executable cases recover to an attachable shell without stale fixture proof; the separate kill case asserts public reason `killed` and then reads the private registry to check `resume` is null. Class B for public terminal.kill result decoding and kept-terminal usability after recovery; test state/events and reattachment rather than local process or registry internals. The Rust fixture polls and attaches, not event ordering. Exclude owner-grace expiry, missing-path probes, and private resume-record cleanup (OpenRPC schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b; issue #3).' ,
        ),
        'crates/herdr-core/src/resume.rs::replay_preserves_the_last_word_and_related_owners_prefer_an_ancestor': (
            '9a981daccf64723010674aa7b973731f27dee6cdfbaade77bde7aa3fc7b54608',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/resume.rs: accepts set/clear reports, ignores rejected reports and repeated or older offsets/timestamps, and accepts newer reports in the same second. When a child names a recorded parent in its ancestor chain, selection keeps the parent record and suppresses that child; the newest unrelated record wins. Reusing a PID with a different process identity does not make that process the recorded ancestor. These assertions cover Core-private OSC 7577 replay and process ownership, not SDK RPC, event, or frame behavior. Class C-reviewed; public recovery under `terminal.run.keep` remains a separate SDK black-box target (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/src/resume.rs::owner_exit_gets_grace_and_rapid_loss_clears_rearmed_records': (
            '9a981daccf64723010674aa7b973731f27dee6cdfbaade77bde7aa3fc7b54608',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/resume.rs: retains an exited owner before the 2-second grace expires and removes it at the boundary. After rearm, holder loss at 9,999 ms clears records, while loss at 10,000 ms does not. These checks assert Core recovery scheduling and private OSC 7577 state, not SDK timing behavior. Class C-reviewed; verify public kept-terminal recovery through the SDK without reproducing these timers (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/src/resume.rs::terminal_projection_never_serializes_resume_data': (
            '9a981daccf64723010674aa7b973731f27dee6cdfbaade77bde7aa3fc7b54608',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/resume.rs: stored registry JSON retains the resume token and command, Debug output hides the token, and the Core `Public` projection omits the resume field, token, and command. This checks Core storage and RPC projection, not client serialization. The SDK models the public Terminal shape; Core owns filtering private resume state. Class C-reviewed (docs/spec/scope.md; pinned OpenRPC `Terminal` schema SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).',
        ),
        'crates/herdr-core/src/resume/protocol.rs::authenticates_the_published_reports': (
            '801b8d1018d33ae3335613c29a325ccd55268b90b46c21a8b0c5eb95e4187192',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/resume/protocol.rs: the assertions authenticate fixed OSC 7577 report examples, check clear/set actions, accept timestamps at the 60-second boundary, reject timestamps 61 seconds away and a wrong token, and parse one Unix cwd example, for which the test expects `action: None` on Windows and does not assert the decoded cwd value. This tests Core-private report authentication, field parsing, and timestamp policy for the OSC 7577 resume-report protocol. The SDK transports terminal output as raw bytes and does not implement or authenticate Core\'s private resume-report protocol; public `terminal.run.keep` recovery remains a separate SDK black-box target (schema/hc.openrpc.json `terminal.run` SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b; issue #3).',
        ),
        'crates/herdr-core/src/resume/protocol.rs::frames_at_every_split_and_restarts_after_an_unterminated_string': (
            '801b8d1018d33ae3335613c29a325ccd55268b90b46c21a8b0c5eb95e4187192',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/resume/protocol.rs: the assertions split both OSC 7577 terminators at every byte boundary, recover after an interrupted OSC, ignore a cancelled report, accept the exact parser limit, and reject one byte over it. These exercise Core\'s private OSC 7577 stream parser, including its 8192-byte bound. SDK preserves the raw terminal stream and does not parse or authenticate this Core-private recovery telemetry; raw-byte transport coverage is a separate SDK requirement and does not make this parser implementation a client contract (docs/spec/protocol.md raw terminal output section; schema/hc.openrpc.json `terminal.run` SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).',
        ),
        'crates/herdr-core/src/resume/protocol.rs::authenticated_malformed_reports_reject_but_untrusted_ones_are_ignored': (
            '801b8d1018d33ae3335613c29a325ccd55268b90b46c21a8b0c5eb95e4187192',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/resume/protocol.rs: the looped malformed fields (duplicate/conflicting keys, unsupported or empty `need`, invalid/noncanonical base64, invalid UTF-8/control data, non-command argv, and relative cwd) each produce an authenticated report with `action: None`; conflicting PID fields and an overflowed timestamp make authentication return `None`. The accepted case asserts unpadded base64, an empty trailing argument, and an ignored unknown field; the argument-count assertions accept exactly 64 and return `action: None` at 65. The tested `Action` is Core-private OSC 7577 recovery state, not an SDK RPC or wire type. The SDK must preserve terminal bytes but does not parse or authenticate these private reports; public kept-terminal recovery and RPC decoding remain separate SDK black-box targets (schema/hc.openrpc.json `terminal.run` SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/protocol.md; issue #3).',
        ),
        'crates/herdr-core/src/templates.rs::crlf_frontmatter_and_body_match_lf': (
            '0ba2e3c9aa33b8fbfab6682f66d2193b316def8c0854a0e230844f6f11e10269',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/templates.rs: LF input yields body `First line.\\nSecond line.`; CRLF input and a mixed-ending input produce the same parsed Template. This exercises Core private template frontmatter parsing and line-ending normalization, not a Kotlin encoder, decoder, transport, or independently callable SDK operation. Core exposes `templates.list` and accepts templates through `terminal.run`, but SDK callers consume those RPCs and do not parse Core configuration files (docs/spec/scope.md; schema/hc.openrpc.json methods `templates.list` and `terminal.run`, SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8). Public RPC arguments and results remain in scope for separate SDK tests.',
        ),
        'crates/herdr-core/src/templates.rs::frontmatter_and_body_parse_like_the_spec_example': (
            '0ba2e3c9aa33b8fbfab6682f66d2193b316def8c0854a0e230844f6f11e10269',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/templates.rs: the spec-shaped file parses its command and description, combines the instruction body with the task using a blank line, defaults readiness to report mode, rejects missing frontmatter, and rejects an absent command. These assertions target Core private template parsing and message composition; `terminal.run` and `templates.list` expose the results of Core behavior but do not make parsing Core configuration files an SDK responsibility (docs/spec/scope.md; schema/hc.openrpc.json methods `templates.list` and `terminal.run`, SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8). Public RPC serialization and result decoding remain separate SDK test targets.',
        ),
        'crates/herdr-core/src/platform/session.rs::only_a_new_gui_login_repairs_an_old_gui_core': (
            '5c2a9b92be4e02f9ce6c87a3e21ba397cc41d9c42ee7debd1bfea01d0cf64ab8',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/session.rs: a different session repairs only when both the new and old identities are GUI sessions for the same user; it does not repair for no old session, the same session ID, an old non-GUI/unknown session, a new non-GUI/unknown session, or a different user. macos_session.rs::connect/repair consumes this predicate to refresh the Core after a new macOS login (macos_session.rs SHA-256 e2d658c8c9cd29664449177c3e6783d01648031c517f96e2113c0c4a4fea2355). This is macOS login-domain/Core process recovery, not an SDK connection or RPC responsibility (docs/spec/scope.md; schema LoginSession SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8). Class C-reviewed for the platform lifecycle predicate; public Core restart and connection behavior remains separate integration scope.',
        ),
        'crates/herdr-core/src/platform/session.rs::a_holder_needs_the_build_session_and_no_prior_drain': (
            '5c2a9b92be4e02f9ce6c87a3e21ba397cc41d9c42ee7debd1bfea01d0cf64ab8',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/session.rs: holder_current is true for matching builds with no drain and equal known login-session id/user; it is false for a different build, a draining holder, or a known session mismatch (including a non-GUI holder session). The assertions also explicitly treat an absent (`None`) core or holder login-session identity as compatible, so `current` remains true when either identity is missing and build/drain checks pass. runtime.rs uses this value for each HolderInfo.current and api.rs returns it in server.status (runtime.rs SHA-256 cc403f03f099c00e0c281faff1628705ad28490967d2b5cbbfec32bb4de13756; OpenRPC StatusResult/HolderInfo SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8). Class B for black-box SDK assertions on server.status holder selection and current flags; the SDK transports the server result and does not implement Core build or login-session matching.',
        ),
        'crates/herdr-core/src/client.rs::the_package_manager_is_read_from_the_path': (
            '2d7c12982274ab8bbff342c3ce0610a1c54eba6e711d3677a92ba1706b0328eb',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/client.rs: maps paths containing /Cellar/, /nix/store/, and /mise/installs/ to homebrew, nix, and mise, while a replaceable local binary path yields no package manager. Core exposes installed_by in the public server status result and the OpenRPC StatusResult schema describes its package-manager values and null for a replaceable install (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8). Class B for black-box status-result coverage of installed_by; test the public result rather than Core path helper internals.',
        ),
        'crates/herdr-core/src/client.rs::the_build_is_named_by_the_linkers_build_id': (
            '2d7c12982274ab8bbff342c3ce0610a1c54eba6e711d3677a92ba1706b0328eb',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/client.rs: reads /proc/self/exe, requires a GNU linker build-id, checks the parsed identifier against the ELF note byte length and first byte, and rejects a shell-script byte string. This tests Linux ELF note parsing and Core build identity; build_id is sent only on the private Core-holder protocol (holder_proto.rs) to decide which holder accepts new terminals. OpenRPC exposes the resulting current-holder boolean, not ELF identifiers or parsing, and SDK clients do not parse Core executables (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8). Class C-reviewed for the OS-specific Core process/holder implementation; public holder lifecycle behavior remains covered separately through SDK-facing black-box tests.',
        ),
        'crates/herdr-core/src/runtime/persistence.rs::a_slow_write_keeps_only_the_newest_pending_snapshot_and_drop_flushes_it': (
            'cefd3c2e28e817d80d22e398d70fa78fa757681a5d83fff7294c2609a1cf04f9',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/runtime/persistence.rs: blocks the first private registry write, queues snapshots [2] and [3], and asserts Drop waits for the active write, writes only the newest pending bytes [3], waits for that write, then exits with no further write. This verifies RegistryWriter queue coalescing and destructor draining, not a public RPC, frame, event, or SDK-owned persistence contract; the helper is private to Core runtime registry storage (runtime.rs SHA-256 cc403f03f099c00e0c281faff1628705ad28490967d2b5cbbfec32bb4de13756; schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8). Class C-reviewed for server-internal disk persistence; SDK coverage should target public protocol behavior, not the Core writer queue.',
        ),
        'crates/herdr-core/src/runtime/persistence.rs::flush_waits_for_the_atomic_replacement': (
            'cefd3c2e28e817d80d22e398d70fa78fa757681a5d83fff7294c2609a1cf04f9',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/runtime/persistence.rs: submits registry bytes `first` then `last`, awaits the private writer flush, and asserts the file contains exactly `last` and its temporary sibling is absent. This is Core filesystem persistence; the assertions check flush completion and final on-disk state, not atomic visibility to a concurrent reader. It does not exercise an SDK call or public protocol result, and OpenRPC exposes no registry file or temporary-file contract (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8). Class C-reviewed as Core storage implementation, not SDK scope.',
        ),
        'crates/herdr-core/src/runtime/persistence.rs::a_flush_does_not_wait_for_later_snapshots': (
            'cefd3c2e28e817d80d22e398d70fa78fa757681a5d83fff7294c2609a1cf04f9',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/runtime/persistence.rs: starts a blocked write for snapshot [1], begins flush for that submitted version, confirms it remains pending, then submits [2] and verifies flush completes after [1] finishes even while [2] is still blocked. The assertions specify a private RegistryWriter version-watermark rule, not a public RPC, event, or stream guarantee; runtime.rs calls the helper for Core-owned registry shutdown persistence (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8). Class C-reviewed for internal disk-write scheduling; do not port its private flush timing into the SDK.',
        ),
        'crates/herdr-core/src/runtime/persistence.rs::a_failed_flush_reports_the_error_and_retries_the_newest_snapshot': (
            'cefd3c2e28e817d80d22e398d70fa78fa757681a5d83fff7294c2609a1cf04f9',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/runtime/persistence.rs: blocks snapshot [1], starts its flush, queues [2] then [3], returns a disk error for [1] and asserts that flush reports `disk failed`; the worker then writes [3], and a later flush succeeds. This tests RegistryWriter error propagation, pending-snapshot replacement, and retry internals. It does not exercise the public server.restart RPC or a client-visible JSON-RPC error, and OpenRPC does not expose Core registry disk failures (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8). Class C-reviewed for Core persistence implementation, outside the SDK contract.',
        ),
        'crates/herdr-core/src/runtime/tests.rs::adopting_a_holder_announces_a_status_its_tail_changed': (
            '924330281ed8fd4e91edcd634cbc21fb145ff6e08808d5cfdf923710fcbf3f31',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/runtime/tests.rs: replays a crashed holder tail containing working then idle status reports and asserts exactly one public status event for the final idle state, with a uint status_ms timestamp. S05 defines status as a subscribed event containing current status facts and timestamp (schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); class B for SDK event-stream coverage of the final state and timestamp, not crash-tail replay internals.',
        ),
        'crates/herdr-core/src/runtime/tests.rs::adopting_a_holder_whose_tail_repeats_the_status_announces_nothing': (
            '924330281ed8fd4e91edcd634cbc21fb145ff6e08808d5cfdf923710fcbf3f31',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/runtime/tests.rs: starts with a previously reported working status, adopts a holder tail reporting the same working state, and asserts that subscribers receive no duplicate status event. This is observable event-stream behavior under S05 status notifications and subscription snapshots (schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); class B for verifying duplicate suppression via the SDK, without porting the Core adoption mechanism.',
        ),
        'crates/herdr-core/src/runtime/tests.rs::expiring_an_ended_terminals_image_wait_does_not_recreate_its_gate': (
            '924330281ed8fd4e91edcd634cbc21fb145ff6e08808d5cfdf923710fcbf3f31',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/runtime/tests.rs: expires a deadline for an ended terminal, asserts the Core-private image deadline is removed, and verifies that no Core gate is recreated. These are internal timer and gate lifecycle invariants; the test does not assert a public RPC result, frame, or event. Class C-reviewed as Core runtime bookkeeping (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/src/runtime/tests.rs::image_streams_share_one_timer_task_and_keep_the_latest_deadline': (
            '924330281ed8fd4e91edcd634cbc21fb145ff6e08808d5cfdf923710fcbf3f31',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/runtime/tests.rs: verifies image-query replies and DA1 bytes reach the attached terminal stream in order. Expiry of an earlier answered wait does not release the DA1 for a newer unanswered wait early; the newer deadline releases it. Further assertions keep queued answers ahead of expiry or later DA1 replies, cover partial image answers across input chunks, and verify detach does not flush held input. Class B for SDK black-box verification that terminal stream bytes and ordering are preserved, not for implementing image-query emulation. The single timer-task count and `image_deadlines` map are private Core scheduling state and are excluded (schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b; docs/spec/protocol.md; issue #3).',
        ),
        'crates/herdr-core/src/runtime/tests.rs::keys_pressed_during_a_paste_follow_its_submit': (
            '924330281ed8fd4e91edcd634cbc21fb145ff6e08808d5cfdf923710fcbf3f31',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/runtime/tests.rs: while terminal.send is paused before submit, viewer input is held; after the paste submit byte, the fake holder observes the viewer key. Class B for SDK black-box verification of caller input ordering on the terminal stream. The internal PASTE_GAP scheduling and send future polling are not SDK timing guarantees (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/protocol.md; issue #3).',
        ),
        'crates/herdr-core/src/runtime/tests.rs::server_exit_flushes_even_when_background_tasks_still_own_core': (
            '924330281ed8fd4e91edcd634cbc21fb145ff6e08808d5cfdf923710fcbf3f31',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/runtime/tests.rs: keeps an extra Core clone alive in the test, queues a registry snapshot, and asserts `server::finish` waits for the write before returning. This tests Core-owned server shutdown and registry persistence, not an SDK RPC, transport, or client lifecycle contract; SDK clients do not own Core references or its on-disk registry (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/src/runtime/tests.rs::server_stop_succeeds_even_when_the_registry_flush_times_out': (
            '924330281ed8fd4e91edcd634cbc21fb145ff6e08808d5cfdf923710fcbf3f31',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/runtime/tests.rs: calls public `server.stop` while a registry write is blocked, then asserts the RPC result has `stopped: true`. Class B for SDK black-box coverage of the stop result despite a blocked Core-owned registry flush. The injected writer and its ten-second timeout are Core persistence implementation details, not SDK timing requirements (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).',
        ),
        'crates/herdr-core/src/runtime/tests.rs::a_wait_leaves_nothing_registered_however_it_ends': (
            '924330281ed8fd4e91edcd634cbc21fb145ff6e08808d5cfdf923710fcbf3f31',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/runtime/tests.rs: `terminal.wait` returns reason `exit` for an ended terminal and `timeout` for a quiet terminal. Class B for SDK black-box coverage of these caller-visible WaitResult reasons. The final subscription and output-watcher counts inspect Core cleanup internals and are excluded from SDK behavior (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).',
        ),
        'crates/herdr-core/src/runtime/tests.rs::label_and_kill_reply_with_the_record_observed_before_flushing': (
            '924330281ed8fd4e91edcd634cbc21fb145ff6e08808d5cfdf923710fcbf3f31',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/runtime/tests.rs: calls `terminal.kill` and `terminal.label`, advances the stored turn while each request is waiting, and checks each RPC result retains the previously observed `turn: 0`. Class B for SDK decoding of the public Terminal result fields returned by both methods. The barrier, snapshot flush, and exact persistence race are Core implementation details; this does not make their scheduling an SDK guarantee (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).',
        ),
        'crates/herdr-core/src/runtime/tests.rs::a_blocked_registry_write_does_not_hold_the_core_lock': (
            '924330281ed8fd4e91edcd634cbc21fb145ff6e08808d5cfdf923710fcbf3f31',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/runtime/tests.rs: blocks Core registry persistence on a FIFO, then asserts the save call returns and Core state can be locked before unblocking disk I/O. This is a private Core lock and writer-thread responsiveness invariant with no SDK RPC or wire assertion. Class C-reviewed as server persistence concurrency, not SDK responsibility (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/src/runtime/tests.rs::a_prepared_restart_survives_sigterm_and_rejects_stop': (
            '924330281ed8fd4e91edcd634cbc21fb145ff6e08808d5cfdf923710fcbf3f31',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/runtime/tests.rs: calls public `server.restart` and observes RPC success; after Core handoff cleanup, `server.stop` also succeeds. The intermediate `unavailable` kind is a Core `api::dispatch` assertion, not an OpenRPC error or a JSON-RPC error-envelope result, so it is excluded from SDK requirements. This test does not establish a generic JSON-RPC error-decoding contract. Class B only for SDK black-box coverage that `server.restart` and the post-cleanup `server.stop` succeed. The restart note file, stopping flag, SIGTERM hook, and prepare ordering are Core handoff internals (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).',
        ),
        'crates/herdr-core/src/runtime/tests.rs::host_shutdown_is_lost_without_overriding_explicit_actions': (
            '924330281ed8fd4e91edcd634cbc21fb145ff6e08808d5cfdf923710fcbf3f31',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/runtime/tests.rs: the helper returns the public Terminal.reason strings `exited`, `host_shutdown`, `server_stop`, and `killed` for the listed input combinations. Class B only for SDK black-box decoding of these documented reason values. The schema and wire specification do not define precedence when host shutdown, stop, and kill overlap, so the SDK need not reproduce this private helper policy (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8, Terminal.reason; issue #3).',
        ),
        'crates/herdr-core/src/runtime/tests.rs::a_new_holder_of_another_build_reports_both_identities': (
            '924330281ed8fd4e91edcd634cbc21fb145ff6e08808d5cfdf923710fcbf3f31',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/runtime/tests.rs: a fake holder handshake presents a different build ID; Core rejects takeover, reports both build IDs in its internal error, and registers no holder. These assertions cover the private Core-to-holder handshake, not SDK RPC or client-to-Core wire behavior (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/src/runtime/tests.rs::waiting_for_holder_start_does_not_block_the_core_executor': (
            '924330281ed8fd4e91edcd634cbc21fb145ff6e08808d5cfdf923710fcbf3f31',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/runtime/tests.rs: a thread holds Core\'s private holder-start mutex while a Tokio task runs `ensure_holder`. After a 20 ms async sleep, the test reads Core\'s `stopping` flag and asserts it remains false; after releasing the thread it asserts `ensure_holder` returns an error. This checks Core executor and lock scheduling, not an SDK operation or protocol outcome; class C-reviewed as Core task management (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/tests/files.rs::files_are_written_read_and_edited_here_and_on_a_machine': (
            'ec52c9da60cc8d2b920a79573b611aafd2cbd271f6f6884489c9ab279937e222',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/files.rs: writes a large payload through stdin and asserts the file.write result path/byte count and created parent directory, reads the same bytes unchanged and reads a requested line range with result boundaries, then applies two exact file.edit replacements and verifies the full resulting file. A later multi-edit request has an ambiguous match and must return edit_failed without changing the file. The test repeats these read/write/edit behaviors locally and through a remote machine. These assertions map to public file.read, file.write, and file.edit RPC outcomes and should be tested through the SDK; exclude CLI argument parsing, stdout/stderr rendering, and exact human-readable error text from the SDK equivalent (OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/tests/files.rs::a_write_swaps_the_file_in_whole_and_keeps_what_it_was': (
            'ec52c9da60cc8d2b920a79573b611aafd2cbd271f6f6884489c9ab279937e222',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/files.rs: file.write follows an existing symlink, keeps the link and target mode, writes through a dangling link to its target, and leaves no temporary file; the pinned OpenRPC explicitly promises whole-file replacement, mode preservation, and symlink following. It also checks invalid UTF-8 as not_text and the public 8 MiB file.write bound as invalid_params. Class B for SDK black-box coverage of these public file RPC effects and errors. The `nope` case checks only CLI exit status 3; it does not assert a `not_found` RPC kind. Do not port the CLI relative --cwd behavior, its numeric exit codes, or Core-specific FIFO and 64 MiB read guards as SDK contracts (OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/src/files.rs::edits_each_match_once_in_the_original_and_never_overlap': (
            '7039f759a5a27e7560c4ebea2a0c97e8b1808457603773e4e88852af80d7d638',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/files.rs: the first success assertion applies two unique, non-overlapping edits. The second checks the expected result for two edits and labels the expectation `matched as it was`, but these strings produce the same result under sequential application, so this test does not independently establish original-text matching. The `aa` in `aaa` assertion checks the overlapping duplicate-match message only. The missing-old, repeated-old, and overlapping-span cases assert `edit_failed`, while an empty old string asserts `invalid_params`. The pinned OpenRPC `file.edit` description promises each old string occurs exactly once in the file as it was, edits do not overlap, and all edits are made or none (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8). Class B for SDK black-box coverage of the public `file.edit` results and error kinds; exact internal error messages and the private `apply` helper are not SDK contracts. Atomic no-partial-write behavior is separately asserted by `tests/files.rs` and is not established by this helper-only test.',
        ),
        'crates/herdr-core/src/files.rs::reads_give_whole_lines_from_an_offset_within_a_byte_cap': (
            '7039f759a5a27e7560c4ebea2a0c97e8b1808457603773e4e88852af80d7d638',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/files.rs: asserts offset 2 with limit 2 returns whole lines and reports first=2, last=3, lines=4; a byte cap stops before a partial next line; JSON-escaped control bytes count toward the cap; a single line larger than the cap returns invalid_params; an empty file reports first=1, last=0, lines=0; and an offset past the available lines returns invalid_params. These are caller-visible `file.read` offset/limit/result and bounded whole-line behavior (pinned schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8, `file.read`); add SDK black-box coverage through the RPC. This test uses small injected byte caps to exercise the same whole-line and JSON-size behavior, not a separate public 9- or 15-byte limit.',
        ),
        'crates/herdr-core/src/wait.rs::what_ends_a_wait': (
            'b393cd26fd8b0107e80ca6de223e2278a692e0d3521038d8f651e478f3021e13',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/wait.rs: `working` ends on done, blocked, idle, error, or a cleared status; a repeated idle status does not end the wait, returning from idle to working does not end it, and a later done status does. These assertions map to the public `terminal.wait` rule that any status other than `working` ends the wait and already-not-working returns at once (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; S05 status events SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b). Class B for SDK black-box terminal.wait coverage of status transitions; do not port the private `ends` helper.',
        ),
        'crates/herdr-core/src/wait.rs::a_character_cut_between_chunks_is_matched_whole': (
            'b393cd26fd8b0107e80ca6de223e2278a692e0d3521038d8f651e478f3021e13',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/wait.rs: splits valid multibyte text containing Latin, Korean, checkmark, and emoji at every byte boundary, then one byte at a time, and requires the decoded text to remain intact; byte sequences that cannot become valid UTF-8 produce replacement text immediately. The public `terminal.wait` output filter matches the requested plain text after terminal escape sequences are stripped (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8); class B for an SDK black-box that delivers split terminal output and checks the observable output-match result, not a port of Core’s private `text_of` or chunk decoder.',
        ),
        'crates/herdr-core/tests/login_environment.rs::a_login_profile_running_hc_captures_only_once': (
            '214bd4bce895bd1b0aedb2617cc56339f30b690662bc73eb9777c56f2aa2f681',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/login_environment.rs: a fake login shell invokes `hc ls` while Core is capturing its environment, then asserts the profile capture marker was written once. This tests Core startup reentrancy and login-hook execution count, not an SDK RPC or connection guarantee (docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/login_environment.rs::failed_login_profile_cleans_up_its_background_child': (
            '214bd4bce895bd1b0aedb2617cc56339f30b690662bc73eb9777c56f2aa2f681',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/login_environment.rs: on Linux, a login profile starts `sleep 60` in the background and exits 17; the `LOGIN_TEST` probe prints empty output. The test polls `/proc/<pid>/stat` and passes if any read error occurs or the child state is `Z`; otherwise it kills the child and fails. This checks Core login-capture fallback and child cleanup, not SDK transport or RPC behavior (docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/login_environment.rs::login_profile_exit_chatter_preserves_exports': (
            '214bd4bce895bd1b0aedb2617cc56339f30b690662bc73eb9777c56f2aa2f681',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/login_environment.rs: the login profile EXIT trap prints `goodbye`, and the `LOGIN_TEST` probe still prints `loaded`. This checks Core-managed login-profile export behavior, not an SDK API or wire promise (docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/login_environment.rs::holder_recaptures_login_environment_after_a_crash': (
            '214bd4bce895bd1b0aedb2617cc56339f30b690662bc73eb9777c56f2aa2f681',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/login_environment.rs: BIRTH_ONLY prints `inherited` before the crash. After replacement it prints `unset`. The replacement also prints LOGIN_TEST=`y`. The readiness predicate accepts any status whose PID differs from the old PID, including a missing PID. These assertions cover Core holder crash recovery and process-environment handoff, not SDK restart guarantees (docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/login_environment.rs::ssh_start_loads_login_exports_once_and_keeps_them_across_restart': (
            '214bd4bce895bd1b0aedb2617cc56339f30b690662bc73eb9777c56f2aa2f681',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/login_environment.rs: the CLI `server.restart` call succeeds without a replacement environment, and the next `LOGIN_TEST` probe prints `login value`. Pinned OpenRPC says omitting the optional environment preserves the Core environment (schema/hc.openrpc.json `server.restart`, SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8). Class B for SDK black-box verification of restart success and environment preservation. The CLI ignores the `StopResult` payload. Exclude profile chatter, login-export capture, and profile-edit non-reload from the SDK contract (docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/login_environment.rs::local_autostart_uses_login_exports_and_keeps_caller_tools_after_the_login_path': (
            '214bd4bce895bd1b0aedb2617cc56339f30b690662bc73eb9777c56f2aa2f681',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/login_environment.rs: PROFILE_CWD canonicalizes to the test HOME, LOGIN_TEST is `profile`, the FOO_LEAK probe prints `unset`, `onlycaller` prints `caller`, the login `collision` prints `login`, and `cwd-only` fails from `elsewhere`. These are Core implicit-start process-environment behaviors, not caller-supplied SDK RPC or transport behavior (docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/login_environment.rs::failing_login_profile_falls_back_and_logs_the_shell_and_reason': (
            '214bd4bce895bd1b0aedb2617cc56339f30b690662bc73eb9777c56f2aa2f681',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/login_environment.rs: after a profile writes private stderr and exits 17, LOGIN_TEST prints empty output rather than `inherited`; `hc exec onlycaller` succeeds and its stdout is exactly b"caller". The log contains `/bin/bash` and `17` and excludes `private-profile-output`. These assertions check Core startup fallback and log contents, not an SDK RPC error or logging contract (docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/login_environment.rs::a_stale_login_capture_marker_does_not_block_a_new_start': (
            '214bd4bce895bd1b0aedb2617cc56339f30b690662bc73eb9777c56f2aa2f681',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/login_environment.rs: the first exec prints `unset` for HC_LOGIN_CAPTURE; `server.stop` then runs, and a later exec prints `loaded`. This checks Core startup-marker handling and login-profile capture, not SDK start or stop RPC semantics (docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/login_environment.rs::systemd_autostart_overlays_login_exports_on_the_user_manager_environment': (
            '214bd4bce895bd1b0aedb2617cc56339f30b690662bc73eb9777c56f2aa2f681',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/login_environment.rs: the test asserts the server PID cgroup contains `/hc-serve-`; `hc exec env` succeeds; its stdout contains the whole lines `HC_MANAGER_ONLY_<test-pid>=manager` and `HC_MANAGER_COLLISION_<test-pid>=login` in either order. It does not contain HC_TEST_CALLER_ONLY=. The variable suffix is the test process PID. These assertions cover Core systemd autostart and environment precedence, not an SDK RPC or transport contract (docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/login_environment.rs::a_login_profile_cannot_block_machine_start_forever': (
            '214bd4bce895bd1b0aedb2617cc56339f30b690662bc73eb9777c56f2aa2f681',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/login_environment.rs: a login profile sleeps for 30 seconds; the full `LOGIN_TEST` probe prints empty output and completes in under 10 seconds. The Core log contains `/bin/bash` and `exceeded 5 s`. This verifies Core login-capture timeout and fallback, not SDK connection timeouts or RPC behavior (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/unix_login.rs::login_environment_ignores_profile_chatter_and_preserves_values': (
            '7b9c0c1bcedf039432b962d6c435ec2b8da1d2dd66bfc7ecc0858a802d5f780f',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/unix_login.rs: ignores bytes before HC_LOGIN_ENV and after HC_LOGIN_END, preserves PATH=/home/me/bin:/bin and a VALUE containing the embedded newline `one\\ntwo=three`, and rejects both missing start and missing end markers. This tests the private parser for Core’s Unix login-shell environment capture, which restores process environment for Core-managed programs; no public SDK RPC or wire contract promises this profile-output parsing (docs/spec/scope.md; pinned OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/src/platform/macos_launchd.rs::startup_command_timeout_reaps_only_its_child': (
            '7a06f88b4413af45b32cd9ad4e140613b681192392d6f84780c568b54fa0be69',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_launchd.rs: wait_startup_command returns TimedOut after its loop observes the deadline; separately, the test asserts elapsed time is less than Duration::from_secs(2), child.try_wait() returns Some, and libc::kill(pid as i32, 0) returns -1. The timeout and child cleanup belong to Core\'s launchd command helper; the SDK does not supervise this Core-owned startup process (docs/spec/scope.md and transports.md).',
        ),
        'crates/herdr-core/src/platform/macos_launchd.rs::job_diagnostics_report_spawn_state_without_environment': (
            '7a06f88b4413af45b32cd9ad4e140613b681192392d6f84780c568b54fa0be69',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_launchd.rs: job_state formats `spawn scheduled`, `runs = 0`, `pid = 42`, and `last exit code = 1` while omitting the nested SECRET environment, and returns the exact `no spawn state reported` message for an empty job state. No public SDK result exposes this Core-only launchd diagnostic formatting (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/macos_launchd.rs::one_shot_job_waits_for_demand_and_starts_once': (
            '7a06f88b4413af45b32cd9ad4e140613b681192392d6f84780c568b54fa0be69',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_launchd.rs: this test reaches its assertions only if `launchctl print gui/<uid>` succeeds and bootstrap succeeds. A failed GUI-domain `launchctl print` returns early; any `launchctl bootstrap` error prints a skip message and returns. Then job_state reports `runs = 0` before demand, one kickstart yields `runs = 1` with `pid =` absent, a later check still reports one run, and `job.request("print", deadline).is_err()` after removal. This is Core daemon registration and one-shot lifecycle, outside client connection behavior (docs/spec/scope.md and transports.md).',
        ),
        'crates/herdr-core/src/platform/macos_launchd.rs::job_preserves_the_command_and_never_relaunches': (
            '7a06f88b4413af45b32cd9ad4e140613b681192392d6f84780c568b54fa0be69',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_launchd.rs: plist generation keeps the executable and internal --hc-launchd sentinel but omits serve, LESS_TERMCAP_md, and HOME; it encodes the KeepAlive and AbandonProcessGroup plist keys as false/true, the `Umask` key as 23, and the StandardErrorPath. The SDK does not construct the Core service\'s launchd plist (docs/spec/scope.md and transports.md).',
        ),
        'crates/herdr-core/src/platform/macos_launchd.rs::environment_transfer_preserves_arbitrary_unix_bytes_and_removals': (
            '7a06f88b4413af45b32cd9ad4e140613b681192392d6f84780c568b54fa0be69',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_launchd.rs: private Inherited serialization round-trips resource limits whose count exceeds RLIMIT_NOFILE and a non-UTF-8 LESS_TERMCAP_md value, filters HOME/DETACH/DIRECT/XPC_FLAGS, and supplies XPC_SERVICE_NAME=0. This is Core\'s handoff state between macOS launch processes; the SDK byte-stream transport does not own it (docs/spec/scope.md and transports.md).',
        ),
        'crates/herdr-core/src/platform/macos_launchd.rs::an_implicit_launch_overlays_the_launchd_environment': (
            '7a06f88b4413af45b32cd9ad4e140613b681192392d6f84780c568b54fa0be69',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_launchd.rs: environment_changes preserves MANAGER_ONLY, replaces EDITOR with `login-editor` from the launch environment, and removes HC_SOCKET, SSH_CONNECTION, and REMOVE_ME for an implicit Core launch. This controls programs launched by Core rather than parameters or environment supplied by an SDK caller (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/macos_launchd.rs::only_old_finished_core_jobs_are_removed': (
            '7a06f88b4413af45b32cd9ad4e140613b681192392d6f84780c568b54fa0be69',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_launchd.rs: stale_labels receives `-\\t0\\t{PREFIX}1.{old}`, `42\\t0\\t{PREFIX}2.{old}`, `-\\t0\\t{PREFIX}3.{recent}`, and `-\\t0\\tother.4.{old}`; it returns `vec![label.as_str()]` with only the first label. The selected jobs are Core\'s private launchd registrations, not SDK-managed processes (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/macos_launchd.rs::stale_directories_need_a_dead_starter_and_never_follow_symlinks': (
            '7a06f88b4413af45b32cd9ad4e140613b681192392d6f84780c568b54fa0be69',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_launchd.rs: remove_stale_dirs removes the dead-starter path and preserves the recent path, live-pid path, and symlink plus target. These temporary directories belong to Core\'s launchd recovery path, not SDK file operations (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/macos_launchd.rs::an_older_target_rejects_the_job_instead_of_starting_a_default_core': (
            '7a06f88b4413af45b32cd9ad4e140613b681192392d6f84780c568b54fa0be69',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_launchd.rs: the test reaches its launch assertions only when HC_OLD_BIN is set and `launchctl print gui/<uid>` succeeds. It returns early when HC_OLD_BIN is unset or the GUI-domain `launchctl print` fails; after launch, it skips only if `error.to_string().contains("launchctl bootstrap")`; it does not check `error.kind()` or require PermissionDenied. It then requires TimedOut, `older binary` in the error, SENTINEL in the child log, and no process-prefixed job in `launchctl list`. This checks Core\'s old-binary startup handoff; SDK hello/version negotiation is a separate contract (docs/spec/scope.md and transports.md).',
        ),
        'crates/herdr-core/src/platform/macos_launchd.rs::unrepresentable_paths_require_direct_spawn': (
            '7a06f88b4413af45b32cd9ad4e140613b681192392d6f84780c568b54fa0be69',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_launchd.rs: calls `xml` directly and asserts `xml(value).is_err()` for invalid UTF-8 (`OsStr::from_bytes(b"bad\\xff")`), an embedded carriage return (`OsStr::new("line\\rbreak")`), and ESC (`OsStr::new("\\x1b[0m")`). It expects `&lt;&amp;&gt;&quot;\'\\t\\n` for the representable XML-escaped value. This tests Core launchd plist conversion, not filesystem paths, direct spawning, or the SDK RPC/frame format (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/macos_responsibility.rs::disclaimer_failure_falls_back_to_plain_exec': (
            '719ced71a6f944722a705b75b7a7d51c578368f1a7282052492e5abd781a5e43',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_responsibility.rs: the injected callback checks that its disclaimer enable argument equals 1 and returns EPERM; the test then asserts the ordinary `/nonexistent/hc-disclaim-test` exec fallback reports NotFound. This exercises Core’s macOS responsibility-disclaimer error fallback, not an SDK RPC, transport, or client process-launch contract (docs/spec/scope.md; public OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/src/platform/macos_responsibility.rs::missing_spi_uses_the_previous_exec_path': (
            '719ced71a6f944722a705b75b7a7d51c578368f1a7282052492e5abd781a5e43',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_responsibility.rs: calls the Core helper with no responsibility SPI callback and asserts the prior ordinary exec path is attempted and returns NotFound for the nonexistent executable. The assertion protects Core’s fallback when a macOS private SPI is absent; it is not SDK-visible RPC or wire behavior (docs/spec/scope.md; public OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/src/platform/macos_responsibility.rs::c_arguments_reject_embedded_nuls': (
            '719ced71a6f944722a705b75b7a7d51c578368f1a7282052492e5abd781a5e43',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_responsibility.rs: passes the byte string `bad\\0arg` into Core’s private OsStr-to-CString adapter and asserts it returns InvalidInput because C arguments cannot contain embedded NUL bytes. This is an internal macOS posix_spawn argument-conversion guard, not SDK RPC parameter validation or transport behavior (docs/spec/scope.md; public OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).'
        ),
        'crates/herdr-core/src/platform/macos_session.rs::audit_identity_is_readable_without_privileged_process_inspection': (
            'e2d658c8c9cd29664449177c3e6783d01648031c517f96e2113c0c4a4fea2355',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_session.rs: calls macOS `getaudit_addr` and asserts only that the returned session ID is nonzero. This checks Core’s OS-specific login identity lookup; it does not assert privilege behavior, SDK RPC behavior, or a wire guarantee (docs/spec/scope.md; OpenRPC LoginSession SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/src/platform/macos_session.rs::a_graphic_core_remains_repairable_after_its_login_domain_is_gone': (
            'e2d658c8c9cd29664449177c3e6783d01648031c517f96e2113c0c4a4fea2355',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_session.rs: constructs a synthetic GUI LoginSession with ID `u32::MAX - 1`, asserts `usable(stale.id)` is false, confirms `stale.gui == Some(true)`, then builds a local session from `audit().session` and asserts `local.replaces(Some(stale))` is true. The test does not perform a logout; these assertions test Core’s macOS login-domain eligibility and automatic-repair predicate; the SDK exposes LoginSession data but does not decide which Core process to restart (OpenRPC LoginSession SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/macos_session.rs::the_last_repair_is_observed_after_interrupted_handshakes': (
            'e2d658c8c9cd29664449177c3e6783d01648031c517f96e2113c0c4a4fea2355',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_session.rs: a fake Core listener observes two peers that close during `hello`, then three handshakes reporting stale login session 10 each followed by a `server.restart` request; the fourth reports the local session 20 and is not restarted, and the test writes `app bytes\\n` to the returned stream while the fake server reads and asserts that first line; it does not inspect later stream bytes. This exercises Core’s own macOS login-repair loop over its local control socket, not the Kotlin SDK’s transport or client lifecycle contract. The SDK still needs separate typed `hello` and `server.restart` RPC verification; this client-side repair sequence is not their acceptance test (OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/transports.md).',
        ),
        'crates/herdr-core/src/platform/macos_appkit.rs::a_missing_gui_login_is_not_eligible_for_appkit': (
            'eea5255f1aea49003d1d1bd2694e7e2ad42f4f827a6e3d00f6d948cbc48c5de4',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_appkit.rs: the sole assertion calls gui_session_usable(u32::MAX) and expects false for a nonexistent macOS launchctl login session. This guards Core’s macOS AppKit accessory-app startup eligibility, not a public SDK RPC, stream, or client-side OS integration (docs/spec/scope.md and architecture.md).',
        ),
        'crates/herdr-core/src/locale.rs::a_missing_locale_comes_from_the_system_else_english': (
            '1b9f0dc7d32a45278c4f45b9188830472ab66bea1af60208ace211e29db43fb2',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/locale.rs: a present tr_TR.UTF-8 locale is selected, unavailable en_TR and absent system locale fall back to en_US.UTF-8, empty LANG is treated as missing, and any nonempty LANG, LC_ALL, or LC_CTYPE preserves the user setting. Core applies this fallback to its managed child-process environment on macOS (crates/herdr-core/src/exec.rs::for_programs and api/run.rs); it is host locale and process-environment policy, not an SDK RPC or wire behavior (docs/spec/scope.md; pinned OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/src/keys.rs::names_encode_like_a_real_terminal_in_the_programs_modes': (
            'a8b778e4b203efc00a212b01eec4902c2913f94f96e7d2dc8c5b57cb6eb1d25b',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/keys.rs: under default modes, checks exact bytes for enter, esc, tab, backspace, a, shift+a, 7, ctrl+c, alt+x, up, f1, and space; after DEC application-cursor mode, up/left produce ESC O A/D; after Kitty keyboard negotiation, esc/ctrl+backslash produce ESC[27u and ESC[92;5u; hello, hyper+x, f13, ctrl+, and empty names fail. These assertions correspond to the public terminal.keys RPC: api.rs dispatches the method, and input.rs encodes each name for the program’s current mode and writes those bytes to the child before returning status and turn (api.rs SHA-256 3364ed7c1981ec52b5338a82fa290c848d38b9767be3e2991411712c630556e5; input.rs SHA-256 fa9dc19803608cbfe9d22d9f11fee013ffa9dd4572fe22fd110d395637c8ceeb; OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8). Class B: black-box the RPC by checking bytes received by a raw-mode child and invalid_params for rejected names. The attach-stream contract separately says viewers encode their own DATA; this test is not that contract (schema/README.md, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b). Do not implement Core’s VT screen state in the SDK.',
        ),
        'crates/herdr-core/src/kept.rs::retries_back_off_forever_and_reset_only_after_a_stable_program': (
            '9721986dad25185d7d55b0e845ff0a0b527ffce455f1b4806539705622dfca24',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/kept.rs: checks repeated restart delays of 1.5, 3, 6, 12, 30, and 60 seconds, the computed restart_after_ms for each, no reset after a 9,999 ms program, reset to 1.5 seconds after a program reaches 10 seconds, a following 3-second delay, and that the terminal remains live. The test reaches two consecutive 60-second retries and checks both restart deadlines; the 1.5, 3, 6, 12, 30, then repeated 60-second sequence and 10-second stable reset are documented public kept-terminal behavior (schema/README.md, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b, kept terminal section). Class B: verify retry/restarted behavior through SDK events and terminal state; do not assert Core’s private scheduling fields in SDK tests.',
        ),
        'crates/herdr-core/src/foreground.rs::command_flags_keep_shell_roots_from_clearing_live_status': (
            '9313183d00704a596c91d7570f19cf4473e081c61a05e7e9b013ce26f632632b',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/foreground.rs: checks that each of sh, bash, zsh, fish, nu, dash, ksh, and tcsh is recognized as the root shell with no arguments and with -i, -li, --login, or --no-config, while -c, -cecho, -ic echo, --command, --command=echo, --commands, and --commands=echo are not. Core uses this distinction in watch_foreground to clear status when the root interactive shell returns, but retain status for direct commands and shell command/script wrappers. This behavior is enabled only where foreground_tracks_jobs() is true (`cfg!(unix)`); Core documents Unix PowerShell and Windows as not clearing status on shell return (crates/herdr-core/src/platform/mod.rs SHA-256 4864f9fbcb18f179a6758a9e3d0b470d14768dd3020e7dea7172a9f747fdefb1; crates/herdr-core/src/SKILL.md SHA-256 eb9165f0750b827acfe2a667d5e886ab20cf001a9a4b330fd8c43008b5c81ccf; schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b). Class B covers only Unix caller-visible status outcomes through SDK RPC/events; do not port Core shell-argument parsing or expect this clearing on Windows or Unix PowerShell.',
        ),
        'crates/herdr-core/src/config.rs::detach_keys_are_ctrl_chords_only': (
            '733e100f5ea7b7466b78772a73dbbe5eb0693902d57a0ca166aa417543ebc31a',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/config.rs: asserts the default ctrl+\\ maps to byte 0x1c and Kitty key code 92, ctrl+] maps to byte 0x1d/code 93, ctrl+A is normalized to byte 0x01/code 97, and alt+x, ctrl+, ctrl+ab, ctrl+1, and x fail with error kind config. The key is consumed by crates/herdr-core/src/attach.rs::run and find_detach to implement the Core `hc attach` CLI detach interaction; it does not assert a public SDK RPC or wire contract. The SDK transports caller bytes and does not own this CLI input mapping (docs/spec/scope.md and docs/spec/architecture.md).',
        ),
        'crates/herdr-core/src/cli/tests.rs::human_folders_follow_the_foreground_but_json_keeps_the_launch_folder': (
            '2791e5cb85c10cc84c23bf3900567d3d0e8ff09471349d41cc1d30083211929e',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/cli/tests.rs: uses a string foreground cwd when present and falls back to launch cwd for null foreground cwd or a null foreground record. It checks the picker row and describe output use the selected folder, the short JSON summary retains launch cwd, and the input get record stays unchanged. These are Core CLI presentation rules; SDK clients return typed `terminal.get` data and do not choose human-facing working-directory labels (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/cli/tests.rs::get_keeps_an_unsent_first_message_visible_to_people': (
            '2791e5cb85c10cc84c23bf3900567d3d0e8ff09471349d41cc1d30083211929e',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/cli/tests.rs: checks the human-readable `hc get` description omits a first-message notice when absent and renders `first message NOT sent: output did not settle` when `sent` is false. This is CLI presentation text over a Core record, not an SDK RPC or wire guarantee (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/cli/tests.rs::every_api_method_has_a_command_or_is_api_only': (
            '2791e5cb85c10cc84c23bf3900567d3d0e8ff09471349d41cc1d30083211929e',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/cli/tests.rs: clap validates the Core CLI command tree, each API method must have either a command entry or membership in the `API_ONLY` list, and every declared command path must exist. This is Core CLI command-surface completeness; SDK scope requires typed RPC methods, not CLI commands or `API_ONLY` list membership (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/cli/tests.rs::a_command_line_becomes_the_api_request': (
            '2791e5cb85c10cc84c23bf3900567d3d0e8ff09471349d41cc1d30083211929e',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/cli/tests.rs: besides parsing CLI syntax, asserts the serialized send parameters contain terminal/text/`if`/force/wait/timeout/caller fields and deserialize as SendParams; wait serializes the `output` filter; run emits `argv` as an array and `labels` as an object with values containing `=`. The last repeated `--label` key wins in this CLI adapter and is not an SDK contract. These assertions define concrete RPC parameter shapes that typed SDK serialization should cover against pinned OpenRPC; do not port the CLI flags or command parser (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/src/cli/tests.rs::a_wait_prints_what_happened': (
            '2791e5cb85c10cc84c23bf3900567d3d0e8ff09471349d41cc1d30083211929e',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/cli/tests.rs: formats timeout, exit code, child completion, no working children, incoming message, and interrupted wait cases into human-readable strings. The SDK exposes structured wait results and does not own this CLI prose or formatting (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/cli/tests.rs::older_compares_versions_as_numbers': (
            '2791e5cb85c10cc84c23bf3900567d3d0e8ff09471349d41cc1d30083211929e',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/cli/tests.rs: checks numeric ordering (`0.1.9 < 0.2.0 < 0.10.0`) and, in one conjunction, asserts equal versions, reverse ordering, and `hc dev` are not considered older. Core uses this comparator for update/restart decisions; this is not an SDK RPC, protocol, or version-negotiation contract (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/cli/tests.rs::labels_need_a_key': (
            '2791e5cb85c10cc84c23bf3900567d3d0e8ff09471349d41cc1d30083211929e',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/cli/tests.rs: rejects `nokey` (no `=` separator) and `=v` (empty key), then serializes `gone=` as `params.labels == {"gone":""}`. This assertion checks the parameter map only, not a full RPC request or removal effect. Pinned OpenRPC `terminal.label` documents that an empty string removes a label (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8); retain B for SDK serialization coverage of this public parameter shape, not the CLI parser (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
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
        'crates/herdr-core/src/platform/systemd.rs::linger_marker_is_rechecked_after_admin_changes': (
            'c90384b27da19fd4ad9f03d06c088bdff4141b411eb84dddad9685bd686bc864',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/systemd.rs: checks that linger_enabled reads false before the account marker exists, true after creating it, and false after removing it. This is Core systemd service-retention policy and a local marker lookup, not an SDK RPC, wire, or client-transport behavior (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/systemd.rs::escaped_account_marker_is_rechecked': (
            'c90384b27da19fd4ad9f03d06c088bdff4141b411eb84dddad9685bd686bc864',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/systemd.rs: uses the account name DOMAIN\\\\o\'né, checks linger_enabled is false before its escaped marker exists, true after creating the marker, and false after removing it. The assertions cover Core systemd account-marker path encoding and rereading, not a public SDK or protocol contract (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/systemd.rs::stalled_policy_query_does_not_block_and_is_reaped': (
            'c90384b27da19fd4ad9f03d06c088bdff4141b411eb84dddad9685bd686bc864',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/systemd.rs: starts a fake busctl process that sleeps 30 seconds, requires it to start within the 250 ms setup deadline, runs 100 logout_linger calls within another 250 ms, expects stop_delay_command to return None, and asserts the child PID is gone. This verifies Core systemd policy-query timeout, executor responsiveness, and child reaping, not SDK transport or RPC behavior (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/systemd.rs::missing_linger_warns_only_with_a_known_finite_stop_delay': (
            'c90384b27da19fd4ad9f03d06c088bdff4141b411eb84dddad9685bd686bc864',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/systemd.rs: for finite and zero delays, checks disabled linger returns Some(false) and enabled linger returns Some(true); unknown linger returns None. For overflow, malformed, or missing delays, checks disabled or unknown linger returns None while enabled linger still returns Some(true). These are Core logout-survival warning and systemd policy calculations, not an SDK result or guarantee (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/systemd.rs::linger_does_not_wait_for_loginctl': (
            'c90384b27da19fd4ad9f03d06c088bdff4141b411eb84dddad9685bd686bc864',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/systemd.rs: passes a one-second shell command to enable_linger, joins its worker, and requires enable_linger itself to return in under 500 ms. This is Core startup delegation for loginctl and does not exercise a public SDK operation or connection (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/systemd.rs::missing_loginctl_is_best_effort': (
            'c90384b27da19fd4ad9f03d06c088bdff4141b411eb84dddad9685bd686bc864',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/systemd.rs: invokes enable_linger with a nonexistent executable and requires that worker creation and join succeed. This is best-effort Core loginctl/service setup, not a public SDK error or transport contract (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/systemd.rs::a_service_keeps_the_callers_paths_but_not_its_ssh_login': (
            'c90384b27da19fd4ad9f03d06c088bdff4141b411eb84dddad9685bd686bc864',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/systemd.rs: service_env keeps HC_SESSION and PATH while filtering SSH_CONNECTION, SSH_AUTH_SOCK, INVOCATION_ID, RUNTIME_DIRECTORY, and BASH_FUNC_f%%; a desktop environment retains DISPLAY. These assertions specify Core systemd service-environment construction, not caller-supplied terminal.run environment or SDK transport behavior (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/systemd.rs::a_service_command_line_holds_no_values_and_no_expansions': (
            'c90384b27da19fd4ad9f03d06c088bdff4141b411eb84dddad9685bd686bc864',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/systemd.rs: unit_args omits secret-canary, includes EnvironmentFile=/run/user/1/hc-hold-1/environment, RuntimeDirectory=hc-hold-1, RuntimeDirectoryMode=0700, RuntimeDirectoryPreserve=restart, UnsetEnvironment=HC_SCOPE, OOMPolicy=continue, WorkingDirectory=/, --service-type=exec, and StandardError=append:/s/x.log, and excludes ManagedOOM; literal changes `/run/${USER}.sock` to `/run/$${USER}.sock` so systemd does not expand `$USER`. These are Core unit-file security and compatibility settings, not SDK parameters or guarantees (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/systemd.rs::el8_services_keep_the_callers_directory_without_newer_options': (
            'c90384b27da19fd4ad9f03d06c088bdff4141b411eb84dddad9685bd686bc864',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/systemd.rs: for systemd 239, preserves a cwd containing spaces and percent text, omits OOMPolicy and newer working-directory options, selects simple service type and journal stderr, and excludes exec/append-stderr settings. This is Core compatibility across systemd versions, outside the SDK RPC and wire contract (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/systemd.rs::restart_unsets_each_environment_name_only_once': (
            'c90384b27da19fd4ad9f03d06c088bdff4141b411eb84dddad9685bd686bc864',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/systemd.rs: for systemd versions 239 and 252, duplicate SSH_CONNECTION and HC_SCOPE inputs produce one UnsetEnvironment=HC_SCOPE SSH_CONNECTION argument. This checks Core unit-argument deduplication during restart setup, not SDK request serialization (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/systemd.rs::newer_systemd_keeps_direct_exec_and_append_logging': (
            'c90384b27da19fd4ad9f03d06c088bdff4141b411eb84dddad9685bd686bc864',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/systemd.rs: for versions 240, 243, and 259, expects direct exec and append logging, enables OOMPolicy only from 243, and preserves the executable plus argv in service_command_args. These are Core-owned version-dependent systemd launch settings, not an SDK or RPC contract (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/systemd.rs::older_systemd_appends_logs_without_changing_the_main_pid': (
            'c90384b27da19fd4ad9f03d06c088bdff4141b411eb84dddad9685bd686bc864',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/systemd.rs: launches the legacy stderr-forwarding command, requires success and empty captured stderr, and checks the log keeps its prior line followed by the main child PID and a literal argument containing shell metacharacters. This validates Core systemd log appending and command escaping, not SDK byte-stream or RPC behavior (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/systemd.rs::shutdown_stops_every_core_before_its_holders_even_after_a_restart': (
            'c90384b27da19fd4ad9f03d06c088bdff4141b411eb84dddad9685bd686bc864',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/systemd.rs: serve units share the same After shutdown guard across restart, hold units receive the matching Before dependency, and another session gets a distinct guard. The test checks generated unit ordering dependencies, not units actually stopping. This tests Core service shutdown ordering and unit naming, not client-visible server.restart behavior (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/systemd.rs::environment_file_quotes_values_without_shell_expansion': (
            'c90384b27da19fd4ad9f03d06c088bdff4141b411eb84dddad9685bd686bc864',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/systemd.rs: environment_file serializes an empty value and a value containing whitespace, newlines, quotes, backslashes, dollar signs, backticks, and carriage returns into systemd environment-file syntax. This is Core service environment-file escaping, not SDK serialization or JSON-RPC behavior (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/systemd.rs::environment_file_and_directory_are_private': (
            'c90384b27da19fd4ad9f03d06c088bdff4141b411eb84dddad9685bd686bc864',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/systemd.rs: write_environment creates a directory with mode 0700 and a file with mode 0600, writes the secret-canary value, rejects reuse of the same directory name, and leaves the original file unchanged. This covers private Core launcher files and filesystem permissions, not SDK file RPC or transport behavior (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/systemd.rs::manager_environment_decodes_busctl_strings_without_evaluating_values': (
            'c90384b27da19fd4ad9f03d06c088bdff4141b411eb84dddad9685bd686bc864',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/systemd.rs: parses busctl arrays with empty values, spaces, escaped quote/backslash/dollar/backtick, newline/carriage-return/tab, UTF-8 octal bytes, control escapes, and raw UTF-8, and recognizes an empty array. This tests Core D-Bus manager-environment parsing for process startup, not the SDK JSON-RPC or stream parser (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/systemd.rs::manager_environment_rejects_malformed_or_partial_replies': (
            'c90384b27da19fd4ad9f03d06c088bdff4141b411eb84dddad9685bd686bc864',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/systemd.rs: rejects wrong D-Bus types, invalid/missing array counts, unterminated strings, count mismatches, extra values, adjacent unseparated strings, unknown or malformed octal escapes, out-of-range bytes, and NUL. These are Core-private busctl environment parser errors, not SDK input validation or protocol errors (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/systemd.rs::programs_get_the_desktop_the_manager_has_now': (
            'c90384b27da19fd4ad9f03d06c088bdff4141b411eb84dddad9685bd686bc864',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/systemd.rs: apply_session replaces SSH_AUTH_SOCK with the manager value while leaving PATH and DISPLAY unchanged. This asserts which manager-owned variables Core applies to programs in a systemd session, not an SDK RPC, caller environment override, or wire guarantee (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/windows_foreground.rs::the_newest_program_the_shell_started_is_in_front': (
            'beba0bc34d0b385b65e2b1f00d3a6022f32a5b7b2afe982ec815eb0f98b74d38',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/windows_foreground.rs: asserts that a shell with no child has no selected foreground child, then chooses the newest direct child of a known shell, excludes `conhost.exe`, and ignores a grandchild helper started by the selected program. This is Core\'s Windows foreground-selection policy. The public Foreground record carries the resulting pid, name, argv, and cwd, but OpenRPC does not make Core\'s child-selection algorithm a client responsibility (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/scope.md). SDK coverage should verify decoding and delivery of Foreground records, not port this Core process heuristic.',
        ),
        'crates/herdr-core/src/platform/windows_foreground.rs::a_direct_program_keeps_its_place_when_it_starts_a_helper': (
            'beba0bc34d0b385b65e2b1f00d3a6022f32a5b7b2afe982ec815eb0f98b74d38',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/windows_foreground.rs: asserts that a direct `node.exe` root does not gain a foreground child when it starts `ping.exe`, while `cmd.exe`, `PwSh.EXE`, `powershell.exe`, `nu.exe`, `bash`, and `sh.exe` roots select their direct child. This is Core\'s Windows foreground-selection policy, including its shell-name recognition list. The test does not assert SDK serialization or decoding behavior (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/windows_env.rs::path_expands_user_and_late_added_system_variables': (
            'da1f76448e0b961ba533561caf6b200aa565f8770a619c5278d2ab76b1a54f53',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/windows_env.rs: the test first requires opening the current process token, then calls Core’s private ExpandEnvironmentStringsForUserW helper with a path containing %ProgramFiles% and %APPDATA% and asserts those resolve to the current user/system values while %HC_UNKNOWN_WINPATH_VAR% remains literal. platform/mod.rs uses windows_env::refresh when Core prepares a Windows process environment (SHA-256 4864f9fbcb18f179a6758a9e3d0b470d14768dd3020e7dea7172a9f747fdefb1). This tests Core-owned Windows environment construction, not SDK RPC serialization or transport behavior. The public terminal.run env field overrides the Core process environment (OpenRPC schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8), but does not assign this Core PATH-expansion policy to the SDK (docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/distribution.rs::a_macos_system_install_uses_the_standalone_release': (
            '28e3a7d628ae147874815ab1a0d97ffca7994f9193cbac7000f883ed5db3d10e',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/distribution.rs: the mocked macOS root installer returns success and produces a regular file at system-bin/herdr-core, not a symlink, with no current bundle under the user data directory. These assertions cover Core installation layout and release selection, not SDK RPC or transport behavior (docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/distribution.rs::bundle_completion_skips_releases_without_a_bundle': (
            '28e3a7d628ae147874815ab1a0d97ffca7994f9193cbac7000f883ed5db3d10e',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/distribution.rs: the bundle-only installer returns success when a release has no bundle and leaves no install directory; the assertion describes no binary swap or restart. These are Core installer decisions, not SDK RPC or transport behavior (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/platform/windows_exec.rs::windows_via_preserves_paths_quoted_arguments_and_the_remote_line': (
            '0ad30c1d88ce595e13d883cc663af564aacedd39d0a9ee73aa9bd36b9f68e21c',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/windows_exec.rs: `via_command` preserves executable path `C:\\Program Files\\bridge.exe` as one target despite its space, preserves `Ubuntu Test` as one argument, and appends `line` as one final argument; `via_words` parses a trailing backslash, escaped quote, and empty quoted argument; `check_via` rejects an empty executable and control characters; and `via_add_hint` doubles an apostrophe in its CLI hint. These assertions cover Core’s Windows `hc machine add --via` process-launch helper, not an SDK transport or JSON-RPC contract (docs/spec/scope.md, docs/spec/transports.md). The SDK owns local and SSH startup of `hc connect`; Core owns Windows `hc machine add --via` command construction.',
        ),
        'crates/herdr-core/src/platform/environment_tests.rs::a_restart_restores_settings_without_reusing_paths_or_lifecycle_marks': (
            'c22022736c6b12ce5d5a3b37e6041eb7660fee8099700e849d51264478c4b27e',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/environment_tests.rs: restored PATH and HC_VALUE stay from the saved environment; launcher HOME, HC_SESSION, and HC_SOCKET replace saved values; HC_RUNTIME is reset to 1; HC_CALLER_ONLY, HC_SCOPE, and launchd flags do not leak; and Linux INVOCATION_ID comes from the launcher. The OpenRPC server.restart environment description (SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8) says replacement settings use normal startup filtering and session paths/service bookkeeping belong to the next launcher; Wire README restart behavior (SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b) confirms preservation/replacement semantics. Class B for caller-visible environment behavior only; HC_SCOPE, HC_RUNTIME, and launch flags are Core lifecycle details, not SDK assertions (platform/mod.rs SHA-256 4864f9fbcb18f179a6758a9e3d0b470d14768dd3020e7dea7172a9f747fdefb1).',
        ),
        'crates/herdr-core/src/platform/environment_tests.rs::a_fresh_ssh_environment_uses_normal_service_filtering_but_direct_keeps_its_session': (
            'c22022736c6b12ce5d5a3b37e6041eb7660fee8099700e849d51264478c4b27e',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/environment_tests.rs: on Linux, a direct fresh environment retains SSH_AUTH_SOCK=/forwarded-agent; a systemd-service environment instead uses /manager-agent, retains NO_COLOR and INVOCATION_ID=service, and filters SSH_CONNECTION, XDG_SESSION_ID, XAUTHORITY, and BASH_FUNC_f%%. OpenRPC restart.environment requires normal startup filtering (SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8), and Core documents startup environment ownership (schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b). Class B for the external direct-versus-service environment outcome; this helper test does not invoke systemd or establish the final program environment, so an SDK equivalent must exercise the real Linux Core launcher, not assert an intermediate map (platform/systemd.rs SHA-256 c90384b27da19fd4ad9f03d06c088bdff4141b411eb84dddad9685bd686bc864).',
        ),
        'crates/herdr-core/src/platform/environment_tests.rs::windows_path_keys_are_matched_without_case': (
            'c22022736c6b12ce5d5a3b37e6041eb7660fee8099700e849d51264478c4b27e',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/environment_tests.rs: saved lowercase home cannot override launcher HOME=new, saved hc_scope is removed case-insensitively, and saved Path beats caller Path in this restored map. The public restart contract assigns session paths to the next launcher (OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; Wire README SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b). Class B only for case-insensitive HOME/session-path ownership; Windows later refreshes user/system environment, so do not assert saved Path from a program (platform/mod.rs SHA-256 4864f9fbcb18f179a6758a9e3d0b470d14768dd3020e7dea7172a9f747fdefb1; platform/windows_env.rs SHA-256 da1f76448e0b961ba533561caf6b200aa565f8770a619c5278d2ab76b1a54f53).',
        ),
        'crates/herdr-core/src/platform/environment_tests.rs::a_restart_refreshes_only_a_dead_saved_ssh_agent_socket': (
            'c22022736c6b12ce5d5a3b37e6041eb7660fee8099700e849d51264478c4b27e',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/environment_tests.rs: a live saved SSH_AUTH_SOCK wins; once its listener is closed, the launcher /new-agent replaces the stale socket path; a removed path is likewise replaced; a forwarded SSH_CONNECTION prevents adopting the launcher agent; and no launcher agent leaves the key absent. Core documents this macOS restart behavior explicitly (schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add a macOS black-box test of the environment seen by a new program, without copying the two-second socket-fixture deadline (platform/mod.rs SHA-256 4864f9fbcb18f179a6758a9e3d0b470d14768dd3020e7dea7172a9f747fdefb1).',
        ),
        'crates/herdr-core/src/platform/environment_tests.rs::xpc_flags_belong_to_neither_a_replacement_core_nor_its_programs': (
            'c22022736c6b12ce5d5a3b37e6041eb7660fee8099700e849d51264478c4b27e',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/environment_tests.rs: removes XPC_FLAGS from a restored macOS launcher map even when both saved and current maps provide values, takes XPC_SERVICE_NAME=0 from the launcher, and confirms program_env excludes XPC_FLAGS. OpenRPC restart.environment and schema/README.md discuss generic service bookkeeping but do not name these XPC keys or promise their literal values (OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; README SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b). This is macOS launcher/program environment policy implemented by Core (platform/mod.rs SHA-256 4864f9fbcb18f179a6758a9e3d0b470d14768dd3020e7dea7172a9f747fdefb1; platform/macos_launchd.rs SHA-256 7a06f88b4413af45b32cd9ad4e140613b681192392d6f84780c568b54fa0be69), not an SDK contract.',
        ),
        'crates/herdr-core/src/sweep.rs::finds_only_processes_carrying_the_token': (
            '870cf1f63bc4825b6cd6c1dcab1983141b9be09f6426e9ba4a9d82b138e31545',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/sweep.rs: finds the live child carrying the supplied cleanup token but not a child carrying a different token; sweeping ends the matching child and leaves no matching process. This is a black-box equivalent for the public machine.exec promise that processes it starts end with the request lifecycle (schema/README.md machine.exec section, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); test cleanup through SDK requests, not Core token matching or signal sequence.',
        ),
        'crates/herdr-core/src/sweep.rs::a_child_that_dropped_the_token_still_counts_while_its_parent_does': (
            '870cf1f63bc4825b6cd6c1dcab1983141b9be09f6426e9ba4a9d82b138e31545',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/sweep.rs: starts a shell with HC_SCOPE and a sleep descendant after removing HC_SCOPE from the descendant environment; both processes are discovered and terminated by sweep when the parent request is cleaned up. The public machine.exec contract says everything it started ends when it exits, times out, or the caller goes away (schema/README.md machine.exec section, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add SDK black-box cleanup coverage for descendants without asserting HC_SCOPE.',
        ),
        'crates/herdr-core/src/sweep.rs::a_process_older_than_its_token_is_never_read': (
            '870cf1f63bc4825b6cd6c1dcab1983141b9be09f6426e9ba4a9d82b138e31545',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/sweep.rs: supplies a token with a synthetic future timestamp, confirms a normal fresh token finds its own child, and confirms no process matches the future token. This asserts Core’s private token-age pruning optimization for /proc enumeration, not the external cleanup result promised by machine.exec (schema/README.md machine.exec section, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b).',
        ),
        'crates/herdr-core/src/sweep.rs::a_fresh_token_finds_its_own_in_a_shifted_time_namespace': (
            '870cf1f63bc4825b6cd6c1dcab1983141b9be09f6426e9ba4a9d82b138e31545',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/sweep.rs: runs a nested ignored test inside a shifted Linux time namespace and treats only successful namespace execution, explicit unshare restrictions, or missing unshare as expected outcomes. It verifies that Core’s monotonic/boottime timestamp comparison survives a particular host clock offset; this is process-enumeration implementation behavior, not an SDK API or wire contract (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/sweep.rs::a_fresh_token_finds_its_own': (
            '870cf1f63bc4825b6cd6c1dcab1983141b9be09f6426e9ba4a9d82b138e31545',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/sweep.rs: the ignored inner test launches a child with the cleanup token, asserts that the private members helper discovers it, then kills and waits for the child itself. It never calls sweep or exercises the public machine.exec lifecycle, so this is Core process-enumeration coverage, not SDK behavior (docs/spec/scope.md). The ignore reason says the test runs inside the shifted-time-namespace wrapper.',
        ),
        'crates/herdr-core/src/paths.rs::only_a_missing_state_file_starts_fresh': (
            'f5be1baeafdc5bc2115f1f02bb0e42b22d68fc0fccc77740d81bd29804e1c48f',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/paths.rs: a nonexistent state file loads the default empty vector; a directory at unreadable.json returns an error naming that path; malformed bytes `[1,` return an error rather than a default; an atomic write of `[1,2]` reads back both values; and the test removes its temporary directory. These assertions cover Core-owned state-file recovery and persistence, not the public file.read/file.write methods, which address caller-selected files (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/paths.rs::a_session_name_is_trimmed_and_must_fit_in_a_path': (
            'f5be1baeafdc5bc2115f1f02bb0e42b22d68fc0fccc77740d81bd29804e1c48f',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/paths.rs: trims trailing space from `smoke `, defaults absent or all-space session values to `default`, preserves `MyTest`, and rejects forward slash, backslash, colon, `..`, and a tab. HC_SESSION names Core-local state folders/endpoints during process startup; this is Core path/configuration validation, not an SDK request field or transport contract (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/notes.rs::notes_say_what_happened_and_where_to_look': (
            'aa860bc7d8f4cc9b1e14763bc3e34ba9a5ac936257dde4553b8b3b73c57b9cf3',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/notes.rs: requires exact parent-note text for blocked (permission), error using only the first `rate limited` line despite a 500-character second line, the empty-error fallback, exit 3 addressed as `rohan/t1`, and a last-lines note retaining `a` and the `b[201~` to `c` tab while dropping blank lines and the ESC control byte. The formatter also synthesizes `<hc>` tags and `hc read` directions for Core agent orchestration. The SDK exposes caller-provided RPC and raw terminal streams; it does not generate this application-level parent/child notification content or Core-managed history text (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/notes.rs::a_kept_parent_without_a_program_takes_no_note_until_it_has_one': (
            'aa860bc7d8f4cc9b1e14763bc3e34ba9a5ac936257dde4553b8b3b73c57b9cf3',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/notes.rs: a reported live kept parent with a program can take a note; removing the program for both signaled and spawn_pending states makes it ineligible; a recovered shell that has not reported is ineligible; after its new program reports it is eligible again. These assertions exercise the private can_take_note scheduling gate for Core-generated child notifications, not an SDK RPC, wire field, or client state transition (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/machines.rs::a_name_comes_from_the_target_host': (
            '784021832fa9c227022c95bf162a42b969d83a53d331a2e98153d63a3714c355',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/machines.rs: verifies machine.add target normalization for host:port and user@host:port while preserving bare hosts, explicit ssh://, IPv6-like, and malformed-port inputs; derives lowercase short DNS hostnames, preserves full IPv4, truncates long names, avoids collisions, rejects IPv6 names, and validates SSH targets against leading options/whitespace while allowing a via command. These inputs and generated machine name are observable through machine.add (pinned schema/hc.openrpc.json, method machine.add, SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8). The uname-to-platform mapping assertions support Core installation internals only and are not an SDK requirement; add black-box SDK machine.add coverage for target/name validation and returned machine data, not a port of helper functions.',
        ),
        'crates/herdr-core/src/machines.rs::id_shaped_hosts_get_a_free_name': (
            '784021832fa9c227022c95bf162a42b969d83a53d331a2e98153d63a3714c355',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/machines.rs: checks t440s, t14, and a maximum-length id-shaped hostname receive a free -2 suffix; names colliding with a caller-reported -2 name receive -3; and an invalid punctuated host yields no default name. These rules determine the public machine.add name when no explicit name is supplied (pinned schema/hc.openrpc.json, method machine.add, SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8); add black-box coverage for the generated name and collision handling rather than directly testing the helper.',
        ),
        'crates/herdr-core/src/machines.rs::a_windows_box_gets_one_line_cmd_and_powershell_read_alike': (
            '784021832fa9c227022c95bf162a42b969d83a53d331a2e98153d63a3714c355',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/machines.rs: constructs the remote Windows command for the installed herdr-core.exe, includes the requested session, and uses syntax shared by cmd and PowerShell; when the executable is absent it prints the missing-Core marker and exits 127. This supports the public machine.connect/remote-session behavior over SSH, while the literal command string is Core implementation detail. The upstream unit asserts only command construction; it does not connect to Windows or observe a handshake. Class B proposes a separate black-box SDK integration test for a Windows Core and selected session, not proof that this unit exercised that contract.',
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
        'crates/herdr-core/src/relay.rs::strips_only_the_queries_the_screen_answered': (
            'aa15702b2fb872d19876def818bb29a2e66a2aa7a2431523568e4f0bdcad2891',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/relay.rs: in unsplit and bytewise input, the viewer stream retains an XTGETTCAP query the screen did not answer and all ordinary text/title changes, while dropping answered DA1, OSC 11, and cursor-position queries; the Core still replies to the program and changes its title. S05 says attach output omits only terminal queries answered by Core and carries raw output (schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b). Class B for SDK black-box attach-stream filtering and response preservation, not VT query parsing.',
        ),
        'crates/herdr-core/src/relay.rs::images_are_answered_by_viewers_only': (
            'aa15702b2fb872d19876def818bb29a2e66a2aa7a2431523568e4f0bdcad2891',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/relay.rs: in combined and bytewise output, the Kitty query and upload reach the viewer, the answered cursor query is stripped, and the screen response contains no Kitty acknowledgement. The test sends no viewer answer and does not exercise AUTOMATIC_INPUT. Class B for black-box attach output and Core-response handling; viewer-to-program forwarding is covered by separate tests (schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b).',
        ),
        'crates/herdr-core/src/relay.rs::replies_after_an_image_wait_for_a_viewer_to_answer': (
            'aa15702b2fb872d19876def818bb29a2e66a2aa7a2431523568e4f0bdcad2891',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/relay.rs: the no-viewer path returns both program replies and no wait; with a viewer, the cursor reply passes immediately, DA1 waits for the image answer or expiry, the unanswered feature probe does not hold DA1, and expiry after a successful answer emits nothing. This is observable pinned-Core stream behavior, but S05 does not specify the exact DA1 waiting policy. Class B as a black-box candidate for the public attach path; do not treat Core timing as an SDK timer (schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b).',
        ),
        'crates/herdr-core/src/relay.rs::recovery_finds_ground_between_images_even_when_every_read_ends_mid_image': (
            'aa15702b2fb872d19876def818bb29a2e66a2aa7a2431523568e4f0bdcad2891',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/relay.rs: for APC, OSC, DCS, and PM strings over 70,000 bytes and split or unsplit terminators, the relay returns the entire prefix and tail. The recovering viewer instead gets CAN, a fresh paint, and only bytes after the recovery offset; assertions require before/after text to remain visible, image payload not to leak into screen text, and no Kitty acknowledgement. The test also asserts the screen has no replayable continuation before recovery and that ground is found within the read, even though the read ends inside the next image. S05 promises a fresh repaint instead of a lagging viewer\'s backlog, but not this parser recovery point, continuation state, or full-output reconstruction (schema/README.md attach contract SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b). Class B only for black-box paint and ordered-stream delivery; do not port parser offsets or assert these internal recovery details as SDK contracts.',
        ),
        'crates/herdr-core/src/relay.rs::only_da1_waits_and_answers_must_be_complete_and_correlated': (
            'aa15702b2fb872d19876def818bb29a2e66a2aa7a2431523568e4f0bdcad2891',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/relay.rs: cursor and status replies do not wait; incomplete, pasted, arbitrary, malformed (`i=31,a=q;OK`), and partial Kitty answers do not release the first DA1; a complete correlated answer does, and expiry after that answered wait emits nothing. On a second query reusing image ID 31, an old answer from the prior query does not release the new wait; the matching answer does, and expiry after that answered wait emits nothing. A third unanswered ID 31 query expires and emits DA1. Its late answer does not release DA1 for a fourth query using image ID 32; the matching ID 32 answer does. The test does not inspect whether a second viewer\'s duplicate bytes reach the program, so it does not establish the duplicate-forwarding conflict. Exact DA1 waiting and correlation are pinned-Core observations, not rules stated by S05. Class B for black-box behavior on the public attach path, without elevating implementation timing into SDK policy (schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b).',
        ),
        'crates/herdr-core/src/relay.rs::no_viewer_preserves_reply_order_even_when_prompt_queries_follow_da1': (
            'aa15702b2fb872d19876def818bb29a2e66a2aa7a2431523568e4f0bdcad2891',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/relay.rs: with no answering viewer, the test asserts the image-related DA1, later cursor report, and status report reach the program in order and no wait is scheduled. This is observable pinned-Core attach behavior; S05 does not specify this exact DA1 fallback ordering. Class B as a black-box candidate for the public attach path, without reproducing Core relay state (schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b).',
        ),
        'crates/herdr-core/src/relay.rs::coalesced_queries_need_each_answer_but_skipped_feature_probes_do_not': (
            'aa15702b2fb872d19876def818bb29a2e66a2aa7a2431523568e4f0bdcad2891',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/relay.rs: after two Kitty graphics queries and a feature query, answering only the first leaves DA1 pending; an error answer for the second releases it, and expiry after both answers emits nothing. These are observable pinned-Core attach outcomes; S05 does not specify the exact per-query DA1 wait policy. Class B as a black-box candidate for the public attach path, without adopting Core parser mechanics or timers as SDK rules (schema/README.md attach contract, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b).',
        ),
        'crates/herdr-core/src/relay.rs::animation_frame_replies_with_an_assigned_number_are_forwarded_once': (
            'aa15702b2fb872d19876def818bb29a2e66a2aa7a2431523568e4f0bdcad2891',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/relay.rs: the program sends an animation-frame command for image ID 31; a simulated viewer reply adds frame number `r=2`, is forwarded intact, and releases DA1. A second identical viewer reply is dropped, directly conflicting with S05\'s promise to forward duplicate automatic-input bytes unchanged; track this assertion in docs/decisions/automatic-input-duplicate-replies.md and do not adopt it as SDK policy before resolution. The test checks pinned Core\'s DA1 wait and release, not an S05 timing guarantee. Class B for public first-reply and attach behavior, with only duplicate forwarding held unresolved (schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b).',
        ),
        'crates/herdr-core/src/relay.rs::payload_free_commands_wait_regardless_of_parameter_order': (
            'aa15702b2fb872d19876def818bb29a2e66a2aa7a2431523568e4f0bdcad2891',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/relay.rs: Kitty payload-free placement commands with action and image ID in either parameter order cause DA1 to wait; a matching `ENOENT` image answer releases it. There is no second-viewer duplicate assertion in this test. These are observable pinned-Core attach outcomes, but S05 does not set this exact DA1 wait policy. Class B as a black-box candidate for the public attach path, not as an SDK parameter-parsing or timer requirement (schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b).',
        ),
        'crates/herdr-core/src/relay.rs::long_strings_pass_through_untouched': (
            'aa15702b2fb872d19876def818bb29a2e66a2aa7a2431523568e4f0bdcad2891',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/relay.rs: feeds program output containing a 2,000-character OSC 52 string one byte at a time and asserts the full sequence and trailing text are returned unchanged. S05\'s arbitrary-split clause applies to viewer-generated replies, not this program-output test; the raw attach-output clause independently supports black-box byte-preservation coverage (schema/README.md attach contract, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b). The Core\'s 512-byte query-inspection threshold is not an SDK limit.',
        ),
        'crates/herdr-core/src/relay/graphics.rs::non_kitty_apcs_do_not_affect_answer_correlation': (
            '0492e75b3182c42cda2c5341fde8547dd79ba584414c3f203941213498d76cec',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/relay/graphics.rs: adds a pending Kitty `i=31` query, feeds two non-Kitty APC success/error sequences and expects no correlation, then expects the matching Kitty `;OK` response to map to query 1 at byte offset 12. This unit test exercises Core\'s private APC parser and query-key correlation, not SDK behavior; the SDK transports raw bytes (docs/spec/scope.md and protocol.md).',
        ),
        'crates/herdr-core/src/relay/graphics.rs::number_answers_can_include_an_allocated_id_and_silent_viewers_use_bounded_memory': (
            '0492e75b3182c42cda2c5341fde8547dd79ba584414c3f203941213498d76cec',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/relay/graphics.rs: expects an allocated-ID upload to need an answer, rejects query/feature-query forms, matches case-insensitive `I=3` to an expected `i=3` response, then inserts 9,999 silent queries and asserts the 4,096-entry cap clears pending state and later responses cannot release a wait. This is Core-private answer classification, case-insensitive key matching, and bounded correlation memory; it is not an SDK parser contract. The related multi-viewer duplicate policy remains unresolved in docs/decisions/automatic-input-duplicate-replies.md.',
        ),
        'crates/herdr-core/src/remote/tests.rs::removing_or_replacing_a_machine_drops_its_status_poll': (
            '699305f4f0cdb181fd2f5789b6f83d81d751bad1e0b3d01a64a622ce28856313',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/remote/tests.rs: creates a connected remote line and pending poll task, removes the machine or replaces its line state, then asserts the task is aborted and no detached poll retains the Line. This tests Core task ownership and resource cleanup, not an RPC or wire promise for the SDK (docs/spec/scope.md; internal Line::hold and forget lifecycle).',
        ),
        'crates/herdr-core/src/remote/tests.rs::a_send_on_an_already_closed_line_fails_without_waiting': (
            '699305f4f0cdb181fd2f5789b6f83d81d751bad1e0b3d01a64a622ce28856313',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/remote/tests.rs: tests both a closed Line and a closed writer; `terminal.send` must return within 200 ms with a lost-line error and leave no pending request. Prompt failure after remote disconnect is caller-visible error and connection-lifecycle behavior (docs/spec/scope.md and docs/spec/security.md); add SDK black-box coverage for disconnect cleanup.',
        ),
        'crates/herdr-core/src/remote/tests.rs::remote_misses_and_renames_keep_subscribers_on_the_current_machine': (
            '699305f4f0cdb181fd2f5789b6f83d81d751bad1e0b3d01a64a622ce28856313',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/remote/tests.rs: rewrites a remote missed sequence to local seq 7, respects terminal filtering, produces a renamed/t1 missed snapshot under backpressure, emits removed rohan/t1 then created renamed/t1 with status, rewrites later status events to renamed/t1, and suppresses document events after machine removal. These are caller-visible remote event address, sequence, filtering, snapshot, and removal rules (schema/README.md events and machine-address contract, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add SDK event integration coverage.',
        ),
        'crates/herdr-core/src/remote/tests.rs::the_line_lost_notice_shows_even_if_the_line_dropped_mid_sequence': (
            '699305f4f0cdb181fd2f5789b6f83d81d751bad1e0b3d01a64a622ce28856313',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/remote/tests.rs: paints terminal rows into a Ghostty screen, leaves an image sequence open, inserts the line-lost notice, and checks that the notice appears without adding scrollback after repaint. This tests Core renderer output and terminal drawing; the SDK has no GUI or renderer responsibility (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/remote/tests.rs::the_line_lost_notice_fits_narrow_grids_without_changing_autowrap': (
            '699305f4f0cdb181fd2f5789b6f83d81d751bad1e0b3d01a64a622ce28856313',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/remote/tests.rs: across widths 11, 4, 1, and 0 with autowrap enabled and disabled, checks the rendered lost notice text, preserves DEC autowrap mode, and adds no scrollback. These assertions cover Ghostty renderer layout and Core notice formatting, outside the SDK protocol surface (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/remote/tests.rs::frames_on_a_local_channel_do_not_wait_for_the_state_lock_when_another_channel_is_relayed': (
            '699305f4f0cdb181fd2f5789b6f83d81d751bad1e0b3d01a64a622ce28856313',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/remote/tests.rs: holds Core state lock while another channel is relayed, then asserts CREDIT on a local channel completes within two seconds and is not reported as relayed. This tests Core lock scheduling and channel bookkeeping under a synthetic lock hold, an implementation-level server concurrency guarantee rather than SDK API behavior (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/stitch.rs::similar_screens_tolerate_a_small_changing_region': (
            '05827f26a8f10c6fc468f150e76e82fe33c7772590d4274265b14da0bdf85253',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/stitch.rs: compares equal-length screen pages and expects one changing status row to remain similar, but a shifted page not to. This tests the private `similar` heuristic used by Core history reconstruction; `terminal.read` exposes text and completeness, not a similarity threshold or merge decision (pinned schema/hc.openrpc.json and api.rs::terminal_read; OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8). Exclude helper behavior; cover the public RPC result separately.',
        ),
        'crates/herdr-core/src/stitch.rs::a_scroll_up_adds_only_the_new_rows': (
            '05827f26a8f10c6fc468f150e76e82fe33c7772590d4274265b14da0bdf85253',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/stitch.rs: expects merge_up to return Advanced(2) and append the exact two new rows before the prior page. This directly tests private Core page-overlap reconstruction, not an SDK responsibility; the SDK consumes terminal.read text/result fields without implementing stitch (pinned schema/hc.openrpc.json and api.rs::terminal_read; OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/src/stitch.rs::a_sticky_header_is_not_repeated': (
            '05827f26a8f10c6fc468f150e76e82fe33c7772590d4274265b14da0bdf85253',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/stitch.rs: feeds pages with a repeated sticky header and asserts merge_up adds only the two unseen transcript rows while retaining the header once. This is a private merge algorithm invariant; `terminal.read` exposes the resulting text, not sticky-header detection for SDK implementation (pinned OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/src/stitch.rs::text_a_pinned_header_hid_comes_back_on_the_next_page': (
            '05827f26a8f10c6fc468f150e76e82fe33c7772590d4274265b14da0bdf85253',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/stitch.rs: merges four successive page pairs and asserts the final internal history restores rows hidden by a pinned header in their expected order. The test exercises Core reconstruction internals; SDK conformance is to decode the public terminal.read text/result, not reconstruct pages itself (pinned schema/hc.openrpc.json; OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/src/stitch.rs::repeated_continuation_rows_survive_scrolling': (
            '05827f26a8f10c6fc468f150e76e82fe33c7772590d4274265b14da0bdf85253',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/stitch.rs: varies offsets and scroll shifts across repeated continuation rows, then checks Advanced(shift) and exact concatenated rows. This tests Core alignment/anchor logic over screen rows, not an SDK API; terminal.read consumers receive the final text without performing these merges (pinned OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/src/stitch.rs::an_appearing_scrollbar_is_ignored_and_rows_are_kept_as_they_were': (
            '05827f26a8f10c6fc468f150e76e82fe33c7772590d4274265b14da0bdf85253',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/stitch.rs: expects a new track/thumb scrollbar not to disrupt a three-row merge, preserves the raw rows, treats an unchanged screen with scrollbar as similar, and remains aligned when the thumb moves. Scrollbar identity and row merging are private Core history heuristics; terminal.read exposes text, not a scrollbar parser (pinned OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/src/stitch.rs::a_retained_anchor_still_matches_after_the_thumb_moves': (
            '05827f26a8f10c6fc468f150e76e82fe33c7772590d4274265b14da0bdf85253',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/stitch.rs: inserts repeated rows where the scrollbar thumb moves, expects each page to advance three rows, and verifies the old screen tail remains intact. This isolates a retained unique anchor in private Core stitching; terminal.read exposes only resulting text, not this anchor algorithm (pinned OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/src/stitch.rs::scrollbar_handling_never_hides_real_text_or_aligns_unrelated_pages': (
            '05827f26a8f10c6fc468f150e76e82fe33c7772590d4274265b14da0bdf85253',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/stitch.rs: changes real text beside a scrollbar and expects no similarity or merge, preserves history on Unaligned, keeps changed edge text significant, and refuses to strip a box-border track without a thumb. These assert private scrollbar/text identity heuristics, not terminal.read client behavior (pinned OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/src/stitch.rs::unchanged_and_unaligned_pages_leave_history_alone': (
            '05827f26a8f10c6fc468f150e76e82fe33c7772590d4274265b14da0bdf85253',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/stitch.rs: expects an identical page pair to yield Merge::Unchanged, unrelated text to yield Merge::Unaligned, and both to leave the private history buffer unchanged. This directly tests internal merge return values and mutation boundaries, which the SDK does not expose or implement (pinned OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/src/stitch.rs::at_the_top_a_changing_status_row_still_counts_as_unchanged': (
            '05827f26a8f10c6fc468f150e76e82fe33c7772590d4274265b14da0bdf85253',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/stitch.rs: changes only a `wheels` status row at the top and expects merge_up to report Unchanged without altering history. This tests Core\'s top-page heuristic, not the public meaning or decoding of terminal.read text (pinned OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/src/stitch.rs::competing_unique_anchors_do_not_prove_a_distance': (
            '05827f26a8f10c6fc468f150e76e82fe33c7772590d4274265b14da0bdf85253',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/stitch.rs: constructs pages with competing unique row anchors and expects Unaligned while preserving history. Ambiguous-distance rejection is private Core stitching logic, not an SDK algorithm or public terminal.read field (pinned OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/src/stitch.rs::repeated_rows_alone_do_not_prove_a_distance': (
            '05827f26a8f10c6fc468f150e76e82fe33c7772590d4274265b14da0bdf85253',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/stitch.rs: supplies only repeated `a` and `b` rows and expects no unique alignment distance and no history mutation. This is a Core stitching anchor safeguard; SDK tests should cover terminal.read result text rather than reproduce repeated-row matching (pinned OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/src/status.rs::the_turn_counts_every_way_of_leaving_working': (
            '7900927179a0ba543e89e0d2b4ee43736fe8974b811d709acdc36daf2c6e0141',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/status.rs: asserts idle does not end a turn; transitions from working to done, idle, blocked, clear, and reset do; child-record reports do not; turn becomes 5; and reset leaves status empty while reported stays true. Turn count and turn events are public event data (schema/README.md turn event contract, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add SDK black-box event/state coverage.',
        ),
        'crates/herdr-core/src/status.rs::the_status_time_moves_only_when_the_word_changes': (
            '7900927179a0ba543e89e0d2b4ee43736fe8974b811d709acdc36daf2c6e0141',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/status.rs: checks status_ms starts absent, is set for the first root word, stays unchanged for the same root word and child reports, advances when the root word changes, and advances when reset clears it. status_ms is a public status-event field described as the last root-state change time (schema/README.md status event contract, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add SDK event coverage.',
        ),
        'crates/herdr-core/src/status.rs::getting_stuck_is_news_even_outside_a_turn': (
            '7900927179a0ba543e89e0d2b4ee43736fe8974b811d709acdc36daf2c6e0141',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/status.rs: checks the internal Change.stuck flag becomes true on the first error, stays false for a repeated error, becomes true for blocked, and becomes false after idle. Callers use this flag for Core parent-news bookkeeping in viewers.rs::status_changed; the public SDK contract exposes the status words, not this internal notification trigger (docs/spec/scope.md and schema/README.md status section).',
        ),
        'crates/herdr-core/src/status.rs::clear_removes_a_record_and_its_children': (
            '7900927179a0ba543e89e0d2b4ee43736fe8974b811d709acdc36daf2c6e0141',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/status.rs: writes records `build`, `build/test`, `buildx`, and `deploy`, clears `build`, and asserts the child path and exact record are removed while the similarly prefixed `buildx` and unrelated `deploy` remain. The resulting records map is caller-visible in the public status event (schema/README.md status event contract, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add SDK black-box coverage for the resulting event state.',
        ),
        'crates/herdr-core/src/status.rs::reports_encode_back_to_what_the_parser_reads': (
            '7900927179a0ba543e89e0d2b4ee43736fe8974b811d709acdc36daf2c6e0141',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/status.rs: serializes an internal StatusReport to OSC 7501, feeds it to the Ghostty parser, checks the reconstructed report equality, and checks base64 examples. This is a Core parser/encoder round trip, not an SDK serialization requirement; the SDK transports terminal bytes and consumes typed status from public RPC/events without implementing the Core VT parser (docs/spec/scope.md and schema/README.md status section).',
        ),
        'crates/herdr-core/tests/foreground.rs::root_agent_keeps_status_when_a_foreground_tool_returns': (
            'd11edcd4be07ccb5c0c39d5682d0961d331f93aa7c0e36eb9f2df940fc2b67c3',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/foreground.rs: reports working from a root agent, observes a foreground tool, asserts the status remains working, then observes the root process regain foreground after the tool exits and confirms status is still working. These status and foreground record values are caller-visible fields and events (pinned OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; S05 status/foreground event contract SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add black-box SDK integration coverage.',
        ),
        'crates/herdr-core/tests/foreground.rs::a_shell_that_execs_an_agent_keeps_its_status': (
            'd11edcd4be07ccb5c0c39d5682d0961d331f93aa7c0e36eb9f2df940fc2b67c3',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/foreground.rs: runs an agent through shell exec, waits until its public status is working and its argv appears as foreground, then checks that status remains working across subsequent foreground samples. This exercises caller-visible status and foreground record fields, not a client-side process model (pinned OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; S05 status/foreground contract SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add SDK integration coverage.',
        ),
        'crates/herdr-core/tests/foreground.rs::a_template_command_wrapper_keeps_live_status': (
            'd11edcd4be07ccb5c0c39d5682d0961d331f93aa7c0e36eb9f2df940fc2b67c3',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/foreground.rs: creates a template command that reports idle, waits until the wrapper is foreground, and asserts the terminal record still reports idle. The status value and foreground record are public API facts (pinned OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; S05 status/foreground contract SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add SDK integration coverage without asserting the Core sampling interval.',
        ),
        'crates/herdr-core/tests/foreground.rs::child_exit_before_a_foreground_sample_still_clears_status': (
            'd11edcd4be07ccb5c0c39d5682d0961d331f93aa7c0e36eb9f2df940fc2b67c3',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/foreground.rs: starts a short-lived child before the next foreground sample, waits until the record confirms it reported, then asserts the public status is null after the child exits. This covers status-clearing behavior observable through terminal records and status events (pinned OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; S05 status event contract SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add SDK black-box integration coverage.',
        ),
        'crates/herdr-core/tests/foreground.rs::a_shell_script_root_keeps_its_agents_status': (
            'd11edcd4be07ccb5c0c39d5682d0961d331f93aa7c0e36eb9f2df940fc2b67c3',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/foreground.rs: starts an agent under a shell-script root, observes the agent report working, then confirms the root process is foreground while the public status remains working across samples. These are caller-visible terminal status and foreground values (pinned OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; S05 status/foreground contract SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add SDK integration coverage.',
        ),
        'crates/herdr-core/tests/foreground.rs::an_app_command_wrapper_clears_status_after_execing_its_interactive_shell': (
            'd11edcd4be07ccb5c0c39d5682d0961d331f93aa7c0e36eb9f2df940fc2b67c3',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/foreground.rs: observes the child agent report working, then waits for the interactive shell to become foreground after the child exits and asserts the status clears to null. Both status and foreground are public terminal facts (pinned OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; S05 status/foreground contract SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add SDK black-box integration coverage.',
        ),
        'crates/herdr-core/tests/viewer_activity.rs::automatic_replies_do_not_take_the_size': (
            '26521a28ffc622f4f9cfb291634cdbff2a1259eab94732beec7778395f3c83f7',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/viewer_activity.rs: attaches two viewers, sends terminal-generated image replies as AUTOMATIC_INPUT, and asserts those replies do not steal the 100x30 size; sends replies split at every byte boundary, including a delayed ESC, without changing size; confirms typed input, focus, and resize do take size ownership. It also asserts three replies reach the program after six viewer submissions, conflicting with S05\'s explicit duplicate-byte statement; the contradiction is recorded in docs/decisions/automatic-input-duplicate-replies.md and must not be treated as settled. The capability-gated kind 6, raw bytes, and size ownership are public attach contracts (schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add SDK black-box frame and size tests.',
        ),
        'crates/herdr-core/tests/viewer_activity.rs::image_answers_arrive_before_the_replies_after_them': (
            '26521a28ffc622f4f9cfb291634cdbff2a1259eab94732beec7778395f3c83f7',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/viewer_activity.rs: in separate rounds sends a viewer reply as AUTOMATIC_INPUT and as DATA, then asserts the terminal response `;OK` is observed by the program before the Core response DA1 in each case. This is public attach byte-stream ordering and input-kind behavior (schema/README.md automatic input contract, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add SDK black-box coverage that preserves the ordered bytes.',
        ),
        'crates/herdr-core/tests/viewer_activity.rs::two_viewers_reply_once_per_image_query_even_when_one_is_late_or_detaches': (
            '26521a28ffc622f4f9cfb291634cdbff2a1259eab94732beec7778395f3c83f7',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/viewer_activity.rs: asserts one image reply followed by DA1, rejects a late prior-query response without releasing the current DA1, then supplies answers from both viewers and expects only one reply before DA1; a partial answer from a viewer that detaches does not block the other viewer. This is public multi-viewer automatic-input correlation/order behavior, but its duplicate suppression conflicts with S05\'s statement that duplicate bytes reach the program unchanged. The mismatch and observed implementation are recorded in docs/decisions/automatic-input-duplicate-replies.md; do not settle SDK expectations from this test alone. Add SDK black-box coverage after upstream contract clarification.',
        ),
        'crates/herdr-core/tests/viewer_activity.rs::a_viewer_that_shows_no_images_delays_replies_only_briefly': (
            '26521a28ffc622f4f9cfb291634cdbff2a1259eab94732beec7778395f3c83f7',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/viewer_activity.rs: a viewer receives the Kitty image query but sends no answer; the program still receives DA1 within the two-second test bound and receives no synthetic `;OK`. This is an observable attach-stream progress and raw-byte behavior; SDK verification should ensure it receives the pinned Core output without imposing Core\'s internal 100 ms timeout as an SDK timer (schema/README.md attach stream contract, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b).',
        ),
        'crates/herdr-core/src/terminals.rs::keep_preserves_losses_without_retention_or_rm_but_exit_and_kill_are_final': (
            '2c4e7511a48a292f85b01e2a127d6269222c97acd1c89797c071f2cdc7502a06',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/terminals.rs: for both keep settings and holder_lost, stopped_by_restart, host_shutdown, server_stop, signaled, exited, and killed outcomes, asserts which records remain live, expire, and retain a finished_ms. Core exposes kept loss versus final exit/kill through terminal records and lifecycle events (schema/README.md kept-terminal contract, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add SDK black-box lifecycle coverage, not Registry unit tests.',
        ),
        'crates/herdr-core/src/terminals.rs::a_child_is_kept_until_its_live_parent_has_seen_it': (
            '2c4e7511a48a292f85b01e2a127d6269222c97acd1c89797c071f2cdc7502a06',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/terminals.rs: drives the private Registry::expired selector and asserts a finished child is protected while its live parent has unseen news, ages retention from seen_ms after acknowledgement, and falls back to finished_ms when the parent is no longer live. This retention timing and parent-notification GC policy is not specified by OpenRPC or S05; it is Core record-cleanup behavior, not SDK-owned state (docs/spec/scope.md).',
        ),
        'crates/herdr-core/src/terminals.rs::ids_are_never_reused_and_names_follow_their_live_holder': (
            '2c4e7511a48a292f85b01e2a127d6269222c97acd1c89797c071f2cdc7502a06',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/terminals.rs: asserts duplicate live names fail as name_taken, a finished name resolves to its latest record until another live record takes it, removing a record does not reuse its terminal address, and an unknown address resolves as not_found. Name-to-terminal resolution and stable caller-visible addresses feed public RPCs (pinned schema/hc.openrpc.json and schema/README.md; OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; wire README SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); cover those observable outcomes through SDK RPCs.',
        ),
        'crates/herdr-core/src/terminals.rs::ids_count_with_a_digit_then_digits_and_consonants': (
            '2c4e7511a48a292f85b01e2a127d6269222c97acd1c89797c071f2cdc7502a06',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/terminals.rs: checks exact base-30 address encodings across digit/consonant boundaries, parse_id round trips, invalid and oversized ID-shaped strings, and exhaustion of the u32 allocator. This tests Core internal address encoding/parsing and allocator limits; clients consume the address string as an opaque server-issued identifier, and the public schema does not promise this numeric encoding (pinned schema/hc.openrpc.json, Terminal.address). SDK tests should preserve opaque IDs, not reproduce Core allocation internals.',
        ),
        'crates/herdr-core/src/terminals.rs::retention_keeps_a_day_and_at_most_500_finished': (
            '2c4e7511a48a292f85b01e2a127d6269222c97acd1c89797c071f2cdc7502a06',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/terminals.rs: creates 502 finished Registry entries and one live entry, then asserts the two oldest are eligible above the 500-record cap, 100 aged records expire past a day, and the live record is never expired. This asserts private Registry::expired retention thresholds and cleanup ordering, not an SDK wire or API contract (docs/spec/scope.md; pinned Core terminals.rs RETAIN_MS and MAX_FINISHED).',
        ),
        'crates/herdr-core/tests/docs.rs::a_subscription_can_ask_for_documents_by_name': (
            'af322df3c490e0294340bdc0fa19124d6709cf9a79f8f5ae61c34ee0497a6db0',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/docs.rs: asserts a docs-only events.subscribe snapshot has no terminals, an unfiltered snapshot includes the live terminal, a subscriber naming `app` receives that document event but skips `other`, and the unfiltered subscriber receives both document events in order. These are public document filters, snapshots, and event-stream behavior (pinned schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add SDK black-box coverage.',
        ),
        'crates/herdr-core/tests/docs.rs::documents_are_versioned_persisted_and_evented': (
            'af322df3c490e0294340bdc0fa19124d6709cf9a79f8f5ae61c34ee0497a6db0',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/docs.rs: checks an unwritten doc is null/version 0, a nested JSON value writes as version 1 and emits a doc event with name/version but no terminal, a stale version conflicts and reports the current version, restart preserves value/version, writing null advances to version 2, and server stop/restart preserves that version. These are the versioned JSON-RPC document contract in pinned schema/hc.openrpc.json and schema/README.md (OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; wire README SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add SDK black-box coverage.',
        ),
        'crates/herdr-core/tests/docs.rs::corrupt_documents_are_quarantined_without_stopping_the_core': (
            'af322df3c490e0294340bdc0fa19124d6709cf9a79f8f5ae61c34ee0497a6db0',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/docs.rs: directly inspects that corrupt state bytes are renamed from docs.json to docs.json.bad, then confirms doc.get sees empty version 0 and doc.set can write version 1. The public RPC checks only establish Core recovery, while the case is primarily a private state-file quarantine and filesystem recovery test implemented in runtime.rs; the SDK neither owns Core state files nor controls server startup (docs/spec/scope.md, pinned schema/README.md Documents section). Exclude direct quarantine behavior; ordinary doc.get/doc.set behavior remains covered elsewhere.',
        ),
        'crates/herdr-core/tests/docs.rs::exactly_one_client_can_write_a_version': (
            'af322df3c490e0294340bdc0fa19124d6709cf9a79f8f5ae61c34ee0497a6db0',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/docs.rs: synchronizes two clients attempting doc.set at version 0 and asserts exactly one returns version 1 while the other receives a conflict. This is observable optimistic concurrency behavior of the public doc.set RPC (pinned schema/hc.openrpc.json and schema/README.md Documents section); add SDK concurrent-call black-box coverage.',
        ),
        'crates/herdr-core/tests/docs.rs::terminal_filtered_subscribers_do_not_hear_document_changes': (
            'af322df3c490e0294340bdc0fa19124d6709cf9a79f8f5ae61c34ee0497a6db0',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/docs.rs: subscribes with a terminal filter, writes a document, changes that terminal\'s labels, and asserts the next public event is `labels`, not `doc`. The S05 event-filter contract excludes document events from terminal-only filters (schema/README.md Documents section, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add SDK black-box coverage.',
        ),
        'crates/herdr-core/tests/docs.rs::documents_reject_invalid_names_and_oversized_values': (
            'af322df3c490e0294340bdc0fa19124d6709cf9a79f8f5ae61c34ee0497a6db0',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/docs.rs: requires doc.get to reject empty, slash-containing, and terminal-ID names with invalid_params; rejects a one-MiB serialized string value and confirms the failed write leaves version 0. These are public input and error constraints in pinned schema/hc.openrpc.json and schema/README.md Documents section (OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; wire README SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add SDK black-box coverage.',
        ),
        'crates/herdr-core/tests/docs.rs::reconnecting_a_machine_tells_document_readers_to_refetch': (
            'af322df3c490e0294340bdc0fa19124d6709cf9a79f8f5ae61c34ee0497a6db0',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/docs.rs: subscribes to a remote doc, observes its initial change, disconnects/restarts the remote Core, writes a newer value during the gap, then asserts reconnection produces a missed snapshot with a sequence and that doc.get returns the latest value. This is public remote event-recovery and refetch behavior in schema/README.md (Documents and missed-event sections, SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add SDK integration coverage.',
        ),
        'crates/herdr-core/tests/docs.rs::documents_work_through_another_core_without_rewriting_json': (
            'af322df3c490e0294340bdc0fa19124d6709cf9a79f8f5ae61c34ee0497a6db0',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/docs.rs: adds and renames a machine, writes a nested opaque JSON value through that machine, reads the same JSON/version back, observes a doc event tagged with the renamed machine, and confirms the local doc remains absent. These are public remote doc routing, opaque JSON, and event attribution behaviors (pinned schema/hc.openrpc.json and schema/README.md Documents section; OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; README SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b); add SDK black-box integration coverage.',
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
        'crates/herdr-core/src/server.rs::a_disk_under_another_machine_id_is_a_new_machine_without_the_old_ones_life': (
            '79d46f30ddf530ca956909b70adcf74a495026cb041f5476829bea778822155a',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/server.rs: the test calls private load_identity with injected machine IDs and checks same-machine and missing-ID identity retention, clone detection, legacy core.json migration, and deletion or retention of Core state files. The clone-reset trigger comes from the OS machine ID, and none of these setup or file effects can be exercised through an SDK RPC. OpenRPC CoreInfo.id says the permanent random ID resets only when state is wiped. S05 says documents in docs.json persist in core state and disappear when that state is wiped (schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b). This test asserts docs.json survives the clone reset, but server.rs resets the ID on an OS machine-ID mismatch; the implementation therefore resets the ID without a state wipe under the S05 definition. Record this direct conflict in docs/decisions/core-info-clone-identity.md and make no SDK promise about clone resets until upstream reconciles it. Pinned crates/herdr-core/tests/m0.rs::autostarts_and_keeps_its_identity_across_restarts verifies ordinary restart persistence through server.status; its SDK equivalent remains open. This helper test does not call an RPC (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; CoreInfo). Class C-reviewed for Core-private clone identity and state-cleanup policy; do not require the SDK to detect machine IDs, migrate core.json, or manipulate terminals.json, peers.json, screens, files, execs, machines.json, or docs.json.'
        ),
        'crates/herdr-core/src/viewers/tests.rs::a_writer_with_no_repaint_waiting_does_not_wait_for_the_state_lock': (
            '72684d361ae51c63f36363e3764c397d2c0391cf1e46f7610700885af4bc8332',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/viewers/tests.rs: holds the private Core state lock to stand in for output parsing, calls prepare_repaints with no pending repaint, and expects the writer thread to finish within two seconds. The assertions cover Core-owned repaint scheduling and lock behavior, not an SDK RPC, frame, or attach result. SDK scope carries the protocol and does not own Core scheduling or lock-contention behavior (docs/spec/scope.md). Classify C-reviewed as Core concurrency behavior outside the SDK contract.'
        ),
        'crates/herdr-core/tests/remote.rs::remote_sends_outlive_a_draft_but_not_a_lost_or_frozen_line': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: individual assertions show a remote `terminal.send` waits for the target draft to finish; cancelling the forward caller does not type its pending text; removing the machine or losing/freezing the SSH line makes pending sends fail with the public unavailable/lost-line error within a bounded time; reconnect does not deliver abandoned text. The `--wait` case also checks the send request fails on line loss while waiting for its turn. The test configures Core draft, heartbeat, and timeout values and uses process signals to create failures, but does not make those timing values or SSH process management SDK guarantees. Add black-box coverage through public `terminal.send`, its wait result, errors, and remote terminal state; do not port CLI behavior or Core reconnection internals (pinned schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/tests/remote.rs::a_reverse_send_waits_for_a_draft_but_bounds_a_stuck_peer': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: assertions verify reverse `terminal.send` observes the parent-side draft wait and succeeds after that draft, fails with the public lost-line error when the transport drops, fails with the timeout error when the target Core is frozen, and does not type text from a timed-out request after the draft clears. The configured `draft_wait`, heartbeat intervals, process freeze, and elapsed-time bounds create the scenario; they are not promises for exact Core scheduling constants or reverse SSH implementation. Test the public send result/error and absence of an unintended write through the SDK black box, not Core draft-lock internals (pinned schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/tests/remote.rs::a_frozen_machine_never_freezes_hc': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: checks a run request to a frozen remote returns the public `unavailable` error, the silent machine transitions away from connected, another call during redial returns within a bounded time, and the machine becomes usable again after the peer resumes. The 2-second machine timeout, six/eight-second test deadlines, signal handling, heartbeat, and reconnect mechanics are scenario controls, not SDK timing guarantees. Add an SDK black-box over public `terminal.run` error and the caller-visible machine state/recovery (pinned schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/tests/remote.rs::a_big_answer_on_a_slow_link_is_not_mistaken_for_a_frozen_machine': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: sends `machine.exec` for 750000 zero bytes through a throttled remote link and asserts the successful RPC result stdout string has length 1000000; the test does not compare its contents. Heartbeats and the configured timeout must not turn this still-progressing response into a frozen-machine failure. The bandwidth emulation and 2-second timeout are test setup, not SDK-owned SSH or Core liveness policy. Add SDK black-box coverage for a large result over a slow byte stream, including separate content assertions; do not reproduce the fake SSH script or Core heartbeat algorithm (pinned schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/tests/remote.rs::a_note_made_while_the_line_is_down_arrives_when_it_is_back': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: asserts a remote child finishes while its parent machine line is down, then restarts the remote Core and observes that the parent terminal later receives the caller-visible exit note after reconnection. It does not assert the child remains finished across that restart. Remote restart and note queue storage are Core-owned mechanisms; the SDK obligation is to preserve and surface the public terminal stream/event data after reconnect, not implement or dictate the queue. Add an SDK black-box for remote terminal output/events and reconnect delivery (pinned schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b; docs/spec/scope.md and conformance.md; issue #3).',
        ),
        'crates/herdr-core/tests/remote.rs::failed_or_detached_remote_runs_do_not_grant_access_to_the_caller': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: checks `terminal.run.parent` is null for `--no-parent` and `rohan/<remote-parent-id>` for explicit `--parent`, that a missing program returns `spawn_failed`, then verifies that in all three cases a remote Core `terminal.get` callback to the local parent address returns `denied`. These public remote-run results and the callback authorization outcome need black-box SDK coverage; do not port the hc CLI or Core grant implementation (pinned schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/remote.rs::a_failed_remote_launch_preserves_a_concurrent_and_then_established_grant': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: keeps the original remote child pending during the first failed sibling launch, then waits for the foreground run to finish before issuing the second failed launch. `terminal.get` reports the parent as live both times, and the original foreground `terminal.run` with wait enabled returns `wait.exit_code` 0. These public RPC results require black-box SDK coverage; do not reproduce provisional grant counters or Core synchronization (pinned schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/remote.rs::a_child_on_another_machine_reports_back_to_its_parent': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: checks the remote `terminal.run` result names the local parent, and that the remote parent address ends with the same parent ID. A remote child sends `hi-parent`; the parent `terminal.read` result contains `hi-parent` marked with the child address. The test rejects a send to an unrelated terminal with `denied` and checks the exit notice includes the child address and exit code 3. These remote run, send, authorization, and read results need black-box SDK coverage; the SDK need not create or parse Core message tags (pinned schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/remote.rs::a_send_from_a_plain_shell_on_another_machine_arrives_as_is': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: sends plain text to a reporting terminal on another machine, then observes it through `terminal.read` without an `<hc` message wrapper. This is remote `terminal.send` and terminal-text interoperability; add a black-box SDK test without implementing terminal rendering or agent parsing (pinned schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/remote.rs::a_remote_templates_readiness_wait_leaves_its_child_able_to_report_back': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: checks `first_message.sent` is false with a `never reported` reason for a mute template and `first_message.sent` is true for a slow template. It checks each returned child address is prefixed with `rohan/`, obtains each child’s parent through `terminal.get`, and sends a message back with `terminal.send`. The parent `terminal.read` result includes each machine-qualified child address and message for both outcomes. These caller-visible results need black-box SDK coverage without implementing template parsing or readiness timers (pinned schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/remote.rs::waiting_on_children_counts_the_ones_on_other_machines': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: checks the first `terminal.wait` with children=all returns ended=false and includes the remote child address. The children=any wait then returns ended=true with parent and child addresses; it does not assert the parent process exited. The final children=all wait returns ended=true and the child status idle. These typed wait results and addresses need black-box SDK coverage; do not port Core child tracking (pinned schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/remote.rs::a_child_ends_with_its_parent_on_another_machine_too': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: starts a remote child under an `--rm` parent, ends that parent, then observes through `terminal.get` that the remote child is finished. This caller-visible cross-machine terminal lifecycle needs black-box SDK coverage; parent termination propagation remains Core behavior, not SDK bookkeeping (pinned schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/remote.rs::two_machines_that_added_each_other_list_at_once': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: adds a reciprocal machine and checks each Core CLI `ls` completes under two seconds and lists its own local terminal plus the peer terminal once, with no relayed duplicate; it then removes the reverse machine solely to avoid redialing a stopped test Core. These assertions exercise Core machine federation and CLI listing/timing, not an SDK RPC or client wire behavior. The SDK exposes terminal and machine data but does not own Core-to-Core connection topology or CLI enumeration (docs/spec/scope.md; issue #3). Exclude the CLI/federation policy; do not implement cross-Core discovery in the SDK.',
        ),
        'crates/herdr-core/tests/remote.rs::terminals_on_another_machine_work_like_local_ones': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: asserts remote `terminal.run` returns `rohan/t1`; terminal records are visible from the peer and local Core; `terminal.read` yields startup output and the reply to `terminal.send`; `terminal.get` preserves the name; remote `terminal.wait` returns the address and exit code 3; `terminal.kill` reports finished; `terminal.rm` removes it; and `terminal.read` on an unknown machine returns `machine_unknown`. These public method parameters, results, bytes, and errors merit SDK black-box coverage across a remote Core; CLI `--on` syntax, remote restart/reconnect implementation, and process lifecycle machinery are not SDK-owned (OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/tests/remote.rs::a_first_foreground_remote_child_can_reach_only_its_parent': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: the foreground remote `terminal.run` succeeds, returns wait exit code 0 and output containing the parent record state `live`; a callback `terminal.get` from the remote child reads that parent, while a request for an unrelated terminal returns `denied`. Keep SDK black-box coverage for run/get request and result/error handling. The callback credential/grant rule that authorizes only the reported parent is Core process-security policy, not an SDK mechanism or guarantee (OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/scope.md and security.md; issue #3).',
        ),
        'crates/herdr-core/tests/remote.rs::the_picker_starts_a_shell_on_another_machine': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: types into the interactive Core picker, waits for a human-selected shell on `rohan`, and checks rendered shell output containing that machine\'s terminal ID. This is Core CLI picker interaction, remote shell launch presentation, and terminal rendering; it does not call an SDK RPC binding or assert a wire frame (docs/spec/scope.md; issue #3). Exclude the interactive terminal UI and do not add picker behavior to the SDK.',
        ),
        'crates/herdr-core/tests/remote.rs::a_shell_or_a_shell_line_there_uses_that_machines_own_shell': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: the direct `terminal.run` call with `on` returns the remote shell in `argv`; the line+wait request returns output containing `42` and argv `sh -c <line>`; supplying both `argv` and `line` returns `invalid_params`. These request/result/error shapes merit SDK RPC coverage. The remote machine\'s configured SHELL and macOS login-shell choice are Core execution policy; the SDK must pass caller parameters and decode results without selecting or launching a shell itself (OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/tests/remote.rs::returning_viewers_keep_the_last_active_viewers_size': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: after eight Core viewers attach, one viewer resizes to 109x33; following remote-line restart/reconnect, all receive restored screen output and Core terminal state remains 109x33 rather than adopting a hidden viewer\'s size. This verifies Core viewer arbitration and remote-session recovery, not SDK frame encoding or a client-side resize result; SDK attach frame transport still requires separate black-box verification (schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b; docs/spec/scope.md; issue #3). Class C-reviewed for Core-owned size arbitration and recovery policy.',
        ),
        'crates/herdr-core/tests/remote.rs::a_viewer_back_after_a_dropped_line_does_not_take_the_size': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: the original viewer sets 120x40, the remote Core line drops, a local viewer sets 80x24, and reconnecting the original remote viewer restores output without taking size; after the local viewer detaches, the remaining viewer\'s 120x40 becomes active. These assertions verify Core active-viewer selection across federation reconnect, not SDK-owned resize arbitration or frame parsing (schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b; docs/spec/scope.md; issue #3). Class C-reviewed; cover SDK attach frame transport independently.',
        ),
        'crates/herdr-core/tests/remote.rs::a_run_or_wait_there_rides_out_a_dropped_line': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: a remote `terminal.run` remains observable after the machine line drops and returns its later output plus exit code 3; a separate `terminal.wait` then returns reason `exit` after another line drop. These are public RPC wait/result values and reconnect-spanning response delivery that need SDK black-box coverage; Core machine reconnection and remote process continuation remain server behavior (OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/tests/remote.rs::a_machine_that_drops_off_is_shown_not_waited_on_and_comes_back': (
            'c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/remote.rs: public observations show machine state connected then unreachable then connected; `terminal.list` has no remote terminal while unreachable and restores `rohan/t1` after reconnect; `terminal.read` returns `unavailable` during the outage. These machine/terminal list, state, and typed error results merit SDK black-box coverage. The restart, reconnect scheduling, and decision not to wait on the remote process are Core responsibilities rather than SDK reconnection logic (OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/src/remote/run/tests.rs::provisional_grants_survive_only_successful_or_ambiguous_launches': (
            'a3490b79cdb1c7021127c7703b1f518e7530ebde5c7dd02b6e521ae8621ccf2d',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/remote/run/tests.rs: starts two concurrent private provisional remote-run grants for one parent. Across the seven rows it passes success, two `spawn_failed` errors with `bad program`, cancellation by dropping a grant, `unavailable`, another `spawn_failed` with `the holder did not answer`, and `internal`. After the first guard resolves, the assertions keep the shared grant while the second launch is pending; only the pair of `spawn_failed`/`bad program` outcomes revokes it in this matrix. For every retained outcome, a third `RunGrant::start` returns `None`, and the existing grant remains; each row ends with `afar_runs` empty. The test does not assert whether that RPC is forwarded. `remote/run.rs` owns this reference-counted Core grant lifecycle. OpenRPC defines remote `terminal.run` and its result but no provisional-grant operation or result; SDK scope implements typed RPC and byte transport, not Core parent authorization bookkeeping (docs/spec/scope.md). Class C-reviewed for this server-internal coordination test only; public remote-run and parent/child behavior are classified as separate B cases. Do not port private grant state or this cleanup matrix into the SDK.'
        ),
        'crates/herdr-core/src/picker.rs::a_narrow_screen_shows_the_short_form_and_keeps_the_status': (
            '1928b6241a51cfb405937d71a4f48938fa18f7564ad94aa8f20d22ff4851d3c7',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/picker.rs: checks the `hc ls`/interactive picker row layout: wide output uses the full label, narrow output has the requested width, uses the short form and ellipsis while preserving the tail, and search includes the short form. These are Core CLI picker presentation and search behaviors, not RPC parameter/result, wire, or SDK behavior; the SDK has no CLI or UI responsibility (docs/spec/scope.md). Class C-reviewed for row formatting and UI filtering; do not implement a terminal picker in the SDK.'
        ),
        'crates/herdr-core/src/picker.rs::one_read_can_hold_many_keys': (
            '1928b6241a51cfb405937d71a4f48938fa18f7564ad94aa8f20d22ff4851d3c7',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/picker.rs: checks the Core picker input parser maps combined text, Tab, Enter, arrow sequences, lone Escape, UTF-8, Backspace, and other escape sequences into UI key events. This parser serves the Core interactive CLI picker, not the SDK byte-stream transport or any public RPC/wire contract (docs/spec/scope.md). Class C-reviewed for CLI key handling; the SDK does not own terminal UI input parsing.'
        ),
        'crates/herdr-core/src/picker.rs::children_sit_under_their_parent_with_guide_lines': (
            '1928b6241a51cfb405937d71a4f48938fa18f7564ad94aa8f20d22ff4851d3c7',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/picker.rs: asserts `hc ls` table layout indents children with guide characters, nests a grandchild, orders top-level rows, and presents an item whose parent is absent as a root. Terminal records and parent addresses may be returned through RPC, but the SDK does not own their CLI tree presentation (docs/spec/scope.md). Class C-reviewed for Core row ordering and tree layout, not SDK behavior.'
        ),
        'crates/herdr-core/src/picker.rs::many_children_fold_until_opened': (
            '1928b6241a51cfb405937d71a4f48938fa18f7564ad94aa8f20d22ff4851d3c7',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/picker.rs: asserts the folded layout contains the parent, its first two children, and `Row::More { parent: 0, hidden: 4 }`, counting the grandchild among the four hidden items. After opening the parent, it checks only that the layout row count equals the item count; it does not assert the rendered `4 more` text or each reopened row. This is interactive picker folding and row-count presentation, not an RPC or wire behavior (docs/spec/scope.md). Class C-reviewed; the SDK has no terminal picker UI.'
        ),
        'crates/herdr-core/src/picker.rs::colors_are_kept_but_never_matched_or_counted': (
            '1928b6241a51cfb405937d71a4f48938fa18f7564ad94aa8f20d22ff4851d3c7',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/picker.rs: verifies the CLI label formatter strips ANSI color codes for visible text, does not match escape-code digits as search content, and clips the label while retaining its color prefix. These assertions concern terminal UI rendering and search, not SDK data encoding or wire behavior (docs/spec/scope.md). Class C-reviewed; do not reproduce Core CLI ANSI formatting in the SDK.'
        ),
        'crates/herdr-core/src/picker.rs::a_match_keeps_its_parents_on_screen': (
            '1928b6241a51cfb405937d71a4f48938fa18f7564ad94aa8f20d22ff4851d3c7',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/picker.rs: asserts that filtering for a matching child retains its ancestors and that an empty query shows all rows. This is Core CLI picker filtering; the SDK may expose the underlying records but does not choose which ancestors a user interface displays (docs/spec/scope.md). Class C-reviewed for UI filtering, not SDK contract behavior.'
        ),
        'crates/herdr-core/src/picker.rs::fuzzy_matching_is_an_ordered_subsequence': (
            '1928b6241a51cfb405937d71a4f48938fa18f7564ad94aa8f20d22ff4851d3c7',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/picker.rs: checks that `rvw` matches `reviewer` as an ordered subsequence, `REV` matches `Reviewer` case-insensitively, `rt` does not match `t3  reviewer` because no `t` follows the matched `r`, and the empty query matches the example label `anything`. This is the Core CLI picker fuzzy matching rule, not a public RPC, protocol, or SDK operation (docs/spec/scope.md). Class C-reviewed; do not implement CLI search semantics in the SDK.'
        ),
        'crates/herdr-core/tests/machines.rs::a_machine_is_added_renamed_kept_and_forgotten': (
            '6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/machines.rs: `machine.add` returns the registered machine name, opaque Core ID, target, `via`, and `temporary` values; `machine.rename` changes its public name, `machine.list` exposes that name after server restart, and `machine.rm` leaves an empty machine list. Class B for SDK black-box coverage of these public machine RPC parameters/results and list/remove behavior. Exclude the CLI invocation, fake-SSH setup, and Core restart/persistence mechanism; the test does not define SSH transport bytes or a Kotlin guarantee about Core-managed storage (OpenRPC schema/hc.openrpc.json methods `machine.add`, `machine.rename`, `machine.list`, and `machine.rm`, SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).',
        ),
        'crates/herdr-core/tests/machines.rs::long_host_labels_get_short_names_and_numbered_collisions': (
            '6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/machines.rs: asserts `machine.add` returns the original untruncated `target` and requested `session`, and that an explicit duplicate produces the declared `name_taken` RPC error; these fields and error decoding are SDK-facing black-box coverage. The assertion that `machine.list` contains three entries is also SDK-facing coverage of visible add/list state. Only the exact shortened and numbered names and the policies that derive and allocate them from long labels and collisions are Core behavior not promised by OpenRPC and must not be reimplemented as SDK guarantees (schema/hc.openrpc.json method `machine.add`, SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).',
        ),
        'crates/herdr-core/tests/machines.rs::concurrent_machine_adds_allocate_names_from_the_registered_machines': (
            '6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/machines.rs: starts two concurrent Core CLI `machine add` operations behind gated fake SSH and asserts Core allocates distinct numbered names from the registered machines. The test checks distinct numbered-name allocation under a controlled process schedule, not an SDK transport or request-concurrency rule; SDK concurrency and machine.add result handling remain independent SDK coverage (schema/hc.openrpc.json method `machine.add` describes the public arguments and result but does not promise this allocator policy, SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).',
        ),
        'crates/herdr-core/tests/settings.rs::headless_size_and_history_come_from_config': (
            'df70ec82e0df3357a658d6355d2e33ead661d0e98282f986123f883e2b8d6703',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/settings.rs::headless_size_and_history_come_from_config: the test sets Core TOML `headless = "wide"`, then invokes `run --bg true` without a size argument and asserts RPC error kind `config`. Classify B for SDK `terminal.run` error decoding when the server rejects invalid configuration; do not misstate this as an invalid RPC size parameter. The separate configured-dimensions and history-retention assertions are Core configuration policy, not SDK guarantees (OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/tests/settings.rs::long_session_names_fit_in_a_socket_path_or_say_so': (
            'df70ec82e0df3357a658d6355d2e33ead661d0e98282f986123f883e2b8d6703',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/settings.rs: starts and stops Core for one HC_SESSION length, then asserts a longer session fails through the `hc ls` CLI with a socket-path diagnostic. Session-to-socket naming and platform Unix-socket path limits are Core endpoint provisioning behavior, not an SDK API or stream contract (docs/spec/scope.md and transports.md). Exclude Core path-length policy and CLI wording.',
        ),
        'crates/herdr-core/tests/settings.rs::the_socket_can_live_elsewhere': (
            'df70ec82e0df3357a658d6355d2e33ead661d0e98282f986123f883e2b8d6703',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/settings.rs::the_socket_can_live_elsewhere: the `HC_SOCKET` override branch asserts the configured socket exists and the default socket does not; the TOML-config branch asserts only that the configured socket exists. This tests Core endpoint setup, not SDK local process transport: it does not exercise SDK local process transport through `hc connect` or the arbitrary byte-stream interface (docs/spec/transports.md and scope.md).',
        ),
        'crates/herdr-core/tests/settings.rs::a_shell_looking_at_the_wrong_socket_is_told_where_the_core_is': (
            'df70ec82e0df3357a658d6355d2e33ead661d0e98282f986123f883e2b8d6703',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/settings.rs: starts Core, invokes the `hc ls` CLI with another XDG_RUNTIME_DIR, and checks the user-facing socket path plus a two-second bound. Socket discovery and fast CLI diagnostics are Core command behavior, not a Kotlin SDK RPC, byte transport, or connection guarantee (docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/settings.rs::a_core_with_other_state_leaves_a_running_core_and_its_programs_alone': (
            'df70ec82e0df3357a658d6355d2e33ead661d0e98282f986123f883e2b8d6703',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/settings.rs: starts a terminal, launches a second Core with a different state root against the same socket, and asserts the second process exits while the original PID and terminal remain live. This protects Core single-server ownership, state-root checks, and process lifecycle; it is not behavior implemented by an SDK client merely because status and terminal records are readable through RPC (issue #3; docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/settings.rs::a_label_filtered_subscriber_hears_a_terminal_leave_its_filter': (
            'df70ec82e0df3357a658d6355d2e33ead661d0e98282f986123f883e2b8d6703',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/settings.rs::a_label_filtered_subscriber_hears_a_terminal_leave_its_filter: an events.subscribe snapshot includes the matching terminal; after it leaves the filter, the labels event carries `labels.team == "blue"` and no record; when another terminal enters the filter, the event carries its address and full record/name. These are public filtered event-stream payloads that should be asserted through the SDK (schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b).',
        ),
        'crates/herdr-core/tests/settings.rs::configured_shell_runs_its_arguments_and_leaves_explicit_programs_alone': (
            'df70ec82e0df3357a658d6355d2e33ead661d0e98282f986123f883e2b8d6703',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/settings.rs::configured_shell_runs_its_arguments_and_leaves_explicit_programs_alone: the no-argument and explicit-program cases exercise `terminal.run` argv parameter shapes; the invalid and unspawnable shell cases assert the public `config` and `spawn_failed` error kinds. These parameter/error results need SDK serialization and decoding coverage. Core default-shell selection and TOML validation remain server policy, not SDK behavior (OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).',
        ),
        'crates/herdr-core/tests/exec.rs::exec_returns_exactly_what_the_program_wrote_here_and_on_a_machine': (
            '6e1f7acd8cc1af46aceac914c06042f7da0c83a938934deb9bd6669fd80eb3f7',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/exec.rs::exec_returns_exactly_what_the_program_wrote_here_and_on_a_machine: asserts local and remote machine.exec preserve large stdout and stderr byte-for-byte, including NUL and invalid UTF-8, and return the child exit code. It also exercises remote `line` and `env` inputs and asserts remote stdout is `Rohan\\n<remote HOME>\\n` with no `cwd` argument, checking both the supplied environment and the remote default working directory; a local `cwd="/"` call asserts `code == 0`, stdout `Lwo=` (base64 for slash plus newline), `timed_out=false`, and `truncated=false`; further assertions cover `spawn_failed`, no terminal record, and `machine_unknown` when Rohan targets the originating Core ID. Cover those public request/result fields and error kinds through an SDK black-box test; exclude the CLI heuristic that adapts a single argument into `line` and Core reverse-peer routing policy (OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/tests/exec.rs::a_relative_folder_there_starts_in_its_home_never_where_its_core_runs': (
            '6e1f7acd8cc1af46aceac914c06042f7da0c83a938934deb9bd6669fd80eb3f7',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/exec.rs::a_relative_folder_there_starts_in_its_home_never_where_its_core_runs: with remote Core cwd different from HOME, the CLI commands use `--on rohan --cwd app`; machine.exec prints the expected remote HOME/app path, terminal.run output contains it, and file.read returns `x\\n` from the remote file. The terminal.run CLI call adds `caller` and `wait=true`; the other two calls do not. The caller-conditioned relative-cwd behavior is specific to that terminal.run request and must not be generalized to machine.exec or file.read. These public target/working-directory inputs and observed results merit SDK black-box coverage; exclude Core CLI option parsing (schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/tests/exec.rs::exec_feeds_what_is_piped_with_stdin_flag_and_nothing_without': (
            '6e1f7acd8cc1af46aceac914c06042f7da0c83a938934deb9bd6669fd80eb3f7',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/exec.rs::exec_feeds_what_is_piped_with_stdin_flag_and_nothing_without: sends 300,000 bytes containing every byte value to local and remote machine.exec, asserting exact stdin-to-stdout preservation and successful exit when stdin forwarding is enabled, and zero input when disabled. These caller-visible request/input and binary result fields need SDK black-box coverage; cover the `code == 0` result as well as the bytes, without treating the CLI pipe implementation as an SDK contract (OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8).',
        ),
        'crates/herdr-core/tests/exec.rs::exec_ends_everything_it_started_when_it_exits_or_times_out': (
            '6e1f7acd8cc1af46aceac914c06042f7da0c83a938934deb9bd6669fd80eb3f7',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/exec.rs::exec_ends_everything_it_started_when_it_exits_or_times_out: the CLI test includes a normal successful result (output and code 0) and a timeout result with partial output. Through machine.exec, the SDK-facing result is partial output plus `timed_out`; the CLI synthesizes process exit status 124 from that field, so 124 is not an RPC contract. Cover the successful result and timeout result fields through the SDK. Detached-descendant discovery/termination, helper-held-output handling, and process-group cleanup are Core process-supervision invariants, not independent SDK obligations (OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).',
        ),
        'crates/herdr-core/tests/exec.rs::exec_ends_when_its_caller_goes_away_here_or_across_a_line': (
            '6e1f7acd8cc1af46aceac914c06042f7da0c83a938934deb9bd6669fd80eb3f7',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/exec.rs: drops plain and framed client connections while local or remote machine.exec is active, then asserts Core terminates detached child processes, including notifications sent without request IDs. This verifies Core cancellation and process cleanup on peer disconnect; SDK connection closing is covered separately, but the server-side child-lifetime policy is outside the SDK contract (issue #3; docs/spec/scope.md and protocol.md).',
        ),
        'crates/herdr-core/tests/exec.rs::a_stop_right_after_an_exec_was_given_up_waits_for_its_cleanup': (
            '6e1f7acd8cc1af46aceac914c06042f7da0c83a938934deb9bd6669fd80eb3f7',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/exec.rs: abandons an in-flight machine.exec, invokes server.stop, and asserts the detached child is gone before Core stop returns. This is Core shutdown ordering and process cleanup, not an SDK RPC encoding or client lifecycle acceptance requirement (issue #3; docs/spec/scope.md).',
        ),
        'crates/herdr-core/tests/exec.rs::exec_left_by_a_crashed_core_ends_at_its_next_start': (
            '6e1f7acd8cc1af46aceac914c06042f7da0c83a938934deb9bd6669fd80eb3f7',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/exec.rs: kills Core while machine.exec owns a detached child, starts Core again, and asserts that Core reaps the orphan. This tests server crash-recovery and process ownership; the SDK does not implement or promise Core child-process recovery (issue #3; docs/spec/scope.md and security.md).',
        ),
        'crates/herdr-core/tests/environment.rs::fresh_restart_replaces_the_base_without_losing_live_programs': (
            '4ed040f0b98c671d403c0fc1f7ef7d83d74ad409b7caa2af45e1a07f6a830afc',
            'B',
            (
                'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/environment.rs: the '
                'ordinary `server.restart` is followed by output `1|dirty`, confirming the inherited FOO environment '
                'is preserved when `environment` is omitted, as the pinned schema specifies. The final terminal PID assertion is '
                'after both ordinary and CLI fresh restarts; it does not separately prove survival immediately after '
                'the ordinary call. The later CLI `server restart --fresh` replaces the environment while the '
                'program survives, but `--fresh` is not an SDK RPC parameter. Class B for the public omitted-'
                'environment result; exclude caller-shell capture and CLI fresh-restart policy (OpenRPC '
                'SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).'
            ),
        ),
        'crates/herdr-core/tests/environment.rs::fresh_restart_without_a_running_core_uses_the_caller_environment': (
            '4ed040f0b98c671d403c0fc1f7ef7d83d74ad409b7caa2af45e1a07f6a830afc',
            'C-reviewed',
            (
                'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/environment.rs: saves a '
                'Core restart snapshot, removes the caller variable, invokes the CLI `server restart --fresh` with no '
                'Core running, and checks the newly launched program sees the current caller environment. This covers '
                'Core startup and CLI fresh-restart handoff, not SDK parameters or RPC framing; public server.restart '
                'replacement-environment behavior remains a separate SDK black-box test target and is not verified '
                'in this inventory run (OpenRPC SHA-256 '
                'bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).'
            ),
        ),
        'crates/herdr-core/tests/environment.rs::a_holder_winning_the_restart_race_restores_the_callers_environment': (
            '4ed040f0b98c671d403c0fc1f7ef7d83d74ad409b7caa2af45e1a07f6a830afc',
            'B',
            (
                'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/environment.rs: sends '
                'JSON-RPC `server.restart` with an explicit environment, expects no RPC error, observes a replacement '
                'server PID, verifies the live terminal PID is unchanged, and checks the new program sees the '
                'supplied HC_CALLER_ONLY value rather than the old HC_RESTART_VALUE. These assertions map to the '
                'public replacement-environment parameter and planned restart keeping programs alive; the '
                'holder-election race and successor launch mechanism are Core internals and are not SDK guarantees '
                '(OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).'
            ),
        ),
        'crates/herdr-core/tests/environment.rs::the_install_restart_starts_a_missing_core_without_the_callers_environment': (
            '4ed040f0b98c671d403c0fc1f7ef7d83d74ad409b7caa2af45e1a07f6a830afc',
            'C-reviewed',
            (
                'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/environment.rs: runs the '
                'packaged `scripts/restart-core.sh` with FOO_LEAK in the build shell, then asserts the started Core '
                'program does not inherit it and gets the test HOME. These are installation-script and Core '
                'child-process environment rules, not SDK RPC behavior (docs/spec/scope.md and transports.md; issue '
                '#3).'
            ),
        ),
        'crates/herdr-core/tests/environment.rs::the_install_restart_keeps_a_running_cores_environment': (
            '4ed040f0b98c671d403c0fc1f7ef7d83d74ad409b7caa2af45e1a07f6a830afc',
            'C-reviewed',
            (
                'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/environment.rs: runs the '
                'install restart script after changing the script shell environment, expects a replacement Core PID, '
                'and checks an existing-Core variable survives while FOO_LEAK does not reach the child. The '
                'script-selected Core environment and installation restart lifecycle are outside SDK responsibility; '
                'server.restart RPC environment behavior remains a separate SDK test target (docs/spec/scope.md; '
                'issue #3).'
            ),
        ),
        'crates/herdr-core/tests/environment.rs::fresh_restart_refuses_a_core_without_environment_handoff_support': (
            '4ed040f0b98c671d403c0fc1f7ef7d83d74ad409b7caa2af45e1a07f6a830afc',
            'C-reviewed',
            (
                'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/environment.rs: a fake old '
                'Core replies to `hello` with `features: []`, after which the fake peer asserts the CLI closes '
                'without sending a restart request. This proves the CLI `server restart --fresh` refusal and '
                'diagnostic only; it does not prove the peer process remains alive. Core also advertises the '
                '`restart_environment` hello feature in a separate handshake contract; preserve that SDK capability '
                'mapping without porting CLI refusal policy (crates/herdr-core/src/api.rs; issue #3; '
                'docs/spec/scope.md).'
            ),
        ),
        'crates/herdr-core/tests/environment.rs::fresh_restart_refuses_an_in_progress_handoff_without_a_socket': (
            '4ed040f0b98c671d403c0fc1f7ef7d83d74ad409b7caa2af45e1a07f6a830afc',
            'C-reviewed',
            (
                'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/environment.rs: holds '
                'Core’s private lock without a socket and expects the CLI `server restart --fresh` to fail with a '
                'startup/restart diagnostic. Lock ownership and user-facing CLI startup reporting are Core process '
                'behavior, not SDK contract (docs/spec/scope.md; issue #3).'
            ),
        ),
        'crates/herdr-core/tests/environment.rs::fresh_restart_warns_inside_a_herdr_terminal': (
            '4ed040f0b98c671d403c0fc1f7ef7d83d74ad409b7caa2af45e1a07f6a830afc',
            'C-reviewed',
            (
                'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/environment.rs: runs CLI '
                '`server restart --fresh` with HC_TERMINAL_ID and asserts success plus human warning text about '
                'restarting outside Herdr. This is terminal-context CLI guidance, not an SDK RPC result or transport '
                'behavior (docs/spec/scope.md; issue #3).'
            ),
        ),
        'crates/herdr-core/tests/environment.rs::a_replacement_environment_is_validated_before_restarting': (
            '4ed040f0b98c671d403c0fc1f7ef7d83d74ad409b7caa2af45e1a07f6a830afc',
            'B',
            (
                'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/environment.rs: directly '
                'calls JSON-RPC `server.restart` with an empty map, missing PATH, invalid key, and NUL value; each '
                'returns the public `invalid_params` error kind and leaves the Core PID unchanged. Verify request '
                'serialization, error decoding, and absence of a successful restart through the SDK; do not port '
                'Core’s environment validator implementation (schema/hc.openrpc.json SHA-256 '
                'bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).'
            ),
        ),
        'crates/herdr-core/tests/environment.rs::inherited_drive_entries_do_not_break_saving_or_restoring_environment': (
            '4ed040f0b98c671d403c0fc1f7ef7d83d74ad409b7caa2af45e1a07f6a830afc',
            'C-reviewed',
            (
                'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/environment.rs: builds a '
                'raw Unix `execve` environment containing Windows-style `=C:` entries, verifies Core does not panic '
                'at startup, and checks HC_RESTART_VALUE survives Core save/restore. The decisive assertions concern '
                'Core conversion and persistence of unusual OS environment entries; the empty restart RPC is only '
                'setup, so this is not an SDK acceptance test for ordinary server.restart environment semantics '
                '(issue #3; docs/spec/scope.md).'
            ),
        ),
        'crates/herdr-core/tests/environment.rs::a_restart_does_not_inherit_a_parent_panes_resume_token': (
            '4ed040f0b98c671d403c0fc1f7ef7d83d74ad409b7caa2af45e1a07f6a830afc',
            'C-reviewed',
            (
                'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/environment.rs: asserts '
                'OSC7577_TOKEN is absent from the Core process, saved restart snapshot, and holder process; the '
                'terminal-output assertion checks only that the stale token value does not appear in the child '
                'output, not that the variable is absent from its environment. This is Core-owned token filtering '
                'and process-isolation policy; the SDK neither '
                'launches Core-managed programs nor promises to remove that variable from server state '
                '(docs/spec/security.md and scope.md; issue #3).'
            ),
        ),
        'crates/herdr-core/tests/environment.rs::a_core_started_directly_restores_the_snapshot_before_adopting_holders': (
            '4ed040f0b98c671d403c0fc1f7ef7d83d74ad409b7caa2af45e1a07f6a830afc',
            'C-reviewed',
            (
                'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/environment.rs: edits the '
                'private restart snapshot to add a non-UTF-8 variable, starts `serve` directly, and checks restored '
                'program environment, raw holder environment, live state, stop cleanup, and snapshot deletion. These '
                'assertions target Core startup ordering, OS environment conversion, holder adoption, and snapshot '
                'lifecycle; they are not SDK RPC implementation requirements (docs/spec/scope.md and security.md; '
                'issue #3).'
            ),
        ),
        'crates/herdr-core/tests/environment.rs::invalid_or_stale_snapshots_leave_the_fresh_environment_intact': (
            '4ed040f0b98c671d403c0fc1f7ef7d83d74ad409b7caa2af45e1a07f6a830afc',
            'C-reviewed',
            (
                'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/environment.rs: mutates '
                'private restart snapshots to broken JSON, a directory, mismatched machine/boot IDs, expired/future '
                'timestamps, missing metadata, invalid keys/values, or duplicate keys; fresh startup uses the new '
                'environment. For non-directory invalid snapshots it asserts Core removes the rejected file; the '
                'directory fixture is removed by the test itself after execution. Snapshot parsing and recovery are '
                'Core storage policy, not '
                'SDK contract (docs/spec/scope.md and security.md; issue #3).'
            ),
        ),
        'crates/herdr-core/tests/environment.rs::a_failed_or_competing_start_does_not_consume_a_valid_snapshot': (
            '4ed040f0b98c671d403c0fc1f7ef7d83d74ad409b7caa2af45e1a07f6a830afc',
            'C-reviewed',
            (
                'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/environment.rs: corrupts '
                'the Core registry so direct `serve` startup fails and checks the snapshot remains; then verifies a '
                'successful start consumes it, a competing starter does not, and deliberate stop removes it. These '
                'are private Core startup race and handoff-file lifecycle assertions, not client RPC behavior '
                '(docs/spec/scope.md and security.md; issue #3).'
            ),
        ),
        'crates/herdr-core/tests/environment.rs::stop_while_down_and_startup_remove_abandoned_environment_files': (
            '4ed040f0b98c671d403c0fc1f7ef7d83d74ad409b7caa2af45e1a07f6a830afc',
            'C-reviewed',
            (
                'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/environment.rs: places '
                'saved bytes in the private restart snapshot and abandoned temporary file; stop while down removes '
                'both, and next startup removes a recreated temporary file. This is Core filesystem recovery cleanup, '
                'not SDK file RPC or transport behavior (docs/spec/scope.md; issue #3).'
            ),
        ),
        'crates/herdr-core/tests/environment.rs::an_unsavable_environment_never_blocks_restart_or_sigterm': (
            '4ed040f0b98c671d403c0fc1f7ef7d83d74ad409b7caa2af45e1a07f6a830afc',
            'C-reviewed',
            (
                'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/environment.rs: makes the '
                'private snapshot path a directory and checks Core restart still changes the PID, or SIGTERM still '
                'exits. Snapshot write failure handling and Unix signal shutdown are Core process resilience, not SDK '
                'error contract; public server.restart RPC behavior must be tested independently under ordinary valid '
                'state (docs/spec/scope.md and security.md; issue #3).'
            ),
        ),
        'crates/herdr-core/tests/environment.rs::sigterm_leaves_no_environment_for_the_next_fresh_start': (
            '4ed040f0b98c671d403c0fc1f7ef7d83d74ad409b7caa2af45e1a07f6a830afc',
            'C-reviewed',
            (
                'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/environment.rs: sends '
                'SIGTERM, waits for the Core process to exit, checks no snapshot remains, then starts Core with a '
                'fresh value and verifies a program sees it. Signal handling and snapshot cleanup are Core lifecycle '
                'internals; the test does not exercise the SDK RPC path (docs/spec/scope.md and security.md; issue '
                '#3).'
            ),
        ),
        'crates/herdr-core/tests/environment.rs::a_program_gets_no_display_whose_server_is_gone': (
            '4ed040f0b98c671d403c0fc1f7ef7d83d74ad409b7caa2af45e1a07f6a830afc',
            'C-reviewed',
            (
                'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/environment.rs: passes '
                'DISPLAY=:99999 to Core and checks `hc exec` removes it before launching a child because the display '
                'server is gone. This is Core child-process environment filtering; it is distinct from SDK '
                'display-facts negotiation and does not establish a client RPC or frame guarantee (docs/spec/scope.md '
                'and conformance.md; issue #3).'
            ),
        ),
        'crates/herdr-core/tests/environment.rs::a_display_on_another_machine_stays': (
            '4ed040f0b98c671d403c0fc1f7ef7d83d74ad409b7caa2af45e1a07f6a830afc',
            'C-reviewed',
            (
                'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/environment.rs: passes '
                'DISPLAY=otherhost:0 and checks the Core-launched program receives it unchanged. Remote X display '
                'environment policy belongs to Core and the host process; it is not the SDK display-facts or terminal '
                'stream contract (docs/spec/scope.md and conformance.md; issue #3).'
            ),
        ),
        'crates/herdr-core/src/platform/macos_bundle.rs::the_legacy_notice_reaches_stderr_once_even_before_the_core_has_started': (
            '633a5b7ab0ce123255b05c7d6a2d07753e88852bc3b78b808a78f0c0be4ff800',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_bundle.rs: calls the private legacy_notice_once helper twice with a Vec sink, checks one exact legacy upgrade notice in the captured output bytes and a Core state marker file. It does not capture process stderr. This is Core installer CLI output and local state bookkeeping, not SDK output or RPC behavior (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/src/platform/macos_bundle.rs::only_the_exact_bundle_executable_has_a_bundle_root': (
            '633a5b7ab0ce123255b05c7d6a2d07753e88852bc3b78b808a78f0c0be4ff800',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_bundle.rs: recognizes the exact `Herdr Core.app/Contents/MacOS/herdr-core` layout and rejects `/bin/herdr-core`, a mismatched executable filename, and paths with missing bundle components. This is Core installer bundle executable path recognition, not SDK path handling or a remote RPC contract (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/tests/cli_docs.rs::help_reference_and_examples_are_current': (
            'c6805696625a837f7ab35654562ef6f297b50b2a570f18055d08d3f546b45759',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/cli_docs.rs: invokes the built Core CLI help, compares the generated command reference with docs/commands.md, and checks Markdown command examples against the discovered CLI commands and flags. These assertions verify generated CLI documentation stays synchronized with shipped help; they do not test RPC serialization, results, or wire behavior exposed by the SDK (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/tests/cli_docs.rs::checker_catches_drift_without_treating_program_arguments_as_hc_flags': (
            'c6805696625a837f7ab35654562ef6f297b50b2a570f18055d08d3f546b45759',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/cli_docs.rs: supplies valid and invalid command-line text to the Markdown checker, including unknown subcommands and flags, and verifies quoted payloads and program arguments are treated as opaque rather than parsed as `hc` flags. This tests Core CLI documentation-checker behavior, not an SDK operation, RPC mapping, or wire contract (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/tests/update.rs::an_up_to_date_binary_restarts_only_an_older_running_core': (
            '4523edc9f8f6471eb63ba884f8f89d755db6480409cb3dbf8b441e28e139361e',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/update.rs: writes a local release manifest and requires an equal-version update to return `updated: false` without starting an absent Core. For fake `server.status` replies, equal, newer, and unknown running versions must not request `server.restart`; both `0.0.0` cases, including the invocation without `--version` that uses latest status, must request restart, return `restarted: true`, and then report the current package version. Every invocation reports `updated: false`. These checks are Core updater version-selection and restart policy; `update` is not an OpenRPC method. The fake status/restart exchanges drive the CLI and do not establish SDK RPC serialization or decoding behavior (docs/spec/scope.md; schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).',
        ),
        'crates/herdr-core/tests/update.rs::an_install_in_a_read_only_folder_explains_how_to_update_it': (
            '4523edc9f8f6471eb63ba884f8f89d755db6480409cb3dbf8b441e28e139361e',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/update.rs: only `server.status.installed_by == "system package manager"` is retained as B. `StatusResult.installed_by` is a public nullable/string field that distinguishes package-managed installs from replaceable plain installs; add SDK black-box decoding coverage (OpenRPC schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8). The test skips when run as root. It also checks the read-only directory, unsuccessful CLI exit, `error.kind == refused`, the exact message that `<canonical-dir>` is not writable by you, and the exact hint `update herdr-core the way it was installed (package manager, or sudo)`. Those values come from CLI stderr JSON, not a JSON-RPC error response, so they remain Core updater/CLI behavior (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/tests/update.rs::update_from_a_file_swaps_hc_and_keeps_everything_running': (
            '4523edc9f8f6471eb63ba884f8f89d755db6480409cb3dbf8b441e28e139361e',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/update.rs: Class B for the existing terminal `send` and `terminal.read` results and for `terminal.run` explicit environment/result behavior. The test observes `ENV:unset|original|unset` on the existing Core environment and `ENV:1|override|unset` for per-terminal overrides after the update. The pinned `tests/common/mod.rs::text` helper uses the CLI `read` command and extracts its JSON `text` field; it does not attach a framed stream (SHA-256 a0571f23b160eb1cf42095d43ad2c2fdc6e304d408cdb50ce58c052b0fa3b4ae). These RPC results are suitable SDK black-box checks (OpenRPC schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; S05 schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b). Exclude the updater assertions for canonical executable path, `was`/`now` prefixes, the preserved `hc` symlink, PID change, rejection of older/junk executables, and absence of `.new` files. Core updater-environment non-leakage and executable replacement are not SDK guarantees (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/tests/upgrade.rs::draft_handover_works_with_a_previous_core_in_both_directions': (
            'd12c20a44db89747258b7fdcb34f35121a75700b5bb94dd45cc5e8ec9f8f6fec',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/upgrade.rs: returns without assertions when `HC_OLD_BIN` is absent. With the prior binary, initial attach and input set up the case. After each Core swap, the test reads `terminal.get.screen` and requires the screen-fidelity metadata to be `exact`; this is not an assertion that displayed text equals `exact`. It sends `x` before the second swap, then requires sending `y` to finish within two seconds and the CLI `terminal.read` result to contain `79`. The pinned `tests/common/mod.rs::text` helper runs CLI `read` and extracts JSON `text` (SHA-256 a0571f23b160eb1cf42095d43ad2c2fdc6e304d408cdb50ce58c052b0fa3b4ae). Class B for SDK black-box coverage of `terminal.get`, `terminal.send`, and `terminal.read` results (OpenRPC schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; S05 schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b). It does not assert a new attach after restart or attach recovery. The absent legacy draft field and two-version update procedure are Core compatibility details, not SDK data-model promises (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/tests/upgrade.rs::an_old_retained_holder_restores_the_new_cores_environment_after_raw_restart': (
            'd12c20a44db89747258b7fdcb34f35121a75700b5bb94dd45cc5e8ec9f8f6fec',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/upgrade.rs: returns without assertions when `HC_OLD_BIN` is absent. With the prior binary, it calls `server.restart` through raw JSON-RPC and checks only that the reply has no `error` member; it does not validate the result object. It then observes a changed PID and verifies the existing terminal accepts input and its CLI `read` output contains `got-after`. The pinned `tests/common/mod.rs::text` helper uses CLI `read` and extracts JSON `text` (SHA-256 a0571f23b160eb1cf42095d43ad2c2fdc6e304d408cdb50ce58c052b0fa3b4ae). Class B only for SDK black-box handling of the public restart reply and terminal send/read behavior (OpenRPC schema/hc.openrpc.json methods `server.restart`, `server.status`, and `terminal.send`, SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; S05 schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b). The exact inherited environment equality, PID transition, holder-grace timing, raw holder launch, and reconnection mechanism are Core process lifecycle, not SDK guarantees; this test does not exercise an SDK reconnect (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/tests/upgrade.rs::a_materialized_or_replaced_executable_can_start_its_first_holder': (
            'd12c20a44db89747258b7fdcb34f35121a75700b5bb94dd45cc5e8ec9f8f6fec',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/upgrade.rs: both iterations install a replacement executable; one first renames the existing binary to `retired-core`. The test checks first-holder output, that the original Core PID remains current, and `holder.current == true` before killing Core with SIGKILL. It then requires recovery under a new PID, verifies `/proc/<pid>/exe` names the installed binary, and observes the terminal state as `live`. These assertions cover Linux Core holder selection, executable choice, process launch, and automatic recovery. The terminal record confirms Core recovery; no SDK RPC or stream operation owns host-process supervision. SDK disconnect/reconnect behavior remains separate (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/tests/upgrade.rs::an_update_keeps_terminals_and_machines_running': (
            'd12c20a44db89747258b7fdcb34f35121a75700b5bb94dd45cc5e8ec9f8f6fec',
            'B',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/tests/upgrade.rs: returns without assertions when `HC_OLD_BIN` is absent. With the prior binary, it restarts the local Core and checks local terminal `state: live`, `name: echo`, retained output, input, and response. It checks a finished terminal has `state: finished`, exit code 5, and output containing `finished-early`; it also checks the live terminal remains in the list. Remote assertions run only when old CLI help advertises `machine add`; they use `hc machine ls` and terminal commands to check the remote line is connected, input/output work, and communication resumes after updating the remote Core. The old-side `run` warning is checked only when the older Core lacks `--bg`; the `put`/`needs_update` assertion runs only when the older CLI lacks `put`. The pinned `tests/common/mod.rs::text` helper uses CLI `read` and extracts JSON `text` (SHA-256 a0571f23b160eb1cf42095d43ad2c2fdc6e304d408cdb50ce58c052b0fa3b4ae). Class B for SDK black-box coverage of `terminal.get`, `terminal.send`, `terminal.read`, `terminal.list`, `machine.add`, and `machine.list` behavior; `hc machine ls` maps to the RPC name `machine.list`, not `machine.ls` (OpenRPC schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; S05 schema/README.md remote-terminal and event contracts SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b). The test does not subscribe to events or attach a framed stream. Exclude executable installation/restart and the Core PID change, CLI capability checks, the old-side `run` warning, and `put` availability/error as Core updater/CLI behavior; the test does not establish an SDK Core-version compatibility matrix (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/src/platform/macos_bundle.rs::only_missing_processes_or_executables_are_safe_to_skip': (
            '633a5b7ab0ce123255b05c7d6a2d07753e88852bc3b78b808a78f0c0be4ff800',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_bundle.rs: permits skipping process executable lookup only for ESRCH and ENOENT, and rejects EPERM, EACCES, EIO, and an unknown error. This protects Core macOS process inventory before bundle reclamation; it does not define SDK transport or RPC error handling (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/src/platform/macos_bundle.rs::live_paths_include_this_process': (
            '633a5b7ab0ce123255b05c7d6a2d07753e88852bc3b78b808a78f0c0be4ff800',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_bundle.rs: enumerates macOS live executable paths and asserts the canonical current executable is present. This is Core installer process enumeration, not SDK behavior or an application-owned process API (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/src/platform/macos_bundle.rs::another_vendor_is_not_a_core_release': (
            '633a5b7ab0ce123255b05c7d6a2d07753e88852bc3b78b808a78f0c0be4ff800',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_bundle.rs: rejects `/bin/ls` as a signed Core app even when local-build allowance is enabled. This checks Core bundle code-signing identity, not SDK trust validation for the byte-stream connection (docs/spec/scope.md and security.md; issue #3).',
        ),
        'crates/herdr-core/src/platform/macos_bundle.rs::bundle_base_is_shared_by_active_retained_and_legacy_paths': (
            '633a5b7ab0ce123255b05c7d6a2d07753e88852bc3b78b808a78f0c0be4ff800',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_bundle.rs: maps active, version-retained, and legacy app bundle paths to their shared installation base. This is Core bundle installation directory selection, not SDK filesystem behavior (docs/spec/scope.md and transports.md; issue #3).',
        ),
        'crates/herdr-core/src/platform/macos_bundle.rs::atomic_activation_preserves_old_inodes_and_recovers_interrupted_slots': (
            '633a5b7ab0ce123255b05c7d6a2d07753e88852bc3b78b808a78f0c0be4ff800',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_bundle.rs: swaps staged and active bundle contents atomically, preserves the old inode in the staging slot, leaves active content unchanged after a failed activation, and retains or reclaims prior versions according to process-inventory results, including unreadable inventory. This is Core macOS bundle replacement and live process retention, not SDK update behavior or RPC semantics (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/src/platform/macos_bundle.rs::reclaim_keeps_live_bundles_and_removes_unused_ones': (
            '633a5b7ab0ce123255b05c7d6a2d07753e88852bc3b78b808a78f0c0be4ff800',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_bundle.rs: keeps a bundle containing a live executable path and removes an unused bundle directory. This is Core installer bundle reclamation, not SDK cleanup behavior or client-visible stream state (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/src/platform/macos_shutdown.rs::only_an_uncancelled_recent_shutdown_intent_arms_no_return': (
            '19d01786b111a17042ec0af61537c27071ed7a9c7d85768ee918a709a935a0ce',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_shutdown.rs: this test covers Core\'s `loginwindow` shutdown policy for restart/shutdown intents. That policy is not an SDK RPC or stream contract. The SDK transports public terminal state and reason values but does not observe Darwin shutdown notifications (docs/spec/scope.md; schema/README.md host-shutdown behavior; issue #3).',
        ),
        'crates/herdr-core/src/platform/macos_shutdown.rs::abandoned_shutdown_requests_expire': (
            '19d01786b111a17042ec0af61537c27071ed7a9c7d85768ee918a709a935a0ce',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_shutdown.rs: this test covers Core\'s process-local grace window for abandoned shutdown requests. That window is not an SDK timing or retry contract. Public terminal reason decoding remains separate SDK value coverage (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/src/platform/macos_shutdown.rs::private_loginwindow_notifications_keep_shutdown_exits_but_not_explicit_kills': (
            '19d01786b111a17042ec0af61537c27071ed7a9c7d85768ee918a709a935a0ce',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/macos_shutdown.rs: this test covers Darwin shutdown notifications and Core registry lifecycle across host shutdown and explicit kill. It reads Core\'s private registry, not SDK RPC results. Public terminal state and reason decoding remain separate SDK value tests; the SDK does not implement macOS notification policy (schema/README.md host-shutdown and kept-terminal behavior; issue #3).',
        ),
        'crates/herdr-core/src/platform/unix.rs::nofile_target_respects_hard_limit_cap_and_existing_soft_limit': (
            'eb72cdbc59cd0f746b50ab979d45527b3d524bb84e2a9c797654e6bfdf043062',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/unix.rs: checks Core\'s private RLIMIT_NOFILE startup calculation: soft 256 with an infinite hard limit becomes 8192; hard limit 1024 caps the target at 1024; soft 16384 stays above the 8192 cap; and equal soft/hard limit 256 remains 256. This does not exercise an RPC, stream, or SDK-owned resource limit; it verifies Core process setup (docs/spec/scope.md and security.md; issue #3).',
        ),
        'crates/herdr-core/src/platform/unix.rs::a_display_whose_server_is_gone_is_not_handed_out': (
            'eb72cdbc59cd0f746b50ab979d45527b3d524bb84e2a9c797654e6bfdf043062',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/unix.rs: calls the private `display_is_live` probe for a live `:1` socket in `:1`, `:1.0`, and `unix:1` forms; requires missing `:2` to be false; preserves host/TCP and localhost-forwarded displays without a local socket; observes `:1` become false after its listener closes; and on Linux treats a regular file at `X2` as a dead local socket. It does not call the environment filter. These local X11 reachability assertions are Core platform behavior, not SDK RPC or wire behavior (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/src/platform/unix.rs::an_abstract_x_socket_needs_no_filesystem_entry': (
            'eb72cdbc59cd0f746b50ab979d45527b3d524bb84e2a9c797654e6bfdf043062',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/unix.rs: creates a Linux abstract X11 socket without a filesystem entry, checks `display_is_live` for `:1` and `unix:1.0` while listening, then checks the probe returns false after listener close. It does not assert environment removal. This is Linux socket discovery for Core platform behavior, not SDK transport selection or RPC behavior (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/src/platform/unix.rs::a_full_listener_backlog_does_not_block_or_remove_a_display': (
            'eb72cdbc59cd0f746b50ab979d45527b3d524bb84e2a9c797654e6bfdf043062',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/unix.rs: sets the Wayland listener backlog to zero, queues one connection, and requires both `socket_is_live` and `wayland_is_live` to return true. It does not assert an environment mutation. This exercises Core\'s OS-level Wayland liveness probe; it is not an SDK timeout or transport contract (docs/spec/scope.md and security.md; issue #3).',
        ),
        'crates/herdr-core/src/platform/unix.rs::an_uncertain_socket_error_keeps_the_display': (
            'eb72cdbc59cd0f746b50ab979d45527b3d524bb84e2a9c797654e6bfdf043062',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/unix.rs: uses a regular file as a non-directory path component in `file/not-a-socket` and requires `wayland_is_live` to remain true for the resulting uncertain socket error. This is Core OS-level Wayland liveness handling; the test does not exercise SDK JSON-RPC error mapping or stream behavior (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/src/platform/unix.rs::a_missing_cookie_does_not_remove_a_host_display': (
            'eb72cdbc59cd0f746b50ab979d45527b3d524bb84e2a9c797654e6bfdf043062',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/unix.rs: asserts that `drop_unreachable_displays` leaves the complete environment unchanged when it contains `DISPLAY=localhost:10.0` and a nonexistent XAUTHORITY path. This is Core\'s host-forwarded display policy, not SDK display-fact serialization or wire behavior (docs/spec/scope.md; issue #3).',
        ),
        'crates/herdr-core/src/platform/unix.rs::a_wayland_listener_inherited_at_fork_closes_in_the_child': (
            'eb72cdbc59cd0f746b50ab979d45527b3d524bb84e2a9c797654e6bfdf043062',
            'C-reviewed',
            'Pinned d21484342a1431b018f41e753b328ad049983649, crates/herdr-core/src/platform/unix.rs: verifies fork succeeds, the inherited Wayland listener keeps the probe live while the child holds its descriptor, then releases the child and waits until the probe reports the endpoint is no longer live before reaping it. The test does not distinguish explicit close from close during child exit and does not assert filesystem path disappearance. These assertions cover Core process-fork descriptor lifecycle and local display probing, not SDK stream/process ownership (docs/spec/scope.md; issue #3).',
        ),
    }
    test_id = f'{path.as_posix()}::{name}'
    if test_id in SDK_EVIDENCE:
        audited_sha, reason, _ = SDK_EVIDENCE[test_id]
        if file_sha256 != audited_sha:
            return ('C-unreviewed', 'Audited decision not applied: source SHA-256 changed; individual assertion review required.')
        return ('B', reason)
    if test_id in assertion_level_core_tests:
        audited_sha, assertions = assertion_level_core_tests[test_id]
        if file_sha256 != audited_sha:
            return ('C-unreviewed', 'Audited decision not applied: source SHA-256 changed; individual assertion review required.')
        classification = 'B' if any(item[0] == 'B' for item in assertions) else 'C-reviewed'
        details = '; '.join(f'[{kind}] {assertion}: {boundary}' for kind, assertion, boundary in assertions)
        coverage = (
            'Class B assertions need Kotlin black-box coverage; C-reviewed assertions are Core-owned or CLI/test mechanics'
            if classification == 'B'
            else 'All assertions are Core-owned or CLI/test mechanics and remain outside SDK responsibility'
        )
        reason = (
            f'Pinned d21484342a1431b018f41e753b328ad049983649, {path.as_posix()}: assertion-level decisions: {details}. '
            f'{coverage} (docs/spec/scope.md; schema/hc.openrpc.json SHA-256 '
            'bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8; issue #3).'
        )
        return classification, reason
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
        source_text = f.read_text(errors='replace')
        for m in pattern.finditer(source_text):
            if not re.search(r'#\[(?:tokio::)?test(?:\s*\([^]]*\))?\s*\]', m.group('attrs')): continue
            name = m.group('name')
            ignored = re.search(r'#\[ignore(?:\s*=\s*"([^"]*)")?\]', m.group('attrs'))
            cfg = (
                file_cfgs(source_text)
                + module_cfgs(base, f)
                + inline_module_cfgs(source_text, m.start())
                + re.findall(r'#\[cfg\(([^]]+)\)\]', m.group('attrs'))
            )
            file_sha256 = hashlib.sha256(f.read_bytes()).hexdigest()
            cls, reason = classify(pathlib.PurePosixPath(rel), name, file_sha256)
            if ignored:
                ignored_reason = 'Ignored upstream test: ' + (ignored.group(1) or 'no reason stated')
                if cls in ('A', 'B', 'C-reviewed'):
                    reason = ignored_reason + '; ' + reason
                elif cls == 'C-unreviewed' and 'source SHA-256 changed' in reason:
                    reason = ignored_reason + '; ' + reason
                else:
                    reason = ignored_reason
            kotlin_test = 'not yet implemented'
            if (label == 'Core' and rel == 'crates/herdr-core/tests/m2.rs' and name in M2_CLI_NOT_APPLICABLE
                    and cls == 'C-reviewed'):
                kotlin_test = 'not applicable'
            evidence = SDK_EVIDENCE.get(f'{rel}::{name}') if label == 'Core' else None
            if evidence and file_sha256 == evidence[0]:
                kotlin_test = evidence[2]
            rows.append((label, f'{label}:{rel}::{name}', rel, name, file_sha256, cls, reason, ';'.join(cfg) or 'none', 'ignored' if ignored else 'not ignored', 'not run; inventory only', kotlin_test))

a.output.parent.mkdir(parents=True, exist_ok=True)
with a.output.open('w') as out:
    out.write('source\ttest_id\tfile\tfunction\tfile_sha256\tclass\texclusion_or_action_reason\tcfg\tignored\tupstream_result\tkotlin_test_id\n')
    for row in rows:
        out.write('\t'.join(x.replace('\t',' ').replace('\n',' ') for x in row) + '\n')
print(f'wrote {len(rows)} individually identified tests to {a.output}')
