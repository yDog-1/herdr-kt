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

    def test_ghostty_vt_decisions_match_the_reviewed_source_and_fail_closed(self):
        import hashlib

        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "ghostty-vt" / "src" / "tests.rs"
            source.parent.mkdir(parents=True)
            test_source = (
                "#[test] fn display_changes_report_to_subscribers_and_queries_use_the_latest_facts() {}\n"
                "#[test] fn display_changes_do_not_report_without_a_subscription() {}\n"
                "#[test] fn parses_reads_and_round_trips_a_snapshot() {}\n"
                "#[test] fn a_painted_terminal_looks_the_same_on_a_fresh_one() {}\n"
                "#[test] fn continuation_restores_split_sequences_and_long_strings_resume_at_ground() {}\n"
                "#[test] fn the_primary_screens_pen_margins_and_charset_stay_out_of_the_alternate_replay() {}\n"
                "#[test] fn repaint_uses_the_active_screen_not_stale_alternate_screen_modes() {}\n"
                "#[test] fn program_status_reports_and_title_changes_reach_us() {}\n"
                "#[test] fn wheel_notches_follow_the_programs_mouse_mode_and_rows_keep_their_width() {}\n"
                "#[test] fn answers_queries_like_ghostty_with_viewer_facts() {}\n"
                "#[test] fn grapheme_clustering_is_on_like_ghostty() {}\n"
                "#[test] fn a_replay_carries_the_text_and_colors_but_not_the_programs_modes_or_title() {}\n"
                "#[test] fn a_replay_of_a_full_screen_program_keeps_what_it_hid_then_its_last_frame() {}\n"
                "#[test] fn a_repaint_into_a_dirty_viewer_turns_off_modes_the_screen_no_longer_has() {}\n"
                "#[test] fn attaching_on_alternate_screen_preserves_primary_when_the_program_exits() {}\n"
            )
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "f772410c1c7a069fb784ba2652017e24eb4962d089746bd3d1da6bd92618e2bd",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            subprocess.run(
                [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                check=True,
                capture_output=True,
                text=True,
            )
            rows = output.read_text(encoding="utf-8").splitlines()
            decisions = {row.split("\t")[3]: row.split("\t")[5:] for row in rows[1:]}
            expected_classes = {
                "display_changes_report_to_subscribers_and_queries_use_the_latest_facts": "C-reviewed",
                "display_changes_do_not_report_without_a_subscription": "C-reviewed",
                "parses_reads_and_round_trips_a_snapshot": "C-reviewed",
                "a_painted_terminal_looks_the_same_on_a_fresh_one": "B",
                "continuation_restores_split_sequences_and_long_strings_resume_at_ground": "C-reviewed",
                "the_primary_screens_pen_margins_and_charset_stay_out_of_the_alternate_replay": "B",
                "repaint_uses_the_active_screen_not_stale_alternate_screen_modes": "B",
                "program_status_reports_and_title_changes_reach_us": "B",
                "wheel_notches_follow_the_programs_mouse_mode_and_rows_keep_their_width": "C-reviewed",
                "answers_queries_like_ghostty_with_viewer_facts": "C-reviewed",
                "grapheme_clustering_is_on_like_ghostty": "B",
                "a_replay_carries_the_text_and_colors_but_not_the_programs_modes_or_title": "B",
                "a_replay_of_a_full_screen_program_keeps_what_it_hid_then_its_last_frame": "B",
                "a_repaint_into_a_dirty_viewer_turns_off_modes_the_screen_no_longer_has": "B",
                "attaching_on_alternate_screen_preserves_primary_when_the_program_exits": "B",
            }
            for name, expected_class in expected_classes.items():
                self.assertEqual(decisions[name][0], expected_class, name)
            reviewed_reasons = {name: decisions[name][1] for name in expected_classes}
            self.assertIn("neither of which S05 or OpenRPC promises", reviewed_reasons["continuation_restores_split_sequences_and_long_strings_resume_at_ground"])
            self.assertIn("Only the resulting screen text has a public equivalent", reviewed_reasons["grapheme_clustering_is_on_like_ghostty"])
            self.assertIn("not specified as client-facing guarantees", reviewed_reasons["a_replay_carries_the_text_and_colors_but_not_the_programs_modes_or_title"])
            self.assertIn("same-scheme foreground and cursor changes", reviewed_reasons["display_changes_report_to_subscribers_and_queries_use_the_latest_facts"])
            self.assertIn("latest viewer facts", reviewed_reasons["display_changes_report_to_subscribers_and_queries_use_the_latest_facts"])
            self.assertIn("corrupt bytes `garbage`", reviewed_reasons["parses_reads_and_round_trips_a_snapshot"])
            self.assertIn("pending escape", reviewed_reasons["parses_reads_and_round_trips_a_snapshot"])
            self.assertIn("base64-decoded message Apply?", reviewed_reasons["program_status_reports_and_title_changes_reach_us"])
            self.assertIn("protocol-support query", reviewed_reasons["program_status_reports_and_title_changes_reach_us"])
            self.assertIn("public title event", reviewed_reasons["program_status_reports_and_title_changes_reach_us"])

            source.write_text(test_source + "// source changed\n", encoding="utf-8")
            subprocess.run(
                [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                check=True,
                capture_output=True,
                text=True,
            )
            rows = output.read_text(encoding="utf-8").splitlines()
            decisions = {row.split("\t")[3]: row.split("\t")[5:] for row in rows[1:]}
            for name in expected_classes:
                self.assertEqual(decisions[name][0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", decisions[name][1], name)

    def test_cli_picker_decisions_are_individually_classified_and_fail_closed(self):
        import hashlib

        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "cli" / "tests.rs"
            source.parent.mkdir(parents=True)
            test_source = (
                "#[test] fn the_picker_orders_by_last_change_by_what_needs_you_and_by_name() {}\n"
                "#[test] fn picker_rows_narrower_than_the_headings_list_without_a_header() {}\n"
                "#[test] fn rows_say_where_a_terminal_lives_else_its_folder_and_no_other_labels() {}\n"
            )
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "2791e5cb85c10cc84c23bf3900567d3d0e8ff09471349d41cc1d30083211929e",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            subprocess.run(
                [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                check=True,
                capture_output=True,
                text=True,
            )
            rows = output.read_text(encoding="utf-8").splitlines()
            decisions = {row.split("\t")[3]: row.split("\t")[5:] for row in rows[1:]}
            expected = (
                "the_picker_orders_by_last_change_by_what_needs_you_and_by_name",
                "picker_rows_narrower_than_the_headings_list_without_a_header",
                "rows_say_where_a_terminal_lives_else_its_folder_and_no_other_labels",
            )
            for name in expected:
                self.assertEqual(decisions[name][0], "C-reviewed", name)

            source.write_text(test_source + "// source changed\n", encoding="utf-8")
            subprocess.run(
                [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                check=True,
                capture_output=True,
                text=True,
            )
            rows = output.read_text(encoding="utf-8").splitlines()
            decisions = {row.split("\t")[3]: row.split("\t")[5:] for row in rows[1:]}
            for name in expected:
                self.assertEqual(decisions[name][0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", decisions[name][1], name)

    def test_run_integration_decisions_match_reviewed_source_and_fail_closed(self):
        import hashlib

        test_names = (
            "initial_size_is_optional_and_applies_before_the_program_starts",
            "initial_display_answers_the_programs_first_color_query",
            "xtversion_matches_the_programs_terminal_identity",
            "callers_use_the_cores_terminal_identity",
            "a_program_that_says_it_stopped_working_returns_and_a_slow_one_keeps_running",
        )
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "tests" / "run.rs"
            source.parent.mkdir(parents=True)
            source.write_text(
                "".join(f"#[test] fn {name}() {{}}\n" for name in test_names),
                encoding="utf-8",
            )
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "4dbcbee6f9851a287b55c6619261ada491254cbe64c3952066e4ce9df27b70c7",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            subprocess.run(
                [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                check=True,
                capture_output=True,
                text=True,
            )

            rows = output.read_text(encoding="utf-8").splitlines()
            decisions = {row.split("\t")[3]: row.split("\t")[5:] for row in rows[1:]}
            for name in test_names:
                self.assertEqual(decisions[name][0], "B", name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", decisions[name][1], name)
            self.assertIn("invalid_params", decisions[test_names[0]][1])
            self.assertIn("raw terminal response", decisions[test_names[1]][1])
            self.assertIn("XTVERSION", decisions[test_names[2]][1])
            self.assertIn("explicit RPC environment overrides", decisions[test_names[3]][1])
            self.assertIn("wait result", decisions[test_names[4]][1])

            source.write_text(source.read_text(encoding="utf-8") + "// changed source\n", encoding="utf-8")
            subprocess.run(
                [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                check=True,
                capture_output=True,
                text=True,
            )
            rows = output.read_text(encoding="utf-8").splitlines()
            decisions = {row.split("\t")[3]: row.split("\t")[5:] for row in rows[1:]}
            for name in test_names:
                self.assertEqual(decisions[name][0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", decisions[name][1], name)


    def test_machine_logout_warning_decision_matches_reviewed_source_and_fails_closed(self):
        import hashlib

        name = "logout_warning_is_human_only_and_requires_observed_false"
        test_source = '''#[test]
fn logout_warning_is_human_only_and_requires_observed_false() {
    for state in [json!(false), json!(true), Value::Null] {
        let remote = json!({"keeps_running_after_logout":state,"logout_linger_user":"-remote-user"});
        let added = machine(&paths, MachineCmd::Add(params), |_, _| Ok(remote.clone())).unwrap();
        assert_eq!(added.json, remote);
        assert_eq!(added.human.contains("warning:"), state == false);
        if state == false {
            assert!(added.human.contains("sudo loginctl enable-linger -- -remote-user"));
        }
        let listed = machine(&paths, MachineCmd::Ls, |_, _| Ok(json!({"machines":[remote]}))).unwrap();
        assert_eq!(listed.human.contains("stops at logout"), state == false);
    }
}
'''
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "cli" / "machine.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "2ce302588b3873766dc2589a4e8ca0b7ab05e9a8a535f89bb69b902f120e5e3b",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            subprocess.run(
                [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                check=True,
                capture_output=True,
                text=True,
            )
            rows = output.read_text(encoding="utf-8").splitlines()
            decisions = {row.split("\t")[3]: row.split("\t")[5:] for row in rows[1:]}
            self.assertEqual(decisions[name][0], "C-reviewed", name)
            self.assertIn("prints a human warning", decisions[name][1])
            self.assertIn("loginctl enable-linger", decisions[name][1])
            self.assertIn("stops-at-logout", decisions[name][1])
            self.assertIn("outside the SDK API and wire contract", decisions[name][1])

            source.write_text(test_source + "// changed source\n", encoding="utf-8")
            subprocess.run(
                [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                check=True,
                capture_output=True,
                text=True,
            )
            rows = output.read_text(encoding="utf-8").splitlines()
            decisions = {row.split("\t")[3]: row.split("\t")[5:] for row in rows[1:]}
            self.assertEqual(decisions[name][0], "C-unreviewed", name)
            self.assertIn("source SHA-256 changed", decisions[name][1])


if __name__ == "__main__":
    unittest.main()
