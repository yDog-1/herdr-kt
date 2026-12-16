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
NEXT_PREVIEW = '0.1.0-alpha.2'


def stem(artifact, version):
    return f'{GROUP}/{artifact}/{version}/{artifact}-{version}'


def payload_names(version):
    return {
        stem(artifact, version) + suffix
        for artifact, binary in ARTIFACTS.items()
        for suffix in (f'.{binary}', '.pom', '.module', '-sources.jar', '-javadoc.jar')
    } | {stem('herdr-kt', version) + '-kotlin-tooling-metadata.json'}


ANDROID_MODULE = stem('herdr-kt-android', VERSION) + '.module'
ANDROID_DOCS = ANDROID_MODULE.removesuffix('.module') + '-javadoc.jar'


def command(*args):
    return subprocess.run(args, capture_output=True, text=True, timeout=60)


class CandidateFixture(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.candidate = self.root / 'candidate'

    def write_candidate(self, version):
        repo = self.candidate / 'repository'
        for name in payload_names(version) | {f'{GROUP}/herdr-kt/maven-metadata.xml', 'unrelated.txt',
                                              stem('herdr-kt-android', version) + '.module.sha256'}:
            path = repo / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes((name + '\n').encode())
        for artifact, packaging in ARTIFACTS.items():
            name = stem(artifact, version)
            (repo / (name + '.pom')).write_text(
                '<project xmlns="http://maven.apache.org/POM/4.0.0">'
                f'<groupId>jp.ydog.herdr-kt</groupId><artifactId>{artifact}</artifactId>'
                f'<version>{version}</version><packaging>{packaging}</packaging></project>'
            )
            component = {'group': 'jp.ydog.herdr-kt', 'module': 'herdr-kt', 'version': version}
            variants = [{'files': [{'name': Path(name).name + f'.{packaging}',
                                     'url': Path(name).name + f'.{packaging}'}]}]
            if artifact == 'herdr-kt':
                for variant in ('herdr-kt-jvm', 'herdr-kt-android'):
                    variants.append({'available-at': {
                        'group': component['group'], 'module': variant, 'version': version,
                        'url': f'../../{variant}/{version}/{variant}-{version}.module',
                    }})
            else:
                component['url'] = f'../../herdr-kt/{version}/herdr-kt-{version}.module'
            (repo / (name + '.module')).write_text(json.dumps({'component': component, 'variants': variants}))
        self.write_manifest(version)

    def write_manifest(self, version=VERSION):
        result = command(sys.executable, RELEASE / 'bundle-manifest.py', 'write',
                         self.candidate, version, 'true')
        self.assertEqual(result.returncode, 0, result.stderr)


class UnsignedPreflightTest(CandidateFixture):
    def preflight(self, version=None):
        return command(sys.executable, RELEASE / 'central-bundle.py', 'preflight', self.candidate,
                       *([] if version is None else ['--version', version]))

    def test_preflights_second_preview_without_signing_options_or_writes(self):
        self.write_candidate(NEXT_PREVIEW)
        files = {p: p.read_bytes() for p in self.root.rglob('*') if p.is_file()}
        result = self.preflight(NEXT_PREVIEW)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn(f'{NEXT_PREVIEW}', result.stdout)
        self.assertIn('16 unsigned components', result.stdout)
        self.assertEqual({p: p.read_bytes() for p in self.root.rglob('*') if p.is_file()}, files)

    def test_preflights_stable_semver_with_build_metadata(self):
        version = '1.0.0+build.42'
        self.write_candidate(version)
        result = self.preflight(version)
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_rejects_missing_unsafe_and_non_exact_versions(self):
        self.write_candidate(NEXT_PREVIEW)
        for version, error in ((None, '--version'), ('../0.1.0', 'non-SNAPSHOT SemVer'),
                               ('0.1.0-sNaPsHoT', 'non-SNAPSHOT SemVer'),
                               ('01.1.0', 'non-SNAPSHOT SemVer'),
                               ('0.1.0-alpha.02', 'non-SNAPSHOT SemVer'),
                               (VERSION, f'expected retained {VERSION}')):
            with self.subTest(version=version):
                result = self.preflight(version)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(error, result.stderr)

    def test_rejects_off_version_coordinates_and_variant_references(self):
        self.write_candidate(NEXT_PREVIEW)
        repo = self.candidate / 'repository'
        android_stem = stem('herdr-kt-android', NEXT_PREVIEW)
        root_module = stem('herdr-kt', NEXT_PREVIEW) + '.module'
        for name, old, wrong, error in (
            (android_stem + '.pom', f'<version>{NEXT_PREVIEW}', f'<version>{VERSION}', 'coordinates'),
            (android_stem + '.module', f'"version": "{NEXT_PREVIEW}"', f'"version": "{VERSION}"', 'coordinates'),
            (android_stem + '.module', f'../../herdr-kt/{NEXT_PREVIEW}/', f'../../herdr-kt/{VERSION}/', 'coordinates'),
            (root_module, f'../../herdr-kt-jvm/{NEXT_PREVIEW}/', f'../../herdr-kt-jvm/{VERSION}/', 'variant'),
            (root_module, f'"module": "herdr-kt-jvm", "version": "{NEXT_PREVIEW}"',
             f'"module": "herdr-kt-jvm", "version": "{VERSION}"', 'variant'),
            (root_module, f'"url": "herdr-kt-{NEXT_PREVIEW}.jar"',
             f'"url": "herdr-kt-{VERSION}.jar"', 'variant'),
        ):
            with self.subTest(name=name, wrong=wrong):
                path = repo / name
                original = path.read_text()
                self.assertIn(old, original)
                path.write_text(original.replace(old, wrong))
                self.write_manifest(NEXT_PREVIEW)
                result = self.preflight(NEXT_PREVIEW)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(error, result.stderr)
                self.assertIn(name, result.stderr)
                path.write_text(original)

    def test_rejects_missing_platform_variant_reference(self):
        self.write_candidate(NEXT_PREVIEW)
        module = self.candidate / 'repository' / (stem('herdr-kt', NEXT_PREVIEW) + '.module')
        metadata = json.loads(module.read_text())
        metadata['variants'] = [variant for variant in metadata['variants']
                                if variant.get('available-at', {}).get('module') != 'herdr-kt-android']
        module.write_text(json.dumps(metadata))
        self.write_manifest(NEXT_PREVIEW)
        result = self.preflight(NEXT_PREVIEW)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('missing variant', result.stderr)
        self.assertIn('herdr-kt-android', result.stderr)

    def test_rejects_tampering_unexpected_retained_files_and_missing_payload(self):
        self.write_candidate(NEXT_PREVIEW)
        jar = self.candidate / 'repository' / (stem('herdr-kt-jvm', NEXT_PREVIEW) + '-javadoc.jar')
        original = jar.read_bytes()
        unexpected = jar.with_suffix('.extra')
        for path, data in ((jar, b'tampered'), (unexpected, b'unlisted')):
            with self.subTest(path=path):
                path.write_bytes(data)
                result = self.preflight(NEXT_PREVIEW)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn('bundle files do not match manifest', result.stderr)
                path.unlink()
                jar.write_bytes(original)
        jar.unlink()
        self.write_manifest(NEXT_PREVIEW)
        result = self.preflight(NEXT_PREVIEW)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('missing Central component', result.stderr)
        self.assertIn(jar.name, result.stderr)


class CentralBundleTest(CandidateFixture):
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
        super().setUp()
        self.write_candidate(VERSION)

    def central(self, mode, archive, *, fingerprint=None, candidate=None, version=VERSION):
        return command(sys.executable, RELEASE / 'central-bundle.py', mode,
                       candidate or self.candidate, archive, '--gnupg-home',
                       self.home if mode == 'assemble' else self.public_home,
                       '--fingerprint', fingerprint or self.fingerprint,
                       *([] if version is None else ['--version', version]))

    def assemble(self, archive, *, candidate=None, version=VERSION):
        result = self.central('assemble', archive, candidate=candidate, version=version)
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_exact_payload_and_sidecars(self):
        candidate = Path(os.environ.get('CENTRAL_TEST_CANDIDATE', self.candidate))
        version = os.environ['CENTRAL_TEST_VERSION'] if candidate != self.candidate else VERSION
        self.assert_signed_bundle(candidate, version)

    def test_signs_and_checks_the_explicit_second_preview(self):
        self.candidate = self.root / 'next'
        self.write_candidate(NEXT_PREVIEW)
        archive = self.assert_signed_bundle(self.candidate, NEXT_PREVIEW)
        result = self.central('check', archive, version=VERSION)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(f'expected retained {VERSION}', result.stderr)

    def test_signed_commands_require_an_independent_version(self):
        archive = self.root / 'central.zip'
        with self.subTest(mode='assemble', version=None):
            result = self.central('assemble', archive, version=None)
            self.assertEqual(result.returncode, 2, result.stdout + result.stderr)
            self.assertIn('--version', result.stderr)
            self.assertFalse(archive.exists())
        checked = self.assert_signed_bundle(self.candidate, VERSION)
        for mode, target in (('assemble', self.root / 'new.zip'), ('check', checked)):
            for version, error in ((None, '--version'), (NEXT_PREVIEW, f'expected retained {NEXT_PREVIEW}')):
                with self.subTest(mode=mode, version=version):
                    result = self.central(mode, target, version=version)
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn(error, result.stderr)
        self.assertFalse((self.root / 'new.zip').exists())

    def test_signed_check_rejects_unsigned_payload_zip(self):
        archive = self.root / 'unsigned.zip'
        with ZipFile(archive, 'w') as zipped:
            for name in payload_names(VERSION):
                zipped.write(self.candidate / 'repository' / name, name)
        result = self.central('check', archive)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('missing', result.stderr)
        self.assertIn(ANDROID_MODULE + '.asc', result.stderr)

    def assert_signed_bundle(self, candidate, version):
        archive = self.root / 'central.zip'
        self.assemble(archive, candidate=candidate, version=version)
        result = self.central('check', archive, candidate=candidate, version=version)
        self.assertEqual(result.returncode, 0, result.stderr)
        payload = payload_names(version)
        with ZipFile(archive) as zipped:
            self.assertCountEqual(zipped.namelist(), [name + suffix for name in payload
                                  for suffix in ('', '.asc', '.md5', '.sha1')])
            for name in payload:
                original = (candidate / 'repository' / name).read_bytes()
                self.assertEqual(zipped.read(name), original, name)
                self.assertEqual(zipped.read(name + '.md5'), hashlib.md5(original).hexdigest().encode())
                self.assertEqual(zipped.read(name + '.sha1'), hashlib.sha1(original).hexdigest().encode())
        before = archive.read_bytes()
        result = self.central('assemble', archive, candidate=candidate, version=version)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(archive.read_bytes(), before)
        return archive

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
