import copy
import importlib.util
import tempfile
import unittest
from pathlib import Path

spec = importlib.util.spec_from_file_location('security_matrix_gate', Path(__file__).with_name('security_matrix_gate.py'))
gate = importlib.util.module_from_spec(spec)
spec.loader.exec_module(gate)

SHA = 'a' * 40
MATRIX = {'requirements': [{'id': 'timeout', 'cases': [{'suite': 'unit', 'class': 'example.SessionTest', 'name': 'timeout'}]}], 'gaps': []}
NEEDS = {name: {'result': 'success', 'outputs': {'sha': SHA}} for name in ('build', 'jvm_core', 'ssh_e2e', 'android')}


class SecurityMatrixGateTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.unit = Path(self.temp.name) / 'unit'
        self.core = Path(self.temp.name) / 'core'
        self.unit.mkdir()
        self.core.mkdir()
        self.report = self.unit / 'TEST-example.xml'
        self.write_case()

    def write_case(self, inner='', duplicate=False):
        case = f'<testcase classname="example.SessionTest" name="timeout">{inner}</testcase>'
        self.report.write_text(f'<testsuite>{case}{case if duplicate else ""}</testsuite>')

    def check(self, matrix=MATRIX, needs=NEEDS):
        return gate.verify(matrix, self.unit, self.core, needs, SHA)

    def test_present_passing_case(self):
        self.assertEqual([], self.check())

    def test_missing_case(self):
        self.report.unlink()
        self.assertTrue(any('missing' in e for e in self.check()))

    def test_skipped_or_failed_case(self):
        for outcome in ('skipped', 'failure', 'error'):
            with self.subTest(outcome=outcome):
                self.write_case(f'<{outcome}/>')
                self.assertTrue(any(outcome in e for e in self.check()))

    def test_duplicate_case(self):
        self.write_case(duplicate=True)
        self.assertTrue(any('duplicate' in e for e in self.check()))

    def test_other_candidate_and_unavailable_jobs(self):
        for job in NEEDS:
            needs = copy.deepcopy(NEEDS)
            needs[job]['outputs']['sha'] = 'b' * 40
            self.assertTrue(any(job in e for e in self.check(needs=needs)))
            needs[job] = {'result': 'skipped', 'outputs': {}}
            self.assertTrue(any(job in e for e in self.check(needs=needs)))

    def test_uncovered_requirement_blocks(self):
        matrix = copy.deepcopy(MATRIX)
        matrix['gaps'] = [{'id': 'credentials', 'detail': 'No log assertion'}]
        self.assertTrue(any('credentials' in e for e in self.check(matrix=matrix)))


if __name__ == '__main__':
    unittest.main()
