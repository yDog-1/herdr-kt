import os
import socket
import subprocess
import sys
import tempfile
import threading
import unittest
from pathlib import Path

HELPER = Path(__file__).with_name('android-ssh-readiness.py')


class ReadinessTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.adb = Path(self.tmp.name) / 'adb'
        self.adb.write_text('''#!/usr/bin/env python3
import os, socket, sys, time
args = sys.argv[1:]
assert args[:7] == ['-H', '127.0.0.1', '-P', '5038', '-s', 'emulator-15620', 'shell']
if os.environ.get('FAKE_HANG'):
    time.sleep(10)
if 'route' in args:
    print('SECRET unrelated route credential')
    if os.environ.get('FAKE_ROUTE_DENIED'):
        print('RTNETLINK answers: Permission denied', file=sys.stderr)
        sys.exit(1)
    sys.exit(0)
if os.environ.get('FAKE_LIE'):
    sys.exit(0)
try:
    s = socket.create_connection(('127.0.0.1', int(args[-1])), timeout=.2)
    s.close()
except OSError:
    reason = os.environ.get('FAKE_CONNECT_ERROR', 'Connection refused')
    print(f'SECRET raw tcp error: {reason}', file=sys.stderr)
    sys.exit(1)
''')
        self.adb.chmod(0o755)
        self.listener = socket.socket()
        self.listener.bind(('127.0.0.1', 0))
        self.port = self.listener.getsockname()[1]
        self.addCleanup(self.listener.close)

    def run_helper(self, mode, seconds='1', **env):
        return subprocess.run([sys.executable, str(HELPER), mode, str(self.port), seconds,
                               str(self.adb), '5038', 'emulator-15620'],
                              capture_output=True, text=True, timeout=5,
                              env={**os.environ, **env})

    def test_host_waits_until_listener_and_fails_if_missing(self):
        result = self.run_helper('host', '.3')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('host SSH listen deadline', result.stderr)
        self.listener.listen()
        self.assertEqual(self.run_helper('host').returncode, 0)

    def test_guest_requires_real_connect_and_sanitizes_failures(self):
        result = self.run_helper('guest', '.4')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('guest TCP', result.stderr)
        self.assertIn('connection refused', result.stderr)
        self.assertNotIn('SECRET', result.stderr + result.stdout)
        self.listener.listen()
        result = self.run_helper('guest')
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_route_lookup_denial_is_distinct_from_guest_network_unreachable(self):
        result = self.run_helper('guest', '.5', FAKE_ROUTE_DENIED='1',
                                 FAKE_CONNECT_ERROR='Network is unreachable')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('route lookup not permitted', result.stderr)
        self.assertIn('network unreachable', result.stderr)
        self.assertNotIn('SECRET', result.stderr + result.stdout)

    def test_guest_rejects_probe_that_always_succeeds(self):
        self.listener.listen()
        result = self.run_helper('guest', '.4', FAKE_LIE='1')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('control', result.stderr)

    def test_hung_adb_is_bounded(self):
        result = self.run_helper('guest', '.3', FAKE_HANG='1')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('deadline', result.stderr)

    def test_guest_succeeds_when_listener_appears_before_deadline(self):
        timer = threading.Timer(.25, self.listener.listen)
        timer.start()
        self.addCleanup(timer.join)
        result = self.run_helper('guest', '2')
        self.assertEqual(result.returncode, 0, result.stderr)


if __name__ == '__main__':
    unittest.main()
