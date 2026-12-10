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
