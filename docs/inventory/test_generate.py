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

    def test_preserves_audited_run_test_decisions(self):
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "api" / "run.rs"
            source.parent.mkdir(parents=True)
            source.write_text(
                "#[test] fn child_env_replaces_herdr_and_preserves_an_explicit_empty_ghostty_version() {}\n"
                "#[test] fn client_environment_cannot_override_the_resume_token() {}\n"
                "#[test] fn a_long_output_keeps_whole_lines_from_its_end_even_mid_character() {}\n",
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
            decisions = {row.split("\t")[3]: row.split("\t")[5:] for row in rows[1:]}
            self.assertEqual(decisions["child_env_replaces_herdr_and_preserves_an_explicit_empty_ghostty_version"][0], "C-reviewed")
            self.assertEqual(decisions["client_environment_cannot_override_the_resume_token"][0], "C-reviewed")
            tail_decision = decisions["a_long_output_keeps_whole_lines_from_its_end_even_mid_character"]
            self.assertEqual(tail_decision[0], "B")
            self.assertIn("terminal.run", tail_decision[1])


if __name__ == "__main__":
    unittest.main()
