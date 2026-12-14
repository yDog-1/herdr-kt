import tempfile
import unittest
from pathlib import Path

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
