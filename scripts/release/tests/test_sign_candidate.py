import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile
from textwrap import dedent

import test_central_bundle as fixture


PASSPHRASE = 'Disposable test phrase with spaces + punctuation!'


class SignCandidateTest(fixture.CandidateFixture):
    @classmethod
    def setUpClass(cls):
        temp = tempfile.TemporaryDirectory(prefix='sign-candidate-test-', dir='/tmp')
        cls.addClassCleanup(temp.cleanup)
        secret = Path(temp.name) / 'secret'
        cls.public_home = Path(temp.name) / 'public'
        for home in (secret, cls.public_home):
            home.mkdir(mode=0o700)
            cls.addClassCleanup(fixture.command, 'gpgconf', '--homedir', home, '--kill', 'all')

        def gpg(home, *args, input=None):
            return subprocess.run(
                ['gpg', '--no-options', '--homedir', home, '--batch', '--no-tty',
                 '--disable-dirmngr', *args], input=input, capture_output=True, text=True,
                timeout=60, check=True,
            ).stdout

        pinentry = ('--pinentry-mode', 'loopback', '--passphrase-fd', '0')
        gpg(secret, *pinentry, '--quick-gen-key', 'Disposable Signer <signer@example.invalid>',
            'rsa2048', 'sign', '1d', input=PASSPHRASE + '\n')
        listed = gpg(secret, '--with-colons', '--list-keys')
        cls.fingerprint = next(line.split(':')[9] for line in listed.splitlines()
                               if line.startswith('fpr:'))
        gpg(secret, *pinentry, '--quick-add-key', cls.fingerprint, 'rsa2048', 'sign', '1d',
            input=PASSPHRASE + '\n')
        listed = gpg(secret, '--with-colons', '--list-keys')
        _, cls.subkey_fingerprint = [line.split(':')[9] for line in listed.splitlines()
                                    if line.startswith('fpr:')]
        cls.armored_key = gpg(secret, *pinentry, '--armor', '--export-secret-keys',
                              cls.fingerprint, input=PASSPHRASE + '\n')
        gpg(cls.public_home, '--import', input=gpg(secret, '--armor', '--export', cls.fingerprint))

    def setUp(self):
        super().setUp()
        self.write_candidate(fixture.VERSION)
        self.archive = self.root / 'central.zip'
        self.digest = hashlib.sha256((self.candidate / 'manifest.json').read_bytes()).hexdigest()

    def sign(self, *, version=fixture.VERSION, fingerprint=None, passphrase=PASSPHRASE, env=None):
        result = subprocess.run(
            ['bash', '-x', fixture.RELEASE / 'sign-candidate.sh', self.candidate, version,
             self.archive, self.digest], capture_output=True, text=True, timeout=80,
            env={**os.environ, **(env or {}), 'GNUPGHOME': str(self.public_home),
                 'RELEASE_GPG_PRIVATE_KEY': self.armored_key,
                 'RELEASE_GPG_PASSPHRASE': passphrase,
                 'RELEASE_GPG_FINGERPRINT': fingerprint or self.fingerprint},
        )
        output = result.stdout + result.stderr
        self.assertFalse('BEGIN PGP PRIVATE KEY' in output or passphrase in output,
                         'Signing credentials appeared in diagnostics')
        return result

    def test_signs_retained_candidate_and_verifies_with_public_key_only(self):
        signed = self.sign()
        self.assertEqual(signed.returncode, 0, signed.stderr)
        self.assertEqual(signed.stdout, 'Release signing: signed bundle verified\n')
        checked = fixture.command(sys.executable, fixture.RELEASE / 'central-bundle.py', 'check',
                                  self.candidate, self.archive, '--version', fixture.VERSION,
                                  '--gnupg-home', self.public_home, '--fingerprint', self.fingerprint)
        self.assertEqual(checked.returncode, 0, checked.stderr)
        self.assertIn('16 signed components', checked.stdout)
        keys = fixture.command('gpg', '--no-options', '--homedir', self.public_home, '--batch',
                               '--with-colons', '--list-secret-keys')
        self.assertEqual(keys.returncode, 0, keys.stderr)
        self.assertNotIn('sec:', keys.stdout)

    def test_public_only_check_must_pass_before_final_zip_appears(self):
        proof = self.root / 'public-check-observed'
        python = self.root / 'python3'
        python.write_text(f'#!{sys.executable}\n' + dedent(f'''\
            import os
            from pathlib import Path
            import subprocess
            import sys

            args = sys.argv[1:]
            if Path(args[0]).name == 'central-bundle.py' and args[1] == 'check':
                home = args[args.index('--gnupg-home') + 1]
                listed = subprocess.run(['gpg', '--no-options', '--homedir', home, '--batch',
                                         '--with-colons', '--list-secret-keys'], capture_output=True,
                                        text=True, timeout=15, check=True)
                if 'sec:' in listed.stdout or Path({str(self.archive)!r}).exists():
                    raise RuntimeError('check had a secret key or final ZIP already existed')
                Path({str(proof)!r}).touch()
                Path(args[3]).write_bytes(b'Corrupt ZIP before real public-only verification')
            os.execv(sys.executable, [sys.executable, *args])
            '''))
        python.chmod(0o700)
        result = self.sign(env={'PATH': f'{self.root}:{os.environ["PATH"]}'})
        self.assert_rejected(result, 'public-key-only bundle verification failed')
        self.assertTrue(proof.exists(), 'separate check did not run without secrets before publication')
        self.assertEqual(result.stdout, '')

    def test_rejects_modified_manifest_bytes_even_when_valid_json(self):
        manifest = self.candidate / 'manifest.json'
        manifest.write_bytes(manifest.read_bytes() + b'\n')
        self.assert_rejected(self.sign(), 'manifest SHA-256 mismatch')

    def test_rejects_invalid_candidate_without_forwarding_preflight_output(self):
        marker = 'CANDIDATE-FILENAME-MUST-NOT-REACH-SIGNING-LOGS'
        # Keep the independently pinned manifest bytes intact; the helper rejects the added symlink.
        (self.candidate / marker).symlink_to('manifest.json')
        result = self.sign()
        self.assertNotIn(marker, result.stdout)
        self.assertNotIn(marker, result.stderr)
        self.assertEqual(result.stdout, '')
        self.assert_rejected(result, 'Release signing: candidate preflight failed\n')

    def test_rejects_wrong_version(self):
        self.assert_rejected(self.sign(version=fixture.NEXT_PREVIEW), 'candidate preflight failed')

    def test_rejects_mismatched_primary_fingerprint(self):
        for fingerprint in ('0' * 40, self.subkey_fingerprint):
            with self.subTest(fingerprint=fingerprint):
                self.assert_rejected(self.sign(fingerprint=fingerprint), 'primary fingerprint')

    def test_rejects_wrong_passphrase_without_publishing(self):
        self.assert_rejected(self.sign(passphrase='Incorrect disposable phrase!'), 'signing failed')

    def assert_rejected(self, result, diagnostic):
        self.assertNotEqual(result.returncode, 0, result.stdout)
        self.assertIn(diagnostic, result.stderr)
        self.assertFalse(self.archive.exists())
