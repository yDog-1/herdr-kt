import json
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).with_name('detect.py')

def git(repo, *args):
    return subprocess.check_output(['git', '-C', str(repo), *args], text=True).strip()

class DetectionTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.core = self.repo('core')
        self.app = self.repo('app')
        self.commit(self.core, {'schema/hc.openrpc.json': '{"methods": []}\n', 'schema/README.md': 'wire\n', 'crates/herdr-core/tests/m0.rs': 'test\n'})
        self.core_pin = git(self.core, 'rev-parse', 'HEAD')
        git(self.core, 'tag', 'v1.2.3')
        self.commit(self.app, {'src/hc.rs': 'client\n', 'distribution/core-version': '1.0.0\n', 'Cargo.toml': 'cargo\n'})
        self.app_pin = git(self.app, 'rev-parse', 'HEAD')
        git(self.app, 'tag', 'v1.0.0')
        digest = lambda p: hashlib.sha256(p.read_bytes()).hexdigest()
        self.lock = self.root / 'upstream.lock'
        self.lock.write_text(f"""\
core:
  repository: {self.core}
  tag: v1.2.3
  commit: {self.core_pin}
  schema:
    path: schema/hc.openrpc.json
    sha256: {digest(self.core / 'schema/hc.openrpc.json')}
  wire_spec:
    path: schema/README.md
    sha256: {digest(self.core / 'schema/README.md')}
herdr_app:
  repository: {self.app}
  tag: v1.0.0
  commit: {self.app_pin}
  hc_source: {self.app}/blob/{self.app_pin}/src/hc.rs
  hc_source_sha256: {digest(self.app / 'src/hc.rs')}
  cargo_toml_sha256: {digest(self.app / 'Cargo.toml')}
  core_minimum_source: {self.app}/blob/{self.app_pin}/distribution/core-version
""")

    def repo(self, name):
        p = self.root / name
        p.mkdir()
        git(p, 'init', '-q')
        git(p, 'config', 'user.email', 'fixture@example.test')
        git(p, 'config', 'user.name', 'Fixture')
        return p

    def commit(self, repo, files):
        for name, content in files.items():
            p = repo / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(content)
        git(repo, 'add', '.')
        git(repo, 'commit', '-qm', 'fixture')

    def run_detection(self):
        p = subprocess.run(['python3', str(SCRIPT), '--lock', str(self.lock)], text=True, capture_output=True)
        return p, json.loads(p.stdout)

    def test_unchanged(self):
        p, result = self.run_detection()
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertEqual(result['status'], 'unchanged')
        self.assertEqual(result['core']['candidate_sha'], self.core_pin)

    def test_new_tag_without_releases_and_contract_change(self):
        self.commit(self.core, {'schema/README.md': 'new wire\n', 'crates/herdr-core/tests/m0.rs': 'new test\n'})
        expected = git(self.core, 'rev-parse', 'HEAD')
        git(self.core, 'tag', '-a', 'v1.10.0', '-m', 'annotated')
        git(self.core, 'tag', 'v2.0.0-rc.1')
        git(self.core, 'tag', 'v01.99.0')
        p, result = self.run_detection()
        self.assertEqual(p.returncode, 1, p.stderr)
        self.assertEqual(result['core']['candidate_tag'], 'v1.10.0')
        self.assertEqual(result['core']['candidate_sha'], expected)
        self.assertIn('Wire document changed:', result['contract_diff'])
        self.assertIn('crates/herdr-core/tests/m0.rs', result['core']['review_paths'])

    def test_untagged_head_and_stable_have_separate_deltas(self):
        self.commit(self.core, {'schema/README.md': 'stable wire\n'})
        stable = git(self.core, 'rev-parse', 'HEAD')
        git(self.core, 'tag', 'v1.2.4')
        self.commit(self.core, {'schema/README.md': 'head wire\n', 'head-only': 'new\n'})
        head = git(self.core, 'rev-parse', 'HEAD')
        p, result = self.run_detection()
        self.assertEqual(p.returncode, 1, result)
        core = result['core']
        self.assertEqual(core['pin'], {'tag': 'v1.2.3', 'sha': self.core_pin})
        self.assertEqual(core['stable'], {'tag': 'v1.2.4', 'sha': stable})
        self.assertEqual(core['head'], {'sha': head})
        self.assertIn('head-only', core['head_delta']['review_paths'])
        self.assertNotIn('head-only', core['stable_delta']['review_paths'])
        self.assertIn('stable wire', core['stable_delta']['contract_diff'])

    def test_untagged_head_preserves_non_utf8_path(self):
        name = b'head-\xff'
        with open(os.path.join(os.fsencode(self.core), name), 'wb') as fixture:
            fixture.write(b'new\n')
        git(self.core, 'add', '.')
        git(self.core, 'commit', '-qm', 'add non-UTF-8 path')
        p, result = self.run_detection()
        self.assertEqual(p.returncode, 1, result)
        delta = result['core']['head_delta']
        self.assertEqual(delta['status'], 'changed')
        self.assertEqual([path.encode('utf-8', 'surrogateescape') for path in delta['review_paths']], [name])

    def test_untagged_head_can_remove_schema(self):
        git(self.core, 'mv', 'schema/hc.openrpc.json', 'schema/renamed.json')
        git(self.core, 'commit', '-qm', 'move schema')
        head = git(self.core, 'rev-parse', 'HEAD')
        p, result = self.run_detection()
        self.assertEqual(p.returncode, 1, result)
        self.assertEqual(result['core']['head']['sha'], head)
        self.assertEqual(result['core']['head_delta']['status'], 'changed')
        self.assertIn('schema/hc.openrpc.json', result['core']['head_delta']['review_paths'])
        self.assertEqual(result['core']['stable_delta']['status'], 'unchanged')

    def test_stable_release_can_change_while_head_stays_pinned(self):
        self.commit(self.core, {'release-only': 'new\n'})
        git(self.core, 'tag', 'v1.2.4')
        git(self.core, 'reset', '--hard', self.core_pin)
        p, result = self.run_detection()
        self.assertEqual(p.returncode, 1, result)
        self.assertEqual(result['core']['head_delta']['status'], 'unchanged')
        self.assertEqual(result['core']['stable_delta']['status'], 'changed')
        self.assertEqual(result['core']['stable_delta']['review_paths'], ['release-only'])

    def test_untagged_head_is_detected_without_new_release(self):
        self.commit(self.core, {'head-only': 'new\n'})
        p, result = self.run_detection()
        self.assertEqual(p.returncode, 1, result)
        self.assertEqual(result['core']['stable_delta']['status'], 'unchanged')
        self.assertEqual(result['core']['head_delta']['status'], 'changed')

    def test_app_only_change(self):
        self.commit(self.app, {'src/hc.rs': 'new client\n'})
        p, result = self.run_detection()
        self.assertEqual(p.returncode, 1, p.stderr)
        self.assertEqual(result['status'], 'changed')
        self.assertEqual(result['contract_status'], 'unchanged')
        self.assertIn('src/hc.rs', result['app']['review_paths'])

    def test_invalid_schema_fails(self):
        self.commit(self.core, {'schema/hc.openrpc.json': '{invalid'})
        git(self.core, 'tag', 'v1.2.4')
        p, result = self.run_detection()
        self.assertEqual(p.returncode, 2)
        self.assertEqual(result['status'], 'failed')
        self.assertIn('comparator failed', result['error'])

    def test_schema_method_change(self):
        self.commit(self.core, {'schema/hc.openrpc.json': '{"methods": [{"name": "new.method"}]}\n'})
        git(self.core, 'tag', 'v1.2.4')
        p, result = self.run_detection()
        self.assertEqual(p.returncode, 1)
        self.assertIn('new.method', result['contract_diff'])

    def test_missing_or_wrong_hash_fails(self):
        original = self.lock.read_text()
        for replacement in ('', '0' * 64):
            import re
            self.lock.write_text(re.sub(r'(?m)^    sha256: [0-9a-f]{64}$', '    sha256: ' + replacement, original, count=1))
            p, result = self.run_detection()
            self.assertEqual(p.returncode, 2, result)

    def test_retargeted_core_tag_fails(self):
        self.commit(self.core, {'schema/README.md': 'changed'})
        git(self.core, 'tag', '-f', 'v1.2.3')
        p, result = self.run_detection()
        self.assertEqual(p.returncode, 2, result)
        self.assertIn('tag moved', result['error'])

    def test_wrong_app_source_hash_fails(self):
        import re
        self.lock.write_text(re.sub(r'(?m)^  hc_source_sha256: [0-9a-f]{64}$', '  hc_source_sha256: ' + '0' * 64, self.lock.read_text()))
        p, result = self.run_detection()
        self.assertEqual(p.returncode, 2, result)
        self.assertIn('App hc source pinned hash mismatch', result['error'])

    def test_retargeted_app_tag_fails(self):
        self.commit(self.app, {'src/hc.rs': 'changed'})
        git(self.app, 'tag', '-f', 'v1.0.0')
        p, result = self.run_detection()
        self.assertEqual(p.returncode, 2, result)
        self.assertIn('tag moved', result['error'])

    def test_empty_app_commit_is_change(self):
        git(self.app, 'commit', '--allow-empty', '-qm', 'empty')
        p, result = self.run_detection()
        self.assertEqual(p.returncode, 1, result)

    def test_acquisition_error_has_diagnostic(self):
        self.lock.write_text(self.lock.read_text().replace(str(self.core), str(self.root / 'missing')))
        p, result = self.run_detection()
        self.assertEqual(p.returncode, 2, result)
        self.assertIn('missing', result['error'])

    def test_duplicate_lock_key_fails(self):
        self.lock.write_text(self.lock.read_text().replace('core:\n', 'core:\n  tag: v1.2.3\n', 1))
        p, result = self.run_detection()
        self.assertEqual(p.returncode, 2, result)

    def test_failure_is_not_unchanged(self):
        git(self.core, 'tag', '-d', 'v1.2.3')
        p, result = self.run_detection()
        self.assertEqual(p.returncode, 2)
        self.assertEqual(result['status'], 'failed')

if __name__ == '__main__':
    unittest.main()
