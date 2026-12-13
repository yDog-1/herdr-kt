#!/usr/bin/env python3
"""Add the eight keyword-B rows to the three decision fragments.

Each entry is an assertion-level decision bound to the containing-file SHA by
the fragment's top-level sha256. Idempotent: rerunning replaces the entries.
"""
import json
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]
FRAGMENTS = ROOT / '.audit/issue3-remaining90'

DECISIONS = {
    'keep': {
        'expected_tests': 19,
        'tests': {
            'pending_programs_refuse_input_and_attach_and_can_be_killed': {
                'name_checked': (
                    'name says pending programs refuse input and attach and can be killed; the body '
                    'asserts all four input RPCs are refused while the replacement is pending, the kill '
                    'result is finished/killed, and terminal.get keeps reason killed after the queued '
                    'replacement resumes; it does not assert attach detaches, the kill CLI exit status, '
                    'or the JSON-RPC error code'
                ),
                'markers': [
                    {
                        'class': 'B',
                        'assertion': (
                            'terminal.send, terminal.keys, terminal.interrupt, and terminal.attach fail '
                            'with error kind `unavailable` while the replacement shell is still pending '
                            '(assert_pending_input, called at line 230, asserts line 220)'
                        ),
                        'boundary': 'public error-kind decoding for four RPC methods while a kept replacement is claimed',
                        'helpers': [230],
                    },
                    {
                        'class': 'C-reviewed',
                        'assertion': (
                            'the same errors carry the message text `lost, waiting for its new shell` '
                            '(assert_pending_input, called at line 230, asserts line 221)'
                        ),
                        'boundary': 'Core diagnostic message text, not an SDK string promise',
                        'helpers': [230],
                    },
                    {
                        'class': 'B',
                        'assertion': 'terminal.kill reports state `finished`',
                        'boundary': 'public terminal.kill result state decoding',
                        'lines': [240],
                    },
                    {
                        'class': 'B',
                        'assertion': 'terminal.kill reports reason `killed`',
                        'boundary': 'public terminal.kill result reason decoding',
                        'lines': [241],
                    },
                    {
                        'class': 'B',
                        'assertion': (
                            'terminal.get keeps reason `killed` after the queued replacement is resumed, '
                            'so it does not revive the record'
                        ),
                        'boundary': 'public terminal.get reason decoding after a kill',
                        'lines': [243],
                    },
                ],
                'helper_calls': [
                    {
                        'helper': 'paused_replacement',
                        'lines': [229],
                        'check': (
                            'builds a kept terminal whose replacement shell is paused before it spawns '
                            'and waits until the record is claimed; arrangement, its only assert is the '
                            '30 s claim timeout'
                        ),
                    },
                    {
                        'helper': 'assert_pending_input',
                        'lines': [230],
                        'check': (
                            'opens a framed connection and calls terminal.send, terminal.keys, '
                            'terminal.interrupt, and terminal.attach, requiring error kind `unavailable` '
                            '(B) and the lost-shell message (C-reviewed)'
                        ),
                    },
                    {
                        'helper': 'json',
                        'lines': [236],
                        'check': 'terminal.kill returns the JSON result whose state and reason are asserted',
                    },
                ],
            },
        },
    },
    'machines': {
        'expected_tests': 17,
        'tests': {
            'localized_windows_shells_connect_to_an_installed_core': {
                'name_checked': (
                    'name says localized Windows shells connect to an installed core; the body repeats '
                    'machine.add returning the remote core id for three localized `sh not found` '
                    'messages, but does not assert which probe line ran, the localized text, or the '
                    'installed version'
                ),
                'markers': [
                    {
                        'class': 'B',
                        'assertion': (
                            'machine.add returns the remote Core public server.status core.id as the '
                            'machine id for each of three localized `sh not found` messages'
                        ),
                        'boundary': 'public machine.add result id and remote server.status core.id decoding',
                        'lines': [158],
                    },
                ],
                'helper_calls': [
                    {
                        'helper': 'json',
                        'lines': [157],
                        'check': 'machine.add returns the JSON result whose id is asserted',
                    },
                    {
                        'helper': 'json',
                        'lines': [159],
                        'check': 'the remote session server.status supplies the expected core.id',
                    },
                ],
            },
            'an_ssh_connection_failure_does_not_try_the_windows_line': {
                'name_checked': (
                    'name says an SSH connection failure does not try the Windows line; the body asserts '
                    'error kind unreachable, the timeout message suffix, and a single dial for both the '
                    'HC_SSH wrapper and `--via`; it does not observe the Windows line directly and the '
                    'one dial is the only retry evidence'
                ),
                'markers': [
                    {
                        'class': 'B',
                        'assertion': (
                            'machine.add fails with public error kind `unreachable` when the SSH dial '
                            'fails, for both the HC_SSH wrapper and `--via`'
                        ),
                        'boundary': 'public machine.add error-kind decoding of the declared `unreachable` kind',
                        'lines': [203],
                    },
                    {
                        'class': 'C-reviewed',
                        'assertion': 'the error message ends with the SSH `Connection timed out` text',
                        'boundary': 'Core diagnostic message text relayed from the SSH client, not an SDK string promise',
                        'lines': [204],
                    },
                    {
                        'class': 'C-reviewed',
                        'assertion': 'the fake SSH wrapper is dialed exactly once, so Core does not retry the Windows line',
                        'boundary': 'Core SSH dial and retry policy plus test fixture file state',
                        'lines': [205],
                    },
                ],
                'helper_calls': [
                    {
                        'helper': 'err',
                        'lines': [202],
                        'check': 'machine.add fails and returns the JSON error object whose kind and message are asserted',
                    },
                ],
            },
        },
    },
    'windows': {
        'expected_tests': 42,
        'tests': {
            'an_update_that_cannot_finish_puts_everything_back': {
                'name_checked': (
                    'name says an update that cannot finish puts everything back; the body asserts the '
                    'update fails and the old herdr-core.exe, hc.exe, and conpty file remain and hc still '
                    'runs; every assertion is installer rollback, which has no SDK RPC'
                ),
                'markers': [
                    {
                        'class': 'C-reviewed',
                        'assertion': 'the CLI update exits unsuccessfully when a file is held open',
                        'boundary': 'Core CLI `hc update` process exit status',
                        'lines': [324],
                    },
                    {
                        'class': 'C-reviewed',
                        'assertion': 'herdr-core.exe is rolled back to the old build',
                        'boundary': 'Core installer file rollback',
                        'lines': [325],
                    },
                    {
                        'class': 'C-reviewed',
                        'assertion': 'hc.exe is rolled back to the old build',
                        'boundary': 'Core installer file rollback',
                        'lines': [326],
                    },
                    {
                        'class': 'C-reviewed',
                        'assertion': 'the conpty bundle file is restored',
                        'boundary': 'Core installer bundle layout',
                        'lines': [327],
                    },
                    {
                        'class': 'C-reviewed',
                        'assertion': 'hc --version still runs after the rollback',
                        'boundary': 'Core CLI executable integrity',
                        'lines': [328],
                    },
                ],
                'helper_calls': [],
            },
            'attach_types_non_ascii_text_unchanged': {
                'name_checked': (
                    'name says attach types non-ASCII text unchanged; the body asserts the inner program '
                    'read the line and exited 0, and that the file holds 233 for é in code page 437; it '
                    'does not inspect the SDK wire bytes, only the program result Core produced'
                ),
                'markers': [
                    {
                        'class': 'B',
                        'assertion': (
                            'terminal.wait on the inner terminal reports exit_code 0 after the non-ASCII '
                            'line was typed through the outer attach'
                        ),
                        'boundary': 'public terminal.wait result exit_code after terminal.send of non-ASCII text',
                        'lines': [345],
                    },
                    {
                        'class': 'B',
                        'assertion': 'the inner program read é as code page 437 byte 233, so the character arrived unchanged',
                        'boundary': (
                            'public terminal.send text fidelity through attach; 233 is the CP437 code the '
                            'Windows console uses, not an SDK encoding promise'
                        ),
                        'lines': [346],
                    },
                ],
                'helper_calls': [
                    {
                        'helper': 'json',
                        'lines': [344],
                        'check': 'terminal.wait returns the JSON result whose exit_code is asserted',
                    },
                ],
            },
            'connect_answers_a_caller_that_is_done_sending': {
                'name_checked': (
                    'name says connect answers a caller that is done sending; the body asserts one reply '
                    'per request id after stdin ends, no output when nothing was sent, no reply for a '
                    'notification or blank line, a null-id error for malformed JSON, and a reply for a '
                    'final line without a newline; it does not assert the Windows console path specifically'
                ),
                'markers': [
                    {
                        'class': 'B',
                        'assertion': 'each stdin form, a pipe and a file, gets one reply with id 1 after the input ends',
                        'boundary': 'line-framed JSON-RPC request/reply discipline on the public session transport',
                        'lines': [473],
                        'helpers': [469, 470],
                    },
                    {
                        'class': 'B',
                        'assertion': 'the reply carries the public doc.get result version',
                        'boundary': 'public doc.get result field decoding',
                        'lines': [474],
                        'helpers': [469, 470],
                    },
                    {
                        'class': 'B',
                        'assertion': 'no reply is written when the input ends before any request is read',
                        'boundary': 'public session behavior: no output without a request',
                        'lines': [477],
                        'helpers': [477],
                    },
                    {
                        'class': 'B',
                        'assertion': (
                            'a notification, a blank line, and a malformed line produce ids [1, null, 2]: '
                            'the notification and blank line get no reply, the malformed line gets the '
                            'null-id JSON-RPC error, and the final request without a trailing newline '
                            'still gets id 2'
                        ),
                        'boundary': 'public JSON-RPC envelope: notification and blank-line suppression, parse error with null id, final line answered',
                        'lines': [484],
                        'helpers': [482],
                    },
                    {
                        'class': 'B',
                        'assertion': 'a subscription or a framed hello still gets its own id-3 reply',
                        'boundary': 'public JSON-RPC reply for events.subscribe and hello before the stream ends',
                        'lines': [493],
                        'helpers': [490],
                    },
                    {
                        'class': 'C-reviewed',
                        'assertion': 'the hc connect CLI process exits successfully in every case',
                        'boundary': 'Core CLI process exit status',
                        'helpers': [469, 470, 477, 482, 490],
                    },
                ],
                'helper_calls': [
                    {
                        'helper': 'json',
                        'lines': [463],
                        'check': 'server.start arrangement; its result is not asserted',
                    },
                    {
                        'helper': 'connect_once',
                        'lines': [469],
                        'check': 'pipes one request line and returns the reply lines; also asserts the CLI exit status',
                    },
                    {
                        'helper': 'connect_once',
                        'lines': [470],
                        'check': 'feeds the same request from a file and returns the reply lines; also asserts the CLI exit status',
                    },
                    {
                        'helper': 'connect_once',
                        'lines': [477],
                        'check': 'runs with null stdin and returns its output; also asserts the CLI exit status',
                    },
                    {
                        'helper': 'connect_once',
                        'lines': [482],
                        'check': 'feeds request, notification, blank, malformed, and final request lines; also asserts the CLI exit status',
                    },
                    {
                        'helper': 'connect_once',
                        'lines': [490],
                        'check': 'feeds a subscription or framed hello and returns the first reply line; also asserts the CLI exit status',
                    },
                ],
            },
            'run_waits_and_returns_the_output_and_exit_code': {
                'name_checked': (
                    'name says run waits and returns the output and exit code; the body asserts stdout '
                    'contains hello and the CLI exits 3; it reads the CLI stdout and process status, not '
                    'the typed terminal.run result'
                ),
                'markers': [
                    {
                        'class': 'B',
                        'assertion': 'the CLI run prints the program output containing `hello`',
                        'boundary': 'public terminal.run output text observed through CLI stdout',
                        'lines': [621],
                    },
                    {
                        'class': 'C-reviewed',
                        'assertion': "the CLI run exits with the program's code 3",
                        'boundary': 'Core CLI process exit status, not the typed WaitResult.exit_code',
                        'lines': [622],
                    },
                ],
                'helper_calls': [],
            },
            'attach_types_into_the_program_and_detaches_on_its_key': {
                'name_checked': (
                    'name says attach types into the program and detaches on its key; the body asserts '
                    'the typed line reached the inner program, the outer attach ends on ctrl+\\, read '
                    'shows detached, no query reply leaked, and the inner stays live; the typed-line and '
                    'finished checks are wait_until conditions, not assert statements'
                ),
                'markers': [
                    {
                        'class': 'B',
                        'assertion': 'terminal.read of the inner terminal shows the line typed through the outer attach (wait_until condition at line 989)',
                        'boundary': 'public terminal.read text after terminal.keys into an attach terminal',
                        'helpers': [989],
                    },
                    {
                        'class': 'B',
                        'assertion': 'terminal.get reports the outer attach terminal state finished after ctrl+\\ (wait_until condition at line 991)',
                        'boundary': 'public terminal.get state decoding after the detach key',
                        'helpers': [991],
                    },
                    {
                        'class': 'B',
                        'assertion': 'terminal.read of the outer terminal contains the Core `detached` notice',
                        'boundary': 'public terminal.read text after detach; the word itself is Core-generated, not an SDK string promise',
                        'lines': [992],
                    },
                    {
                        'class': 'C-reviewed',
                        'assertion': 'no terminal query reply (`[6;` or `^[`) reached the inner program',
                        'boundary': 'Core attach reply filtering and escape rendering, not an SDK guarantee',
                        'lines': [994],
                    },
                    {
                        'class': 'B',
                        'assertion': 'terminal.get reports the inner terminal state live after the outer attach detaches',
                        'boundary': 'public terminal.get state decoding; detach does not end the program',
                        'lines': [995],
                    },
                ],
                'helper_calls': [
                    {
                        'helper': 'wait_until',
                        'lines': [989],
                        'check': 'waits until terminal.read of the inner terminal shows the typed line; its only assert is the 20 s timeout',
                    },
                    {
                        'helper': 'json',
                        'lines': [991],
                        'check': 'terminal.get of the outer terminal supplies the state inside the wait_until condition',
                    },
                    {
                        'helper': 'wait_until',
                        'lines': [991],
                        'check': 'waits until terminal.get reports the outer attach finished; its only assert is the 20 s timeout',
                    },
                ],
            },
        },
    },
}


def main():
    for stem, addition in DECISIONS.items():
        path = FRAGMENTS / f'{stem}.fragment.json'
        fragment = json.loads(path.read_text())
        for name, decision in addition['tests'].items():
            fragment['tests'][name] = decision
        fragment['expected_tests'] = addition['expected_tests']
        path.write_text(json.dumps(fragment, indent=1, ensure_ascii=False) + '\n')
        print(f'{stem}: {len(fragment["tests"])} tests, expected {fragment["expected_tests"]}')


if __name__ == '__main__':
    sys.exit(main())
