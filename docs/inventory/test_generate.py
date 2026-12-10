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

    def test_stale_app_decisions_are_not_applied_after_source_changes(self):
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            (app / "src").mkdir(parents=True)
            source = app / "src" / "hc.rs"
            source.write_text(
                "#[test] fn the_event_stream_keeps_the_terminals_as_the_core_has_them() {}\n"
                "#[test] #[ignore] fn two_app_viewers_answer_queries_without_idle_size_theft() {}\n",
                encoding="utf-8",
            )
            output = root / "inventory.tsv"

            subprocess.run(
                [sys.executable, str(GENERATOR), "--core", str(core), "--app", str(app), "--output", str(output)],
                check=True,
                capture_output=True,
                text=True,
            )

            rows = output.read_text(encoding="utf-8").splitlines()
            decisions = {row.split("\t")[3]: row.split("\t")[5:] for row in rows[1:]}
            for name, fields in decisions.items():
                self.assertEqual(fields[0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", fields[1], name)
            self.assertEqual(decisions["two_app_viewers_answer_queries_without_idle_size_theft"][3], "ignored")
            self.assertIn("Ignored upstream test: no reason stated", decisions["two_app_viewers_answer_queries_without_idle_size_theft"][1])

    def test_stale_run_decisions_are_not_applied_after_source_changes(self):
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
            source.write_text(source.read_text(encoding="utf-8") + "// changed source\n", encoding="utf-8")
            subprocess.run(
                [sys.executable, str(GENERATOR), "--core", str(core), "--app", str(app), "--output", str(output)],
                check=True,
                capture_output=True,
                text=True,
            )

            rows = output.read_text(encoding="utf-8").splitlines()
            decisions = {row.split("\t")[3]: row.split("\t")[5:] for row in rows[1:]}
            for name, fields in decisions.items():
                self.assertEqual(fields[0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", fields[1], name)

if __name__ == "__main__":
    unittest.main()
