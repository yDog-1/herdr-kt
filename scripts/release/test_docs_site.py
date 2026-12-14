import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name("verify_docs_site.py")


class DocsSiteTest(unittest.TestCase):
    def run_gate(self, site):
        return subprocess.run([sys.executable, str(SCRIPT), str(site)], capture_output=True, text=True)

    def test_missing_site_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            result = self.run_gate(Path(tmp))
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("index.html", result.stderr)

    def test_missing_link_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "index.html").write_text('<a href="missing.html">missing</a>')
            result = self.run_gate(root)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("missing.html", result.stderr)

    def test_valid_site_passes(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "index.html").write_text('<a href="page.html#details">page</a>')
            (root / "page.html").write_text('<h1 id="details">Details</h1>')
            result = subprocess.run(
                [sys.executable, str(SCRIPT), str(root), "--require", "page.html"],
                capture_output=True, text=True,
            )
            self.assertEqual(result.returncode, 0, result.stderr)

    def test_required_page_fails_when_absent(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "index.html").write_text("<h1>Reference</h1>")
            result = subprocess.run(
                [sys.executable, str(SCRIPT), str(root), "--require", "api/index.html"],
                capture_output=True, text=True,
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("missing required page: api/index.html", result.stderr)

    def test_missing_fragment_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "index.html").write_text('<a href="page.html#absent">page</a>')
            (root / "page.html").write_text('<h1 id="details">Details</h1>')
            result = self.run_gate(root)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("absent", result.stderr)


if __name__ == "__main__":
    unittest.main()
