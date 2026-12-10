import pathlib
import subprocess
import sys
import tempfile
import unittest


GENERATOR = pathlib.Path(__file__).with_name("generate.py")


class GenerateInventoryTests(unittest.TestCase):
    def test_discovers_async_tokio_test(self):
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "sample" / "tests" / "async.rs"
            source.parent.mkdir(parents=True)
            source.write_text(
                "#[tokio::test]\n"
                "async fn async_contract_case() { assert!(true); }\n",
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            subprocess.run(
                [sys.executable, str(GENERATOR), "--core", str(core), "--app", str(app), "--output", str(output)],
                check=True,
                capture_output=True,
                text=True,
            )

            rows = output.read_text(encoding="utf-8").splitlines()
            self.assertTrue(any("Core:crates/sample/tests/async.rs::async_contract_case" in row for row in rows))


if __name__ == "__main__":
    unittest.main()
