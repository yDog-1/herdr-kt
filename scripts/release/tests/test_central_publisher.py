import base64
import hashlib
import http.client
import importlib.util
import io
import json
import ssl
import sys
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from email import policy
from email.parser import BytesParser
from pathlib import Path
from unittest.mock import patch
from zipfile import ZipFile

SCRIPT = Path(__file__).resolve().parents[1] / 'central-publisher.py'
VERSION = '0.12.3'
HISTORICAL_VERSION = '0.1.0-alpha.2'
DEPLOYMENT = '28570f16-da32-4c14-bd2e-c1acc0782365'
OTHER_ID = '28570f16-da32-4c14-bd2e-c1acc0782366'
NAME = 'herdr-kt-0.12.3'
GROUP = 'jp.ydog.herdr-kt'
ARTIFACTS = ('herdr-kt', 'herdr-kt-jvm', 'herdr-kt-android')
PURLS = [f'pkg:maven/{GROUP}/{artifact}@{VERSION}' for artifact in ARTIFACTS]
ANDROID_AAR_PURL = f'pkg:maven/{GROUP}/herdr-kt-android@{VERSION}?type=aar'
API = '/api/v1/publisher'
STATUS = f'{API}/status?id={DEPLOYMENT}'
PROMOTE = f'{API}/deployment/{DEPLOYMENT}'
TOKEN_NAME = 'CENTRAL_TOKEN_BASE64'
USERNAME = 'mock-user'
PASSWORD = 'mock-pass:💿z'


def encode_token(value):
    return base64.b64encode(value).decode('ascii')


TOKEN = encode_token(f'{USERNAME}:{PASSWORD}'.encode('utf-8'))
BEARER = f'Bearer {TOKEN}'
REAL_HTTPS_CONNECTION = http.client.HTTPSConnection


def status(state='VALIDATED', *, include_purls=True, **changes):
    response = dict(deploymentId=DEPLOYMENT, deploymentName=NAME, deploymentState=state)
    if include_purls:
        response['purls'] = PURLS
    response.update(changes)
    return 200, json.dumps(response).encode()


def fixture_entries(version=VERSION):
    entries = {}
    for artifact in ARTIFACTS:
        binary = '.aar' if artifact == 'herdr-kt-android' else '.jar'
        stem = f'jp/ydog/herdr-kt/{artifact}/{version}/{artifact}-{version}'
        suffixes = [binary, '.pom', '.module', '-sources.jar', '-javadoc.jar']
        if artifact == 'herdr-kt':
            suffixes.append('-kotlin-tooling-metadata.json')
        for suffix in suffixes:
            for sidecar in ('', '.md5', '.sha1', '.asc'):
                name = stem + suffix + sidecar
                # The real offline signature check is separate. Tests never sign or use a key.
                entries[name] = f'fixture content for {name}'.encode()
    return entries


class Response(io.BytesIO):
    def __init__(self, code, data):
        super().__init__(data)
        self.status = code


class PublisherTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.responses = []
        self.requests = []
        self.start_patch(patch.dict('os.environ', {TOKEN_NAME: TOKEN}, clear=True))
        self.start_patch(patch('socket.create_connection', side_effect=AssertionError('No network in tests')))
        self.assertTrue(SCRIPT.is_file(), 'Central Publisher CLI entry point is missing')
        spec = importlib.util.spec_from_file_location('central_publisher', SCRIPT)
        self.cli = importlib.util.module_from_spec(spec)
        with patch.object(sys, 'path', [str(SCRIPT.parent), *sys.path]):
            spec.loader.exec_module(self.cli)
        self.start_patch(patch.object(self.cli.time, 'sleep'))
        self.start_patch(patch.object(self.cli.http.client, 'HTTPSConnection', self.connect))
        self.zip_args = self.archive(fixture_entries())

    def start_patch(self, patcher):
        patcher.start()
        self.addCleanup(patcher.stop)

    def connect(self, host, *, timeout, context=None):
        test = self
        self.assertIn(host, ('central.sonatype.com', 'repo.maven.apache.org'))
        self.assertGreater(timeout, 0)

        class Connection:
            def request(self, method, path, body=None, headers=None):
                test.requests.append((host, method, path, headers, body))

            def getresponse(self):
                test.assertTrue(test.responses, 'Unexpected HTTP request')
                response = test.responses.pop(0)
                if isinstance(response, Exception):
                    raise response
                return Response(*response)

            def close(self):
                pass

        return Connection()

    def archive(self, entries):
        archive = self.root / 'artifact.zip'
        with ZipFile(archive, 'w') as zipped:
            for name, contents in entries.items():
                zipped.writestr(name, contents)
        return [str(archive), hashlib.sha256(archive.read_bytes()).hexdigest()]

    def invoke(self, *args, ok=True):
        out, err = io.StringIO(), io.StringIO()
        with redirect_stdout(out), redirect_stderr(err):
            try:
                code = self.cli.main(list(args))
            except SystemExit as exit:
                code = exit.code
        if ok:
            self.assertEqual(code, 0, err.getvalue())
        else:
            self.assertNotEqual(code, 0)
            self.assertEqual(out.getvalue(), '')
        for secret in (USERNAME, 'mock-pass', TOKEN):
            self.assertNotIn(secret, out.getvalue() + err.getvalue())
        return out.getvalue(), err.getvalue()

    def assert_portal(self, *paths):
        self.assertEqual([(host, method, path, headers['Authorization'])
                          for host, method, path, headers, _ in self.requests],
                         [('central.sonatype.com', 'POST', path, BEARER) for path in paths])

    def test_stage_posts_exact_checked_bytes_as_user_managed_and_returns_id_without_polling(self):
        self.responses.append((201, DEPLOYMENT.encode()))
        out, _ = self.invoke('stage', VERSION, *self.zip_args)
        self.assertEqual(out, DEPLOYMENT + '\n')
        self.assert_portal(f'{API}/upload?name={NAME}&publishingType=USER_MANAGED')
        _, _, _, headers, body = self.requests[0]
        message = BytesParser(policy=policy.default).parsebytes(
            b'Content-Type: ' + headers['Content-Type'].encode() + b'\r\n\r\n' + body)
        part, = message.iter_parts()
        self.assertEqual(part.get_content_type(), 'application/octet-stream')
        self.assertEqual(part.get_param('name', header='content-disposition'), 'bundle')
        self.assertTrue(part.get_filename().endswith('.zip'))
        self.assertEqual(part.get_payload(decode=True), Path(self.zip_args[0]).read_bytes())

    def test_stage_rejects_bad_hash_wrong_version_unexpected_paths_and_unsigned_zip(self):
        for version, archive, digest in (
            (VERSION, self.zip_args[0], '0' * 64),
            (VERSION, self.zip_args[0], 'not-a-digest'),
            ('0.12.4', *self.zip_args),
        ):
            with self.subTest(version=version, digest=digest):
                self.invoke('stage', version, archive, digest, ok=False)
        entries = fixture_entries()
        self.invoke('stage', VERSION, *self.archive(dict(entries, **{'../../extra': b'no'})), ok=False)
        self.invoke('stage', VERSION,
                    *self.archive({name: data for name, data in entries.items() if not name.endswith('.asc')}),
                    ok=False)
        self.assertEqual(self.requests, [])

    def test_portal_commands_reject_non_release_versions_before_requests(self):
        for version in (HISTORICAL_VERSION, '0.1.0-alpha.1', '0.1.0-alpha.3', '0.1.0-alpha.02',
                        '0.1.0-SNAPSHOT', '1.0.0', '1.2.3', '00.1.0', '0.01.0', '0.1.00',
                        '0.1.0+build', 'v0.1.0', '0.1.0\n', '0.1.٢', f"0.{'1' * 77}.0"):
            zip_args = self.archive(fixture_entries(version))
            for command, args, responses in (
                ('stage', zip_args, [(201, DEPLOYMENT.encode())]),
                ('wait-validated', [DEPLOYMENT], [status()]),
                ('promote', [DEPLOYMENT], [status(), (204, b'')]),
                ('wait-published', [DEPLOYMENT], [status('PUBLISHED')]),
            ):
                with self.subTest(version=version, command=command):
                    self.responses[:] = responses
                    self.requests.clear()
                    self.invoke(command, version, *args, ok=False)
                    self.assertEqual(self.requests, [])

    def test_stage_accepts_80_character_release_version(self):
        version = f"0.{'1' * 76}.0"
        self.responses.append((201, DEPLOYMENT.encode()))
        self.invoke('stage', version, *self.archive(fixture_entries(version)))
        self.assert_portal(f'{API}/upload?name=herdr-kt-{version}&publishingType=USER_MANAGED')

    def test_invalid_id_fails_before_requests(self):
        for deployment in ('not-a-uuid', DEPLOYMENT.upper(), DEPLOYMENT + '/extra'):
            self.invoke('promote', VERSION, deployment, ok=False)
        self.assertEqual(self.requests, [])

    def test_missing_token_never_falls_back_to_legacy_credentials(self):
        legacy = {'CENTRAL_TOKEN_USERNAME': USERNAME, 'CENTRAL_TOKEN_PASSWORD': PASSWORD}
        for env in ({}, legacy, {**legacy, TOKEN_NAME: 'not-a-token'}):
            with self.subTest(names=sorted(env)), patch.dict('os.environ', env, clear=True):
                _, err = self.invoke('stage', VERSION, *self.zip_args, ok=False)
                self.assertIn(TOKEN_NAME, err)
                self.assertEqual(self.requests, [])

    def test_invalid_token_stops_every_portal_command_with_one_safe_diagnostic(self):
        invalid = {
            'empty': '',
            'prefixed': BEARER,
            'single quoted': f"'{TOKEN}'",
            'double quoted': f'"{TOKEN}"',
            'leading space': ' ' + TOKEN,
            'trailing newline': TOKEN + '\n',
            'embedded tab': TOKEN[:4] + '\t' + TOKEN[4:],
            'url safe': TOKEN.replace('+', '-').replace('/', '_'),
            'missing padding': TOKEN.rstrip('='),
            'extra padding': TOKEN + '=',
            'nonzero pad bits': 'YWJjOmR=',  # Canonical encoding of b'abc:d' is YWJjOmQ=.
            'environment surrogate': 'synthetic-malformed\udcff',
            'invalid UTF-8': encode_token(b'example:invalid-\xff'),
            'missing separator': encode_token(b'delimiter-free'),
            'empty username': encode_token(b':example'),
            'empty password': encode_token(b'example:'),
            'username space': encode_token(b'example user:example-pass'),
            'password unicode space': encode_token('example-user:example\u00a0pass'.encode()),
            'username NUL': encode_token(b'example\x00user:example-pass'),
            'password C1 control': encode_token('example-user:example\u0080pass'.encode()),
        }
        for reason, value in invalid.items():
            with self.subTest(reason=reason), patch.dict('os.environ', {TOKEN_NAME: value}):
                for command, args in (('stage', self.zip_args), ('wait-validated', [DEPLOYMENT]),
                                      ('promote', [DEPLOYMENT]), ('wait-published', [DEPLOYMENT])):
                    with self.subTest(command=command):
                        _, err = self.invoke(command, VERSION, *args, ok=False)
                        self.assertEqual(err, 'central-publisher: set CENTRAL_TOKEN_BASE64 to the exact '
                                              'Portal token in canonical base64\n')
                        self.assertEqual(self.requests, [])

    def test_uncertain_upload_is_never_retried_and_reports_only_safe_diagnostics(self):
        private = 'untrusted-response-or-exception-detail'
        for reply, diagnostic in (
            (TimeoutError(private), 'HTTPS request failed or timed out'),
            (http.client.BadStatusLine(private), 'HTTPS request failed or timed out'),
            ((401, private.encode()), 'HTTP status 401'),
            ((403, f'{private} {BEARER} {PASSWORD}'.encode()), 'HTTP status 403'),
            ((503, private.encode()), 'HTTP status 503'),
            ((302, private.encode()), 'HTTP status 302'),
            ((202, DEPLOYMENT.encode()), 'HTTP status 202'),
            ((201, private.encode()), 'invalid deployment UUID'),
            ((201, b'\xff' + private.encode()), 'invalid deployment UUID'),
            ((201, json.dumps({'deploymentId': DEPLOYMENT}).encode()), 'invalid deployment UUID'),
            ((201, b''), 'invalid deployment UUID'),
            ((201, private.encode() * 10), 'HTTP response too large or incomplete'),
        ):
            with self.subTest(diagnostic=diagnostic):
                self.requests.clear()
                self.responses[:] = [reply]
                _, err = self.invoke('stage', VERSION, *self.zip_args, ok=False)
                self.assertIn(diagnostic, err)
                self.assertIn('may already exist', err)
                self.assertIn('inspect Portal, do not retry', err)
                self.assertNotIn(private, err)
                self.assertNotIn(DEPLOYMENT, err)
                self.assert_portal(f'{API}/upload?name={NAME}&publishingType=USER_MANAGED')

    def test_wait_validated_polls_without_publishing(self):
        self.responses[:] = [status('PENDING', purls=[]), status('VALIDATING'), status(purls=PURLS[::-1])]
        self.invoke('wait-validated', VERSION, DEPLOYMENT)
        self.assert_portal(STATUS, STATUS, STATUS)

    def test_wait_validated_polls_through_in_progress_diagnostics(self):
        errors = {'synthetic-component': ['synthetic validation diagnostic']}
        for pending_errors in (errors, None, ['synthetic validation diagnostic']):
            with self.subTest(errors=pending_errors):
                self.requests.clear()
                self.responses[:] = [status('PENDING', include_purls=False, errors=pending_errors),
                                     status('VALIDATING', purls=[], errors=errors), status()]
                _, err = self.invoke('wait-validated', VERSION, DEPLOYMENT)
                self.assertIn('PENDING', err)
                self.assertIn('VALIDATING', err)
                self.assertNotIn('synthetic validation diagnostic', err)
                self.assert_portal(STATUS, STATUS, STATUS)

    def test_validation_diagnostics_do_not_extend_the_poll_deadline(self):
        now = 0

        def advance(seconds):
            nonlocal now
            now += seconds

        errors = {'synthetic-component': ['synthetic validation diagnostic']}
        self.responses[:] = [status('VALIDATING', errors=errors), status()]
        with patch.object(self.cli, 'POLL_TIMEOUT', 1), \
                patch.object(self.cli.time, 'monotonic', lambda: now), \
                patch.object(self.cli.time, 'sleep', advance):
            _, err = self.invoke('wait-validated', VERSION, DEPLOYMENT, ok=False)
        self.assertIn('timed out waiting for VALIDATED', err)
        self.assert_portal(STATUS)

    def test_authenticated_connection_does_not_honor_inherited_ssl_keylog_file(self):
        keylog = self.root / 'tls-keylog'
        contexts = []

        def inspect_tls(host, **kwargs):
            # Construction runs stdlib TLS configuration but does not connect.
            with patch.object(http.client, 'HTTPSConnection', REAL_HTTPS_CONNECTION):
                connection = REAL_HTTPS_CONNECTION(host, **kwargs)
            contexts.append(connection._context)
            connection.close()
            return self.connect(host, **kwargs)

        self.responses[:] = [status()]
        with patch.dict('os.environ', {'SSLKEYLOGFILE': str(keylog)}), \
                patch.object(http.client, 'HTTPSConnection', inspect_tls):
            self.invoke('wait-validated', VERSION, DEPLOYMENT)
        context, = contexts
        self.assertIsNone(context.keylog_filename)
        self.assertFalse(keylog.exists())
        self.assertEqual(context.verify_mode, ssl.CERT_REQUIRED)
        self.assertTrue(context.check_hostname)
        self.assert_portal(STATUS)

    def test_promote_accepts_portals_additional_android_aar_purl(self):
        self.responses[:] = [status(purls=[ANDROID_AAR_PURL, *PURLS]), (204, b'')]
        self.invoke('promote', VERSION, DEPLOYMENT)
        self.assert_portal(STATUS, PROMOTE)

    def test_promote_fresh_validated_same_id_exactly_once(self):
        self.responses[:] = [status(errors={}), (204, b'')]
        self.invoke('promote', VERSION, DEPLOYMENT)
        self.assert_portal(STATUS, PROMOTE)

    def test_promote_refuses_unsafe_status_without_posting_publish(self):
        bad = [status(state) for state in ('PENDING', 'VALIDATING', 'PUBLISHING', 'PUBLISHED', 'FAILED', 'UNKNOWN')]
        bad += [status(deploymentId=OTHER_ID), status(deploymentName='central.zip'),
                status(errors={'mock-user': ['mock-pass']}), status(errors=[]), status(errors=None),
                status('VALIDATING', errors={'mock-user': ['mock-pass']}, purls=[]),
                status(purls=PURLS[:2]), status(purls=PURLS + PURLS[1:]),
                status(purls=PURLS + [ANDROID_AAR_PURL] * 2),
                status(purls=PURLS + [ANDROID_AAR_PURL.replace('type=aar', 'type=jar')]),
                status(purls=PURLS + [ANDROID_AAR_PURL.replace(VERSION, '0.1.0-alpha.3')]),
                status(purls=PURLS + [PURLS[1] + '?type=aar']),
                status(purls=PURLS + [ANDROID_AAR_PURL + '&classifier=sources']),
                status(purls=[purl.replace(VERSION, '0.1.0-alpha.3') for purl in PURLS]),
                status(purls=[PURLS[0], PURLS[1], 'pkg:maven/some.other/foreign@0.1.0-alpha.2']),
                (200, b'{"deploymentState":"FAILED","deploymentState":"VALIDATED"}'),
                (200, b'not-json mock-pass'), (401, b'mock-user mock-pass')]
        for reply in bad:
            with self.subTest(reply=reply):
                self.requests.clear()
                self.responses[:] = [reply]
                self.invoke('promote', VERSION, DEPLOYMENT, ok=False)
                self.assert_portal(STATUS)

    def test_uncertain_promote_is_never_retried(self):
        for reply in (TimeoutError('mock-pass'), (502, b'mock-pass'), (307, b'https://example.invalid')):
            self.requests.clear()
            self.responses[:] = [status(), reply]
            _, err = self.invoke('promote', VERSION, DEPLOYMENT, ok=False)
            self.assertIn('do not retry', err)
            self.assert_portal(STATUS, PROMOTE)

    def test_wait_published_never_posts_publish(self):
        self.responses[:] = [status(), status('PUBLISHING'), status('PUBLISHED')]
        self.invoke('wait-published', VERSION, DEPLOYMENT)
        self.assert_portal(STATUS, STATUS, STATUS)
        self.assertEqual([headers.get('User-Agent') for _, _, _, headers, _ in self.requests],
                         ['herdr-kt-central-publisher/1'] * 3)

    def test_wait_published_continues_after_acknowledged_promotion_with_publishing_errors(self):
        errors = {'synthetic-component': ['synthetic publishing diagnostic']}
        for publishing in (status('PUBLISHING', errors=errors, include_purls=False),
                           status('PUBLISHING', errors=errors, purls=[]),
                           status('PUBLISHING', errors=errors)):
            with self.subTest(publishing=publishing):
                self.requests.clear()
                self.responses[:] = [status('VALIDATING'), status(), status(), (204, b''),
                                     publishing, status('PUBLISHED', errors={})]
                self.invoke('wait-validated', VERSION, DEPLOYMENT)
                self.invoke('promote', VERSION, DEPLOYMENT)
                self.invoke('wait-published', VERSION, DEPLOYMENT)
                self.assert_portal(STATUS, STATUS, STATUS, PROMOTE, STATUS, STATUS)

    def test_wait_validated_rejects_unsafe_status_without_polling_again(self):
        errors = {'synthetic-component': ['synthetic validation diagnostic']}
        bad = {
            'failed': (status('FAILED', errors={}, include_purls=False), 'FAILED'),
            'validated with errors': (status(errors=errors), 'VALIDATED'),
            'validated with invalid errors': (status(errors=None), 'not an object'),
            'publishing with errors': (status('PUBLISHING', errors=errors), 'PUBLISHING'),
            'wrong ID': (status('PENDING', errors=errors, deploymentId=OTHER_ID), 'expected deployment ID'),
            'wrong name': (status('PENDING', errors=errors, deploymentName='central.zip'), 'expected deployment ID'),
            'wrong coordinates': (status('VALIDATING', errors=errors, purls=PURLS[:2]), 'expected release components'),
            'unknown state': (status('synthetic validation diagnostic', errors=errors), 'unrecognized'),
            'invalid JSON': (status('VALIDATING', errors=float('nan')), 'invalid Portal status JSON'),
        }
        for reason, (reply, diagnostic) in bad.items():
            with self.subTest(reason=reason):
                self.requests.clear()
                self.responses[:] = [reply, status()]
                _, err = self.invoke('wait-validated', VERSION, DEPLOYMENT, ok=False)
                self.assertIn(diagnostic, err)
                self.assertNotIn('synthetic validation diagnostic', err)
                self.assert_portal(STATUS)

    def test_wait_published_rejects_unsafe_status_without_polling_again(self):
        errors = {'synthetic-component': ['synthetic publishing diagnostic']}
        bad = {
            'failed': status('FAILED', errors=errors, include_purls=False),
            'unexpected state': status('VALIDATING', purls=[]),
            'validated with errors': status(errors=errors),
            'published with errors': status('PUBLISHED', errors=errors),
            'published without purls': status('PUBLISHED', include_purls=False),
            'published with wrong purls': status('PUBLISHED', purls=PURLS[:2]),
            'wrong ID': status('PUBLISHING', errors=errors, purls=[], deploymentId=OTHER_ID),
            'wrong name': status('PUBLISHING', errors=errors, purls=[], deploymentName='central.zip'),
            'wrong coordinates': status('PUBLISHING', errors=errors, purls=PURLS[:2]),
            'malformed purls': status('PUBLISHING', errors=errors, purls=None),
            'malformed errors': status('PUBLISHING', errors=[], purls=[]),
            'malformed JSON': status('PUBLISHING', errors={'bad': float('nan')}, purls=[]),
            'oversized errors': status('PUBLISHING', errors={'bad': 'a' * (128 * 1024)}, purls=[]),
        }
        for reason, reply in bad.items():
            with self.subTest(reason=reason):
                self.requests.clear()
                self.responses[:] = [reply, status('PUBLISHED')]
                _, err = self.invoke('wait-published', VERSION, DEPLOYMENT, ok=False)
                self.assertNotIn('synthetic publishing diagnostic', err)
                self.assert_portal(STATUS)

    def test_wait_published_times_out_with_only_status_requests(self):
        now = 0

        def advance(seconds):
            nonlocal now
            now += seconds

        self.responses[:] = [status('PUBLISHING', errors={'synthetic-component': ['diagnostic']}, purls=[])]
        with patch.object(self.cli, 'POLL_TIMEOUT', 1), \
                patch.object(self.cli.time, 'monotonic', lambda: now), \
                patch.object(self.cli.time, 'sleep', advance):
            _, err = self.invoke('wait-published', VERSION, DEPLOYMENT, ok=False)
        self.assertIn('timed out waiting for PUBLISHED', err)
        self.assert_portal(STATUS)

    def test_public_verifies_payload_and_signatures_and_retries_only_missing_files(self):
        entries = {name: data for name, data in sorted(fixture_entries().items())
                   if not name.endswith(('.sha1', '.md5'))}
        first = next(iter(entries))
        self.responses[:] = [(404, b'not yet'), *((200, data) for data in list(entries.values())[1:]),
                             (200, entries[first])]
        with patch.dict('os.environ', {}, clear=True):
            self.invoke('verify-public', VERSION, *self.zip_args)
        self.assertEqual([(method, f'https://{host}{path}') for host, method, path, _, _ in self.requests],
                         [('GET', f'https://repo.maven.apache.org/maven2/{name}') for name in [*entries, first]])
        self.assertTrue(all('Authorization' not in headers for _, _, _, headers, _ in self.requests))

    def test_public_accepts_historical_alpha_for_unauthenticated_readback(self):
        entries = fixture_entries(HISTORICAL_VERSION)
        paths = sorted(name for name in entries if not name.endswith(('.sha1', '.md5')))
        self.responses[:] = [(200, entries[name]) for name in paths]
        with patch.dict('os.environ', {}, clear=True):
            self.invoke('verify-public', HISTORICAL_VERSION, *self.archive(entries))
        self.assertEqual([(host, method, path) for host, method, path, _, _ in self.requests],
                         [('repo.maven.apache.org', 'GET', f'/maven2/{name}') for name in paths])
        self.assertTrue(all('Authorization' not in headers for _, _, _, headers, _ in self.requests))

    def test_public_rejects_changed_bytes_or_redirects_without_retry(self):
        for reply in ((200, b'wrong bytes'), (302, b'https://example.invalid')):
            self.requests.clear()
            self.responses[:] = [reply]
            self.invoke('verify-public', VERSION, *self.zip_args, ok=False)
            _, _, _, headers, _ = self.requests[0]
            self.assertEqual(len(self.requests), 1)
            self.assertNotIn('Authorization', headers)


if __name__ == '__main__':
    unittest.main()
