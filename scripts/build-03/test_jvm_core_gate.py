import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

GATE = Path(__file__).with_name('jvm_core_gate.py')
MANIFEST = GATE.with_name('jvm_core_required.tsv')


class JvmCoreGateTest(unittest.TestCase):
    def run_gate(self, reports):
        return subprocess.run([sys.executable, str(GATE), str(reports)], capture_output=True, text=True)

    def test_report_checks(self):
        with tempfile.TemporaryDirectory() as directory:
            reports = Path(directory)
            suites = {}
            for line in MANIFEST.read_text().splitlines():
                classname, name = line.split('\t')
                suite = suites.setdefault(classname, ET.Element('testsuite'))
                ET.SubElement(suite, 'testcase', classname=classname, name=name)
            for classname, suite in suites.items():
                ET.ElementTree(suite).write(reports / f'TEST-{classname}.xml')

            classname = 'jp.ydog.herdr.kt.conformance.PinnedCoreRestartSdkInteropTest'
            witness = 'restartRejectsReplacementEnvironmentWithoutPath'
            path = reports / f'TEST-{classname}.xml'
            tree = ET.parse(path)
            suite = tree.getroot()
            case = suite.find(f"testcase[@name='{witness}']")
            self.assertIsNotNone(case, 'missing PATH refusal must be a required witness')
            result = self.run_gate(reports)
            self.assertEqual(result.returncode, 0, result.stderr)

            suite.remove(case)
            tree.write(path)
            result = self.run_gate(reports)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn(f'missing required test identities: {[(classname, witness)]}', result.stderr)

            suite.append(case)
            suite.append(ET.fromstring(ET.tostring(case)))
            tree.write(path)
            self.assertNotEqual(self.run_gate(reports).returncode, 0)
            suite.remove(suite[-1])
            for tag in ('skipped', 'failure', 'error'):
                child = ET.SubElement(case, tag)
                tree.write(path)
                self.assertNotEqual(self.run_gate(reports).returncode, 0)
                case.remove(child)
            ET.SubElement(suite, 'testcase', classname='extra.Class', name='extra')
            tree.write(path)
            self.assertEqual(self.run_gate(reports).returncode, 0)
            path.unlink()
            self.assertNotEqual(self.run_gate(reports).returncode, 0)


if __name__ == '__main__':
    unittest.main()
