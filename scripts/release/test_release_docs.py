import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from scripts.release import verify_release_docs as release_docs
from scripts.release.verify_release_docs import verify_guides


class ReleaseGuidesTest(unittest.TestCase):
    def setUp(self):
        workspace = tempfile.TemporaryDirectory()
        self.addCleanup(workspace.cleanup)
        self.root = Path(workspace.name)

    def write(self, name, content):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")

    def test_release_build_enables_warning_report_and_rejects_undocumented_output(self):
        warning = "w: [:dokkaGeneratePublicationHtml] Undocumented: example/Foo/ (jvm)\n"
        result = subprocess.CompletedProcess([], 0, stdout="BUILD SUCCESSFUL\n", stderr=warning)
        with patch.object(release_docs.subprocess, "run", return_value=result) as run, \
             patch("sys.argv", ["verify_release_docs.py", "--offline"]):
            self.assertNotEqual(release_docs.main(), 0)
        args = run.call_args.args[0]
        self.assertIn("-PdocsReportUndocumented=true", args)
        self.assertIn("--offline", args)

    def test_release_build_rejects_warning_on_stdout(self):
        result = subprocess.CompletedProcess([], 0, "w: Undocumented: sample/Foo/ (jvm)\n", "")
        with patch.object(release_docs.subprocess, "run", return_value=result):
            self.assertNotEqual(release_docs.build_reference(self.root, offline=False), 0)

    def test_release_build_accepts_clean_report_but_not_build_failure(self):
        for result, expected in [(subprocess.CompletedProcess([], 0, "ok\n", ""), 0),
                                 (subprocess.CompletedProcess([], 2, "", "failed\n"), 2)]:
            with self.subTest(result=result), patch.object(release_docs.subprocess, "run", return_value=result):
                self.assertEqual(release_docs.build_reference(self.root, offline=False), expected)

    def test_reference_requires_generated_content_and_navigation(self):
        root = self.root
        self.write("index.html", '<a href="api/index.html">API</a>')
        self.write("api/index.html", '<h1>API</h1><a href="model.html">Model</a>')
        self.write("api/model.html", '<h1>Model</h1><p>Wire name</p>')
        required = {"api/index.html": ("index.html", "API"),
                    "api/model.html": ("api/index.html", "Wire name")}
        self.assertEqual(release_docs.verify_reference(root, required), [])
        self.write("api/model.html", '<h1>Model</h1>')
        self.assertIn("missing reference text: api/model.html: Wire name", release_docs.verify_reference(root, required))
        (root / "api/model.html").unlink()
        self.assertIn("missing required page: api/model.html", release_docs.verify_reference(root, required))
        self.write("api/model.html", '<p>Wire name</p>')
        self.write("api/index.html", '<h1>API</h1>')
        self.assertIn("missing navigation: api/index.html -> api/model.html", release_docs.verify_reference(root, required))

    def test_missing_generated_member_is_rejected(self):
        package = release_docs.GENERATED
        member = package + "-file-read-rpc/read.html"
        parent = package + "-file-read-rpc/index.html"
        self.write(parent, '<a href="read.html">read</a>')
        self.write("index.html", "<h1>Reference</h1>")
        errors = release_docs.verify_reference(self.root, {member: (parent, "Wire name")})
        self.assertIn(f"missing required page: {member}", errors)

    def test_local_links_to_files_directories_and_headings(self):
        self.write("README.md", """# Setup
[guide](docs/guide.md#ssh-v2)
[assets](docs/)
[setup](#setup)
[external](https://example.test/not-fetched)

```sh
[example](not-a-link.md)
```
""")
        self.write("docs/guide.md", "# SSH v2\n")
        self.assertEqual(verify_guides(self.root, ("README.md", "docs/guide.md")), [])

    def test_missing_and_empty_required_docs_fail(self):
        self.write("LICENSE", " \n")
        self.assertEqual(
            verify_guides(self.root, ("LICENSE", "NOTICE")),
            ["missing or empty required document: LICENSE", "missing or empty required document: NOTICE"],
        )

    def test_broken_markdown_links_fail(self):
        self.write("README.md", "[missing](missing.md) [bad heading](guide.md#missing) [outside](../outside.md)\n")
        self.write("guide.md", "# Present\n")
        self.assertEqual(
            verify_guides(self.root, ("README.md",)),
            [
                "README.md: missing target: missing.md",
                "README.md: missing heading: guide.md#missing",
                "README.md: link escapes repository: ../outside.md",
            ],
        )
