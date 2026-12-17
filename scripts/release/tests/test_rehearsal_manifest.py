import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

RELEASE = Path(__file__).resolve().parents[1]
SCRIPT = RELEASE / 'rehearsal-manifest.py'
VERSION = '0.0.0-alpha.0'


class RehearsalManifestTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.bundle = Path(temp.name) / 'candidate'
        self.record = Path(temp.name) / 'rehearsal.json'
        self.env = dict(os.environ, GITHUB_REPOSITORY='example/herdr-kt', GITHUB_REF='refs/heads/main',
                        GITHUB_SHA='a' * 40, GITHUB_RUN_ID='123', GITHUB_RUN_ATTEMPT='1',
                        GITHUB_JOB='candidate')

    def command(self, *args, env=None):
        return subprocess.run([sys.executable, SCRIPT, *args], env=self.env if env is None else env,
                              capture_output=True, text=True)

    def make_bundle(self, version=VERSION):
        for artifact, binary in [('herdr-kt', 'jar'), ('herdr-kt-jvm', 'jar'), ('herdr-kt-android', 'aar')]:
            base = self.bundle / 'repository' / 'jp/ydog/herdr-kt' / artifact / version
            base.mkdir(parents=True)
            for extension in ('pom', 'module', binary):
                (base / f'{artifact}-{version}.{extension}').write_text(artifact)
        self.write_bundle_manifest(version)
        self.assert_success(self.command('record', version, self.bundle, self.record))

    def write_bundle_manifest(self, version=VERSION):
        subprocess.run([sys.executable, RELEASE / 'bundle-manifest.py', 'write', self.bundle,
                        version, 'true'], check=True)

    def assert_success(self, result):
        self.assertEqual(result.returncode, 0, result.stderr)

    def assert_rejected(self, result, reason):
        self.assertNotEqual(result.returncode, 0, result.stdout)
        self.assertIn(reason, result.stderr)

    def test_candidate_version_is_a_concrete_prerelease_or_canonical_zero_major_release(self):
        for version in (VERSION, '2.3.4-rc.2', '1.2.3-7', '0.0.0', '0.12.3', f"0.1.{'9' * 76}"):
            with self.subTest(version=version):
                self.assert_success(self.command('validate-version', version))
        for version in ('1.0.0', '1.0.0+rc.1', '0.1.0-SNAPSHOT', '0.1.0-rc.SnapShot',
                        '0.01.0-rc', '0.1.0-rc.01', '0.1.0-rc+build', '0.1.0-rc\n',
                        '0.1.0-rc/extra', '0.1.0-rc; touch owned', '',
                        '00.1.0', '0.01.0', '0.1.00', '0.1.0+build', 'v0.1.0',
                        '0.1.0\n', '0.1.٢', f"0.1.{'9' * 77}", f"0.1.0-{'a' * 75}"):
            with self.subTest(version=version):
                self.assert_rejected(self.command('validate-version', version), 'non-SNAPSHOT prerelease')

    def test_records_and_verifies_stable_zero_major_bundle(self):
        version = '0.12.3'
        self.make_bundle(version)
        self.assertEqual(json.loads(self.record.read_text())['version'], version)
        self.assert_success(self.command('verify', version, self.bundle, self.record))

    def test_retained_bundle_and_identity(self):
        self.make_bundle()
        data = json.loads(self.record.read_text())
        self.assertEqual(data['commit'], 'a' * 40)
        self.assertEqual(data['core']['commit'], 'd21484342a1431b018f41e753b328ad049983649')
        self.assert_success(self.command('verify', VERSION, self.bundle, self.record))
        self.assert_rejected(self.command('verify', VERSION, self.bundle, self.record,
                                          env=dict(self.env, GITHUB_RUN_ATTEMPT='2')), 'rehearsal identity')
        self.assert_rejected(self.command('verify', '0.0.0-alpha.1', self.bundle, self.record),
                             'expected an Android bundle for')
        self.assert_rejected(self.command('record', VERSION, self.bundle, self.record), 'File exists')

    def test_changed_payload_even_with_rewritten_bundle_manifest(self):
        self.make_bundle()
        aar = next(self.bundle.rglob('*.aar'))
        aar.write_text('different AAR')
        self.assert_rejected(self.command('verify', VERSION, self.bundle, self.record),
                             'bundle files do not match manifest')
        self.write_bundle_manifest()
        self.assert_rejected(self.command('verify', VERSION, self.bundle, self.record),
                             'rehearsal identity')


if __name__ == '__main__':
    unittest.main()
