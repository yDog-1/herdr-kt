import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from zipfile import ZipFile

RELEASE = Path(__file__).resolve().parents[1]
VERSION = '0.1.0-alpha.1'
GROUP = 'jp/ydog/herdr-kt'
ARTIFACTS = {'herdr-kt': 'jar', 'herdr-kt-jvm': 'jar', 'herdr-kt-android': 'aar'}
PAYLOAD = {
    f'{GROUP}/{artifact}/{VERSION}/{artifact}-{VERSION}{suffix}'
    for artifact, binary in ARTIFACTS.items()
    for suffix in (f'.{binary}', '.pom', '.module', '-sources.jar', '-javadoc.jar')
} | {f'{GROUP}/herdr-kt/{VERSION}/herdr-kt-{VERSION}-kotlin-tooling-metadata.json'}
ANDROID_MODULE = f'{GROUP}/herdr-kt-android/{VERSION}/herdr-kt-android-{VERSION}.module'
ANDROID_DOCS = ANDROID_MODULE.removesuffix('.module') + '-javadoc.jar'


def command(*args):
    return subprocess.run(args, capture_output=True, text=True, timeout=60)


class CentralBundleTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        tmp = tempfile.TemporaryDirectory(prefix='central-test-', dir='/tmp')
        cls.addClassCleanup(tmp.cleanup)
        cls.home = Path(tmp.name) / 'gpg'
        cls.home.mkdir(mode=0o700)
        cls.addClassCleanup(command, 'gpgconf', '--homedir', cls.home, '--kill', 'all')
        gpg = ('gpg', '--no-options', '--homedir', cls.home, '--batch', '--disable-dirmngr')
        generated = command(*gpg, '--pinentry-mode', 'loopback', '--passphrase', '',
                            '--quick-gen-key', 'Central rehearsal <local@example.invalid>',
                            'rsa2048', 'sign', '1d')
        generated.check_returncode()
        listed = command(*gpg, '--with-colons', '--list-keys')
        listed.check_returncode()
        cls.fingerprint = next(line.split(':')[9] for line in listed.stdout.splitlines()
                               if line.startswith('fpr:'))
        cls.public_home = Path(tmp.name) / 'public'
        cls.public_home.mkdir(mode=0o700)
        cls.addClassCleanup(command, 'gpgconf', '--homedir', cls.public_home, '--kill', 'all')
        public_key = Path(tmp.name) / 'public.asc'
        command(*gpg, '--output', public_key, '--armor', '--export', cls.fingerprint).check_returncode()
        command('gpg', '--no-options', '--homedir', cls.public_home, '--batch', '--disable-dirmngr',
                '--import', public_key).check_returncode()

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.candidate = self.root / 'candidate'
        for name in PAYLOAD | {f'{GROUP}/herdr-kt/maven-metadata.xml', 'unrelated.txt',
                               ANDROID_MODULE + '.sha256'}:
            path = self.candidate / 'repository' / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes((name + '\n').encode())
        for artifact, packaging in ARTIFACTS.items():
            stem = self.candidate / 'repository' / GROUP / artifact / VERSION / f'{artifact}-{VERSION}'
            Path(f'{stem}.pom').write_text(
                '<project xmlns="http://maven.apache.org/POM/4.0.0">'
                f'<groupId>jp.ydog.herdr-kt</groupId><artifactId>{artifact}</artifactId>'
                f'<version>{VERSION}</version><packaging>{packaging}</packaging></project>'
            )
            component = {'group': 'jp.ydog.herdr-kt', 'module': 'herdr-kt', 'version': VERSION}
            if artifact != 'herdr-kt':
                component['url'] = f'../../herdr-kt/{VERSION}/herdr-kt-{VERSION}.module'
            Path(f'{stem}.module').write_text(json.dumps({'component': component}))
        self.write_manifest()

    def write_manifest(self):
        result = command(sys.executable, RELEASE / 'bundle-manifest.py', 'write',
                         self.candidate, VERSION, 'true')
        self.assertEqual(result.returncode, 0, result.stderr)

    def central(self, mode, archive, *, fingerprint=None, candidate=None):
        return command(sys.executable, RELEASE / 'central-bundle.py', mode,
                       candidate or self.candidate, archive, '--gnupg-home',
                       self.home if mode == 'assemble' else self.public_home,
                       '--fingerprint', fingerprint or self.fingerprint)

    def assemble(self, archive, *, candidate=None):
        result = self.central('assemble', archive, candidate=candidate)
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_exact_payload_and_sidecars(self):
        candidate = Path(os.environ.get('CENTRAL_TEST_CANDIDATE', self.candidate))
        archive = self.root / 'central.zip'
        self.assemble(archive, candidate=candidate)
        result = self.central('check', archive, candidate=candidate)
        self.assertEqual(result.returncode, 0, result.stderr)
        with ZipFile(archive) as zipped:
            self.assertCountEqual(zipped.namelist(), [name + suffix for name in PAYLOAD
                                  for suffix in ('', '.asc', '.md5', '.sha1')])
            for name in PAYLOAD:
                original = (candidate / 'repository' / name).read_bytes()
                self.assertEqual(zipped.read(name), original, name)
                self.assertEqual(zipped.read(name + '.md5'), hashlib.md5(original).hexdigest().encode())
                self.assertEqual(zipped.read(name + '.sha1'), hashlib.sha1(original).hexdigest().encode())
        before = archive.read_bytes()
        result = self.central('assemble', archive, candidate=candidate)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(archive.read_bytes(), before)

    def test_rejects_missing_and_tampered_candidate(self):
        archive = self.root / 'central.zip'
        (self.candidate / 'repository' / ANDROID_DOCS).unlink()
        self.write_manifest()
        result = self.central('assemble', archive)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(ANDROID_DOCS, result.stderr)
        self.assertFalse(archive.exists())

        (self.candidate / 'repository' / ANDROID_DOCS).write_bytes(b'documentation')
        self.write_manifest()
        (self.candidate / 'repository' / ANDROID_MODULE).write_bytes(b'tampered')
        result = self.central('assemble', archive)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('bundle files do not match manifest', result.stderr)
        self.assertFalse(archive.exists())

    def test_rejects_mislabeled_module_even_with_updated_manifest(self):
        archive = self.root / 'central.zip'
        module = self.candidate / 'repository' / ANDROID_MODULE
        module.write_text(module.read_text().replace('jp.ydog.herdr-kt', 'jp.ydog'))
        self.write_manifest()
        result = self.central('assemble', archive)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('incorrect coordinates', result.stderr)
        self.assertFalse(archive.exists())

    def test_rejects_changed_zip_entries_and_wrong_signer(self):
        archive = self.root / 'central.zip'
        self.assemble(archive)
        wrong_fingerprint = '0' * 40
        result = self.central('check', archive, fingerprint=wrong_fingerprint)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('fingerprint', result.stderr)
        with ZipFile(archive) as zipped:
            original = {name: zipped.read(name) for name in zipped.namelist()}
        cases = (
            (ANDROID_MODULE, None, 'missing'),
            ('maven-metadata.xml', b'not a component', 'unexpected'),
            (ANDROID_MODULE, b'tampered', 'payload'),
            (ANDROID_MODULE + '.sha1', b'0' * 40, 'checksum'),
            (ANDROID_MODULE + '.asc', original[ANDROID_DOCS + '.asc'], 'signature'),
        )
        for name, data, error in cases:
            with self.subTest(name=name, error=error):
                altered = self.root / 'altered.zip'
                with ZipFile(altered, 'w') as zipped:
                    for entry, contents in original.items():
                        if entry != name:
                            zipped.writestr(entry, contents)
                    if data is not None:
                        zipped.writestr(name, data)
                result = self.central('check', altered)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(error, result.stderr)

    def test_rejects_zip_name_truncated_at_nul(self):
        archive = self.root / 'central.zip'
        self.assemble(archive)
        altered = self.root / 'altered.zip'
        with ZipFile(archive) as original, ZipFile(altered, 'w') as zipped:
            for name in original.namelist():
                zipped.writestr(name + '_extra' if name == ANDROID_MODULE else name, original.read(name))
        contents = altered.read_bytes()
        longer_name = (ANDROID_MODULE + '_extra').encode()
        self.assertEqual(contents.count(longer_name), 2)  # Local header and central directory.
        altered.write_bytes(contents.replace(longer_name, (ANDROID_MODULE + '\0extra').encode()))
        with ZipFile(altered) as zipped:
            self.assertIn(ANDROID_MODULE, zipped.namelist())
            self.assertEqual(zipped.read(ANDROID_MODULE),
                             (self.candidate / 'repository' / ANDROID_MODULE).read_bytes())

        result = self.central('check', altered)
        self.assertNotEqual(result.returncode, 0, result.stdout)
        self.assertIn('normalized ZIP entry name', result.stderr)

    def test_rejects_valid_text_signature_from_expected_primary(self):
        archive = self.root / 'central.zip'
        self.assemble(archive)
        payload = self.candidate / 'repository' / ANDROID_MODULE
        signature = self.root / 'text.asc'
        command('gpg', '--no-options', '--homedir', self.home, '--batch', '--disable-dirmngr',
                '--local-user', self.fingerprint + '!', '--armor', '--textmode', '--output', signature,
                '--detach-sign', payload).check_returncode()
        verification = command('gpg', '--no-options', '--homedir', self.public_home, '--batch',
                               '--disable-dirmngr', '--status-fd', '1', '--verify', signature, payload)
        self.assertEqual(verification.returncode, 0, verification.stderr)
        valid = next(line.split() for line in verification.stdout.splitlines()
                     if line.startswith('[GNUPG:] VALIDSIG '))
        self.assertEqual((valid[2], valid[10], valid[11]), (self.fingerprint, '01', self.fingerprint))
        altered = self.root / 'altered.zip'
        with ZipFile(archive) as original, ZipFile(altered, 'w') as zipped:
            for name in original.namelist():
                data = signature.read_bytes() if name == ANDROID_MODULE + '.asc' else original.read(name)
                zipped.writestr(name, data)

        result = self.central('check', altered)
        self.assertNotEqual(result.returncode, 0, result.stdout)
        self.assertIn('binary-document signature', result.stderr)


if __name__ == '__main__':
    unittest.main()
