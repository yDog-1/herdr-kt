import pathlib
import subprocess
import sys
import tempfile
import unittest


GENERATOR = pathlib.Path(__file__).with_name("generate.py")


class GenerateInventoryTests(unittest.TestCase):
    def test_input_cli_and_outbox_reviews_are_source_bound(self):
        import csv
        import hashlib

        reviewed = {
            "crates/herdr-core/src/attach.rs": (
                "21788dc19f17fa8f8c7dc0df4653b3c3029fa42e7b40434fd50c85b05647c66f",
                ("a_sequence_cut_off_at_the_end_of_a_read_is_held_back", "detach_leaves_no_key_mode_behind_on_either_screen", "after_detach_the_next_text_follows_the_last_line_not_the_top", "conpty_never_switches_our_keys_to_win32_input_mode", "detach_chord_is_found_in_every_keyboard_encoding"),
            ),
            "crates/herdr-core/src/wire.rs": ("25a63ee22a5797fcc46c4383a2b148e0e0c897a6b6426716db8145a60e731810", ("replies_past_the_cap_drop_everything_and_take_nothing_more",)),
            "crates/herdr-core/tests/m3.rs": ("688e8159969d4445b67597afe91d07d0c0c6e14eaf26b3495ef05ed69b64e1f2", ("hc_events_prints_the_snapshot_then_one_line_per_event",)),
        }
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core, app = root / "core", root / "app"
            generator_text = GENERATOR.read_text(encoding="utf-8")
            sources = []
            for path, (pinned, names) in reviewed.items():
                source = core / path
                source.parent.mkdir(parents=True, exist_ok=True)
                source.write_text("\n".join(f"#[test] fn {name}() {{}}" for name in names), encoding="utf-8")
                generator_text = generator_text.replace(pinned, hashlib.sha256(source.read_bytes()).hexdigest())
                sources.append(source)
            generator = root / "generate.py"
            generator.write_text(generator_text, encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src/hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run([sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)], check=True, capture_output=True, text=True)
                with output.open(encoding="utf-8", newline="") as stream:
                    return list(csv.DictReader(stream, delimiter="\t"))

            rows = generate()
            self.assertEqual(len(rows), 7)
            self.assertTrue(all(row["class"] == "C-reviewed" for row in rows))
            for source in sources:
                source.write_text(source.read_text(encoding="utf-8") + "\n// changed\n", encoding="utf-8")
            rows = generate()
            self.assertTrue(all(row["class"] == "C-unreviewed" and "source SHA-256 changed" in row["exclusion_or_action_reason"] for row in rows))

    def test_reviewed_put_sweep_is_reproduced_and_source_bound(self):
        import csv
        import hashlib

        name = "a_put_sweep_skips_links_in_the_staging_path"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core, app = root / "core", root / "app"
            source = core / "crates/herdr-core/src/put.rs"
            source.parent.mkdir(parents=True)
            source.write_text(f"#[test] fn {name}() {{}}\n", encoding="utf-8")
            digest = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "4bac1f7f14a0ca6c078d0c39b040177f458f5cad00afd3a52843d6d491afabbb", digest
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src/hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run([sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)], check=True, capture_output=True, text=True)
                with output.open(encoding="utf-8", newline="") as stream:
                    return next(csv.DictReader(stream, delimiter="\t"))

            row = generate()
            self.assertEqual(row["class"], "C-reviewed")
            self.assertIn("private staging sweep", row["exclusion_or_action_reason"])
            source.write_text(source.read_text(encoding="utf-8") + "// changed\n", encoding="utf-8")
            row = generate()
            self.assertEqual(row["class"], "C-unreviewed")
            self.assertIn("source SHA-256 changed", row["exclusion_or_action_reason"])

    def test_m2_cli_reviews_regenerate_not_applicable_and_are_source_bound(self):
        import csv
        import hashlib

        names = (
            "without_a_target_pipes_get_candidates_and_terminals_get_a_picker",
            "a_terminal_cannot_attach_to_itself",
            "a_late_reply_from_the_viewers_terminal_never_reaches_the_program",
        )
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core, app = root / "core", root / "app"
            source = core / "crates/herdr-core/tests/m2.rs"
            source.parent.mkdir(parents=True)
            source.write_text("\n".join(f"#[test] fn {name}() {{}}" for name in names), encoding="utf-8")
            digest = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "8679b0032f18222e91b94768c606292fc410f12356483a2fef3823f885d0cfe4", digest
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src/hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run([sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)], check=True, capture_output=True, text=True)
                with output.open(encoding="utf-8", newline="") as stream:
                    return {row["function"]: row for row in csv.DictReader(stream, delimiter="\t")}

            rows = generate()
            self.assertEqual(set(rows), set(names))
            for row in rows.values():
                self.assertEqual(row["class"], "C-reviewed")
                self.assertEqual(row["kotlin_test_id"], "not applicable")
            source.write_text(source.read_text(encoding="utf-8") + "\n// changed\n", encoding="utf-8")
            for row in generate().values():
                self.assertEqual(row["class"], "C-unreviewed")
                self.assertEqual(row["kotlin_test_id"], "not yet implemented")

    def test_cli_only_reviews_are_source_bound(self):
        import csv
        import hashlib

        names = ("invalid_utf8_arguments_are_usage_errors_not_panics", "help_is_for_people_and_points_agents_to_their_own")
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core, app = root / "core", root / "app"
            source = core / "crates/herdr-core/tests/m0.rs"
            source.parent.mkdir(parents=True)
            source.write_text("\n".join(f"#[test] fn {name}() {{}}" for name in names), encoding="utf-8")
            digest = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "823aac74e7c69ba119c97a2585dc4f58ea7fe2ccf32caf9e435af1cbe957df86", digest
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src/hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run([sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)], check=True, capture_output=True, text=True)
                with output.open(encoding="utf-8", newline="") as stream:
                    return {row["function"]: row for row in csv.DictReader(stream, delimiter="\t")}

            rows = generate()
            for name in names:
                self.assertEqual(rows[name]["class"], "C-reviewed", name)
                self.assertIn("[C-reviewed]", rows[name]["exclusion_or_action_reason"])
            source.write_text(source.read_text(encoding="utf-8") + "\n// changed\n", encoding="utf-8")
            for row in generate().values():
                self.assertEqual(row["class"], "C-unreviewed")
                self.assertIn("source SHA-256 changed", row["exclusion_or_action_reason"])

    def test_document_only_sdk_mapping_is_source_bound(self):
        import csv
        import hashlib

        name = "naming_documents_alone_asks_for_documents_alone"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core, app = root / "core", root / "app"
            source = core / "crates/herdr-core/src/events.rs"
            source.parent.mkdir(parents=True)
            source.write_text(f"#[test] fn {name}() {{}}\n", encoding="utf-8")
            source_hash = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "585fa7d4cb2429da55f4f9cd0e7db17b9a80383d96365d21924994fe105b9abc", source_hash
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src/hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run([sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)], check=True, capture_output=True, text=True)
                with output.open(encoding="utf-8", newline="") as stream:
                    return next(csv.DictReader(stream, delimiter="\t"))

            row = generate()
            self.assertEqual(row["class"], "B")
            self.assertEqual(row["kotlin_test_id"], "sdk:jvmTest#EventsCoreInteropTest.documentSubscriptionHasAnEmptySnapshotAndHearsDocumentChanges (partial)")
            source.write_text(source.read_text(encoding="utf-8") + "// changed\n", encoding="utf-8")
            row = generate()
            self.assertEqual(row["class"], "C-unreviewed")
            self.assertEqual(row["kotlin_test_id"], "not yet implemented")

    def test_ghost_survival_assertions_are_classified_and_source_bound(self):
        import csv
        import hashlib

        expected = {
            "a_lost_holder_takes_its_programs_with_it": (
                "B", ("[B] terminal.get reports reason `holder_lost`", "[C-reviewed] log records one unexpected lost holder", "[C-reviewed] leader and detached programs end")
            ),
            "a_stop_right_after_a_lost_holder_still_ends_its_programs": (
                "C-reviewed", ("[C-reviewed] public server.status holders becomes empty", "[C-reviewed] leader and detached programs end before CLI stop returns")
            ),
            "a_holder_dying_during_stop_still_has_its_programs_ended_before_stop_returns": (
                "C-reviewed", ("[C-reviewed] CLI stop exits successfully", "[C-reviewed] detached program ends before CLI stop returns")
            ),
            "kill_wakes_stopped_foreground_job_after_foreground_poll": (
                "C-reviewed", ("[C-reviewed] stopped foreground job ends after terminal kill",)
            ),
            "kill_escalation_spares_former_foreground_job_ignoring_hangup": (
                "C-reviewed", ("[C-reviewed] hangup-ignoring former foreground job survives escalation",)
            ),
            "kept_recovery_does_not_sweep_after_a_normal_stop": (
                "C-reviewed", ("[C-reviewed] detached program survives normal server stop", "[C-reviewed] detached program survives recovery and restart")
            ),
            "kill_spares_programs_that_ignore_hangup": (
                "C-reviewed", ("[C-reviewed] both hangup-ignoring processes survive terminal kill",)
            ),
            "detached_programs_survive_a_normal_exit": (
                "B", ("[B] terminal.get reports state `finished`", "[C-reviewed] both hangup-ignoring processes survive normal exit")
            ),
        }
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core, app = root / "core", root / "app"
            source = core / "crates/herdr-core/tests/ghosts.rs"
            source.parent.mkdir(parents=True)
            source.write_text("\n".join(f"#[test] fn {name}() {{}}" for name in expected) + "\n", encoding="utf-8")
            source_hash = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "0a1d020d824c1a307dc00349eb701532ab2ca88122ce102e14d1d996b8a8b677", source_hash
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src/hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run([sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)], check=True, capture_output=True, text=True)
                with output.open(encoding="utf-8", newline="") as stream:
                    return {row["function"]: row for row in csv.DictReader(stream, delimiter="\t")}

            rows = generate()
            self.assertEqual(set(rows), set(expected))
            for name, (classification, markers) in expected.items():
                self.assertEqual(rows[name]["class"], classification, name)
                for marker in markers:
                    self.assertIn(marker, rows[name]["exclusion_or_action_reason"], name)
            source.write_text(source.read_text(encoding="utf-8") + "// changed\n", encoding="utf-8")
            for row in generate().values():
                self.assertEqual(row["class"], "C-unreviewed")
                self.assertIn("source SHA-256 changed", row["exclusion_or_action_reason"])

    def test_macos_and_skill_assertions_are_classified_and_source_bound(self):
        import csv
        import hashlib

        expected = {
            "crates/herdr-core/tests/skill.rs": {
                "eef2aa8d9e96c8e96b0bb682a66dfe4bbb793c2cd20056df3845b98e6185fee3": {
                    "the_installable_stub_is_a_valid_skill": (
                        "C-reviewed", ("[C-reviewed] stub front matter and manual pointer",)
                    ),
                }
            },
            "crates/herdr-core/tests/macos_distribution.rs": {
                "6f4fe8972eabed2a01036484dd0ba8b5d7f390a06fff2512611b1ce836c22187": {
                    "calendar_and_reminder_descriptions_cover_macos_13_and_14": (
                        "C-reviewed", ("[C-reviewed] Info.plist usage descriptions",)
                    ),
                    "mac_sign_uses_runtime_and_entitlements_even_for_ad_hoc_builds": (
                        "C-reviewed", ("[C-reviewed] ad-hoc signing command order and options",)
                    ),
                    "release_archive_binaries_verify_independently": (
                        "C-reviewed", ("[C-reviewed] archive extraction and independent signature verification",)
                    ),
                    "production_signing_covers_both_release_targets": (
                        "C-reviewed", ("[C-reviewed] release workflow signing of both targets",)
                    ),
                    "advertised_personal_information_has_runtime_entitlements": (
                        "C-reviewed", ("[C-reviewed] entitlement plist keys",)
                    ),
                    "notarization_requires_acceptance_before_gatekeeper_assessment": (
                        "C-reviewed", ("[C-reviewed] notarization acceptance gate",)
                    ),
                    "gatekeeper_assessment_waits_for_a_fresh_ticket": (
                        "C-reviewed", ("[C-reviewed] Gatekeeper ticket retry bound",)
                    ),
                }
            },
            "crates/herdr-core/tests/macos.rs": {
                "7e2303efd62ce046c4c9e9b40fce4aed2c9ebb46dd7de1a5086ebb58d046f28e": {
                    "executable_has_bound_core_identity_and_usage_descriptions": (
                        "C-reviewed", ("[C-reviewed] Mach-O embedded identity and usage strings",)
                    ),
                    "launchd_core_and_program_survive_the_launcher_and_leave_no_job": (
                        "C-reviewed", ("[C-reviewed] one-shot launchd job is removed", "[C-reviewed] core log file is owned by the caller", "[C-reviewed] detached core and holder keep responsibility", "[C-reviewed] program survives restart and stops with the server")
                    ),
                    "launchd_core_registers_the_host_shutdown_watch": (
                        "C-reviewed", ("[C-reviewed] host shutdown watch registration",)
                    ),
                    "a_direct_serve_from_an_old_launcher_relaunches_before_taking_the_lock": (
                        "C-reviewed", ("[C-reviewed] old launcher fallback marker does not skip relaunch",)
                    ),
                    "launchd_preserves_environment_bytes_and_hard_file_limit_without_its_own_variables": (
                        "C-reviewed", ("[C-reviewed] environment bytes and descriptor limits inherited through launchd",)
                    ),
                    "resource_limits_survive_launchd_except_the_raised_nofile_soft_limit": (
                        "C-reviewed", ("[C-reviewed] resource limits inherited except the raised NOFILE soft limit",)
                    ),
                    "serve_help_does_not_start_a_core_and_leading_global_options_still_escape": (
                        "C-reviewed", ("[C-reviewed] help prints usage and neither help nor invalid flags start a core", "[C-reviewed] leading global options still escape through launchd")
                    ),
                    "ssh_starts_directly_without_an_app_lifetime_warning": (
                        "C-reviewed", ("[C-reviewed] SSH sessions start directly rather than through launchd",)
                    ),
                    "launchd_failure_logs_once_and_preserves_direct_start": (
                        "C-reviewed", ("[C-reviewed] launchd failure logs once and starts directly",)
                    ),
                    "an_old_core_hands_over_to_an_independent_fixed_core": (
                        "B", ("[B] retained terminal stays `live` and receives input after an updater handover", "[C-reviewed] update replaces the installed binary and starts a fixed core", "[C-reviewed] new holder and terminals share the fixed core coalition")
                    ),
                }
            },
        }
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core, app = root / "core", root / "app"
            generator_text = GENERATOR.read_text(encoding="utf-8")
            for relative, cases in expected.items():
                source = core / relative
                source.parent.mkdir(parents=True, exist_ok=True)
                source.write_text(
                    "\n".join(f"#[test] fn {name}() {{}}" for name in cases[next(iter(cases))]) + "\n",
                    encoding="utf-8",
                )
                for pinned, names in cases.items():
                    generator_text = generator_text.replace(pinned, hashlib.sha256(source.read_bytes()).hexdigest())
            generator = root / "generate.py"
            generator.write_text(generator_text, encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src/hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run([sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)], check=True, capture_output=True, text=True)
                with output.open(encoding="utf-8", newline="") as stream:
                    return {row["function"]: row for row in csv.DictReader(stream, delimiter="\t")}

            rows = generate()
            for relative, cases in expected.items():
                for names in cases.values():
                    for name, (classification, markers) in names.items():
                        self.assertEqual(rows[name]["class"], classification, name)
                        for marker in markers:
                            self.assertIn(marker, rows[name]["exclusion_or_action_reason"], name)
            for relative, cases in expected.items():
                source = core / relative
                source.write_text(source.read_text(encoding="utf-8") + "// changed\n", encoding="utf-8")
            for row in generate().values():
                self.assertEqual(row["class"], "C-unreviewed")
                self.assertIn("source SHA-256 changed", row["exclusion_or_action_reason"])

    def test_recorded_assertion_hashes_match_the_pinned_manifest(self):
        import csv
        import re

        manifest = pathlib.Path(__file__).with_name("official-tests.tsv")
        with manifest.open(encoding="utf-8", newline="") as stream:
            pinned = {}
            for row in csv.DictReader(stream, delimiter="\t"):
                pinned.setdefault(row["file"], row["file_sha256"])
        recorded = re.findall(
            r"'([^']+::[A-Za-z_][A-Za-z0-9_]*)':\s*\(\s*'([0-9a-f]{64})'",
            GENERATOR.read_text(encoding="utf-8"),
        )
        self.assertGreater(len(recorded), 300)
        for key, recorded_hash in recorded:
            file = key.split("::", 1)[0]
            self.assertIn(file, pinned, key)
            self.assertEqual(pinned[file], recorded_hash, key)

    def test_installer_cases_are_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        expected = {
            "a_macos_system_install_uses_the_standalone_release": (
                "success", "regular file", "not a symlink", "no current bundle"
            ),
            "bundle_completion_skips_releases_without_a_bundle": (
                "success", "no install directory", "no binary swap or restart"
            ),
        }
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core, app = root / "core", root / "app"
            source = core / "crates/herdr-core/tests/distribution.rs"
            source.parent.mkdir(parents=True)
            source.write_text("\n".join(f"#[test] fn {name}() {{}}" for name in expected) + "\n", encoding="utf-8")
            source_hash = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "28e3a7d628ae147874815ab1a0d97ffca7994f9193cbac7000f883ed5db3d10e", source_hash
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src/hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run([sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)], check=True, capture_output=True, text=True)
                with output.open(encoding="utf-8", newline="") as stream:
                    return {row["function"]: row for row in csv.DictReader(stream, delimiter="\t")}

            rows = generate()
            self.assertEqual(set(rows), set(expected))
            for name, markers in expected.items():
                self.assertEqual(rows[name]["class"], "C-reviewed", name)
                for marker in markers:
                    self.assertIn(marker, rows[name]["exclusion_or_action_reason"], name)
                self.assertIn("d21484342a1431b018f41e753b328ad049983649", rows[name]["exclusion_or_action_reason"])
            source.write_text(source.read_text(encoding="utf-8") + "// changed\n", encoding="utf-8")
            for row in generate().values():
                self.assertEqual(row["class"], "C-unreviewed")
                self.assertIn("source SHA-256 changed", row["exclusion_or_action_reason"])

    def test_windows_via_inventory_review_requires_matching_source_hash(self):
        import csv
        import hashlib

        name = "windows_via_preserves_paths_quoted_arguments_and_the_remote_line"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "platform" / "windows_exec.rs"
            source.parent.mkdir(parents=True)
            source.write_text(f"#[test] fn {name}() {{}}\n", encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "0ad30c1d88ce595e13d883cc663af564aacedd39d0a9ee73aa9bd36b9f68e21c",
                source_sha256,
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                rows = csv.reader(output.read_text(encoding="utf-8").splitlines()[1:], delimiter="\t")
                return next(row[5:7] for row in rows)

            decision = generate()
            self.assertEqual(decision[0], "C-reviewed")
            for marker in (
                "C:\\Program Files\\bridge.exe",
                "one target despite its space",
                "Ubuntu Test",
                "one final argument",
                "trailing backslash",
                "escaped quote",
                "empty quoted argument",
                "empty executable",
                "control characters",
                "apostrophe",
                "Windows `hc machine add --via` process-launch helper",
                "not an SDK transport or JSON-RPC contract",
            ):
                self.assertIn(marker, decision[1])
            self.assertIn("d21484342a1431b018f41e753b328ad049983649", decision[1])

            source.write_text(source.read_text(encoding="utf-8") + "// changed source\n", encoding="utf-8")
            decision = generate()
            self.assertEqual(decision[0], "C-unreviewed")
            self.assertIn("source SHA-256 changed", decision[1])

    def test_resume_state_helpers_are_classified_and_fail_closed(self):
        import csv
        import hashlib

        expected = {
            "replay_preserves_the_last_word_and_related_owners_prefer_an_ancestor": (
                "C-reviewed", "accepts set/clear reports", "repeated or older offsets/timestamps", "keeps the parent record", "suppresses that child", "different process identity"
            ),
            "owner_exit_gets_grace_and_rapid_loss_clears_rearmed_records": (
                "C-reviewed", "2-second grace", "9,999 ms", "10,000 ms", "Core recovery scheduling"
            ),
            "terminal_projection_never_serializes_resume_data": (
                "C-reviewed", "registry JSON retains the resume token and command", "Debug output hides the token", "projection omits the resume field", "Core owns filtering private resume state"
            ),
        }
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "resume.rs"
            source.parent.mkdir(parents=True)
            source.write_text("\n".join(f"#[test] fn {name}() {{}}" for name in expected) + "\n", encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "9a981daccf64723010674aa7b973731f27dee6cdfbaade77bde7aa3fc7b54608",
                source_sha256,
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                return {row[3]: row[5:7] for row in csv.reader(output.read_text(encoding="utf-8").splitlines()[1:], delimiter="\t")}

            decisions = generate()
            for name, (classification, *markers) in expected.items():
                self.assertEqual(decisions[name][0], classification, name)
                for marker in markers:
                    self.assertIn(marker, decisions[name][1], name)
                self.assertIn("d21484342a1431b018f41e753b328ad049983649", decisions[name][1], name)

            source.write_text(source.read_text(encoding="utf-8") + "\n", encoding="utf-8")
            decisions = generate()
            for name in expected:
                self.assertEqual(decisions[name][0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", decisions[name][1], name)

    def test_windows_foreground_tests_are_classified_and_fail_closed(self):
        import csv
        import hashlib

        expected = {
            "the_newest_program_the_shell_started_is_in_front": (
                "C-reviewed", "shell with no child", "newest direct child", "conhost.exe", "grandchild helper", "public Foreground record"
            ),
            "a_direct_program_keeps_its_place_when_it_starts_a_helper": (
                "C-reviewed", "direct `node.exe` root", "cmd.exe", "PwSh.EXE", "powershell.exe", "nu.exe", "bash", "sh.exe"
            ),
        }
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "platform" / "windows_foreground.rs"
            source.parent.mkdir(parents=True)
            source.write_text("\n".join(f"#[test] fn {name}() {{}}" for name in expected) + "\n", encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "beba0bc34d0b385b65e2b1f00d3a6022f32a5b7b2afe982ec815eb0f98b74d38",
                source_sha256,
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                rows = csv.reader(output.read_text(encoding="utf-8").splitlines()[1:], delimiter="\t")
                return {row[3]: row[5:7] for row in rows}

            decisions = generate()
            for name, (classification, *markers) in expected.items():
                self.assertEqual(decisions[name][0], classification, name)
                for marker in markers:
                    self.assertIn(marker, decisions[name][1], name)
                self.assertIn("Core's Windows foreground-selection policy", decisions[name][1], name)

            source.write_text(source.read_text(encoding="utf-8") + "// changed source\n", encoding="utf-8")
            decisions = generate()
            for name in expected:
                self.assertEqual(decisions[name][0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", decisions[name][1], name)

    def test_windows_path_expansion_is_classified_and_fails_closed(self):
        import csv
        import hashlib

        name = "path_expands_user_and_late_added_system_variables"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "platform" / "windows_env.rs"
            source.parent.mkdir(parents=True)
            source.write_text(f'#[cfg(windows)]\n#[test]\nfn {name}() {{}}\n', encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "da1f76448e0b961ba533561caf6b200aa565f8770a619c5278d2ab76b1a54f53",
                source_sha256,
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                rows = csv.reader(output.read_text(encoding="utf-8").splitlines()[1:], delimiter="\t")
                return {row[3]: row[5:] for row in rows}

            decision = generate()[name]
            self.assertEqual(decision[0], "C-reviewed", name)
            for marker in ("ExpandEnvironmentStringsForUserW", "ProgramFiles", "APPDATA", "HC_UNKNOWN_WINPATH_VAR", "does not assign this Core PATH-expansion policy to the SDK"):
                self.assertIn(marker, decision[1], name)
            self.assertEqual(decision[2], "windows")

            source.write_text(source.read_text(encoding="utf-8") + "// changed source\n", encoding="utf-8")
            decision = generate()[name]
            self.assertEqual(decision[0], "C-unreviewed", name)
            self.assertIn("source SHA-256 changed", decision[1], name)

    def test_resume_protocol_parser_assertions_are_individually_classified_and_fail_closed(self):
        import csv
        import hashlib

        expected = {
            "authenticates_the_published_reports": ("C-reviewed", "authenticate", "60-second", "61 seconds", "wrong token", "action: None` on Windows", "does not assert the decoded cwd value"),
            "frames_at_every_split_and_restarts_after_an_unterminated_string": ("C-reviewed", "split", "8192-byte", "interrupted OSC", "cancelled"),
            "authenticated_malformed_reports_reject_but_untrusted_ones_are_ignored": ("C-reviewed", "authenticated report with `action: None`", "conflicting PID fields", "overflowed timestamp make authentication return `None`", "unpadded base64", "empty trailing argument", "ignored unknown field", "exactly 64 and return `action: None` at 65"),
        }
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "resume" / "protocol.rs"
            source.parent.mkdir(parents=True)
            source.write_text("\n".join(f"#[test] fn {name}() {{}}" for name in expected) + "\n", encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "801b8d1018d33ae3335613c29a325ccd55268b90b46c21a8b0c5eb95e4187192",
                source_sha256,
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                return {row[3]: row[5:7] for row in csv.reader(output.read_text(encoding="utf-8").splitlines()[1:], delimiter="\t")}

            decisions = generate()
            for name, (classification, *markers) in expected.items():
                self.assertEqual(decisions[name][0], classification, name)
                for marker in markers:
                    self.assertIn(marker, decisions[name][1], name)
                self.assertIn("d21484342a1431b018f41e753b328ad049983649", decisions[name][1], name)
            self.assertIn("Core-private report authentication", decisions["authenticates_the_published_reports"][1])
            self.assertIn("SDK preserves the raw terminal stream", decisions["frames_at_every_split_and_restarts_after_an_unterminated_string"][1])
            self.assertIn("does not parse or authenticate", decisions["authenticated_malformed_reports_reject_but_untrusted_ones_are_ignored"][1])

            source.write_text(source.read_text(encoding="utf-8") + "// changed source\\n", encoding="utf-8")
            decisions = generate()
            for name in expected:
                self.assertEqual(decisions[name][0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", decisions[name][1], name)

    def test_cli_helper_tests_are_individually_classified_and_fail_closed(self):
        import csv
        import hashlib

        expected = {
            "human_folders_follow_the_foreground_but_json_keeps_the_launch_folder": ("C-reviewed", "picker row and describe output"),
            "get_keeps_an_unsent_first_message_visible_to_people": ("C-reviewed", "first message NOT sent"),
            "every_api_method_has_a_command_or_is_api_only": ("C-reviewed", "membership in the `API_ONLY` list"),
            "a_command_line_becomes_the_api_request": ("B", "serialized send parameters"),
            "a_wait_prints_what_happened": ("C-reviewed", "formats timeout, exit code"),
            "older_compares_versions_as_numbers": ("C-reviewed", "checks numeric ordering"),
            "labels_need_a_key": ("B", "parameter map only"),
        }
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "cli" / "tests.rs"
            source.parent.mkdir(parents=True)
            source.write_text("\n".join(f"#[test] fn {name}() {{}}" for name in expected) + "\n", encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "2791e5cb85c10cc84c23bf3900567d3d0e8ff09471349d41cc1d30083211929e",
                source_sha256,
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                return {row[3]: row[5:7] for row in csv.reader(output.read_text(encoding="utf-8").splitlines()[1:], delimiter="\t")}

            decisions = generate()
            for name, (classification, reason) in expected.items():
                self.assertEqual(decisions[name][0], classification, name)
                self.assertIn(reason, decisions[name][1], name)
                self.assertIn("d21484342a1431b018f41e753b328ad049983649", decisions[name][1], name)
            self.assertIn("`if`/force/wait/timeout/caller", decisions["a_command_line_becomes_the_api_request"][1])
            self.assertIn("The last repeated `--label` key wins in this CLI adapter and is not an SDK contract", decisions["a_command_line_becomes_the_api_request"][1])
            self.assertIn("a full RPC request or removal effect", decisions["labels_need_a_key"][1])

            source.write_text(source.read_text(encoding="utf-8") + "// changed source\\n", encoding="utf-8")
            decisions = generate()
            for name in expected:
                self.assertEqual(decisions[name][0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", decisions[name][1], name)

    def test_file_edit_preconditions_are_classified_and_fail_closed(self):
        import hashlib

        name = "edits_each_match_once_in_the_original_and_never_overlap"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "files.rs"
            source.parent.mkdir(parents=True)
            source.write_text(f"#[test] fn {name}() {{}}\n", encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "7039f759a5a27e7560c4ebea2a0c97e8b1808457603773e4e88852af80d7d638",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True,
                    capture_output=True,
                    text=True,
                )
                return next(row.split("\t") for row in output.read_text(encoding="utf-8").splitlines()[1:])

            row = generate()
            self.assertEqual(row[5], "B", name)
            self.assertIn("each old string occurs exactly once in the file as it was", row[6])
            self.assertIn("does not independently establish original-text matching", row[6])
            self.assertIn("checks the overlapping duplicate-match message only", row[6])
            self.assertIn("edits do not overlap", row[6])
            self.assertIn("edit_failed", row[6])

            source.write_text(source.read_text(encoding="utf-8") + "// changed source\n", encoding="utf-8")
            row = generate()
            self.assertEqual(row[5], "C-unreviewed", name)
            self.assertIn("source SHA-256 changed", row[6])

    def test_relay_tests_are_individually_classified_and_fail_closed(self):
        import hashlib

        test_names = (
            "strips_only_the_queries_the_screen_answered",
            "images_are_answered_by_viewers_only",
            "replies_after_an_image_wait_for_a_viewer_to_answer",
            "recovery_finds_ground_between_images_even_when_every_read_ends_mid_image",
            "only_da1_waits_and_answers_must_be_complete_and_correlated",
            "no_viewer_preserves_reply_order_even_when_prompt_queries_follow_da1",
            "coalesced_queries_need_each_answer_but_skipped_feature_probes_do_not",
            "animation_frame_replies_with_an_assigned_number_are_forwarded_once",
            "payload_free_commands_wait_regardless_of_parameter_order",
            "long_strings_pass_through_untouched",
        )
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "relay.rs"
            source.parent.mkdir(parents=True)
            source.write_text("\n".join(f"#[test] fn {name}() {{}}" for name in test_names) + "\n", encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "aa15702b2fb872d19876def818bb29a2e66a2aa7a2431523568e4f0bdcad2891",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True,
                    capture_output=True,
                    text=True,
                )
                return {row.split("\t")[3]: row.split("\t")[5:] for row in output.read_text(encoding="utf-8").splitlines()[1:]}

            decisions = generate()
            for name in test_names:
                self.assertEqual(decisions[name][0], "B", name)
                self.assertIn("d21484342a1431b018f41e753b328ad049983649", decisions[name][1], name)
            reasons = {name: decisions[name][1] for name in test_names}
            self.assertIn("raw attach-output clause", reasons["long_strings_pass_through_untouched"])
            self.assertIn("byte at a time", reasons["long_strings_pass_through_untouched"])
            self.assertIn("does not inspect whether a second viewer's duplicate bytes reach the program", reasons["only_da1_waits_and_answers_must_be_complete_and_correlated"])
            self.assertIn("expiry after that answered wait emits nothing", reasons["only_da1_waits_and_answers_must_be_complete_and_correlated"])
            self.assertIn("A third unanswered ID 31 query expires and emits DA1", reasons["only_da1_waits_and_answers_must_be_complete_and_correlated"])
            self.assertIn("fourth query using image ID 32", reasons["only_da1_waits_and_answers_must_be_complete_and_correlated"])
            self.assertIn("directly conflicting with S05", reasons["animation_frame_replies_with_an_assigned_number_are_forwarded_once"])
            self.assertIn("r=2", reasons["animation_frame_replies_with_an_assigned_number_are_forwarded_once"])
            self.assertIn("sends an animation-frame command for image ID 31", reasons["animation_frame_replies_with_an_assigned_number_are_forwarded_once"])
            self.assertIn("not an S05 timing guarantee", reasons["animation_frame_replies_with_an_assigned_number_are_forwarded_once"])
            self.assertIn("docs/decisions/automatic-input-duplicate-replies.md", reasons["animation_frame_replies_with_an_assigned_number_are_forwarded_once"])
            self.assertIn("with only duplicate forwarding held unresolved", reasons["animation_frame_replies_with_an_assigned_number_are_forwarded_once"])
            self.assertIn("do not adopt it as SDK policy before resolution", reasons["animation_frame_replies_with_an_assigned_number_are_forwarded_once"])
            self.assertIn("no replayable continuation", reasons["recovery_finds_ground_between_images_even_when_every_read_ends_mid_image"])
            self.assertIn("PM strings", reasons["recovery_finds_ground_between_images_even_when_every_read_ends_mid_image"])
            self.assertNotIn("SOS strings", reasons["recovery_finds_ground_between_images_even_when_every_read_ends_mid_image"])
            self.assertIn("ground is found within the read", reasons["recovery_finds_ground_between_images_even_when_every_read_ends_mid_image"])
            self.assertIn("does not exercise AUTOMATIC_INPUT", reasons["images_are_answered_by_viewers_only"])
            self.assertIn("feature probe does not hold DA1", reasons["replies_after_an_image_wait_for_a_viewer_to_answer"])
            self.assertIn("two Kitty graphics queries and a feature query", reasons["coalesced_queries_need_each_answer_but_skipped_feature_probes_do_not"])
            self.assertIn("expiry after both answers emits nothing", reasons["coalesced_queries_need_each_answer_but_skipped_feature_probes_do_not"])
            self.assertIn("only bytes after the recovery offset", reasons["recovery_finds_ground_between_images_even_when_every_read_ends_mid_image"])
            self.assertIn("S05's arbitrary-split clause applies to viewer-generated replies", reasons["long_strings_pass_through_untouched"])
            self.assertIn("no wait is scheduled", reasons["no_viewer_preserves_reply_order_even_when_prompt_queries_follow_da1"])
            self.assertIn("There is no second-viewer duplicate assertion", reasons["payload_free_commands_wait_regardless_of_parameter_order"])
            self.assertIn("does not specify the exact DA1 waiting policy", reasons["replies_after_an_image_wait_for_a_viewer_to_answer"])

            source.write_text(source.read_text(encoding="utf-8") + "// changed source\n", encoding="utf-8")
            decisions = generate()
            for name in test_names:
                self.assertEqual(decisions[name][0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", decisions[name][1], name)

    def test_wait_tests_are_individually_classified_and_fail_closed(self):
        import csv
        import hashlib

        expected = {
            "what_ends_a_wait": ("B", "cleared status", "repeated idle status does not end"),
            "a_character_cut_between_chunks_is_matched_whole": ("B", "one byte at a time", "cannot become valid UTF-8"),
        }
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "wait.rs"
            source.parent.mkdir(parents=True)
            source.write_text("\n".join(f"#[test] fn {name}() {{}}" for name in expected) + "\n", encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "b393cd26fd8b0107e80ca6de223e2278a692e0d3521038d8f651e478f3021e13",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True,
                    capture_output=True,
                    text=True,
                )
                return {row[3]: row[5:7] for row in csv.reader(
                    output.read_text(encoding="utf-8").splitlines()[1:], delimiter="\t"
                )}

            decisions = generate()
            for name, (classification, *phrases) in expected.items():
                self.assertEqual(decisions[name][0], classification, name)
                for phrase in phrases:
                    self.assertIn(phrase, decisions[name][1], name)
                self.assertIn("d21484342a1431b018f41e753b328ad049983649", decisions[name][1], name)
            self.assertIn("already-not-working returns at once", decisions["what_ends_a_wait"][1])
            self.assertIn("output filter", decisions["a_character_cut_between_chunks_is_matched_whole"][1])

            source.write_text(source.read_text(encoding="utf-8") + "// changed source\n", encoding="utf-8")
            decisions = generate()
            for name in expected:
                self.assertEqual(decisions[name][0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", decisions[name][1], name)

    def test_registry_persistence_tests_are_individually_classified_and_fail_closed(self):
        import hashlib

        test_names = (
            "a_slow_write_keeps_only_the_newest_pending_snapshot_and_drop_flushes_it",
            "flush_waits_for_the_atomic_replacement",
            "a_flush_does_not_wait_for_later_snapshots",
            "a_failed_flush_reports_the_error_and_retries_the_newest_snapshot",
        )
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "runtime" / "persistence.rs"
            source.parent.mkdir(parents=True)
            source.write_text("\n".join(f"#[test] fn {name}() {{}}" for name in test_names) + "\n", encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "cefd3c2e28e817d80d22e398d70fa78fa757681a5d83fff7294c2609a1cf04f9",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True,
                    capture_output=True,
                    text=True,
                )
                return {row.split("\t")[3]: row.split("\t")[5:] for row in output.read_text(encoding="utf-8").splitlines()[1:]}

            decisions = generate()
            expected_reasons = {
                "a_slow_write_keeps_only_the_newest_pending_snapshot_and_drop_flushes_it": "Drop waits for the active write, writes only the newest pending bytes [3]",
                "flush_waits_for_the_atomic_replacement": "assertions check flush completion and final on-disk state, not atomic visibility",
                "a_flush_does_not_wait_for_later_snapshots": "flush completes after [1] finishes even while [2] is still blocked",
                "a_failed_flush_reports_the_error_and_retries_the_newest_snapshot": "flush reports `disk failed`; the worker then writes [3]",
            }
            for name, phrase in expected_reasons.items():
                self.assertEqual(decisions[name][0], "C-reviewed", name)
                self.assertIn("d21484342a1431b018f41e753b328ad049983649", decisions[name][1], name)
                self.assertIn(phrase, decisions[name][1], name)

            source.write_text(source.read_text(encoding="utf-8") + "// changed source\n", encoding="utf-8")
            decisions = generate()
            for name in test_names:
                self.assertEqual(decisions[name][0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", decisions[name][1], name)

    def test_cli_documentation_tests_are_individually_classified_and_fail_closed(self):
        import csv
        import hashlib

        expected = {
            "help_reference_and_examples_are_current": (
                "generated CLI documentation stays synchronized with shipped help",
                "checks Markdown command examples against the discovered CLI commands and flags",
                "do not test RPC serialization, results, or wire behavior exposed by the SDK",
            ),
            "checker_catches_drift_without_treating_program_arguments_as_hc_flags": (
                "supplies valid and invalid command-line text",
                "unknown subcommands and flags",
                "program arguments are treated as opaque",
                "not an SDK operation, RPC mapping, or wire contract",
            ),
        }
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "tests" / "cli_docs.rs"
            source.parent.mkdir(parents=True)
            source.write_text("\n".join(f"#[test] fn {name}() {{}}" for name in expected) + "\n", encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "c6805696625a837f7ab35654562ef6f297b50b2a570f18055d08d3f546b45759",
                source_sha256,
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                return {row[3]: row[5:7] for row in csv.reader(output.read_text(encoding="utf-8").splitlines()[1:], delimiter="\t")}

            decisions = generate()
            for name, markers in expected.items():
                self.assertEqual(decisions[name][0], "C-reviewed", name)
                for marker in markers:
                    self.assertIn(marker, decisions[name][1], name)
                self.assertIn("d21484342a1431b018f41e753b328ad049983649", decisions[name][1], name)

            source.write_text(source.read_text(encoding="utf-8") + "// changed source\n", encoding="utf-8")
            decisions = generate()
            for name in expected:
                self.assertEqual(decisions[name][0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", decisions[name][1], name)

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

    def test_core_picker_tests_are_individually_classified_and_fail_closed(self):
        import hashlib

        test_names = (
            "a_narrow_screen_shows_the_short_form_and_keeps_the_status",
            "one_read_can_hold_many_keys",
            "children_sit_under_their_parent_with_guide_lines",
            "many_children_fold_until_opened",
            "colors_are_kept_but_never_matched_or_counted",
            "a_match_keeps_its_parents_on_screen",
            "fuzzy_matching_is_an_ordered_subsequence",
        )
        expected_ids = {f"Core:crates/herdr-core/src/picker.rs::{name}" for name in test_names}
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "picker.rs"
            source.parent.mkdir(parents=True)
            source.write_text(
                "".join(f"#[test] fn {name}() {{}}\n" for name in test_names),
                encoding="utf-8",
            )
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "1928b6241a51cfb405937d71a4f48938fa18f7564ad94aa8f20d22ff4851d3c7",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"
            command = [
                sys.executable,
                str(generator),
                "--core",
                str(core),
                "--app",
                str(app),
                "--output",
                str(output),
            ]

            subprocess.run(command, check=True, capture_output=True, text=True)
            rows = [line.split("\t") for line in output.read_text(encoding="utf-8").splitlines()[1:]]
            self.assertEqual(len(rows), len(expected_ids))
            self.assertEqual({row[1] for row in rows}, expected_ids)
            for row in rows:
                self.assertEqual(row[4], source_sha256, row[1])
                self.assertEqual(row[5], "C-reviewed", row[1])
                self.assertTrue(row[6].strip(), row[1])
                self.assertIn("docs/spec/scope.md", row[6], row[1])

            source.write_text(source.read_text(encoding="utf-8") + "// source changed\n", encoding="utf-8")
            subprocess.run(command, check=True, capture_output=True, text=True)
            rows = [line.split("\t") for line in output.read_text(encoding="utf-8").splitlines()[1:]]
            self.assertEqual(len(rows), len(expected_ids))
            self.assertEqual({row[1] for row in rows}, expected_ids)
            for row in rows:
                self.assertEqual(row[5], "C-unreviewed", row[1])
                self.assertIn("source SHA-256 changed", row[6], row[1])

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

    def test_document_rpc_decisions_match_reviewed_source_and_fail_closed(self):
        import hashlib

        expected = {
            "a_subscription_can_ask_for_documents_by_name": "B",
            "documents_are_versioned_persisted_and_evented": "B",
            "corrupt_documents_are_quarantined_without_stopping_the_core": "C-reviewed",
            "exactly_one_client_can_write_a_version": "B",
            "terminal_filtered_subscribers_do_not_hear_document_changes": "B",
            "documents_reject_invalid_names_and_oversized_values": "B",
            "reconnecting_a_machine_tells_document_readers_to_refetch": "B",
            "documents_work_through_another_core_without_rewriting_json": "B",
        }
        test_source = "".join(f"#[test] fn {name}() {{}}\n" for name in expected)
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "tests" / "docs.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "af322df3c490e0294340bdc0fa19124d6709cf9a79f8f5ae61c34ee0497a6db0",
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
            for name, classification in expected.items():
                self.assertEqual(decisions[name][0], classification, name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", decisions[name][1], name)
            reasons = {name: decisions[name][1] for name in expected}
            self.assertIn("versioned JSON-RPC document contract", reasons["documents_are_versioned_persisted_and_evented"])
            self.assertIn("renamed from docs.json to docs.json.bad", reasons["corrupt_documents_are_quarantined_without_stopping_the_core"])
            self.assertIn("exactly one returns version 1", reasons["exactly_one_client_can_write_a_version"])
            self.assertIn("public remote event-recovery", reasons["reconnecting_a_machine_tells_document_readers_to_refetch"])

            source.write_text(test_source + "// changed source\n", encoding="utf-8")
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

    def test_terminal_registry_decisions_match_reviewed_source_and_fail_closed(self):
        import hashlib

        expected = {
            "keep_preserves_losses_without_retention_or_rm_but_exit_and_kill_are_final": "B",
            "a_child_is_kept_until_its_live_parent_has_seen_it": "C-reviewed",
            "ids_are_never_reused_and_names_follow_their_live_holder": "B",
            "ids_count_with_a_digit_then_digits_and_consonants": "C-reviewed",
            "retention_keeps_a_day_and_at_most_500_finished": "C-reviewed",
        }
        test_source = "".join(f"#[test] fn {name}() {{}}\n" for name in expected)
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "terminals.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "2c4e7511a48a292f85b01e2a127d6269222c97acd1c89797c071f2cdc7502a06",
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
            for name, classification in expected.items():
                self.assertEqual(decisions[name][0], classification, name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", decisions[name][1], name)
            reasons = {name: decisions[name][1] for name in expected}
            self.assertIn("kept loss versus final exit/kill", reasons["keep_preserves_losses_without_retention_or_rm_but_exit_and_kill_are_final"])
            self.assertIn("not specified by OpenRPC or S05", reasons["a_child_is_kept_until_its_live_parent_has_seen_it"])
            self.assertIn("latest record until another live record takes it", reasons["ids_are_never_reused_and_names_follow_their_live_holder"])
            self.assertIn("address encoding", reasons["ids_count_with_a_digit_then_digits_and_consonants"])
            self.assertIn("retention thresholds", reasons["retention_keeps_a_day_and_at_most_500_finished"])

            source.write_text(test_source + "// changed source\n", encoding="utf-8")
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

    def test_viewer_activity_decisions_match_reviewed_source_and_fail_closed(self):
        import hashlib

        expected = {
            "automatic_replies_do_not_take_the_size": "B",
            "image_answers_arrive_before_the_replies_after_them": "B",
            "two_viewers_reply_once_per_image_query_even_when_one_is_late_or_detaches": "B",
            "a_viewer_that_shows_no_images_delays_replies_only_briefly": "B",
        }
        test_source = "".join(f"#[test] fn {name}() {{}}\n" for name in expected)
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "tests" / "viewer_activity.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "26521a28ffc622f4f9cfb291634cdbff2a1259eab94732beec7778395f3c83f7",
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
            for name, classification in expected.items():
                self.assertEqual(decisions[name][0], classification, name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", decisions[name][1], name)
            reasons = {name: decisions[name][1] for name in expected}
            self.assertIn("AUTOMATIC_INPUT", reasons["automatic_replies_do_not_take_the_size"])
            self.assertIn("the program before the Core response DA1", reasons["image_answers_arrive_before_the_replies_after_them"])
            self.assertIn("duplicate bytes reach the program unchanged", reasons["two_viewers_reply_once_per_image_query_even_when_one_is_late_or_detaches"])
            self.assertIn("two-second test bound", reasons["a_viewer_that_shows_no_images_delays_replies_only_briefly"])

            source.write_text(test_source + "// changed source\n", encoding="utf-8")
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

    def test_foreground_status_decisions_match_reviewed_source_and_fail_closed(self):
        import hashlib

        expected = {
            "root_agent_keeps_status_when_a_foreground_tool_returns": "B",
            "a_shell_that_execs_an_agent_keeps_its_status": "B",
            "a_template_command_wrapper_keeps_live_status": "B",
            "child_exit_before_a_foreground_sample_still_clears_status": "B",
            "a_shell_script_root_keeps_its_agents_status": "B",
            "an_app_command_wrapper_clears_status_after_execing_its_interactive_shell": "B",
        }
        test_source = "".join(f"#[test] fn {name}() {{}}\n" for name in expected)
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "tests" / "foreground.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "d11edcd4be07ccb5c0c39d5682d0961d331f93aa7c0e36eb9f2df940fc2b67c3",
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
            for name, classification in expected.items():
                self.assertEqual(decisions[name][0], classification, name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", decisions[name][1], name)
            reasons = {name: decisions[name][1] for name in expected}
            self.assertIn("status remains working", reasons["root_agent_keeps_status_when_a_foreground_tool_returns"])
            self.assertIn("exec", reasons["a_shell_that_execs_an_agent_keeps_its_status"])
            self.assertIn("template command", reasons["a_template_command_wrapper_keeps_live_status"])
            self.assertIn("short-lived child before the next foreground sample", reasons["child_exit_before_a_foreground_sample_still_clears_status"])
            self.assertIn("shell-script root", reasons["a_shell_script_root_keeps_its_agents_status"])
            self.assertIn("status clears to null", reasons["an_app_command_wrapper_clears_status_after_execing_its_interactive_shell"])

            source.write_text(test_source + "// changed source\n", encoding="utf-8")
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

    def test_status_model_decisions_match_reviewed_source_and_fail_closed(self):
        import hashlib

        expected = {
            "the_turn_counts_every_way_of_leaving_working": "B",
            "the_status_time_moves_only_when_the_word_changes": "B",
            "getting_stuck_is_news_even_outside_a_turn": "C-reviewed",
            "clear_removes_a_record_and_its_children": "B",
            "reports_encode_back_to_what_the_parser_reads": "C-reviewed",
        }
        test_source = "".join(f"#[test] fn {name}() {{}}\n" for name in expected)
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "status.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "7900927179a0ba543e89e0d2b4ee43736fe8974b811d709acdc36daf2c6e0141",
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
            for name, classification in expected.items():
                self.assertEqual(decisions[name][0], classification, name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", decisions[name][1], name)
            reasons = {name: decisions[name][1] for name in expected}
            self.assertIn("turn event", reasons["the_turn_counts_every_way_of_leaving_working"])
            self.assertIn("status_ms", reasons["the_status_time_moves_only_when_the_word_changes"])
            self.assertIn("parent-news bookkeeping", reasons["getting_stuck_is_news_even_outside_a_turn"])
            self.assertIn("clears `build`", reasons["clear_removes_a_record_and_its_children"])
            self.assertIn("parser/encoder round trip", reasons["reports_encode_back_to_what_the_parser_reads"])

            source.write_text(test_source + "// changed source\n", encoding="utf-8")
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

    def test_stitch_helper_decisions_match_reviewed_source_and_fail_closed(self):
        import hashlib

        expected = (
            "similar_screens_tolerate_a_small_changing_region",
            "a_scroll_up_adds_only_the_new_rows",
            "a_sticky_header_is_not_repeated",
            "text_a_pinned_header_hid_comes_back_on_the_next_page",
            "repeated_continuation_rows_survive_scrolling",
            "an_appearing_scrollbar_is_ignored_and_rows_are_kept_as_they_were",
            "a_retained_anchor_still_matches_after_the_thumb_moves",
            "scrollbar_handling_never_hides_real_text_or_aligns_unrelated_pages",
            "unchanged_and_unaligned_pages_leave_history_alone",
            "at_the_top_a_changing_status_row_still_counts_as_unchanged",
            "competing_unique_anchors_do_not_prove_a_distance",
            "repeated_rows_alone_do_not_prove_a_distance",
        )
        test_source = "".join(f"#[test] fn {name}() {{}}\n" for name in expected)
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "stitch.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "05827f26a8f10c6fc468f150e76e82fe33c7772590d4274265b14da0bdf85253",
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
            for name in expected:
                self.assertEqual(decisions[name][0], "C-reviewed", name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", decisions[name][1], name)
            reasons = {name: decisions[name][1] for name in expected}
            self.assertIn("changing status row", reasons[expected[0]])
            self.assertIn("Advanced(2)", reasons[expected[1]])
            self.assertIn("sticky header", reasons[expected[2]])
            self.assertIn("pinned header", reasons[expected[3]])
            self.assertIn("repeated continuation rows", reasons[expected[4]])
            self.assertIn("track/thumb", reasons[expected[5]])
            self.assertIn("retained unique anchor", reasons[expected[6]])
            self.assertIn("real text", reasons[expected[7]])
            self.assertIn("Merge::Unchanged", reasons[expected[8]])
            self.assertIn("status row", reasons[expected[9]])
            self.assertIn("competing unique row anchors", reasons[expected[10]])
            self.assertIn("only repeated `a` and `b` rows", reasons[expected[11]])

            source.write_text(test_source + "// changed source\n", encoding="utf-8")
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

    def test_remote_state_decisions_match_reviewed_source_and_fail_closed(self):
        import hashlib

        expected = {
            "removing_or_replacing_a_machine_drops_its_status_poll": "C-reviewed",
            "a_send_on_an_already_closed_line_fails_without_waiting": "B",
            "remote_misses_and_renames_keep_subscribers_on_the_current_machine": "B",
            "the_line_lost_notice_shows_even_if_the_line_dropped_mid_sequence": "C-reviewed",
            "the_line_lost_notice_fits_narrow_grids_without_changing_autowrap": "C-reviewed",
            "frames_on_a_local_channel_do_not_wait_for_the_state_lock_when_another_channel_is_relayed": "C-reviewed",
        }
        test_source = "".join(f"#[test] fn {name}() {{}}\n" for name in expected)
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "remote" / "tests.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "699305f4f0cdb181fd2f5789b6f83d81d751bad1e0b3d01a64a622ce28856313",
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
            for name, classification in expected.items():
                self.assertEqual(decisions[name][0], classification, name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", decisions[name][1], name)
            reasons = {name: decisions[name][1] for name in expected}
            self.assertIn("abort", reasons["removing_or_replacing_a_machine_drops_its_status_poll"])
            self.assertIn("lost-line error", reasons["a_send_on_an_already_closed_line_fails_without_waiting"])
            self.assertIn("renamed/t1", reasons["remote_misses_and_renames_keep_subscribers_on_the_current_machine"])
            self.assertIn("Ghostty screen", reasons["the_line_lost_notice_shows_even_if_the_line_dropped_mid_sequence"])
            self.assertIn("autowrap", reasons["the_line_lost_notice_fits_narrow_grids_without_changing_autowrap"])
            self.assertIn("state lock", reasons["frames_on_a_local_channel_do_not_wait_for_the_state_lock_when_another_channel_is_relayed"])

            source.write_text(test_source + "// changed source\n", encoding="utf-8")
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

    def test_graphics_correlation_decisions_match_reviewed_source_and_fail_closed(self):
        import hashlib

        expected = {
            "non_kitty_apcs_do_not_affect_answer_correlation": "C-reviewed",
            "number_answers_can_include_an_allocated_id_and_silent_viewers_use_bounded_memory": "C-reviewed",
        }
        test_source = "".join(f"#[test] fn {name}() {{}}\n" for name in expected)
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "relay" / "graphics.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "0492e75b3182c42cda2c5341fde8547dd79ba584414c3f203941213498d76cec",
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
            for name in expected:
                self.assertEqual(decisions[name][0], "C-reviewed", name)
                self.assertIn("pinned d21484342a1431b018f41e753b328ad049983649", decisions[name][1].lower(), name)
            reasons = {name: decisions[name][1] for name in expected}
            self.assertIn("non-Kitty APC", reasons["non_kitty_apcs_do_not_affect_answer_correlation"])
            self.assertIn("4,096-entry cap", reasons["number_answers_can_include_an_allocated_id_and_silent_viewers_use_bounded_memory"])
            self.assertIn("case-insensitive", reasons["number_answers_can_include_an_allocated_id_and_silent_viewers_use_bounded_memory"])
            self.assertIn("multi-viewer duplicate policy remains unresolved", reasons["number_answers_can_include_an_allocated_id_and_silent_viewers_use_bounded_memory"])

            source.write_text(test_source + "// changed source\n", encoding="utf-8")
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

    def test_detach_key_decision_matches_reviewed_source_and_fails_closed(self):
        import hashlib

        name = "detach_keys_are_ctrl_chords_only"
        test_source = '''#[test]
fn detach_keys_are_ctrl_chords_only() {
    assert_eq!(Config::default().detach_key().unwrap(), DetachKey { byte: 0x1c, code: 92 });
    assert_eq!(key("ctrl+]").unwrap(), DetachKey { byte: 0x1d, code: 93 });
    assert_eq!(key("ctrl+A").unwrap(), DetachKey { byte: 0x01, code: 97 });
    for bad in ["alt+x", "ctrl+", "ctrl+ab", "ctrl+1", "x"] {
        assert_eq!(key(bad).unwrap_err().kind, "config", "{bad}");
    }
}
'''
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "config.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "733e100f5ea7b7466b78772a73dbbe5eb0693902d57a0ca166aa417543ebc31a",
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
            reason = decisions[name][1]
            self.assertIn("default ctrl+\\ maps to byte 0x1c and Kitty key code 92", reason)
            self.assertIn("ctrl+] maps to byte 0x1d/code 93", reason)
            self.assertIn("ctrl+A is normalized to byte 0x01/code 97", reason)
            self.assertIn("alt+x, ctrl+, ctrl+ab, ctrl+1, and x", reason)
            self.assertIn("CLI detach interaction", reason)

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

    def test_foreground_shell_flags_decision_matches_reviewed_source_and_fails_closed(self):
        import hashlib

        name = "command_flags_keep_shell_roots_from_clearing_live_status"
        test_source = '''#[test]
fn command_flags_keep_shell_roots_from_clearing_live_status() {
    for shell in ["sh", "bash", "zsh", "fish", "nu", "dash", "ksh", "tcsh"] {
        let mut root = Foreground { pid: 1, name: shell.into(), argv: vec![shell.into()], cwd: "/".into() };
        assert!(shell_root(&root), "{shell}");
        for arg in ["-i", "-li", "--login", "--no-config"] {
            root.argv = vec![shell.into(), arg.into()];
            assert!(shell_root(&root), "{shell} {arg}");
        }
        for arg in ["-c", "-cecho", "-ic echo", "--command", "--command=echo", "--commands", "--commands=echo"] {
            root.argv = vec![shell.into(), arg.into()];
            assert!(!shell_root(&root), "{shell} {arg}");
        }
    }
}
'''
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "foreground.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "9313183d00704a596c91d7570f19cf4473e081c61a05e7e9b013ce26f632632b",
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
            self.assertEqual(decisions[name][0], "B", name)
            reason = decisions[name][1]
            self.assertIn("each of sh, bash, zsh, fish, nu, dash, ksh, and tcsh", reason)
            self.assertIn("-i, -li, --login, or --no-config", reason)
            self.assertIn("-c, -cecho, -ic echo, --command, --command=echo, --commands, and --commands=echo", reason)
            self.assertIn("clear status when the root interactive shell returns", reason)
            self.assertIn("enabled only where foreground_tracks_jobs() is true (`cfg!(unix)`)", reason)
            self.assertIn("Unix caller-visible status outcomes", reason)
            self.assertIn("do not port Core shell-argument parsing or expect this clearing on Windows or Unix PowerShell", reason)
            self.assertIn("schema/README.md SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b", reason)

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

    def test_kept_restart_backoff_decision_matches_reviewed_source_and_fails_closed(self):
        import hashlib

        name = "retries_back_off_forever_and_reset_only_after_a_stable_program"
        test_source = '''#[test]
fn retries_back_off_forever_and_reset_only_after_a_stable_program() {
    for delay in [1500, 3000, 6000, 12_000, 30_000, 60_000, 60_000] {
        t.schedule_restart(100_000);
        assert_eq!(t.restart_delay_ms, delay);
        assert_eq!(t.restart_after_ms, 100_000 + delay);
    }
    t.program_started_ms = Some(90_001);
    t.schedule_restart(100_000);
    assert_eq!(t.restart_delay_ms, 60_000, "a short-lived program does not reset retries");
    t.program_started_ms = Some(90_000);
    t.schedule_restart(100_000);
    assert_eq!(t.restart_delay_ms, 1500);
    t.schedule_restart(100_000);
    assert_eq!(t.restart_delay_ms, 3000);
    assert!(t.is_live());
}
'''
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "kept.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "9721986dad25185d7d55b0e845ff0a0b527ffce455f1b4806539705622dfca24",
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
            self.assertEqual(decisions[name][0], "B", name)
            reason = decisions[name][1]
            self.assertIn("repeated restart delays of 1.5, 3, 6, 12, 30, and 60 seconds", reason)
            self.assertIn("two consecutive 60-second retries and checks both restart deadlines", reason)
            self.assertIn("10-second stable reset", reason)
            self.assertIn("restart_after_ms", reason)
            self.assertIn("verify retry/restarted behavior through SDK events and terminal state", reason)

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

    def test_named_key_encoding_decision_matches_reviewed_source_and_fails_closed(self):
        import hashlib

        name = "names_encode_like_a_real_terminal_in_the_programs_modes"
        test_source = '''#[test]
fn names_encode_like_a_real_terminal_in_the_programs_modes() {
    assert_eq!(keys(&screen, &["enter", "esc", "tab", "backspace", "a", "shift+a", "7", "ctrl+c", "alt+x", "up", "f1", "space"]),
        ["\\r", "\\x1b", "\\t", "\\x7f", "a", "A", "7", "\\x03", "\\x1bx", "\\x1b[A", "\\x1bOP", " "]);
    screen.write(b"\\x1b[?1h");
    assert_eq!(keys(&screen, &["up", "left"]), ["\\x1bOA", "\\x1bOD"]);
    screen.write(b"\\x1b[>1u");
    assert_eq!(keys(&screen, &["esc", "ctrl+backslash"]), ["\\x1b[27u", "\\x1b[92;5u"]);
    for bad in ["hello", "hyper+x", "f13", "ctrl+", ""] {
        assert!(encode(&screen, bad).is_err(), "{bad}");
    }
}
'''
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "keys.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "a8b778e4b203efc00a212b01eec4902c2913f94f96e7d2dc8c5b57cb6eb1d25b",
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
            self.assertEqual(decisions[name][0], "B", name)
            reason = decisions[name][1]
            self.assertIn("terminal.keys", reason)
            self.assertIn("enter, esc, tab, backspace", reason)
            self.assertIn("after DEC application-cursor mode, up/left produce ESC O A/D", reason)
            self.assertIn("after Kitty keyboard negotiation, esc/ctrl+backslash produce ESC[27u and ESC[92;5u", reason)
            self.assertIn("hello, hyper+x, f13, ctrl+, and empty names fail", reason)
            self.assertIn("api.rs SHA-256 3364ed7c1981ec52b5338a82fa290c848d38b9767be3e2991411712c630556e5", reason)
            self.assertIn("input.rs SHA-256 fa9dc19803608cbfe9d22d9f11fee013ffa9dd4572fe22fd110d395637c8ceeb", reason)
            self.assertIn("raw-mode child", reason)
            self.assertIn("attach-stream contract separately", reason)
            self.assertIn("OpenRPC SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8", reason)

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

    def test_locale_fallback_decision_matches_reviewed_source_and_fails_closed(self):
        import hashlib

        name = "a_missing_locale_comes_from_the_system_else_english"
        test_source = '''#[test]
fn a_missing_locale_comes_from_the_system_else_english() {
    assert_eq!(missing_lang(&env(&[]), Some("tr_TR".into()), all).as_deref(), Some("tr_TR.UTF-8"));
    assert_eq!(missing_lang(&env(&[]), Some("en_TR".into()), none).as_deref(), Some("en_US.UTF-8"));
    assert_eq!(missing_lang(&env(&[]), None, all).as_deref(), Some("en_US.UTF-8"));
    assert_eq!(missing_lang(&env(&[("LANG", "")]), Some("de_DE".into()), all).as_deref(), Some("de_DE.UTF-8"), "empty is missing");
    for set in ["LANG", "LC_ALL", "LC_CTYPE"] {
        assert_eq!(missing_lang(&env(&[(set, "C")]), Some("tr_TR".into()), all), None, "{set} chosen by the user");
    }
}
'''
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "locale.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "1b9f0dc7d32a45278c4f45b9188830472ab66bea1af60208ace211e29db43fb2",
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
            reason = decisions[name][1]
            self.assertIn("a present tr_TR.UTF-8 locale is selected", reason)
            self.assertIn("unavailable en_TR and absent system locale fall back to en_US.UTF-8", reason)
            self.assertIn("absent system locale fall back to en_US.UTF-8", reason)
            self.assertIn("empty LANG is treated as missing", reason)
            self.assertIn("any nonempty LANG, LC_ALL, or LC_CTYPE preserves the user setting", reason)
            self.assertIn("managed child-process environment on macOS", reason)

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

    def test_macos_appkit_gui_login_decision_matches_reviewed_source_and_fails_closed(self):
        import hashlib

        name = "a_missing_gui_login_is_not_eligible_for_appkit"
        test_source = '''#[test]
fn a_missing_gui_login_is_not_eligible_for_appkit() {
    assert!(!gui_session_usable(u32::MAX));
}
'''
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "platform" / "macos_appkit.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "eea5255f1aea49003d1d1bd2694e7e2ad42f4f827a6e3d00f6d948cbc48c5de4",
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
            self.assertIn("u32::MAX", decisions[name][1])
            self.assertIn("launchctl login session", decisions[name][1])
            self.assertIn("macOS AppKit accessory-app startup", decisions[name][1])
            self.assertIn("not a public SDK RPC, stream, or client-side OS integration", decisions[name][1])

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

    def test_unix_login_environment_parser_decision_matches_reviewed_source_and_fails_closed(self):
        import hashlib

        name = "login_environment_ignores_profile_chatter_and_preserves_values"
        test_source = '''#[test]
fn login_environment_ignores_profile_chatter_and_preserves_values() {
    let vars = parse(b"hello\\n\\0HC_LOGIN_ENV\\0PATH=/home/me/bin:/bin\\0VALUE=one\\ntwo=three\\0\\0HC_LOGIN_END\\0goodbye\\n").unwrap();
    assert_eq!(vars[std::ffi::OsStr::new("PATH")], "/home/me/bin:/bin");
    assert_eq!(vars[std::ffi::OsStr::new("VALUE")], "one\\ntwo=three");
    assert!(parse(b"hello\\n").is_err());
    assert!(parse(b"\\0HC_LOGIN_ENV\\0PATH=/bin").is_err());
}
'''
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "platform" / "unix_login.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "7b9c0c1bcedf039432b962d6c435ec2b8da1d2dd66bfc7ecc0858a802d5f780f",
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
            reason = decisions[name][1]
            self.assertIn("ignores bytes before HC_LOGIN_ENV and after HC_LOGIN_END", reason)
            self.assertIn("PATH=/home/me/bin:/bin", reason)
            self.assertIn("VALUE containing the embedded newline", reason)
            self.assertIn("rejects both missing start and missing end markers", reason)
            self.assertIn("Core’s Unix login-shell environment capture", reason)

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

    def test_external_module_cfg_is_inherited_by_test_rows(self):
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            platform = core / "crates" / "herdr-core" / "src" / "platform"
            platform.mkdir(parents=True)
            (platform / "mod.rs").write_text(
                '#[cfg(target_os = "macos")]\nmod macos_appkit;\n#[cfg(unix)]\nmod unix_login;\n',
                encoding="utf-8",
            )
            (platform / "macos_appkit.rs").write_text(
                "#[test] fn appkit_case() {}\n",
                encoding="utf-8",
            )
            (platform / "unix_login.rs").write_text(
                "#[test] fn unix_login_case() {}\n",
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
            entries = {row.split(chr(9))[3]: row.split(chr(9))[7] for row in rows[1:]}
            self.assertEqual(entries["appkit_case"], 'target_os = "macos"')
            self.assertEqual(entries["unix_login_case"], "unix")


    def test_environment_decisions_match_reviewed_source_and_fail_closed(self):
        import hashlib

        expected = {
            "a_restart_restores_settings_without_reusing_paths_or_lifecycle_marks": "B",
            "a_fresh_ssh_environment_uses_normal_service_filtering_but_direct_keeps_its_session": "B",
            "windows_path_keys_are_matched_without_case": "B",
            "a_restart_refreshes_only_a_dead_saved_ssh_agent_socket": "B",
            "xpc_flags_belong_to_neither_a_replacement_core_nor_its_programs": "C-reviewed",
        }
        declarations = {
            "a_restart_restores_settings_without_reusing_paths_or_lifecycle_marks": "#[test]",
            "a_fresh_ssh_environment_uses_normal_service_filtering_but_direct_keeps_its_session": '#[cfg(target_os = "linux")]\n#[test]',
            "windows_path_keys_are_matched_without_case": "#[cfg(windows)]\n#[test]",
            "a_restart_refreshes_only_a_dead_saved_ssh_agent_socket": '#[cfg(target_os = "macos")]\n#[test]',
            "xpc_flags_belong_to_neither_a_replacement_core_nor_its_programs": '#[cfg(target_os = "macos")]\n#[tokio::test]',
        }
        test_source = "".join(
            f"{declarations[name]}\n{'async ' if name == 'xpc_flags_belong_to_neither_a_replacement_core_nor_its_programs' else ''}fn {name}() {{}}\n"
            for name in expected
        )
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "platform" / "environment_tests.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "c22022736c6b12ce5d5a3b37e6041eb7660fee8099700e849d51264478c4b27e",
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
            decisions = {row.split(chr(9))[3]: row.split(chr(9))[5:] for row in rows[1:]}
            for name, classification in expected.items():
                self.assertEqual(decisions[name][0], classification, name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", decisions[name][1], name)
            reasons = {name: decisions[name][1] for name in expected}
            self.assertIn("launcher HOME, HC_SESSION, and HC_SOCKET", reasons["a_restart_restores_settings_without_reusing_paths_or_lifecycle_marks"])
            self.assertIn("HC_SCOPE", reasons["a_restart_restores_settings_without_reusing_paths_or_lifecycle_marks"])
            self.assertIn("systemd-service environment", reasons["a_fresh_ssh_environment_uses_normal_service_filtering_but_direct_keeps_its_session"])
            self.assertIn("SSH_AUTH_SOCK", reasons["a_fresh_ssh_environment_uses_normal_service_filtering_but_direct_keeps_its_session"])
            self.assertIn("case-insensitive HOME", reasons["windows_path_keys_are_matched_without_case"])
            self.assertIn("live saved SSH_AUTH_SOCK", reasons["a_restart_refreshes_only_a_dead_saved_ssh_agent_socket"])
            self.assertIn("XPC_FLAGS", reasons["xpc_flags_belong_to_neither_a_replacement_core_nor_its_programs"])
            self.assertIn("do not name these XPC keys", reasons["xpc_flags_belong_to_neither_a_replacement_core_nor_its_programs"])
            self.assertEqual(decisions["a_fresh_ssh_environment_uses_normal_service_filtering_but_direct_keeps_its_session"][2], 'target_os = "linux"')
            self.assertEqual(decisions["windows_path_keys_are_matched_without_case"][2], "windows")
            self.assertEqual(decisions["a_restart_refreshes_only_a_dead_saved_ssh_agent_socket"][2], 'target_os = "macos"')

            source.write_text(test_source + "// changed source\\n", encoding="utf-8")
            subprocess.run(
                [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                check=True,
                capture_output=True,
                text=True,
            )
            rows = output.read_text(encoding="utf-8").splitlines()
            decisions = {row.split(chr(9))[3]: row.split(chr(9))[5:] for row in rows[1:]}
            for name in expected:
                self.assertEqual(decisions[name][0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", decisions[name][1], name)

    def test_sweep_decisions_match_reviewed_source_and_fail_closed(self):
        import hashlib

        expected = {
            "finds_only_processes_carrying_the_token": "B",
            "a_child_that_dropped_the_token_still_counts_while_its_parent_does": "B",
            "a_process_older_than_its_token_is_never_read": "C-reviewed",
            "a_fresh_token_finds_its_own_in_a_shifted_time_namespace": "C-reviewed",
            "a_fresh_token_finds_its_own": "C-reviewed",
        }
        test_source = "".join(
            ('#[test] #[ignore = "run by the test above, inside a time namespace"] ' if name == "a_fresh_token_finds_its_own" else "#[test] ")
            + f"fn {name}() {{}}\n"
            for name in expected
        )
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "sweep.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "870cf1f63bc4825b6cd6c1dcab1983141b9be09f6426e9ba4a9d82b138e31545",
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
            decisions = {row.split(chr(9))[3]: row.split(chr(9))[5:] for row in rows[1:]}
            for name, classification in expected.items():
                self.assertEqual(decisions[name][0], classification, name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", decisions[name][1], name)
            reasons = {name: decisions[name][1] for name in expected}
            self.assertIn("matching child", reasons["finds_only_processes_carrying_the_token"])
            self.assertIn("everything it started ends when it exits", reasons["a_child_that_dropped_the_token_still_counts_while_its_parent_does"])
            self.assertIn("synthetic future timestamp", reasons["a_process_older_than_its_token_is_never_read"])
            self.assertIn("shifted Linux time namespace", reasons["a_fresh_token_finds_its_own_in_a_shifted_time_namespace"])
            self.assertIn("private members helper", reasons["a_fresh_token_finds_its_own"])
            self.assertIn("never calls sweep", reasons["a_fresh_token_finds_its_own"])
            self.assertIn("run by the test above", reasons["a_fresh_token_finds_its_own"])
            self.assertEqual(decisions["a_fresh_token_finds_its_own"][3], "ignored")

            source.write_text(test_source + "// changed source\n", encoding="utf-8")
            subprocess.run(
                [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                check=True,
                capture_output=True,
                text=True,
            )
            rows = output.read_text(encoding="utf-8").splitlines()
            decisions = {row.split(chr(9))[3]: row.split(chr(9))[5:] for row in rows[1:]}
            for name in expected:
                self.assertEqual(decisions[name][0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", decisions[name][1], name)

    def test_paths_decisions_match_reviewed_source_and_fail_closed(self):
        import hashlib

        expected = {
            "only_a_missing_state_file_starts_fresh": "C-reviewed",
            "a_session_name_is_trimmed_and_must_fit_in_a_path": "C-reviewed",
        }
        test_source = "".join(f"#[test] fn {name}() {{}}\n" for name in expected)
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "paths.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "f5be1baeafdc5bc2115f1f02bb0e42b22d68fc0fccc77740d81bd29804e1c48f",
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
            decisions = {row.split(chr(9))[3]: row.split(chr(9))[5:] for row in rows[1:]}
            for name, classification in expected.items():
                self.assertEqual(decisions[name][0], classification, name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", decisions[name][1], name)
            reasons = {name: decisions[name][1] for name in expected}
            self.assertIn("nonexistent state file", reasons["only_a_missing_state_file_starts_fresh"])
            self.assertIn("unreadable", reasons["only_a_missing_state_file_starts_fresh"])
            self.assertIn("malformed bytes", reasons["only_a_missing_state_file_starts_fresh"])
            self.assertIn("atomic write", reasons["only_a_missing_state_file_starts_fresh"])
            self.assertIn("HC_SESSION", reasons["a_session_name_is_trimmed_and_must_fit_in_a_path"])
            self.assertIn("trims trailing space", reasons["a_session_name_is_trimmed_and_must_fit_in_a_path"])
            self.assertIn("forward slash, backslash, colon", reasons["a_session_name_is_trimmed_and_must_fit_in_a_path"])
            self.assertIn("not an SDK request field", reasons["a_session_name_is_trimmed_and_must_fit_in_a_path"])

            source.write_text(test_source + "// changed source\n", encoding="utf-8")
            subprocess.run(
                [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                check=True,
                capture_output=True,
                text=True,
            )
            rows = output.read_text(encoding="utf-8").splitlines()
            decisions = {row.split(chr(9))[3]: row.split(chr(9))[5:] for row in rows[1:]}
            for name in expected:
                self.assertEqual(decisions[name][0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", decisions[name][1], name)

    def test_notes_decisions_match_reviewed_source_and_fail_closed(self):
        import hashlib

        expected = {
            "notes_say_what_happened_and_where_to_look": "C-reviewed",
            "a_kept_parent_without_a_program_takes_no_note_until_it_has_one": "C-reviewed",
        }
        test_source = "".join(f"#[test] fn {name}() {{}}\n" for name in expected)
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "notes.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "aa860bc7d8f4cc9b1e14763bc3e34ba9a5ac936257dde4553b8b3b73c57b9cf3",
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
            decisions = {row.split(chr(9))[3]: row.split(chr(9))[5:] for row in rows[1:]}
            for name, classification in expected.items():
                self.assertEqual(decisions[name][0], classification, name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", decisions[name][1], name)
            reasons = {name: decisions[name][1] for name in expected}
            self.assertIn("blocked (permission)", reasons["notes_say_what_happened_and_where_to_look"])
            self.assertIn("first `rate limited` line", reasons["notes_say_what_happened_and_where_to_look"])
            self.assertIn("empty-error fallback", reasons["notes_say_what_happened_and_where_to_look"])
            self.assertIn("exit 3 addressed as `rohan/t1`", reasons["notes_say_what_happened_and_where_to_look"])
            self.assertIn("`b[201~` to `c` tab", reasons["notes_say_what_happened_and_where_to_look"])
            self.assertIn("reported live kept parent", reasons["a_kept_parent_without_a_program_takes_no_note_until_it_has_one"])
            self.assertIn("not an SDK RPC", reasons["a_kept_parent_without_a_program_takes_no_note_until_it_has_one"])

            source.write_text(test_source + "// changed source\n", encoding="utf-8")
            subprocess.run(
                [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                check=True,
                capture_output=True,
                text=True,
            )
            rows = output.read_text(encoding="utf-8").splitlines()
            decisions = {row.split(chr(9))[3]: row.split(chr(9))[5:] for row in rows[1:]}
            for name in expected:
                self.assertEqual(decisions[name][0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", decisions[name][1], name)

    def test_machine_target_decisions_match_reviewed_source_and_fail_closed(self):
        import hashlib

        expected = {
            "a_name_comes_from_the_target_host": "B",
            "id_shaped_hosts_get_a_free_name": "B",
            "a_windows_box_gets_one_line_cmd_and_powershell_read_alike": "B",
        }
        test_source = "".join(f"#[test] fn {name}() {{}}\n" for name in expected)
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "machines.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "784021832fa9c227022c95bf162a42b969d83a53d331a2e98153d63a3714c355",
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
            decisions = {row.split(chr(9))[3]: row.split(chr(9))[5:] for row in rows[1:]}
            for name, classification in expected.items():
                self.assertEqual(decisions[name][0], classification, name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", decisions[name][1], name)
            reasons = {name: decisions[name][1] for name in expected}
            self.assertIn("target normalization", reasons["a_name_comes_from_the_target_host"])
            self.assertIn("installation internals", reasons["a_name_comes_from_the_target_host"])
            self.assertIn("id-shaped", reasons["id_shaped_hosts_get_a_free_name"])
            self.assertIn("cmd and PowerShell", reasons["a_windows_box_gets_one_line_cmd_and_powershell_read_alike"])
            self.assertIn("machine.connect", reasons["a_windows_box_gets_one_line_cmd_and_powershell_read_alike"])
            self.assertIn("does not connect to Windows", reasons["a_windows_box_gets_one_line_cmd_and_powershell_read_alike"])

            source.write_text(test_source + "// changed source\n", encoding="utf-8")
            subprocess.run(
                [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                check=True,
                capture_output=True,
                text=True,
            )
            rows = output.read_text(encoding="utf-8").splitlines()
            decisions = {row.split(chr(9))[3]: row.split(chr(9))[5:] for row in rows[1:]}
            for name in expected:
                self.assertEqual(decisions[name][0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", decisions[name][1], name)

    def test_discovers_parameterized_tokio_tests_and_inline_module_cfg(self):
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            runtime = core / "crates" / "herdr-core" / "src" / "runtime" / "tests.rs"
            systemd = core / "crates" / "herdr-core" / "src" / "platform" / "systemd.rs"
            sweep = core / "crates" / "herdr-core" / "src" / "sweep.rs"
            platform = core / "crates" / "herdr-core" / "src" / "platform"
            platform_module = platform / "mod.rs"
            for source in (runtime, systemd, sweep):
                source.parent.mkdir(parents=True, exist_ok=True)
            runtime.write_text(
                "#[tokio::test(start_paused = true)]\n"
                "async fn expiring_an_ended_terminals_image_wait_does_not_recreate_its_gate() {}\n"
                "#[tokio::test(start_paused = true)]\n"
                "async fn image_streams_share_one_timer_task_and_keep_the_latest_deadline() {}\n"
                "#[tokio::test(start_paused = true)]\n"
                "async fn keys_pressed_during_a_paste_follow_its_submit() {}\n",
                encoding="utf-8",
            )
            systemd.write_text(
                "#[tokio::test(flavor = \"current_thread\")]\n"
                "async fn stalled_policy_query_does_not_block_and_is_reaped() {}\n",
                encoding="utf-8",
            )
            platform_module.write_text(
                '#[cfg(target_os = "linux")]\npub mod systemd;\n',
                encoding="utf-8",
            )
            sweep.write_text(
                "#[cfg(all(test, unix))]\n"
                "mod tests {\n"
                "    #[test] fn finds_only_processes_carrying_the_token() {}\n"
                "}\n",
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
            decisions = {row.split("\t")[3]: row.split("\t") for row in rows[1:]}
            expected = {
                "expiring_an_ended_terminals_image_wait_does_not_recreate_its_gate": "none",
                "image_streams_share_one_timer_task_and_keep_the_latest_deadline": "none",
                "keys_pressed_during_a_paste_follow_its_submit": "none",
                "stalled_policy_query_does_not_block_and_is_reaped": 'target_os = "linux"',
                "finds_only_processes_carrying_the_token": "all(test, unix)",
            }
            for name, cfg in expected.items():
                self.assertIn(name, decisions, name)
                self.assertEqual(decisions[name][7], cfg, name)

    def test_runtime_crash_adoption_status_decisions_match_reviewed_source_and_fail_closed(self):
        import hashlib

        expected = {
            "adopting_a_holder_announces_a_status_its_tail_changed": "one status event for the final word",
            "adopting_a_holder_whose_tail_repeats_the_status_announces_nothing": "replay of what subscribers already heard",
        }
        test_source = "".join(f"#[test] fn {name}() {{}}\n" for name in expected)
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "runtime" / "tests.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "924330281ed8fd4e91edcd634cbc21fb145ff6e08808d5cfdf923710fcbf3f31",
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
            for name in expected:
                self.assertEqual(decisions[name][0], "B", name)
                self.assertIn("pinned d21484342a1431b018f41e753b328ad049983649", decisions[name][1].lower(), name)
            self.assertIn("status event", decisions["adopting_a_holder_announces_a_status_its_tail_changed"][1])
            self.assertIn("status_ms", decisions["adopting_a_holder_announces_a_status_its_tail_changed"][1])
            self.assertIn("previously reported", decisions["adopting_a_holder_whose_tail_repeats_the_status_announces_nothing"][1])

            source.write_text(test_source + "// changed source\n", encoding="utf-8")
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

    def test_file_read_lines_decision_matches_reviewed_source_and_fails_closed(self):
        import hashlib

        name = "reads_give_whole_lines_from_an_offset_within_a_byte_cap"
        test_source = '''#[test]
fn reads_give_whole_lines_from_an_offset_within_a_byte_cap() {
    let r = lines("1\\n2\\n3\\n4", 2, 2, 100).unwrap();
    assert_eq!((r.text.as_str(), r.first, r.last, r.lines), ("2\\n3\\n", 2, 3, 4));
    let r = lines("1\\n2\\n3\\n4", 1, usize::MAX, 15).unwrap();
    assert_eq!((r.text.as_str(), r.last), ("1\\n2\\n", 2), "cut at a line");
    let r = lines("1\\n\\u{1}\\n", 1, usize::MAX, 9).unwrap();
    assert_eq!(r.text, "1\\n", "its JSON size counts: \\\\u0001\\n is 12 bytes");
    assert_eq!(lines("\\u{1}\\u{1}\\n", 1, usize::MAX, 9).err().map(|e| e.kind), Some("invalid_params".into()));
    let r = lines("", 1, usize::MAX, 100).unwrap();
    assert_eq!((r.text.as_str(), r.first, r.last, r.lines), ("", 1, 0, 0));
    assert_eq!(lines("1\\n", 3, 1, 100).err().map(|e| e.kind), Some("invalid_params".into()));
}
'''
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "files.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "7039f759a5a27e7560c4ebea2a0c97e8b1808457603773e4e88852af80d7d638",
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
            self.assertEqual(decisions[name][0], "B", name)
            reason = decisions[name][1]
            self.assertIn("offset 2 with limit 2", reason)
            self.assertIn("first=2, last=3, lines=4", reason)
            self.assertIn("whole lines", reason)
            self.assertIn("JSON-escaped control bytes", reason)
            self.assertIn("invalid_params", reason)
            self.assertIn("first=1, last=0, lines=0", reason)
            self.assertIn("offset/limit/result", reason)
            self.assertIn("file.read", reason)

            source.write_text(test_source + "// changed source\\n", encoding="utf-8")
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

    def test_client_metadata_decisions_match_reviewed_source_and_fail_closed(self):
        import hashlib

        test_source = (
            "#[test] fn the_package_manager_is_read_from_the_path() {}\n"
            "#[test] fn the_build_is_named_by_the_linkers_build_id() {}\n"
        )
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "client.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "2d7c12982274ab8bbff342c3ce0610a1c54eba6e711d3677a92ba1706b0328eb",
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
            decisions = {row.split(chr(9))[3]: row.split(chr(9))[5:] for row in rows[1:]}
            self.assertEqual(decisions["the_package_manager_is_read_from_the_path"][0], "B")
            self.assertIn("installed_by", decisions["the_package_manager_is_read_from_the_path"][1])
            self.assertIn("public server status result", decisions["the_package_manager_is_read_from_the_path"][1])
            self.assertEqual(decisions["the_build_is_named_by_the_linkers_build_id"][0], "C-reviewed")
            self.assertIn("GNU linker build-id", decisions["the_build_is_named_by_the_linkers_build_id"][1])
            self.assertIn("private Core-holder protocol", decisions["the_build_is_named_by_the_linkers_build_id"][1])

            source.write_text(test_source + "// changed source\\n", encoding="utf-8")
            subprocess.run(
                [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                check=True,
                capture_output=True,
                text=True,
            )
            rows = output.read_text(encoding="utf-8").splitlines()
            decisions = {row.split(chr(9))[3]: row.split(chr(9))[5:] for row in rows[1:]}
            for name in ("the_package_manager_is_read_from_the_path", "the_build_is_named_by_the_linkers_build_id"):
                self.assertEqual(decisions[name][0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", decisions[name][1], name)

    def test_platform_session_decisions_match_reviewed_source_and_fail_closed(self):
        import hashlib

        names = (
            "only_a_new_gui_login_repairs_an_old_gui_core",
            "a_holder_needs_the_build_session_and_no_prior_drain",
        )
        test_source = "".join(f"#[test] fn {name}() {{}}\n" for name in names)
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "platform" / "session.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "5c2a9b92be4e02f9ce6c87a3e21ba397cc41d9c42ee7debd1bfea01d0cf64ab8",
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
            decisions = {row.split(chr(9))[3]: row.split(chr(9))[5:] for row in rows[1:]}
            self.assertEqual(decisions[names[0]][0], "C-reviewed")
            self.assertIn("new macOS login", decisions[names[0]][1])
            self.assertIn("same user", decisions[names[0]][1])
            self.assertIn("old non-GUI/unknown session", decisions[names[0]][1])
            self.assertIn("new non-GUI/unknown session", decisions[names[0]][1])
            self.assertEqual(decisions[names[1]][0], "B")
            self.assertIn("HolderInfo.current", decisions[names[1]][1])
            self.assertIn("server.status", decisions[names[1]][1])
            self.assertIn("absent (`None`) core or holder login-session identity", decisions[names[1]][1])
            self.assertIn("current` remains true when either identity is missing", decisions[names[1]][1])

            source.write_text(test_source + "// changed source\n", encoding="utf-8")
            subprocess.run(
                [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                check=True,
                capture_output=True,
                text=True,
            )
            rows = output.read_text(encoding="utf-8").splitlines()
            decisions = {row.split(chr(9))[3]: row.split(chr(9))[5:] for row in rows[1:]}
            for name in names:
                self.assertEqual(decisions[name][0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", decisions[name][1], name)

    def test_file_level_cfg_is_recorded_for_core_test_rows(self):
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "sample" / "tests" / "unix.rs"
            source.parent.mkdir(parents=True)
            source.write_text("//! Unix-only tests.\n#![cfg(unix)]\n#[test] fn unix_case() {}\n", encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            subprocess.run(
                [sys.executable, str(GENERATOR), "--core", str(core), "--app", str(app), "--output", str(output)],
                check=True,
                capture_output=True,
                text=True,
            )

            row = output.read_text(encoding="utf-8").splitlines()[1].split(chr(9))
            self.assertEqual(row[3], "unix_case")
            self.assertEqual(row[7], "unix")

    def test_file_rpc_integration_decisions_match_reviewed_source_and_fail_closed(self):
        import hashlib

        names = (
            "files_are_written_read_and_edited_here_and_on_a_machine",
            "a_write_swaps_the_file_in_whole_and_keeps_what_it_was",
        )
        test_source = "#![cfg(unix)]\n" + "".join(f"#[test] fn {name}() {{}}\n" for name in names)
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "tests" / "files.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "ec52c9da60cc8d2b920a79573b611aafd2cbd271f6f6884489c9ab279937e222",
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
            decisions = {row.split(chr(9))[3]: row.split(chr(9))[5:] for row in rows[1:]}
            for name in names:
                self.assertEqual(decisions[name][0], "B", name)
                self.assertEqual(decisions[name][2], "unix", name)
            first = decisions[names[0]][1]
            for evidence in ("file.read", "file.write", "file.edit", "remote", "path/byte count", "line range", "edit_failed", "without changing the file"):
                self.assertIn(evidence, first)
            second = decisions[names[1]][1]
            for evidence in ("file.write", "whole-file replacement", "symlink", "target mode", "not_text", "8 MiB", "invalid_params", "only CLI exit status 3", "does not assert a `not_found` RPC kind", "FIFO", "64 MiB"):
                self.assertIn(evidence, second)

            source.write_text(test_source + "// source changed\n", encoding="utf-8")
            subprocess.run(
                [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                check=True,
                capture_output=True,
                text=True,
            )
            rows = output.read_text(encoding="utf-8").splitlines()
            decisions = {row.split(chr(9))[3]: row.split(chr(9))[5:] for row in rows[1:]}
            for name in names:
                self.assertEqual(decisions[name][0], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", decisions[name][1], name)

    def test_cloned_machine_identity_is_classified_and_fails_closed(self):
        import hashlib

        name = "a_disk_under_another_machine_id_is_a_new_machine_without_the_old_ones_life"
        test_source = f"#[test] fn {name}() {{}}\n"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "server.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "79d46f30ddf530ca956909b70adcf74a495026cb041f5476829bea778822155a",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True,
                    capture_output=True,
                    text=True,
                )
                return {row.split("\t")[3]: row.split("\t")[5:] for row in output.read_text(encoding="utf-8").splitlines()[1:]}

            decisions = generate()
            row = decisions[name]
            self.assertEqual(row[0], "C-reviewed", name)
            for evidence in (
                "private load_identity", "injected machine IDs", "OS machine ID", "none of these setup or file effects",
                "CoreInfo.id says the permanent random ID resets only when state is wiped",
                "S05 says documents in docs.json persist in core state",
                "This test asserts docs.json survives the clone reset", "direct conflict",
                "docs/decisions/core-info-clone-identity.md",
                "crates/herdr-core/tests/m0.rs::autostarts_and_keeps_its_identity_across_restarts",
                "server.status", "This helper test does not call an RPC", "Core-private clone identity",
            ):
                self.assertIn(evidence, row[1], name)

            source.write_text(test_source + "// changed source\n", encoding="utf-8")
            row = generate()[name]
            self.assertEqual(row[0], "C-unreviewed", name)
            self.assertIn("source SHA-256 changed", row[1])

    def test_viewer_repaint_lock_test_is_classified_and_fails_closed(self):
        import csv
        import hashlib

        name = "a_writer_with_no_repaint_waiting_does_not_wait_for_the_state_lock"
        test_id = f"Core:crates/herdr-core/src/viewers/tests.rs::{name}"
        test_source = f"#[test] fn {name}() {{}}\n"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "viewers" / "tests.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "72684d361ae51c63f36363e3764c397d2c0391cf1e46f7610700885af4bc8332",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["test_id"]: row for row in csv.DictReader(manifest, delimiter="\t")}[test_id]

            row = generate()
            self.assertEqual(row["function"], name)
            self.assertEqual(row["file_sha256"], source_sha256)
            self.assertEqual(row["class"], "C-reviewed")
            self.assertIn("holds the private Core state lock", row["exclusion_or_action_reason"])
            self.assertIn("no pending repaint", row["exclusion_or_action_reason"])
            self.assertIn("not an SDK RPC, frame, or attach result", row["exclusion_or_action_reason"])

            source.write_text(test_source + "// changed source\n", encoding="utf-8")
            row = generate()
            self.assertEqual(row["class"], "C-unreviewed")
            self.assertIn("source SHA-256 changed", row["exclusion_or_action_reason"])

    def test_provisional_remote_run_grant_decision_matches_source_and_fails_closed(self):
        import csv
        import hashlib

        name = "provisional_grants_survive_only_successful_or_ambiguous_launches"
        test_id = f"Core:crates/herdr-core/src/remote/run/tests.rs::{name}"
        test_source = f"#[tokio::test] async fn {name}() {{}}\n"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "remote" / "run" / "tests.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "a3490b79cdb1c7021127c7703b1f518e7530ebde5c7dd02b6e521ae8621ccf2d",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["test_id"]: row for row in csv.DictReader(manifest, delimiter="\t")}[test_id]

            row = generate()
            self.assertEqual(row["function"], name)
            self.assertEqual(row["file_sha256"], source_sha256)
            self.assertEqual(row["class"], "C-reviewed")
            for evidence in (
                "private provisional remote-run grant", "concurrent private provisional",
                "After the first guard resolves, the assertions keep the shared grant while the second launch is pending",
                "cancellation by dropping a grant", "another `spawn_failed` with `the holder did not answer`",
                "only the pair of `spawn_failed`/`bad program` outcomes revokes it",
                "a third `RunGrant::start` returns `None`", "The test does not assert whether that RPC is forwarded",
                "each row ends with `afar_runs` empty",
                "OpenRPC defines remote `terminal.run`", "not Core parent authorization bookkeeping",
                "public remote-run and parent/child behavior are classified as separate B cases",
            ):
                self.assertIn(evidence, row["exclusion_or_action_reason"], name)

            source.write_text(test_source + "// changed source\n", encoding="utf-8")
            row = generate()
            self.assertEqual(row["class"], "C-unreviewed")
            self.assertIn("source SHA-256 changed", row["exclusion_or_action_reason"])

    def test_remote_parent_child_interoperability_decisions_match_source_and_fail_closed(self):
        import csv
        import hashlib

        decisions = {
            "failed_or_detached_remote_runs_do_not_grant_access_to_the_caller": (
                "`terminal.run.parent` is null for `--no-parent`",
                "`rohan/<remote-parent-id>` for explicit `--parent`",
                "missing program returns `spawn_failed`",
                "a remote Core `terminal.get` callback to the local parent address returns `denied`",
            ),
            "a_failed_remote_launch_preserves_a_concurrent_and_then_established_grant": (
                "keeps the original remote child pending during the first failed sibling launch",
                "then waits for the foreground run to finish before issuing the second failed launch",
                "`terminal.get` reports the parent as live both times",
                "foreground `terminal.run` with wait enabled returns `wait.exit_code` 0",
            ),
            "a_child_on_another_machine_reports_back_to_its_parent": (
                "remote `terminal.run` result names the local parent",
                "remote parent address ends with the same parent ID",
                "parent `terminal.read` result contains `hi-parent` marked with the child address",
                "rejects a send to an unrelated terminal with `denied`",
                "exit notice includes the child address and exit code 3",
            ),
            "a_send_from_a_plain_shell_on_another_machine_arrives_as_is": (
                "remote `terminal.send`",
                "through `terminal.read`",
                "without an `<hc` message wrapper",
            ),
            "a_remote_templates_readiness_wait_leaves_its_child_able_to_report_back": (
                "`first_message.sent` is false with a `never reported` reason",
                "`first_message.sent` is true for a slow template",
                "each returned child address is prefixed with `rohan/`",
                "obtains each child’s parent through `terminal.get`",
                "sends a message back with `terminal.send`",
                "parent `terminal.read` result includes each machine-qualified child address and message for both outcomes",
            ),
            "waiting_on_children_counts_the_ones_on_other_machines": (
                "first `terminal.wait` with children=all returns ended=false and includes the remote child address",
                "children=any wait then returns ended=true with parent and child addresses; it does not assert the parent process exited",
                "final children=all wait returns ended=true and the child status idle",
            ),
            "a_child_ends_with_its_parent_on_another_machine_too": (
                "starts a remote child under an `--rm` parent",
                "observes through `terminal.get` that the remote child is finished",
                "schema/hc.openrpc.json SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8",
            ),
        }
        source_text = "#![cfg(unix)]\n" + "\n".join(f"#[test] fn {name}() {{}}" for name in decisions) + "\n"
        test_id_prefix = "Core:crates/herdr-core/tests/remote.rs::"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "tests" / "remote.rs"
            source.parent.mkdir(parents=True)
            source.write_text(source_text, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["test_id"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, evidence in decisions.items():
                row = rows[test_id_prefix + name]
                self.assertEqual(row["file_sha256"], source_sha256)
                self.assertEqual(row["class"], "B", name)
                self.assertEqual(row["cfg"], "unix", name)
                self.assertIn("black-box SDK", row["exclusion_or_action_reason"], name)
                for detail in evidence:
                    self.assertIn(detail, row["exclusion_or_action_reason"], name)

            wrong_path = source.with_name("other.rs")
            source.rename(wrong_path)
            rows = generate()
            for name in decisions:
                row = rows[f"Core:crates/herdr-core/tests/other.rs::{name}"]
                self.assertEqual(row["class"], "C-unreviewed", name)

            wrong_path.rename(source)
            source.write_text(source_text + "// changed source\n", encoding="utf-8")
            rows = generate()
            for name in decisions:
                row = rows[test_id_prefix + name]
                self.assertEqual(row["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", row["exclusion_or_action_reason"], name)

    def test_macos_responsibility_helpers_are_individually_classified_and_fail_closed(self):
        import csv
        import hashlib

        decisions = {
            "disclaimer_failure_falls_back_to_plain_exec": ("disclaimer enable argument equals 1", "returns EPERM", "ordinary `/nonexistent/hc-disclaim-test` exec fallback reports NotFound"),
            "missing_spi_uses_the_previous_exec_path": ("no responsibility SPI callback", "prior ordinary exec path", "macOS private SPI"),
            "c_arguments_reject_embedded_nuls": ("`bad\\0arg`", "InvalidInput", "posix_spawn argument-conversion guard"),
        }
        names = tuple(decisions)
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "platform" / "macos_responsibility.rs"
            source.parent.mkdir(parents=True)
            source.write_text("\n".join(f"#[test] fn {name}() {{}}" for name in names) + "\n", encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "719ced71a6f944722a705b75b7a7d51c578368f1a7282052492e5abd781a5e43",
                source_sha256,
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["function"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, evidence in decisions.items():
                self.assertEqual(rows[name]["class"], "C-reviewed", name)
                self.assertEqual(rows[name]["file_sha256"], source_sha256, name)
                self.assertIn("d21484342a1431b018f41e753b328ad049983649", rows[name]["exclusion_or_action_reason"], name)
                for detail in evidence:
                    self.assertIn(detail, rows[name]["exclusion_or_action_reason"], name)

            source.write_text(source.read_text(encoding="utf-8") + "// changed source\n", encoding="utf-8")
            rows = generate()
            for name in names:
                self.assertEqual(rows[name]["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name]["exclusion_or_action_reason"], name)

    def test_macos_login_repair_tests_are_individually_classified_and_fail_closed(self):
        import csv
        import hashlib

        decisions = {
            "audit_identity_is_readable_without_privileged_process_inspection": ("calls macOS `getaudit_addr`", "session ID is nonzero", "does not assert privilege behavior"),
            "a_graphic_core_remains_repairable_after_its_login_domain_is_gone": ("synthetic GUI LoginSession with ID `u32::MAX - 1`", "`usable(stale.id)` is false", "`stale.gui == Some(true)`", "`local.replaces(Some(stale))` is true", "does not perform a logout"),
            "the_last_repair_is_observed_after_interrupted_handshakes": ("two peers that close during `hello`", "three handshakes reporting stale login session 10", "`server.restart` request", "fourth reports the local session 20", "writes `app bytes\\n` to the returned stream while the fake server reads and asserts that first line", "does not inspect later stream bytes", "Core’s own macOS login-repair loop over its local control socket"),
        }
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "platform" / "macos_session.rs"
            source.parent.mkdir(parents=True)
            source.write_text("\n".join(f"#[test] fn {name}() {{}}" for name in decisions) + "\n", encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "e2d658c8c9cd29664449177c3e6783d01648031c517f96e2113c0c4a4fea2355",
                source_sha256,
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["function"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, evidence in decisions.items():
                self.assertEqual(rows[name]["class"], "C-reviewed", name)
                self.assertEqual(rows[name]["file_sha256"], source_sha256, name)
                self.assertIn("d21484342a1431b018f41e753b328ad049983649", rows[name]["exclusion_or_action_reason"], name)
                for detail in evidence:
                    self.assertIn(detail, rows[name]["exclusion_or_action_reason"], name)

            source.write_text(source.read_text(encoding="utf-8") + "// changed source\n", encoding="utf-8")
            rows = generate()
            for name in decisions:
                self.assertEqual(rows[name]["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name]["exclusion_or_action_reason"], name)


    def test_macos_launchd_tests_are_individually_classified_and_fail_closed(self):
        import csv
        import hashlib

        decisions = {
            "startup_command_timeout_reaps_only_its_child": ("TimedOut", "Duration::from_secs(2)", "child.try_wait()", "libc::kill(pid as i32, 0)"),
            "job_diagnostics_report_spawn_state_without_environment": ("spawn scheduled", "runs = 0", "pid = 42", "last exit code = 1", "SECRET", "no spawn state reported"),
            "one_shot_job_waits_for_demand_and_starts_once": ("launchctl print gui/<uid>", "A failed GUI-domain `launchctl print` returns early", "any `launchctl bootstrap` error prints a skip message and returns", "runs = 0", "one kickstart yields `runs = 1` with `pid =` absent, a later check still reports one run", "job.request(\"print\", deadline).is_err()"),
            "job_preserves_the_command_and_never_relaunches": ("--hc-launchd", "serve", "KeepAlive", "AbandonProcessGroup", "Umask", "StandardErrorPath", "LESS_TERMCAP_md", "HOME"),
            "environment_transfer_preserves_arbitrary_unix_bytes_and_removals": ("RLIMIT_NOFILE", "LESS_TERMCAP_md", "HOME", "DETACH", "DIRECT", "XPC_FLAGS", "XPC_SERVICE_NAME"),
            "an_implicit_launch_overlays_the_launchd_environment": ("MANAGER_ONLY", "login-editor", "HC_SOCKET", "SSH_CONNECTION", "REMOVE_ME"),
            "only_old_finished_core_jobs_are_removed": ("`-\\t0\\t{PREFIX}1.{old}`", "`42\\t0\\t{PREFIX}2.{old}`", "`-\\t0\\t{PREFIX}3.{recent}`", "`-\\t0\\tother.4.{old}`", "vec![label.as_str()]"),
            "stale_directories_need_a_dead_starter_and_never_follow_symlinks": ("dead-starter path", "recent path", "live-pid path", "symlink plus target"),
            "an_older_target_rejects_the_job_instead_of_starting_a_default_core": ("HC_OLD_BIN is unset", "launchctl print gui/<uid>", "returns early when HC_OLD_BIN is unset or the GUI-domain `launchctl print` fails; after launch, it skips only if `error.to_string().contains(\"launchctl bootstrap\")`; it does not check `error.kind()` or require PermissionDenied", "TimedOut", "older binary", "SENTINEL", "launchctl list"),
            "unrepresentable_paths_require_direct_spawn": ("`xml` directly", "asserts `xml(value).is_err()` for invalid UTF-8 (`OsStr::from_bytes(b\"bad\\xff\")`), an embedded carriage return (`OsStr::new(\"line\\rbreak\")`), and ESC (`OsStr::new(\"\\x1b[0m\")`)", "OsStr::from_bytes(b\"bad\\xff\")", "embedded carriage return (`OsStr::new(\"line\\rbreak\")`)", "ESC (`OsStr::new(\"\\x1b[0m\")`)", "&lt;&amp;&gt;&quot;'\\t\\n"),
        }
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "platform" / "macos_launchd.rs"
            source.parent.mkdir(parents=True)
            source.write_text("\n".join(f"#[test] fn {name}() {{}}" for name in decisions) + "\n", encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "7a06f88b4413af45b32cd9ad4e140613b681192392d6f84780c568b54fa0be69",
                source_sha256,
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["function"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, evidence in decisions.items():
                self.assertEqual(rows[name]["class"], "C-reviewed", name)
                self.assertEqual(rows[name]["file_sha256"], source_sha256, name)
                self.assertIn("d21484342a1431b018f41e753b328ad049983649", rows[name]["exclusion_or_action_reason"], name)
                for detail in evidence:
                    self.assertIn(detail, rows[name]["exclusion_or_action_reason"], name)

            source.write_text(source.read_text(encoding="utf-8") + "// changed source\\n", encoding="utf-8")
            rows = generate()
            for name in decisions:
                self.assertEqual(rows[name]["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name]["exclusion_or_action_reason"], name)


    def test_issue3_settings_and_exec_boundaries_are_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        decisions = {
            "headless_size_and_history_come_from_config": ("B", ("Core TOML `headless = \"wide\"`", "without a size argument", "error kind `config`", "Core configuration policy, not SDK guarantees")),
            "long_session_names_fit_in_a_socket_path_or_say_so": ("C-reviewed", ("HC_SESSION length", "Unix-socket path limits", "CLI wording")),
            "the_socket_can_live_elsewhere": ("C-reviewed", ("override branch asserts the configured socket exists and the default socket does not", "TOML-config branch asserts only that the configured socket exists", "does not exercise SDK local process transport", "HC_SOCKET")),
            "a_shell_looking_at_the_wrong_socket_is_told_where_the_core_is": ("C-reviewed", ("another XDG_RUNTIME_DIR", "two-second bound", "CLI diagnostics")),
            "a_core_with_other_state_leaves_a_running_core_and_its_programs_alone": ("C-reviewed", ("different state root", "original PID and terminal remain live", "single-server ownership")),
            "a_label_filtered_subscriber_hears_a_terminal_leave_its_filter": ("B", ("matching terminal", 'labels.team == "blue"', "and no record", "full record/name", "public filtered event-stream")),
            "configured_shell_runs_its_arguments_and_leaves_explicit_programs_alone": ("B", ("`terminal.run` argv parameter shapes", "`config` and `spawn_failed` error kinds", "Core default-shell selection and TOML validation remain server policy")),
            "exec_returns_exactly_what_the_program_wrote_here_and_on_a_machine": ("B", ("including NUL and invalid UTF-8", "remote `line` and `env` inputs", "remote stdout is `Rohan\\n<remote HOME>\\n`", "no `cwd` argument", 'local `cwd="/"` call', '`code == 0`', 'stdout `Lwo=`', '`timed_out=false`', '`truncated=false`', "`spawn_failed`", "when Rohan targets the originating Core ID", "Core reverse-peer routing policy")),
            "a_relative_folder_there_starts_in_its_home_never_where_its_core_runs": ("B", ("with remote Core cwd different from HOME", "CLI commands use `--on rohan --cwd app`", "machine.exec", "terminal.run output", "file.read returns", "terminal.run CLI call adds `caller` and `wait=true`", "caller-conditioned relative-cwd behavior is specific to that terminal.run request", "must not be generalized to machine.exec or file.read", "Core CLI option parsing")),
            "exec_feeds_what_is_piped_with_stdin_flag_and_nothing_without": ("B", ("300,000 bytes containing every byte value", "successful exit", "zero input", "`code == 0` result", "SDK black-box coverage")),
            "exec_ends_everything_it_started_when_it_exits_or_times_out": ("B", ("normal successful result (output and code 0)", "partial output plus `timed_out`", "CLI synthesizes process exit status 124", "process-group cleanup are Core process-supervision invariants")),
            "exec_ends_when_its_caller_goes_away_here_or_across_a_line": ("C-reviewed", ("plain and framed client connections", "notifications sent without request IDs", "server-side child-lifetime policy")),
            "a_stop_right_after_an_exec_was_given_up_waits_for_its_cleanup": ("C-reviewed", ("detached child is gone before Core stop returns", "Core shutdown ordering")),
            "exec_left_by_a_crashed_core_ends_at_its_next_start": ("C-reviewed", ("Core reaps the orphan", "server crash-recovery", "process ownership")),
        }
        sources = {
            "crates/herdr-core/tests/settings.rs": (
                "df70ec82e0df3357a658d6355d2e33ead661d0e98282f986123f883e2b8d6703",
                tuple(name for name in decisions if name in {
                    "headless_size_and_history_come_from_config",
                    "long_session_names_fit_in_a_socket_path_or_say_so",
                    "the_socket_can_live_elsewhere",
                    "a_shell_looking_at_the_wrong_socket_is_told_where_the_core_is",
                    "a_core_with_other_state_leaves_a_running_core_and_its_programs_alone",
                    "a_label_filtered_subscriber_hears_a_terminal_leave_its_filter",
                    "configured_shell_runs_its_arguments_and_leaves_explicit_programs_alone",
                }),
            ),
            "crates/herdr-core/tests/exec.rs": (
                "6e1f7acd8cc1af46aceac914c06042f7da0c83a938934deb9bd6669fd80eb3f7",
                tuple(name for name in decisions if name.startswith("exec_") or name.startswith("a_relative_folder") or name.startswith("a_stop_right")),
            ),
        }
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            replacements = {}
            for relative, (pinned_sha, names) in sources.items():
                source = core / relative
                source.parent.mkdir(parents=True, exist_ok=True)
                source.write_text("#![cfg(unix)]\n" + "\n".join(f"#[test] fn {name}() {{}}" for name in names) + "\n", encoding="utf-8")
                replacements[pinned_sha] = hashlib.sha256(source.read_bytes()).hexdigest()
            generator_text = GENERATOR.read_text(encoding="utf-8")
            for pinned_sha, fixture_sha in replacements.items():
                generator_text = generator_text.replace(pinned_sha, fixture_sha)
            generator = root / "generate.py"
            generator.write_text(generator_text, encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["function"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, (classification, evidence) in decisions.items():
                row = rows[name]
                self.assertEqual(row["class"], classification, name)
                self.assertEqual(row["cfg"], "unix", name)
                for assertion_scope in evidence:
                    self.assertIn(assertion_scope, row["exclusion_or_action_reason"], name)
                self.assertIn("d21484342a1431b018f41e753b328ad049983649", row["exclusion_or_action_reason"], name)
            for relative, (_, names) in sources.items():
                source = core / relative
                source.write_text(source.read_text(encoding="utf-8") + "#[test] fn changed_source() {}\n", encoding="utf-8")
            rows = generate()
            for name in decisions:
                self.assertEqual(rows[name]["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name]["exclusion_or_action_reason"], name)

    def test_issue3_machine_registration_assertions_are_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        decisions = {
            "a_machine_is_added_renamed_kept_and_forgotten": (
                "B",
                ("opaque Core ID", "machine.rename", "machine.list` exposes that name after server restart", "machine.rm` leaves an empty machine list", "does not define SSH transport bytes"),
            ),
            "long_host_labels_get_short_names_and_numbered_collisions": (
                "B",
                ("original untruncated `target`", "requested `session`", "declared `name_taken` RPC error", "exact shortened and numbered names", "error decoding are SDK-facing black-box coverage", "contains three entries is also SDK-facing coverage of visible add/list state"),
            ),
            "concurrent_machine_adds_allocate_names_from_the_registered_machines": (
                "C-reviewed",
                ("starts two concurrent Core CLI `machine add` operations", "checks distinct numbered-name allocation under a controlled process schedule", "SDK concurrency and machine.add result handling remain independent SDK coverage"),
            ),
        }
        pinned_sha = "6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "tests" / "machines.rs"
            source.parent.mkdir(parents=True)
            source.write_text("#![cfg(unix)]\n" + "\n".join(f"#[test] fn {name}() {{}}" for name in decisions) + "\n", encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(pinned_sha, source_sha256), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["function"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, (classification, evidence) in decisions.items():
                row = rows[name]
                self.assertEqual(row["class"], classification, name)
                self.assertEqual(row["cfg"], "unix", name)
                self.assertEqual(row["file_sha256"], source_sha256, name)
                for assertion_scope in evidence:
                    self.assertIn(assertion_scope, row["exclusion_or_action_reason"], name)
                self.assertIn("d21484342a1431b018f41e753b328ad049983649", row["exclusion_or_action_reason"], name)

            source.write_text(source.read_text(encoding="utf-8") + "#[test] fn changed_source() {}\n", encoding="utf-8")
            rows = generate()
            for name in decisions:
                self.assertEqual(rows[name]["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name]["exclusion_or_action_reason"], name)

    def test_environment_restart_assertions_are_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        decisions = {
            "fresh_restart_replaces_the_base_without_losing_live_programs": (
                'B',
                (
                    'output `1|dirty`',
                    'final terminal PID assertion is after both',
                    '`--fresh` is not an SDK RPC parameter',
                ),
            ),
            "fresh_restart_without_a_running_core_uses_the_caller_environment": (
                'C-reviewed',
                (
                    'no Core running',
                    'current caller environment',
                    'remains a separate SDK black-box test target',
                ),
            ),
            "a_holder_winning_the_restart_race_restores_the_callers_environment": (
                'B',
                (
                    'JSON-RPC `server.restart`',
                    'live terminal PID',
                    'holder-election race',
                ),
            ),
            "the_install_restart_starts_a_missing_core_without_the_callers_environment": (
                'C-reviewed',
                (
                    '`scripts/restart-core.sh`',
                    'started Core program',
                    'build shell',
                ),
            ),
            "the_install_restart_keeps_a_running_cores_environment": (
                'C-reviewed',
                (
                    'install restart script',
                    'script shell environment',
                    'installation restart lifecycle',
                ),
            ),
            "fresh_restart_refuses_a_core_without_environment_handoff_support": (
                'C-reviewed',
                (
                    '`features: []`',
                    'without sending a restart request',
                    'does not prove the peer process remains alive',
                    '`restart_environment` hello feature',
                ),
            ),
            "fresh_restart_refuses_an_in_progress_handoff_without_a_socket": (
                'C-reviewed',
                (
                    'private lock',
                    'without a socket',
                    'CLI startup reporting',
                ),
            ),
            "fresh_restart_warns_inside_a_herdr_terminal": (
                'C-reviewed',
                (
                    'HC_TERMINAL_ID',
                    'human warning text',
                    'outside Herdr',
                ),
            ),
            "a_replacement_environment_is_validated_before_restarting": (
                'B',
                (
                    'JSON-RPC `server.restart`',
                    '`invalid_params`',
                    'leaves the Core PID unchanged',
                ),
            ),
            "inherited_drive_entries_do_not_break_saving_or_restoring_environment": (
                'C-reviewed',
                (
                    'raw Unix `execve` environment',
                    'HC_RESTART_VALUE survives Core save/restore',
                    'Core conversion and persistence',
                ),
            ),
            "a_restart_does_not_inherit_a_parent_panes_resume_token": (
                'C-reviewed',
                (
                    'OSC7577_TOKEN is absent from the Core process',
                    'stale token value does not appear in the child output',
                    'not that the variable is absent from its environment',
                ),
            ),
            "a_core_started_directly_restores_the_snapshot_before_adopting_holders": (
                'C-reviewed',
                (
                    'starts `serve` directly',
                    'private restart snapshot',
                    'holder adoption',
                ),
            ),
            "invalid_or_stale_snapshots_leave_the_fresh_environment_intact": (
                'C-reviewed',
                (
                    'private restart snapshots',
                    'machine/boot IDs',
                    'directory fixture is removed by the test itself',
                ),
            ),
            "a_failed_or_competing_start_does_not_consume_a_valid_snapshot": (
                'C-reviewed',
                (
                    'startup fails',
                    'snapshot remains',
                    'deliberate stop removes it',
                ),
            ),
            "stop_while_down_and_startup_remove_abandoned_environment_files": (
                'C-reviewed',
                (
                    'private restart snapshot',
                    'abandoned temporary file',
                    'Core filesystem recovery cleanup',
                ),
            ),
            "an_unsavable_environment_never_blocks_restart_or_sigterm": (
                'C-reviewed',
                (
                    'private snapshot path a directory',
                    'SIGTERM',
                    'Core process resilience',
                ),
            ),
            "sigterm_leaves_no_environment_for_the_next_fresh_start": (
                'C-reviewed',
                (
                    'SIGTERM',
                    'no snapshot remains',
                    'fresh value',
                ),
            ),
            "a_program_gets_no_display_whose_server_is_gone": (
                'C-reviewed',
                (
                    'DISPLAY=:99999',
                    'Core child-process environment filtering',
                    'SDK display-facts negotiation',
                ),
            ),
            "a_display_on_another_machine_stays": (
                'C-reviewed',
                (
                    'DISPLAY=otherhost:0',
                    'Remote X display environment policy',
                    'SDK display-facts',
                ),
            ),
        }
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "tests" / "environment.rs"
            source.parent.mkdir(parents=True)
            source.write_text(
                "#![cfg(unix)]\n" + "\n".join(f"#[test] fn {name}() {{}}" for name in decisions) + "\n",
                encoding="utf-8",
            )
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "4ed040f0b98c671d403c0fc1f7ef7d83d74ad409b7caa2af45e1a07f6a830afc", source_sha256
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["function"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, (classification, evidence) in decisions.items():
                row = rows[name]
                self.assertEqual(row["class"], classification, name)
                self.assertEqual(row["cfg"], "unix", name)
                self.assertIn("d21484342a1431b018f41e753b328ad049983649", row["exclusion_or_action_reason"], name)
                for assertion_scope in evidence:
                    self.assertIn(assertion_scope, row["exclusion_or_action_reason"], name)

            source.write_text(
                source.read_text(encoding="utf-8") + "#[test] fn changed_source() {}\n",
                encoding="utf-8",
            )
            rows = generate()
            for name in decisions:
                self.assertEqual(rows[name]["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name]["exclusion_or_action_reason"], name)

    def test_issue3_remote_send_outage_assertions_are_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        decisions = {
            "remote_sends_outlive_a_draft_but_not_a_lost_or_frozen_line": (
                "B",
                ("waits for the target draft", "does not type its pending text", "unavailable/lost-line", "send request fails on line loss while waiting for its turn"),
            ),
            "a_reverse_send_waits_for_a_draft_but_bounds_a_stuck_peer": (
                "B",
                ("parent-side draft wait", "lost-line error", "timeout error", "does not type text"),
            ),
            "a_frozen_machine_never_freezes_hc": (
                "B",
                ("public `unavailable` error", "away from connected", "usable again"),
            ),
            "a_big_answer_on_a_slow_link_is_not_mistaken_for_a_frozen_machine": (
                "B",
                ("750000 zero bytes", "stdout string has length 1000000", "does not compare its contents", "still-progressing response"),
            ),
            "a_note_made_while_the_line_is_down_arrives_when_it_is_back": (
                "B",
                ("finishes while its parent machine line is down", "parent terminal later receives the caller-visible exit note", "does not assert the child remains finished across that restart"),
            ),
        }
        source_text = "#![cfg(unix)]\n" + "\n".join(f"#[test] fn {name}() {{}}" for name in decisions) + "\n"
        test_id_prefix = "Core:crates/herdr-core/tests/remote.rs::"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "tests" / "remote.rs"
            source.parent.mkdir(parents=True)
            source.write_text(source_text, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["test_id"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, (classification, evidence) in decisions.items():
                row = rows[test_id_prefix + name]
                self.assertEqual(row["file_sha256"], source_sha256)
                self.assertEqual(row["class"], classification, name)
                self.assertEqual(row["cfg"], "unix", name)
                for assertion_scope in evidence:
                    self.assertIn(assertion_scope, row["exclusion_or_action_reason"], name)

            source.write_text(source_text + "// changed source\n", encoding="utf-8")
            rows = generate()
            for name in decisions:
                row = rows[test_id_prefix + name]
                self.assertEqual(row["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", row["exclusion_or_action_reason"], name)

    def test_issue3_remote_boundary_cases_are_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        decisions = {
            "two_machines_that_added_each_other_list_at_once": (
                "C-reviewed",
                ("Core CLI `ls`", "under two seconds", "peer terminal once", "no relayed duplicate", "does not own Core-to-Core connection topology"),
            ),
            "terminals_on_another_machine_work_like_local_ones": (
                "B",
                ("terminal.run", "terminal.send", "terminal.wait", "terminal.kill", "machine_unknown", "terminal records are visible from the peer and local Core", "startup output", "reply to `terminal.send`", "terminal.get` preserves the name", "address and exit code 3"),
            ),
            "a_first_foreground_remote_child_can_reach_only_its_parent": (
                "B",
                ("foreground remote `terminal.run`", "wait exit code 0", "parent record state `live`", "unrelated terminal returns `denied`", "Core process-security policy"),
            ),
            "the_picker_starts_a_shell_on_another_machine": (
                "C-reviewed",
                ("interactive Core picker", "human-selected shell", "rendered shell output", "does not call an SDK RPC binding"),
            ),
            "a_shell_or_a_shell_line_there_uses_that_machines_own_shell": (
                "B",
                ("direct `terminal.run` call with `on`", "returns the remote shell in `argv`", "output containing `42`", "invalid_params", "configured SHELL"),
            ),
            "returning_viewers_keep_the_last_active_viewers_size": (
                "C-reviewed",
                ("eight Core viewers attach", "109x33", "rather than adopting a hidden viewer's size", "Core viewer arbitration", "still requires separate black-box verification"),
            ),
            "a_viewer_back_after_a_dropped_line_does_not_take_the_size": (
                "C-reviewed",
                ("sets 120x40", "sets 80x24", "without taking size", "remaining viewer's 120x40"),
            ),
            "a_run_or_wait_there_rides_out_a_dropped_line": (
                "B",
                ("remote `terminal.run` remains observable", "later output plus exit code 3", "`terminal.wait` then returns reason `exit`", "machine line drops"),
            ),
            "a_machine_that_drops_off_is_shown_not_waited_on_and_comes_back": (
                "B",
                ("state connected then unreachable then connected", "`terminal.list` has no remote terminal", "`terminal.read` returns `unavailable`", "restores `rohan/t1`"),
            ),
        }
        source_text = "#![cfg(unix)]\n" + "\n".join(f"#[test] fn {name}() {{}}" for name in decisions) + "\n"
        test_id_prefix = "Core:crates/herdr-core/tests/remote.rs::"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "tests" / "remote.rs"
            source.parent.mkdir(parents=True)
            source.write_text(source_text, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "c87d4522434705ef61bf142d69bd3a04d66493e1e33794b405aa91cc4ac54027",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["test_id"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, (classification, evidence) in decisions.items():
                row = rows[test_id_prefix + name]
                self.assertEqual(row["file_sha256"], source_sha256)
                self.assertEqual(row["class"], classification, name)
                self.assertEqual(row["cfg"], "unix", name)
                for assertion_scope in evidence:
                    self.assertIn(assertion_scope, row["exclusion_or_action_reason"], name)

            source.write_text(source_text + "// changed source\n", encoding="utf-8")
            rows = generate()
            for name in decisions:
                row = rows[test_id_prefix + name]
                self.assertEqual(row["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", row["exclusion_or_action_reason"], name)

    def test_systemd_platform_assertions_are_individually_classified_and_fail_closed(self):
        import csv
        import hashlib

        evidence = {
            "linger_marker_is_rechecked_after_admin_changes": ("false before", "true after creating", "false after removing"),
            "escaped_account_marker_is_rechecked": ("account name DOMAIN", "false before", "true after creating", "false after removing"),
            "stalled_policy_query_does_not_block_and_is_reaped": ("sleeps 30 seconds", "250 ms setup deadline", "100 logout_linger calls", "child PID is gone"),
            "missing_linger_warns_only_with_a_known_finite_stop_delay": ("finite and zero delays", "disabled linger returns Some(false)", "enabled linger still returns Some(true)"),
            "linger_does_not_wait_for_loginctl": ("under 500 ms", "joins its worker"),
            "missing_loginctl_is_best_effort": ("nonexistent executable", "worker creation and join"),
            "a_service_keeps_the_callers_paths_but_not_its_ssh_login": ("SSH_CONNECTION", "SSH_AUTH_SOCK", "INVOCATION_ID", "DISPLAY"),
            "a_service_command_line_holds_no_values_and_no_expansions": ("omits secret-canary", "includes EnvironmentFile=", "UnsetEnvironment=HC_SCOPE", "OOMPolicy=continue", "excludes ManagedOOM", "changes `/run/${USER}.sock` to `/run/$${USER}.sock`"),
            "el8_services_keep_the_callers_directory_without_newer_options": ("cwd containing spaces", "OOMPolicy", "simple service type", "journal stderr"),
            "restart_unsets_each_environment_name_only_once": ("versions 239 and 252", "UnsetEnvironment=HC_SCOPE SSH_CONNECTION"),
            "newer_systemd_keeps_direct_exec_and_append_logging": ("versions 240, 243, and 259", "OOMPolicy only from 243", "service_command_args"),
            "older_systemd_appends_logs_without_changing_the_main_pid": ("main child PID", "empty captured stderr", "prior line"),
            "shutdown_stops_every_core_before_its_holders_even_after_a_restart": ("After shutdown guard", "Before dependency", "distinct guard", "checks generated unit ordering dependencies"),
            "environment_file_quotes_values_without_shell_expansion": ("empty value", "dollar signs", "backticks", "carriage returns"),
            "environment_file_and_directory_are_private": ("mode 0700", "mode 0600", "secret-canary", "rejects reuse"),
            "manager_environment_decodes_busctl_strings_without_evaluating_values": ("escaped quote/backslash/dollar/backtick", "UTF-8 octal bytes", "empty array"),
            "manager_environment_rejects_malformed_or_partial_replies": ("wrong D-Bus types", "unterminated strings", "out-of-range bytes", "NUL"),
            "programs_get_the_desktop_the_manager_has_now": ("SSH_AUTH_SOCK", "manager value", "PATH and DISPLAY"),
        }
        source_text = "#[cfg(test)]\nmod tests {\n" + "".join(
            f"#[test] fn {name}() {{}}\n" for name in evidence
        ) + "}\n"
        test_id_prefix = "Core:crates/herdr-core/src/platform/systemd.rs::"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "platform" / "systemd.rs"
            source.parent.mkdir(parents=True)
            source.write_text(source_text, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "c90384b27da19fd4ad9f03d06c088bdff4141b411eb84dddad9685bd686bc864",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["test_id"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            self.assertEqual(len(rows), len(evidence))
            for name, assertions in evidence.items():
                row = rows[test_id_prefix + name]
                self.assertEqual(row["file_sha256"], source_sha256)
                self.assertEqual(row["class"], "C-reviewed", name)
                for assertion in assertions:
                    self.assertIn(assertion, row["exclusion_or_action_reason"], name)

            source.write_text(source_text + "// changed source\n", encoding="utf-8")
            rows = generate()
            for name in evidence:
                row = rows[test_id_prefix + name]
                self.assertEqual(row["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", row["exclusion_or_action_reason"], name)

    def test_issue3_login_environment_assertions_are_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        expected = {
            "ssh_start_loads_login_exports_once_and_keeps_them_across_restart": (
                "B",
                (
                    "CLI `server.restart` call succeeds without a replacement environment",
                    "next `LOGIN_TEST` probe prints `login value`",
                    "omitting the optional environment preserves the Core environment",
                    "SDK black-box verification of restart success and environment preservation",
                    "CLI ignores the `StopResult` payload",
                    "Exclude profile chatter, login-export capture, and profile-edit non-reload",
                ),
            ),
            "a_login_profile_running_hc_captures_only_once": (
                "C-reviewed",
                (
                    "invokes `hc ls` while Core is capturing",
                    "capture marker was written once",
                ),
            ),
            "failed_login_profile_cleans_up_its_background_child": (
                "C-reviewed",
                (
                    "`LOGIN_TEST` probe prints empty output",
                    "any read error occurs",
                    "child state is `Z`",
                ),
            ),
            "login_profile_exit_chatter_preserves_exports": (
                "C-reviewed",
                (
                    "login profile EXIT trap prints `goodbye`",
                    "`LOGIN_TEST` probe still prints `loaded`",
                ),
            ),
            "holder_recaptures_login_environment_after_a_crash": (
                "C-reviewed",
                (
                    "BIRTH_ONLY prints `inherited` before the crash",
                    "After replacement it prints `unset`",
                    "replacement also prints LOGIN_TEST=`y`",
                    "including a missing PID",
                ),
            ),
            "local_autostart_uses_login_exports_and_keeps_caller_tools_after_the_login_path": (
                "C-reviewed",
                (
                    "PROFILE_CWD canonicalizes to the test HOME",
                    "LOGIN_TEST is `profile`",
                    "FOO_LEAK probe prints `unset`",
                    "`onlycaller` prints `caller`",
                    "login `collision` prints `login`",
                    "`cwd-only` fails from `elsewhere`",
                ),
            ),
            "failing_login_profile_falls_back_and_logs_the_shell_and_reason": (
                "C-reviewed",
                (
                    "LOGIN_TEST prints empty output rather than `inherited`",
                    "`hc exec onlycaller` succeeds",
                    "stdout is exactly b\"caller\"",
                    "log contains `/bin/bash` and `17`",
                    "excludes `private-profile-output`",
                ),
            ),
            "a_stale_login_capture_marker_does_not_block_a_new_start": (
                "C-reviewed",
                (
                    "first exec prints `unset` for HC_LOGIN_CAPTURE",
                    "`server.stop` then runs",
                    "later exec prints `loaded`",
                ),
            ),
            "systemd_autostart_overlays_login_exports_on_the_user_manager_environment": (
                "C-reviewed",
                (
                    "cgroup contains `/hc-serve-`",
                    "`hc exec env` succeeds",
                    "stdout contains the whole lines",
                    "`HC_MANAGER_ONLY_<test-pid>=manager`",
                    "`HC_MANAGER_COLLISION_<test-pid>=login`",
                    "in either order",
                    "does not contain HC_TEST_CALLER_ONLY=",
                    "suffix is the test process PID",
                ),
            ),
            "a_login_profile_cannot_block_machine_start_forever": (
                "C-reviewed",
                (
                    "full `LOGIN_TEST` probe prints empty output",
                    "completes in under 10 seconds",
                    "log contains `/bin/bash` and `exceeded 5 s`",
                ),
            ),
        }
        ignored_id = "systemd_autostart_overlays_login_exports_on_the_user_manager_environment"
        linux_only = {
            "failed_login_profile_cleans_up_its_background_child",
            ignored_id,
        }
        test_id_prefix = "Core:crates/herdr-core/tests/login_environment.rs::"
        source_text = "#![cfg(unix)]\n" + "\n".join(
            (('#[cfg(target_os = "linux")]\n' if name in linux_only else "")
             + ('#[ignore = "requires a disposable systemd user manager"]\n' if name == ignored_id else "")
             + f"#[test] fn {name}() {{}}")
            for name in expected
        ) + "\n"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "tests" / "login_environment.rs"
            source.parent.mkdir(parents=True)
            source.write_text(source_text, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "214bd4bce895bd1b0aedb2617cc56339f30b690662bc73eb9777c56f2aa2f681",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["test_id"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, (classification, reason_fragments) in expected.items():
                row = rows[test_id_prefix + name]
                self.assertEqual(row["file_sha256"], source_sha256)
                self.assertEqual(row["class"], classification, name)
                expected_cfg = 'unix;target_os = "linux"' if name in linux_only else "unix"
                self.assertEqual(row["cfg"], expected_cfg, name)
                if name == ignored_id:
                    self.assertEqual(row["ignored"], "ignored", name)
                    self.assertEqual(
                        row["exclusion_or_action_reason"].count("requires a disposable systemd user manager"),
                        1,
                        name,
                    )
                for fragment in reason_fragments:
                    self.assertIn(fragment, row["exclusion_or_action_reason"], name)

            source.write_text(source_text + "// changed source\n", encoding="utf-8")
            rows = generate()
            for name in expected:
                row = rows[test_id_prefix + name]
                self.assertEqual(row["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", row["exclusion_or_action_reason"], name)

    def test_issue3_template_parser_assertions_are_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        expected = {
            "crlf_frontmatter_and_body_match_lf": (
                "C-reviewed",
                (
                    "LF input yields body `First line.\\nSecond line.`",
                    "CRLF input and a mixed-ending input produce the same parsed Template",
                    "private template frontmatter parsing and line-ending normalization",
                    "SDK callers consume those RPCs and do not parse Core configuration files",
                ),
            ),
            "frontmatter_and_body_parse_like_the_spec_example": (
                "C-reviewed",
                (
                    "the spec-shaped file parses its command and description",
                    "combines the instruction body with the task using a blank line",
                    "defaults readiness to report mode",
                    "rejects missing frontmatter",
                    "rejects an absent command",
                    "Core private template parsing and message composition",
                    "Core configuration files an SDK responsibility",
                ),
            ),
        }
        test_id_prefix = "Core:crates/herdr-core/src/templates.rs::"
        source_text = "\n".join(
            f"#[test] fn {name}() {{}}" for name in expected
        ) + "\n"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "templates.rs"
            source.parent.mkdir(parents=True)
            source.write_text(source_text, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "0ba2e3c9aa33b8fbfab6682f66d2193b316def8c0854a0e230844f6f11e10269",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["test_id"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, (classification, evidence) in expected.items():
                row = rows[test_id_prefix + name]
                self.assertEqual(row["file_sha256"], source_sha256)
                self.assertEqual(row["class"], classification, name)
                for fragment in evidence:
                    self.assertIn(fragment, row["exclusion_or_action_reason"], name)

            source.write_text(source_text + "// changed source\n", encoding="utf-8")
            rows = generate()
            for name in expected:
                row = rows[test_id_prefix + name]
                self.assertEqual(row["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", row["exclusion_or_action_reason"], name)


    def test_issue3_resume_recovery_assertions_are_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        expected = {
            "a_shared_state_directory_disables_resume_without_changing_its_mode": (
                "C-reviewed",
                ("state directory is shared", "Core security and state-directory policy", "private OSC 7577"),
            ),
            "a_pane_discards_its_resume_record_when_state_becomes_shared": (
                "C-reviewed",
                ("private state-directory mode", "Core security policy", "private record"),
            ),
            "a_surviving_owner_is_not_started_a_second_time": (
                "C-reviewed",
                ("original process owner alive", "private process-ownership invariant", "terminal stream result"),
            ),
            "a_first_process_resume_survives_shutdown_signals_only": (
                "B",
                ("SIGTERM", "SIGKILL", "public kept terminal state, cwd", "does not assert event ordering", "signal-mask probe"),
            ),
            "shell_profiles_supply_path_and_the_helper_restores_cwd_and_exact_arguments": (
                "B",
                ("across available shells", "public cwd", "physical-cwd", "exact helper argv"),
            ),
            "restart_preserves_the_program_and_stop_restores_a_first_process": (
                "B",
                ("JSON-RPC `server.restart`", "success and kept-terminal continuity", "server.stop/server.start", "terminal.get.cwd", "token retention/isolation", "unchanged PID"),
            ),
            "explicit_clear_and_unseen_clear_on_adoption_remove_the_resume_command": (
                "C-reviewed",
                ("explicit and delayed OSC 7577 clear reports", "private resume command", "not public SDK RPC behavior"),
            ),
            "owner_exit_grace_and_rapid_resume_loss": (
                "B",
                ("after a foreground child exits", "another holder loss", "terminal.get.cwd", "original `terminal.run` argv", "owner-grace"),
            ),
            "long_gone_owner_missing_cwd_missing_executable_and_kill": (
                "B",
                ("missing-cwd", "attachable shell", "reason `killed`", "private registry", "event ordering"),
            ),
        }
        test_id_prefix = "Core:crates/herdr-core/tests/resume.rs::"
        source_text = "\n".join(f"#[test] fn {name}() {{}}" for name in expected) + "\n"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "tests" / "resume.rs"
            source.parent.mkdir(parents=True)
            source.write_text(source_text, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "6ac07ba725e430d74512296f2743c945f6818b29bc823e205bf94df7df522a4b",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["test_id"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, (classification, evidence) in expected.items():
                row = rows[test_id_prefix + name]
                self.assertEqual(row["file_sha256"], source_sha256)
                self.assertEqual(row["class"], classification, name)
                for fragment in evidence:
                    self.assertIn(fragment, row["exclusion_or_action_reason"], name)

            source.write_text(source_text + "// changed source\n", encoding="utf-8")
            rows = generate()
            for name in expected:
                row = rows[test_id_prefix + name]
                self.assertEqual(row["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", row["exclusion_or_action_reason"], name)

    def test_macos_bundle_tests_are_individually_classified_and_fail_closed(self):
        import csv
        import hashlib

        expected = {
            "the_legacy_notice_reaches_stderr_once_even_before_the_core_has_started": (
                "C-reviewed", ("legacy upgrade notice", "Vec sink", "does not capture process stderr", "Core state marker", "not SDK output"),
            ),
            "only_the_exact_bundle_executable_has_a_bundle_root": (
                "C-reviewed", ("bundle executable path recognition", "Core installer bundle", "not SDK path handling"),
            ),
            "only_missing_processes_or_executables_are_safe_to_skip": (
                "C-reviewed", ("macOS process inventory", "ESRCH", "ENOENT", "SDK transport"),
            ),
            "live_paths_include_this_process": (
                "C-reviewed", ("Core installer process enumeration", "current executable", "not SDK behavior"),
            ),
            "another_vendor_is_not_a_core_release": (
                "C-reviewed", ("Core bundle code-signing identity", "not SDK trust validation"),
            ),
            "bundle_base_is_shared_by_active_retained_and_legacy_paths": (
                "C-reviewed", ("Core bundle installation directory", "not SDK filesystem behavior"),
            ),
            "atomic_activation_preserves_old_inodes_and_recovers_interrupted_slots": (
                "C-reviewed", ("Core macOS bundle replacement", "live process retention", "not SDK update behavior"),
            ),
            "reclaim_keeps_live_bundles_and_removes_unused_ones": (
                "C-reviewed", ("Core installer bundle reclamation", "live executable", "not SDK cleanup behavior"),
            ),
        }
        test_id_prefix = "Core:crates/herdr-core/src/platform/macos_bundle.rs::"
        source_text = "\n".join(f"#[test] fn {name}() {{}}" for name in expected) + "\n"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "platform" / "macos_bundle.rs"
            source.parent.mkdir(parents=True)
            source.write_text(source_text, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "633a5b7ab0ce123255b05c7d6a2d07753e88852bc3b78b808a78f0c0be4ff800",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["test_id"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, (classification, evidence) in expected.items():
                row = rows[test_id_prefix + name]
                self.assertEqual(row["file_sha256"], source_sha256)
                self.assertEqual(row["class"], classification, name)
                for fragment in evidence:
                    self.assertIn(fragment, row["exclusion_or_action_reason"], name)

            source.write_text(source_text + "// changed source\n", encoding="utf-8")
            rows = generate()
            for name in expected:
                row = rows[test_id_prefix + name]
                self.assertEqual(row["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", row["exclusion_or_action_reason"], name)


    def test_nofile_startup_test_is_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        name = "low_nofile_startup_can_hold_one_hundred_terminals"
        expected_evidence = (
            "`RLIMIT_NOFILE` soft limit 256",
            "successful `server status` JSON and a numeric Core PID",
            "launches 100 background terminals",
            "`hc exec` output to parse as an unsigned soft limit of at least 1024",
            "numeric holder PID",
            "/proc` descriptor counts are logged, not asserted",
            "Core startup resource sizing and child limits",
        )
        source_text = f"#![cfg(unix)]\n#[test] fn {name}() {{}}\n"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "tests" / "nofile.rs"
            source.parent.mkdir(parents=True)
            source.write_text(source_text, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "b083b23277b9b1169e41f7456dea02a449de1c54492746be3ee34ef765ef0176",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["test_id"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            test_id = f"Core:crates/herdr-core/tests/nofile.rs::{name}"
            row = generate()[test_id]
            self.assertEqual(row["file_sha256"], source_sha256)
            self.assertEqual(row["class"], "C-reviewed", name)
            for fragment in expected_evidence:
                self.assertIn(fragment, row["exclusion_or_action_reason"], name)

            source.write_text(source_text + "// changed source\n", encoding="utf-8")
            row = generate()[test_id]
            self.assertEqual(row["class"], "C-unreviewed", name)
            self.assertIn("source SHA-256 changed", row["exclusion_or_action_reason"], name)

    def test_restart_environment_key_validation_is_core_private_and_fails_closed(self):
        import csv
        import hashlib

        name = "inherited_keys_that_cannot_be_unset_are_skipped"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "restart.rs"
            source.parent.mkdir(parents=True)
            source.write_text(f"#[test] fn {name}() {{}}\n", encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "62798ce3b964189272e11294682ae8aaf17013395a58123331d80a9eb54ad1ff",
                source_sha256,
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                with output.open(encoding="utf-8", newline="") as manifest:
                    return next(csv.DictReader(manifest, delimiter="\t"))

            row = generate()
            self.assertEqual(row["class"], "C-reviewed", name)
            for marker in (
                "`valid_key` rejects the empty key",
                "`=C:`",
                "`=::`",
                "`BAD=KEY`",
                "`BAD\\0KEY`",
                "accepts `PATH`",
                "Core private environment-restoration filter",
                "does not exercise the separate public replacement-environment RPC behavior",
            ):
                self.assertIn(marker, row["exclusion_or_action_reason"], name)
            self.assertIn("d21484342a1431b018f41e753b328ad049983649", row["exclusion_or_action_reason"])

            source.write_text(source.read_text(encoding="utf-8") + "// changed source\n", encoding="utf-8")
            row = generate()
            self.assertEqual(row["class"], "C-unreviewed", name)
            self.assertIn("source SHA-256 changed", row["exclusion_or_action_reason"])

    def test_update_and_upgrade_tests_are_classified_per_assertion_and_fail_closed(self):
        import csv
        import hashlib
        import json

        expected = {
            "update.rs": {
                "an_up_to_date_binary_restarts_only_an_older_running_core": (
                    "C-reviewed", "local release manifest", "equal-version update", "absent Core", "unknown", "latest status", "without `--version`", "both `0.0.0` cases", "must request restart", "`restarted: true`", "current package version", "Core updater version-selection"
                ),
                "an_install_in_a_read_only_folder_explains_how_to_update_it": (
                    "B", "server.status.installed_by", "public nullable/string field", "read-only directory", "error.kind == refused", "exact message that `<canonical-dir>` is not writable by you", "exact hint `update herdr-core the way it was installed (package manager, or sudo)`", "CLI stderr JSON", "skips when run as root"
                ),
                "update_from_a_file_swaps_hc_and_keeps_everything_running": (
                    "B", "terminal.run", "terminal `send` and `terminal.read` results", "ENV:unset|original|unset", "ENV:1|override|unset", "canonical executable path", "`was`/`now` prefixes", "symlink", "older/junk executables", "absence of `.new` files", "tests/common/mod.rs::text", "SHA-256 a0571f23b160eb1cf42095d43ad2c2fdc6e304d408cdb50ce58c052b0fa3b4ae"
                ),
            },
            "upgrade.rs": {
                "draft_handover_works_with_a_previous_core_in_both_directions": (
                    "B", "terminal.get.screen", "screen-fidelity metadata", "sends `x`", "sending `y`", "within two seconds", "terminal.read", "does not assert a new attach after restart", "legacy draft field", "`HC_OLD_BIN` is absent", "tests/common/mod.rs::text", "SHA-256 a0571f23b160eb1cf42095d43ad2c2fdc6e304d408cdb50ce58c052b0fa3b4ae"
                ),
                "an_old_retained_holder_restores_the_new_cores_environment_after_raw_restart": (
                    "B", "`server.restart` through raw JSON-RPC", "reply has no `error` member", "does not validate the result object", "exact inherited environment equality", "existing terminal accepts input", "CLI `read` output contains `got-after`", "does not exercise an SDK reconnect", "`HC_OLD_BIN` is absent", "tests/common/mod.rs::text", "SHA-256 a0571f23b160eb1cf42095d43ad2c2fdc6e304d408cdb50ce58c052b0fa3b4ae"
                ),
                "a_materialized_or_replaced_executable_can_start_its_first_holder": (
                    "C-reviewed", "both iterations install a replacement", "original Core PID remains current", "holder.current == true", "first-holder output", "SIGKILL", "new PID", "/proc/", "terminal state as `live`", "host-process supervision"
                ),
                "an_update_keeps_terminals_and_machines_running": (
                    "B", "checks local terminal `state: live`, `name: echo`", "finished terminal has `state: finished`, exit code 5", "finished-early", "Remote assertions run only", "machine.list", "`hc machine ls`", "remains in the list", "Remote assertions run only when old CLI help advertises `machine add`", "`run` warning is checked only when the older Core lacks `--bg`", "`put`/`needs_update` assertion runs only when the older CLI lacks `put`", "`HC_OLD_BIN` is absent", "tests/common/mod.rs::text", "SHA-256 a0571f23b160eb1cf42095d43ad2c2fdc6e304d408cdb50ce58c052b0fa3b4ae"
                ),
            },
        }
        pinned_sha256 = {
            "update.rs": "4523edc9f8f6471eb63ba884f8f89d755db6480409cb3dbf8b441e28e139361e",
            "upgrade.rs": "d12c20a44db89747258b7fdcb34f35121a75700b5bb94dd45cc5e8ec9f8f6fec",
        }
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8"), encoding="utf-8")
            sources = {}
            fixture_hashes = {}
            fixture_contents = {}
            for filename, tests in expected.items():
                source = core / "crates" / "herdr-core" / "tests" / filename
                source.parent.mkdir(parents=True, exist_ok=True)
                cfg = "#![cfg(unix)]\n"
                functions = []
                for name in tests:
                    test_cfg = '#[cfg(target_os = "linux")]\n' if name == "a_materialized_or_replaced_executable_can_start_its_first_holder" else ""
                    functions.append(f"{test_cfg}#[test] fn {name}() {{}}")
                source_text = cfg + "\n".join(functions) + "\n"
                source.write_text(source_text, encoding="utf-8")
                fixture_hash = hashlib.sha256(source.read_bytes()).hexdigest()
                fixture_hashes[filename] = fixture_hash
                fixture_contents[filename] = source_text
                sources[filename] = source
                generator.write_text(
                    generator.read_text(encoding="utf-8").replace(pinned_sha256[filename], fixture_hash),
                    encoding="utf-8",
                )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["test_id"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            self.assertEqual(len(rows), sum(map(len, expected.values())))
            for filename, tests in expected.items():
                for name, (classification, *evidence) in tests.items():
                    test_id = f"Core:crates/herdr-core/tests/{filename}::{name}"
                    row = rows[test_id]
                    self.assertEqual(row["file_sha256"], fixture_hashes[filename], test_id)
                    self.assertEqual(row["class"], classification, test_id)
                    expected_cfg = 'unix;target_os = "linux"' if name == "a_materialized_or_replaced_executable_can_start_its_first_holder" else "unix"
                    self.assertEqual(row["cfg"], expected_cfg, test_id)
                    reason = row["exclusion_or_action_reason"]
                    for marker in evidence:
                        self.assertIn(marker, reason, test_id)
                    self.assertIn("d21484342a1431b018f41e753b328ad049983649", reason)
                    if classification == "B":
                        self.assertIn("schema/hc.openrpc.json", reason, test_id)
                        self.assertIn("SHA-256 bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8", reason, test_id)
                        self.assertIn("docs/spec/scope.md", reason, test_id)
                        if name != "an_install_in_a_read_only_folder_explains_how_to_update_it":
                            self.assertIn("schema/README.md", reason, test_id)
                            self.assertIn("SHA-256 fdb8b947d13ee8954e5e0fd44cb9e4a7d292e12daf4e47b345e56cd8ce064c0b", reason, test_id)

            draft_reason = rows["Core:crates/herdr-core/tests/upgrade.rs::draft_handover_works_with_a_previous_core_in_both_directions"]["exclusion_or_action_reason"]
            self.assertIn("not an assertion that displayed text equals `exact`", draft_reason)
            self.assertNotIn("requires the displayed text to remain `exact`", draft_reason)
            self.assertNotIn("attach recovery across Core restarts", draft_reason)
            update_reason = rows["Core:crates/herdr-core/tests/update.rs::update_from_a_file_swaps_hc_and_keeps_everything_running"]["exclusion_or_action_reason"]
            self.assertNotIn("terminal stream I/O", update_reason)
            remote_reason = rows["Core:crates/herdr-core/tests/upgrade.rs::an_update_keeps_terminals_and_machines_running"]["exclusion_or_action_reason"]
            self.assertNotIn("remote event", remote_reason)
            self.assertNotIn("stream I/O", remote_reason)

            schema_path = pathlib.Path(__file__).resolve().parents[2] / "schema" / "hc.openrpc.json"
            schema_bytes = schema_path.read_bytes()
            self.assertEqual(hashlib.sha256(schema_bytes).hexdigest(), "bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8")
            methods = {method["name"] for method in json.loads(schema_bytes)["methods"]}
            self.assertIn("machine.list", methods)
            self.assertNotIn("machine.ls", methods)

            for changed_filename, source in sources.items():
                for filename, original in fixture_contents.items():
                    sources[filename].write_text(original, encoding="utf-8")
                source.write_text(source.read_text(encoding="utf-8") + "// changed source\n", encoding="utf-8")
                rows = generate()
                for filename, tests in expected.items():
                    for name, (classification, *_) in tests.items():
                        row = rows[f"Core:crates/herdr-core/tests/{filename}::{name}"]
                        if filename == changed_filename:
                            self.assertEqual(row["class"], "C-unreviewed", name)
                            self.assertIn("source SHA-256 changed", row["exclusion_or_action_reason"], name)
                        else:
                            self.assertEqual(row["class"], classification, name)
                            self.assertEqual(row["file_sha256"], fixture_hashes[filename], name)


    def test_macos_shutdown_assertions_are_individually_classified_and_fail_closed(self):
        import csv
        import hashlib

        expected = {
            "only_an_uncancelled_recent_shutdown_intent_arms_no_return": (
                "C-reviewed", "restart/shutdown intents", "shutdown policy", "public terminal state and reason values",
            ),
            "abandoned_shutdown_requests_expire": (
                "C-reviewed", "process-local grace window", "Public terminal reason decoding",
            ),
            "private_loginwindow_notifications_keep_shutdown_exits_but_not_explicit_kills": (
                "C-reviewed", "Darwin shutdown notifications", "Core registry lifecycle", "Public terminal state and reason decoding",
            ),
        }
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "platform" / "macos_shutdown.rs"
            source.parent.mkdir(parents=True)
            source.write_text("\n".join(f"#[test] fn {name}() {{}}" for name in expected) + "\n", encoding="utf-8")
            (source.parent / "mod.rs").write_text('#[cfg(target_os = "macos")]\nmod macos_shutdown;\n', encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "19d01786b111a17042ec0af61537c27071ed7a9c7d85768ee918a709a935a0ce",
                source_sha256,
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                return {row[3]: row for row in csv.reader(output.read_text(encoding="utf-8").splitlines()[1:], delimiter="\t")}

            rows = generate()
            for name, (classification, *markers) in expected.items():
                row = rows[name]
                self.assertEqual(row[5], classification, name)
                self.assertEqual(row[4], source_sha256, name)
                self.assertEqual(row[7], 'target_os = "macos"', name)
                for marker in markers:
                    self.assertIn(marker, row[6], name)
                self.assertIn("issue #3", row[6], name)
                self.assertIn("SDK", row[6], name)

            source.write_text(source.read_text(encoding="utf-8") + "// changed source\n", encoding="utf-8")
            rows = generate()
            for name in expected:
                self.assertEqual(rows[name][5], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name][6], name)


    def test_unix_platform_helpers_are_individually_classified_and_fail_closed(self):
        import csv
        import hashlib

        expected = {
            "nofile_target_respects_hard_limit_cap_and_existing_soft_limit": (
                "C-reviewed", "RLIMIT_NOFILE", "8192", "hard limit 1024", "soft 16384", "limit 256 remains 256", "Core process setup",
            ),
            "a_display_whose_server_is_gone_is_not_handed_out": (
                "C-reviewed", "missing `:2` to be false", "host/TCP and localhost-forwarded displays", "does not call the environment filter"
            ),
            "an_abstract_x_socket_needs_no_filesystem_entry": (
                "C-reviewed", "Linux abstract X11 socket", "filesystem entry", "probe returns false", "does not assert environment removal",
            ),
            "a_full_listener_backlog_does_not_block_or_remove_a_display": (
                "C-reviewed", "sets the Wayland listener backlog to zero", "socket_is_live", "does not assert an environment mutation",
            ),
            "an_uncertain_socket_error_keeps_the_display": (
                "C-reviewed", "regular file as a non-directory path component", "file/not-a-socket", "uncertain socket error"
            ),
            "a_missing_cookie_does_not_remove_a_host_display": (
                "C-reviewed", "localhost:10.0", "XAUTHORITY", "complete environment"
            ),
            "a_wayland_listener_inherited_at_fork_closes_in_the_child": (
                "C-reviewed", "fork succeeds", "inherited Wayland listener", "probe reports the endpoint is no longer live", "does not distinguish explicit close from close during child exit", "does not assert filesystem path disappearance",
            ),
        }
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "platform" / "unix.rs"
            source.parent.mkdir(parents=True)
            linux_tests = {"an_abstract_x_socket_needs_no_filesystem_entry", "a_full_listener_backlog_does_not_block_or_remove_a_display"}
            declarations = [
                f'#[cfg(target_os = "linux")]\n#[test]\nfn {name}() {{}}' if name in linux_tests else f"#[test] fn {name}() {{}}"
                for name in expected if name != "nofile_target_respects_hard_limit_cap_and_existing_soft_limit"
            ]
            source.write_text(
                "#[cfg(test)]\nmod nofile_tests {\n#[test] fn nofile_target_respects_hard_limit_cap_and_existing_soft_limit() {}\n}\n"
                "#[cfg(test)]\nmod tests {\n" + "\n".join(declarations) + "\n}\n",
                encoding="utf-8",
            )
            (source.parent / "mod.rs").write_text('#[cfg(unix)]\nmod unix;\n', encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "eb72cdbc59cd0f746b50ab979d45527b3d524bb84e2a9c797654e6bfdf043062",
                source_sha256,
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                return {row[3]: row for row in csv.reader(output.read_text(encoding="utf-8").splitlines()[1:], delimiter="\t")}

            rows = generate()
            for name, (classification, *markers) in expected.items():
                row = rows[name]
                self.assertEqual(row[5], classification, name)
                self.assertEqual(row[4], source_sha256, name)
                expected_cfg = "unix;test;target_os = \"linux\"" if name in linux_tests else "unix;test"
                self.assertEqual(row[7], expected_cfg, name)
                for marker in markers:
                    self.assertIn(marker, row[6], name)
                self.assertIn("issue #3", row[6], name)
                self.assertIn("SDK", row[6], name)

            source.write_text(source.read_text(encoding="utf-8") + "// changed source\n", encoding="utf-8")
            rows = generate()
            for name in expected:
                self.assertEqual(rows[name][5], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name][6], name)

    def test_runtime_lifecycle_reason_markers_and_sha_binding_fail_closed(self):
        import csv
        import hashlib

        expected = {
            "expiring_an_ended_terminals_image_wait_does_not_recreate_its_gate": (
                "C-reviewed", "Core-private image deadline", "does not assert a public RPC"
            ),
            "image_streams_share_one_timer_task_and_keep_the_latest_deadline": (
                "B", "terminal stream bytes and ordering", "Expiry of an earlier answered wait does not release the DA1 for a newer unanswered wait early; the newer deadline releases it.", "single timer-task count"
            ),
            "keys_pressed_during_a_paste_follow_its_submit": (
                "B", "caller input ordering", "PASTE_GAP", "viewer input"
            ),
            "server_exit_flushes_even_when_background_tasks_still_own_core": (
                "C-reviewed", "server shutdown", "registry persistence", "Core references"
            ),
            "server_stop_succeeds_even_when_the_registry_flush_times_out": (
                "B", "stopped: true", "ten-second timeout", "blocked Core-owned registry flush"
            ),
            "a_wait_leaves_nothing_registered_however_it_ends": (
                "B", "WaitResult reasons", "exit", "subscription"
            ),
            "label_and_kill_reply_with_the_record_observed_before_flushing": (
                "B", "Terminal result fields", "turn: 0", "persistence race"
            ),
            "a_blocked_registry_write_does_not_hold_the_core_lock": (
                "C-reviewed", "private Core lock", "FIFO", "no SDK RPC"
            ),
            "a_prepared_restart_survives_sigterm_and_rejects_stop": (
                "B", "server.restart", "post-cleanup `server.stop`", "The intermediate `unavailable` kind is a Core `api::dispatch` assertion, not an OpenRPC error or a JSON-RPC error-envelope result, so it is excluded from SDK requirements.", "This test does not establish a generic JSON-RPC error-decoding contract.", "Class B only for SDK black-box coverage that `server.restart` and the post-cleanup `server.stop` succeed"
            ),
            "host_shutdown_is_lost_without_overriding_explicit_actions": (
                "B", "Terminal.reason", "host_shutdown", "do not define precedence"
            ),
            "a_new_holder_of_another_build_reports_both_identities": (
                "C-reviewed", "private Core-to-holder handshake", "both build IDs", "no holder"
            ),
            "waiting_for_holder_start_does_not_block_the_core_executor": (
                "C-reviewed", "20 ms", "the test reads Core's `stopping` flag and asserts it remains false", "holder-start mutex", "task management"
            ),
        }
        test_source = "\n".join(f"#[test] fn {name}() {{}}" for name in expected) + "\n"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "runtime" / "tests.rs"
            source.parent.mkdir(parents=True)
            source.write_text(test_source, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "924330281ed8fd4e91edcd634cbc21fb145ff6e08808d5cfdf923710fcbf3f31",
                source_sha256,
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                return {row[3]: row for row in csv.reader(output.read_text(encoding="utf-8").splitlines()[1:], delimiter="\t")}

            rows = generate()
            self.assertEqual(set(rows), set(expected))
            for name, (classification, *markers) in expected.items():
                row = rows[name]
                self.assertEqual(row[5], classification, name)
                self.assertEqual(row[4], source_sha256, name)
                self.assertIn("d21484342a1431b018f41e753b328ad049983649", row[6], name)
                for marker in markers:
                    self.assertIn(marker, row[6], name)

            source.write_text(test_source + "x\n", encoding="utf-8")
            rows = generate()
            for name in expected:
                self.assertEqual(rows[name][5], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name][6], name)


    def test_issue3_persistence_assertions_are_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        decisions = {
            "the_registry_is_private_even_with_a_leftover_temp_file": (
                ("C-reviewed", "initial registry mode is 0600"),
                ("C-reviewed", "registry mode remains 0600 after a 0644 leftover temporary file and another save"),
            ),
            "a_linked_registry_temp_file_is_replaced_without_changing_its_target": (
                ("C-reviewed", "hard-link and symlink target contents remain unchanged"),
                ("C-reviewed", "hard-link and symlink target mode remains 0640"),
                ("C-reviewed", "replacement registry is a regular file"),
                ("C-reviewed", "replacement registry mode is 0600"),
            ),
            "failed_registry_and_stderr_writes_do_not_stop_persistence": (
                ("B", "CLI error kind is `unavailable`"),
                ("C-reviewed", "CLI diagnostic mentions the run may already have completed"),
                ("C-reviewed", "registry retry persists a count of two terminals"),
                ("B", "both public terminal records retain their PIDs across `server.restart`"),
            ),
            "failed_environment_and_stderr_writes_do_not_block_restart": (
                ("B", "`server.status` reports the original Core PID before restart"),
                ("B", "`server.restart` reports a different Core PID"),
                ("B", "the running terminal retains its PID after restart"),
            ),
            "server_stop_replies_when_its_registry_flush_times_out": (
                ("C-reviewed", "FIFO creation succeeds"),
                ("C-reviewed", "the stop process is still blocked after 15 seconds"),
                ("C-reviewed", "public `server.stop` exits successfully"),
                ("B", "public `server.stop` result contains `stopped: true`"),
            ),
        }
        pinned_sha = "717bfa5cb9dca0185bfbf841a3e0ef6e3e4eb2eb39800e427553f59ca6e6827f"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "tests" / "persistence.rs"
            source.parent.mkdir(parents=True)
            source.write_text(
                "#![cfg(target_os = \"linux\")]\n"
                + "\n".join(f"#[test] fn {name}() {{}}" for name in decisions)
                + "\n",
                encoding="utf-8",
            )
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(pinned_sha, source_sha256), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    check=True, capture_output=True, text=True,
                )
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["function"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, assertions in decisions.items():
                row = rows[name]
                expected_class = "B" if any(kind == "B" for kind, _ in assertions) else "C-reviewed"
                self.assertEqual(row["class"], expected_class, name)
                if expected_class == "B":
                    self.assertIn("Class B assertions need Kotlin black-box coverage", row["exclusion_or_action_reason"], name)
                else:
                    self.assertNotIn("Class B assertions need Kotlin black-box coverage", row["exclusion_or_action_reason"], name)
                self.assertEqual(row["cfg"], 'target_os = "linux"', name)
                self.assertEqual(row["file_sha256"], source_sha256, name)
                for classification, assertion in assertions:
                    self.assertIn(f"[{classification}] {assertion}:", row["exclusion_or_action_reason"], name)
                self.assertIn("d21484342a1431b018f41e753b328ad049983649", row["exclusion_or_action_reason"], name)

            source.write_text(source.read_text(encoding="utf-8") + "#[test] fn changed_source() {}\n", encoding="utf-8")
            rows = generate()
            for name in decisions:
                self.assertEqual(rows[name]["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name]["exclusion_or_action_reason"], name)


    def test_issue3_issue85_template_assertions_are_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        decisions = {
            "a_retried_first_message_stays_pending_until_the_delivered_task_finishes": (
                ("B", "`terminal.run` reports `first_message.sent: true`"),
                ("B", "terminal output contains the delivered task exactly once"),
                ("B", "`terminal.wait` children results report `timeout`/`ended: false` while the sent task remains unfinished"),
                ("B", "after release, `any` reports `children` and the child is `ended: true`"),
                ("B", "after task completion, `all` reports `children`"),
                ("B", "a subsequent `any` wait reports `timeout` after the child-completion news is consumed"),
                ("C-reviewed", "the retry takes at least five seconds", "test scheduling condition, not a client-visible timing promise"),
                ("C-reviewed", "the child wait CLI command exits successfully", "CLI process status, not the JSON-RPC result"),
            ),
            "an_unsent_template_message_stays_visible_in_get": (
                ("B", "`terminal.run` reports `first_message.sent: false`"),
                ("B", "`terminal.get` returns the same `first_message` object"),
                ("B", "the unsent task is absent from terminal output"),
                ("B", "after `server.restart`, `terminal.get` still returns the saved `first_message`"),
                ("B", "the public RunResult/Terminal fields and terminal output are SDK black-box targets; the timer duration and ticker output are fixture details, while the task's absence from terminal output is the observable result"),
            ),
            "a_continuously_ticking_template_uses_sends_existing_startup_age_limit": (
                ("B", "`terminal.run` reports `first_message.sent: true`"),
                ("B", "terminal output contains the submitted task"),
                ("B", "SDK coverage should verify delivery through the public RunResult and terminal output without requiring the test's ticker fixture or a particular wait duration; Core owns its configured startup-age policy"),
            ),
        }
        names = tuple(decisions)
        source_text = '#![cfg(unix)]\n' + "\n".join(f"#[test] fn {name}() {{}}" for name in names) + "\n"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "tests" / "issue85.rs"
            source.parent.mkdir(parents=True)
            source.write_text(source_text, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "86df5c0e62ab9fc8ead4109ae108ff5a02d4a0551aac8a51fdfbb83e557ee196",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["function"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, assertions in decisions.items():
                row = rows[name]
                self.assertEqual(row["file_sha256"], source_sha256, name)
                self.assertEqual(row["class"], "B", name)
                self.assertEqual(row["cfg"], "unix", name)
                self.assertIn("Class B assertions need Kotlin black-box coverage", row["exclusion_or_action_reason"], name)
                self.assertIn("d21484342a1431b018f41e753b328ad049983649", row["exclusion_or_action_reason"], name)
                self.assertIn("bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8", row["exclusion_or_action_reason"], name)
                for decision in assertions:
                    classification, evidence, *boundary = decision
                    self.assertIn(f"[{classification}] {evidence}:", row["exclusion_or_action_reason"], name)
                    if boundary:
                        self.assertIn(boundary[0], row["exclusion_or_action_reason"], name)

            source.write_text(source_text + "#[test] fn changed_source() {}\n", encoding="utf-8")
            rows = generate()
            for name in names:
                self.assertEqual(rows[name]["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name]["exclusion_or_action_reason"], name)


    def test_issue3_full_screen_read_assertions_are_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        decisions = {
            "a_full_screen_agent_is_read_whole_and_left_where_it_was": (
                ("C-reviewed", "line 001 is off the initial screen", "Core fake-TUI starting viewport"),
                ("B", "ReadResult reports `how: stitched` and `complete: true`", "typed decoding of public terminal.read fields"),
                ("B", "ReadResult text contains all 50 transcript lines exactly once and in order", "terminal.read text result for requested history"),
                ("C-reviewed", "the viewer is restored to line 050 after the read", "Core-owned TUI scroll-and-restore behavior"),
                ("B", "a repeated read returns the same `text`", "public terminal.read result"),
                ("C-reviewed", "a repeated read does not send additional wheel input", "Core stitch-cache and viewer-input mechanics"),
            ),
            "after_a_full_screen_agent_exits_its_history_is_never_called_complete": (
                ("B", "ReadResult reports `complete: false`", "public ReadResult completeness field"),
                ("C-reviewed", "the ended app's private screen history is not reconstructed", "Core-owned terminal history availability"),
            ),
            "pinned_headers_scrollbars_loading_frames_and_synchronized_output": (
                ("B", "ReadResult reports `how: stitched` and `complete: true`", "public terminal.read result fields"),
                ("B", "ReadResult text contains all 40 transcript lines in order", "public terminal.read text result"),
                ("C-reviewed", "pinned header appears at most once and the loading prompt is absent", "Core screen reconstruction and fake-TUI presentation"),
            ),
            "repainting_blocked_and_error_prompts_are_read_without_scrolling": (
                ("B", "terminal.get status state matches blocked and error", "typed public Terminal status result"),
                ("B", "ReadResult reports `how: screen`, `complete: false`, and matching `why`", "pinned ReadResult schema fields"),
                ("B", "ReadResult text contains the ten screen lines", "typed terminal.read text result"),
                ("C-reviewed", "the CLI wording, sub-second latency, unchanged screen, and zero wheel input", "Core CLI presentation and TUI behavior"),
            ),
            "slow_redraws_still_stitch": (
                ("B", "ReadResult reports `complete: true` and the 30 ordered transcript lines", "public terminal.read result decoding"),
                ("C-reviewed", "the slow redraw fixture is handled by Core's stitch algorithm", "Core-owned screen capture and scroll timing"),
            ),
            "a_very_slow_app_is_never_called_complete_early_and_is_put_back": (
                ("B", "if ReadResult reports `complete: true`, its text contains all 20 transcript lines", "public completeness and text fields agree"),
                ("C-reviewed", "the screen returns to line 020 after the read", "Core-owned TUI restore behavior"),
                ("C-reviewed", "the test does not require an incomplete response before the final repaint", "the conditional assertion cannot prove early completeness is never reported"),
            ),
            "a_short_read_does_not_answer_a_longer_one": (
                ("B", "one-line and 50-line requests return their respective public `complete` and `text` values", "terminal.read lines parameter and ReadResult decoding"),
                ("C-reviewed", "the server's screen-history capture and reuse policy", "Core-owned terminal.read implementation"),
            ),
            "a_key_during_the_first_probe_still_puts_the_view_back": (
                ("C-reviewed", "a key pressed during the probe reaches the app and the view returns to lines 034 through 044", "Core TUI input arbitration and scroll restoration; the `hc read` result is ignored, so the `put` substring in the test name is not SDK evidence"),
            ),
            "any_doubt_returns_the_plain_screen_marked_incomplete": (
                ("B", "ReadResult reports `how: screen`, `complete: false`, bottom-line text, and the optional `why` value", "public ReadResult fields and status-related reason"),
                ("C-reviewed", "CLI fallback wording, scroll stability, and chatty/mouse/working heuristics", "Core CLI and screen-capture policy"),
            ),
            "a_view_someone_scrolled_up_is_left_alone": (
                ("B", "ReadResult reports `how: screen` and `complete: false`", "public terminal.read result fields"),
                ("C-reviewed", "preserving the attached person's scroll position and the four-second limit", "Core-owned viewer interaction and scheduling"),
            ),
            "viewers_never_see_the_scrolling_and_a_persons_key_wins": (
                ("B", "terminal.read returns `complete: true` for the full read and `complete: false` when interrupted", "public ReadResult completeness field"),
                ("C-reviewed", "the attached viewer's raw repaint, visibility, and key-versus-probe ordering", "Core-owned TUI presentation and input arbitration"),
            ),
        }
        names = tuple(decisions)
        source_text = "#![cfg(unix)]\n" + "\n".join(f"#[test] fn {name}() {{}}" for name in names) + "\n"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "tests" / "stitch.rs"
            source.parent.mkdir(parents=True)
            source.write_text(source_text, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace(
                    "99ccf50cc42cbf4e4af9b36ecea826e105664dc33f0e815b0940040f9fe305db",
                    source_sha256,
                ),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["function"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, assertions in decisions.items():
                row = rows[name]
                self.assertEqual(row["file_sha256"], source_sha256, name)
                self.assertEqual(row["class"], "B" if any(item[0] == "B" for item in assertions) else "C-reviewed", name)
                self.assertEqual(row["cfg"], "unix", name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", row["exclusion_or_action_reason"], name)
                self.assertIn("bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8", row["exclusion_or_action_reason"], name)
                for classification, evidence, boundary in assertions:
                    self.assertIn(f"[{classification}] {evidence}: {boundary}", row["exclusion_or_action_reason"], name)

            source.write_text(source_text + "#[test] fn changed_source() {}\n", encoding="utf-8")
            rows = generate()
            for name in names:
                self.assertEqual(rows[name]["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name]["exclusion_or_action_reason"], name)


    def test_resume_launch_claim_assertions_are_classified_and_fail_closed(self):
        import csv
        import hashlib

        name = "a_launch_file_can_only_be_claimed_once"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "resume" / "launch.rs"
            source.parent.mkdir(parents=True)
            source.write_text(f"#[test] fn {name}() {{}}\n", encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "82f78a57144382cd9edeb6d112cd827dd455ca75b413894948b8d0a93cfc55c9",
                source_sha256,
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return next(csv.DictReader(manifest, delimiter="\t"))

            row = generate()
            self.assertEqual(row["file_sha256"], source_sha256)
            self.assertEqual(row["class"], "C-reviewed")
            reason = row["exclusion_or_action_reason"]
            self.assertIn("[C-reviewed] claim(&path).unwrap().argv equals contents.argv", reason)
            self.assertIn("[C-reviewed] a second claim(&path) returns an error", reason)
            self.assertIn("Core-private one-shot resume launch-file consumption", reason)
            self.assertIn("d21484342a1431b018f41e753b328ad049983649", reason)

            source.write_text(source.read_text(encoding="utf-8") + "#[test] fn changed_source() {}\n", encoding="utf-8")
            row = generate()
            self.assertEqual(row["class"], "C-unreviewed")
            self.assertIn("source SHA-256 changed", row["exclusion_or_action_reason"])


    def test_windows_resume_command_is_classified_and_fails_closed(self):
        import csv
        import hashlib

        name = "powershell_resume_quotes_both_paths_as_literals"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core / "crates" / "herdr-core" / "src" / "platform" / "windows_resume.rs"
            source.parent.mkdir(parents=True)
            source.write_text(f"#[cfg(windows)]\n#[test]\nfn {name}() {{}}\n", encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(GENERATOR.read_text(encoding="utf-8").replace(
                "4c15b4838aea8d5512b261d08e4e972096f28c07721efde44c810fc10311f48a",
                source_sha256,
            ), encoding="utf-8")
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return next(csv.DictReader(manifest, delimiter="\t"))

            row = generate()
            self.assertEqual(row["file_sha256"], source_sha256)
            self.assertEqual(row["class"], "C-reviewed")
            reason = row["exclusion_or_action_reason"]
            for marker in (
                "`pwsh.exe -NoExit -Command` argv prefix",
                "exact `argv[3]` value after stripping `PROMPT_HOOK`",
                "PowerShell `&` runs the executable at the helper path, passing private `__resume` and the state-file path as arguments",
                "straight apostrophe in `C:\\O'Name\\hc.exe` and curly apostrophes in `C:\\‘folder’\\$x.json` are doubled",
                "`$x` remains literal",
                "Core-owned Windows kept-terminal recovery command construction",
                "not SDK RPC, frame, or transport behavior",
            ):
                self.assertIn(marker, reason)
            self.assertIn("d21484342a1431b018f41e753b328ad049983649", reason)

            source.write_text(source.read_text(encoding="utf-8") + "#[test] fn changed_source() {}\n", encoding="utf-8")
            row = generate()
            self.assertEqual(row["class"], "C-unreviewed")
            self.assertIn("source SHA-256 changed", row["exclusion_or_action_reason"])

    def test_issue3_ghosts_remaining_assertions_are_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        decisions = {
            'a_program_that_starts_after_its_run_gave_up_is_ended': (
                ('B', 'terminal.run returns error kind `spawn_failed` when the holder misses the spawn window', 'public terminal.run error-kind decoding'),
                ('C-reviewed', 'a program that starts after the run gave up does not live on', 'Core and OS process cleanup after a refused run, conditional on the late program writing its pid file, not an SDK guarantee'),
            ),
            'a_replacement_whose_holder_was_lost_is_recovered_and_cleaned_up': (
                ('B', 'terminal.get reports a numeric pid for the kept replacement after holder-loss recovery', 'public terminal.get result decoding'),
                ('C-reviewed', 'the shell that wrote the abandoned scope record exits successfully', 'test fixture launch and CLI exit status, not an SDK assertion'),
                ('C-reviewed', 'the abandoned scope program is ended during recovery', 'Core orphan cleanup by scope token, not an SDK operation'),
            ),
            'a_run_while_stopping_is_refused': (
                ('B', 'terminal.run returns error kind `unavailable` while the server is stopping', 'public terminal.run error-kind decoding'),
                ('C-reviewed', 'CLI server stop exits successfully', 'Core CLI process exit status, not an SDK RPC result'),
            ),
            'a_terminal_that_started_another_hc_session_does_not_take_it_down': (
                ('C-reviewed', 'the inner session core is still running after its terminal is killed', 'Core and OS process lifetime across sessions, not an SDK kill guarantee'),
            ),
            'closing_detached_terminals_releases_the_holders_pty_masters': (
                ('C-reviewed', 'detached programs survive terminal kill', 'Core and OS process lifetime, not an SDK kill guarantee'),
                ('C-reviewed', 'the holder holds no PTY master after the warm terminal ends and after three detached terminals close', 'Core holder descriptor bookkeeping, not an SDK resource guarantee'),
            ),
        }
        names = tuple(decisions)
        source_text = "\n".join(f"#[test] fn {name}() {{}}" for name in names) + "\n"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core.joinpath(*'crates/herdr-core/tests/ghosts.rs'.split("/"))
            source.parent.mkdir(parents=True)
            source.write_text(source_text, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace('0a1d020d824c1a307dc00349eb701532ab2ca88122ce102e14d1d996b8a8b677', source_sha256),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["function"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, assertions in decisions.items():
                row = rows[name]
                self.assertEqual(row["file_sha256"], source_sha256, name)
                self.assertEqual(row["class"], "B" if any(item[0] == "B" for item in assertions) else "C-reviewed", name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", row["exclusion_or_action_reason"], name)
                self.assertIn("bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8", row["exclusion_or_action_reason"], name)
                for classification, evidence, boundary in assertions:
                    self.assertIn(f"[{classification}] {evidence}: {boundary}", row["exclusion_or_action_reason"], name)

            source.write_text(source_text + "#[test] fn changed_source() {}\n", encoding="utf-8")
            rows = generate()
            for name in names:
                self.assertEqual(rows[name]["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name]["exclusion_or_action_reason"], name)
    def test_issue3_machines_remaining_assertions_are_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        decisions = {
            'a_box_that_asks_for_a_code_is_added_from_a_terminal': (
                ('C-reviewed', 'machine.add answers an un-promptable login with error kind `needs_login`, which the pinned schema does not declare', 'Core login-prompt policy and an undeclared error kind; the declared machine.list state `needs_login` is covered by the state marker'),
                ('B', 'machine.list reports the machine name Core assigned for an interactive add', 'public machine.list result field `name`'),
                ('B', 'machine.list `state` moves to connected for a live line and to needs_login once the login lapses', 'public machine.list result field `state` transitions the SDK must decode; who schedules the reconnect is Core'),
                ('C-reviewed', 'a lapsed login is not retried within 600 ms', 'Core reconnect backoff policy and the fake-SSH attempt log, not an SDK retry rule'),
            ),
            'a_box_without_hc_gets_this_one_when_you_say_yes': (
                ('B', 'machine.add returns error kind `hc_missing` when the target has no Core and stdin is not a terminal', 'public machine.add error-kind decoding'),
                ('C-reviewed', 'the hc_missing hint tells the user to run the command in a terminal', 'Core error-hint wording; the SDK decodes the hint field but does not own this text'),
                ('C-reviewed', 'the approved install leaves herdr-core and hc under .local/bin on the remote box', 'Core installer layout and fixture filesystem, not an SDK artifact'),
                ('B', 'machine.list reports state connected for the newly installed machine', 'public machine.list result field `state`'),
                ('C-reviewed', 'the CLI `machine update` prints a version string beginning `hc `', 'CLI command output; machine.update is absent from the pinned OpenRPC methods, so no SDK method carries it'),
                ('C-reviewed', 'the updated machine\'s core restarts on the new binary, changing server.status pid', 'Core update and restart policy; the pid field itself is already covered elsewhere'),
            ),
            'a_failed_windows_probe_keeps_the_original_posix_error': (
                ('B', 'machine.add returns error kind `unreachable` when the first line fails and the retry also fails', 'public machine.add error-kind decoding'),
                ('C-reviewed', 'the retained message is Core\'s own connection-closed wording', 'Core dial-failure wording, not an SDK decode guarantee; the SDK only carries the message it is given'),
                ('C-reviewed', 'the discarded Windows retry error never surfaces in the caller-visible error', 'Core probe-fallback policy; the assertion proves the retry error is dropped, not an SDK error-shape rule'),
            ),
            'a_login_banner_does_not_get_in_the_way': (
                ('B', 'machine.add returns a JSON result rather than an RPC error for a machine whose login prints a banner first', 'public machine.add result presence; parsing the banner out of the login output is Core behavior'),
            ),
            'a_machine_reached_through_any_command_works_like_one_over_ssh': (
                ('B', 'machine.add returns error kind `invalid_params` when --via is given without a name', 'public machine.add parameter validation and error-kind decoding'),
                ('B', 'machine.add echoes `target`, sets `via` true, and sets `temporary` true for a --via --temp add', 'public machine.add result fields `target`, `via`, `temporary`'),
                ('B', 'machine.exec returns the program stdout bytes unchanged, printed verbatim by `hc exec`', 'public machine.exec `ExecResult.stdout` bytes the SDK must deliver; reading them through the CLI relay follows the exec.rs precedent, while Core routing is excluded'),
                ('B', 'machine.list keeps state connected and the target/via/temporary values across a server restart', 'public machine.list result fields and the state transition; Core persistence is excluded'),
                ('B', 'machine.add returns error kind `hc_missing` through a wrapper that collapses remote failures to exit 1', 'public machine.add error-kind decoding'),
                ('C-reviewed', 'the approved --install copied a Core to .local/bin on the --via box', 'Core installer and fixture filesystem, not an SDK operation'),
            ),
            'a_machine_shows_the_version_its_line_last_saw': (
                ('B', 'machine.list item `version` carries Core\'s version string and is refreshed after a stale stored value', 'public machine.list result field `version` (OpenRPC method machine.list); the on-disk machines.json rewrite and the refresh trigger are Core storage behavior'),
            ),
            'a_missing_unix_core_does_not_try_the_windows_line': (
                ('B', 'machine.add returns error kind `hc_missing` when the target has no Core', 'public machine.add error-kind decoding (stable JSON-RPC error kind per schema/README.md); Core\'s probe policy is excluded'),
                ('C-reviewed', 'the missing-core probe dials the target exactly once and never tries the Windows line', 'Core SSH probe policy and the fake-SSH fixture\'s call log, not an SDK transport guarantee'),
            ),
            'a_windows_machine_with_git_sh_installs_the_native_build_when_missing': (
                ('B', 'machine.add returns error kind `hc_missing` before --install is approved', 'public machine.add error-kind decoding'),
                ('B', 'machine.add after --install returns the id of the core the copy actually starts', 'public machine.add result field `id` (OpenRPC method machine.add)'),
                ('C-reviewed', 'the native Windows installer ran and unpacked the archived build', 'Core installer, scp/zip packaging, and fixture filesystem markers; not an SDK responsibility'),
            ),
            'a_windows_probe_keeps_a_native_protocol_mismatch': (
                ('B', 'machine.add maps a native probe\'s unsupported_generation to error kind `incompatible` instead of the original Windows retry error', 'public machine.add error-kind decoding; which native error maps to which kind is Core probe policy and is not asserted separately'),
            ),
            'a_windows_probe_keeps_native_core_errors': (
                ('B', 'machine.add returns error kind `unavailable` from the native core\'s own error object', 'public machine.add error-kind decoding'),
                ('B', 'the machine.add error message is the native core\'s `native startup failed` unchanged', 'verbatim preservation of the JSON-RPC error `message` the SDK decodes and exposes; the fake core supplies this text, so this is passthrough, not Core wording'),
            ),
            'a_windows_shell_with_sh_on_path_retries_the_native_line': (
                ('B', 'machine.add returns the remote core\'s id as the machine id after Core falls back to the native Windows line', 'public machine.add result field `id` (OpenRPC method machine.add); the CLI drive and Core\'s sh/native retry policy are excluded'),
            ),
            'adding_says_what_went_wrong_and_saves_nothing': (
                ('B', 'machine.add returns error kind `hc_missing` for a box without Core', 'public machine.add error-kind decoding'),
                ('B', 'machine.add returns error kind `unreachable` for an unresolvable host', 'public machine.add error-kind decoding'),
                ('C-reviewed', 'the unresolvable-host message contains Core\'s `Could not resolve` wording', 'Core dial-failure wording, not an SDK decode guarantee'),
                ('B', 'machine.add returns error kind `invalid_params` when the target is this machine itself', 'public machine.add error-kind decoding'),
                ('B', 'machine.add returns error kind `already_added` for an already registered target', 'public machine.add error-kind decoding'),
                ('B', 'machine.add returns error kind `already_added` when the same target is added under a new name', 'public machine.add error-kind decoding'),
                ('C-reviewed', 'adding a copy of a known core reports that it looks like a copy of rohan', 'Core copy-detection policy and its wording; the kind is not asserted here'),
                ('B', 'machine.add returns error kind `invalid_params` for each invalid explicit name, including empty and option-shaped values', 'public machine.add name parameter validation error kind'),
                ('B', 'machine.rename returns error kind `machine_unknown` for an unknown machine', 'public machine.rename error-kind decoding'),
                ('B', 'machine.rm returns error kind `machine_unknown` for an unknown machine', 'public machine.rm error-kind decoding'),
                ('B', 'machine.list still holds exactly the one successfully added machine after every failed add, rename, and remove', 'public machine.list result length; that a failed add persists nothing is visible only through it'),
            ),
            'another_session_on_the_same_box_is_another_machine': (
                ('B', 'adding the same box with another session returns a different machine id', 'public machine.add result field `id`; the identity rule itself is Core'),
                ('B', 'machine.add returns the requested `session` value', 'public machine.add result field `session` (OpenRPC method machine.add)'),
            ),
            'interactive_add_uses_the_same_ssh_target_for_login_and_install': (
                ('C-reviewed', 'the interactive `machine add --install` exits 0 in a terminal', 'Core CLI interactive exit status; the SDK has no terminal UI'),
                ('B', 'machine.list reports the normalized target `ssh://can@bare:2222` for the machine added from a terminal', 'public machine.list result field `target`; target normalization wording is Core, the field is what the SDK must decode'),
                ('C-reviewed', 'the Core was installed at the normalized target\'s .local/bin path', 'Core installer and fixture filesystem, not an SDK operation'),
            ),
            'powershell_with_git_sh_retries_after_a_mangled_script': (
                ('B', 'machine.add returns the remote core\'s id when the first line fails with a mangled-script error and Core retries', 'public machine.add result field `id` (OpenRPC method machine.add); the mangled-script text and Core\'s retry decision are excluded'),
            ),
        }
        names = tuple(decisions)
        source_text = "\n".join(f"#[test] fn {name}() {{}}" for name in names) + "\n"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core.joinpath(*'crates/herdr-core/tests/machines.rs'.split("/"))
            source.parent.mkdir(parents=True)
            source.write_text(source_text, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace('6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3', source_sha256),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["function"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, assertions in decisions.items():
                row = rows[name]
                self.assertEqual(row["file_sha256"], source_sha256, name)
                self.assertEqual(row["class"], "B" if any(item[0] == "B" for item in assertions) else "C-reviewed", name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", row["exclusion_or_action_reason"], name)
                self.assertIn("bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8", row["exclusion_or_action_reason"], name)
                for classification, evidence, boundary in assertions:
                    self.assertIn(f"[{classification}] {evidence}: {boundary}", row["exclusion_or_action_reason"], name)

            source.write_text(source_text + "#[test] fn changed_source() {}\n", encoding="utf-8")
            rows = generate()
            for name in names:
                self.assertEqual(rows[name]["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name]["exclusion_or_action_reason"], name)
    def test_issue3_distribution_remaining_assertions_are_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        decisions = {
            'a_bare_development_core_never_downloads_or_migrates_on_startup': (
                ('C-reviewed', 'server.status reports the same pid after a run on a bare core', 'Core startup policy that a bare build does not self-migrate; the SDK decodes StatusResult.pid elsewhere'),
                ('C-reviewed', 'the bare core is still not a symlink', 'Core startup migration policy'),
                ('C-reviewed', 'no Herdr Core.app is created under the data dir', 'Core startup migration policy'),
            ),
            'a_bundle_install_preserves_an_unrelated_hc_symlink': (
                ('C-reviewed', 'the install script succeeds where hc already links to /usr/bin/true', 'Core installer exit status'),
                ('C-reviewed', 'the unrelated hc symlink still points to /usr/bin/true', 'Core installer alias policy, excluding existing foreign links'),
            ),
            'a_bundle_installer_never_replaces_a_host_application': (
                ('C-reviewed', 'the bundle installer refuses a host application path with a non-zero exit', 'Core bundle installer refusal, not an SDK operation'),
                ('C-reviewed', 'stderr names `host application`', 'Core CLI diagnostic wording'),
                ('C-reviewed', 'the host binary bytes are unchanged', 'Core install atomicity'),
            ),
            'a_bundle_update_preserves_read_only_aliases_to_the_active_executable': (
                ('C-reviewed', 'the first bundle install into an empty dir succeeds', 'Core bundle installer exit status'),
                ('C-reviewed', 'reinstalling the already-installed bundle in a 0555 dir succeeds', 'Core alias policy for an already-correct link in a read-only dir'),
                ('C-reviewed', 'reinstalling with correct direct and chained PATH aliases in 0555 dirs succeeds', 'Core alias policy for chained links in read-only dirs'),
                ('C-reviewed', 'hc still links to the active executable', 'Core alias target preservation'),
                ('C-reviewed', 'the PATH alias still links to hc, keeping the chain', 'Core alias target preservation'),
                ('C-reviewed', 'the chained alias resolves to the active executable', 'Core alias chain resolution'),
            ),
            'a_machine_of_another_cpu_gets_the_released_build_for_it': (
                ('C-reviewed', 'the remote machine ends up with `.local/bin/herdr-core` after the copy answer', 'Core machine install over a fake ssh; the released build\'s identity is not asserted, only the default-path file'),
            ),
            'a_root_remote_gets_the_independently_signed_standalone_release': (
                ('C-reviewed', 'the root remote gets a standalone file, not a symlink', 'Core install layout chosen for a root remote'),
                ('C-reviewed', 'no current bundle dir is created on a root remote', 'Core bundle policy for a root remote'),
                ('C-reviewed', 'the remote hc alias resolves to the same standalone executable', 'Core alias policy on a root remote'),
                ('C-reviewed', 'codesign accepts the standalone release binary', 'macOS release signing and packaging, not an SDK behavior'),
            ),
            'an_explicit_bundle_upgrade_restarts_before_its_first_new_holder': (
                ('C-reviewed', '`update --from <bundle>` replaces the bare binary with a symlink', 'Core bundle install layout'),
                ('C-reviewed', 'the upgrade restarts the core, so server.status pid changes', 'Core updater restart policy; the SDK decodes StatusResult.pid elsewhere'),
                ('C-reviewed', 'the installed bundle has Contents/Info.plist at the fixed path', 'Core bundle layout'),
                ('B', 'a terminal created after migration still receives input after an explicit server.restart', 'public terminal.send input and terminal.read text result delivered across a Core update; Core holder adoption itself is not an SDK guarantee'),
            ),
            'concurrent_bundle_installers_and_a_self_update_share_one_active_path': (
                ('C-reviewed', 'the first concurrent bundle installer exits successfully', 'Core bundle install locking policy, not an SDK concurrency rule'),
                ('C-reviewed', 'the second concurrent bundle installer exits successfully', 'Core bundle install locking policy'),
                ('C-reviewed', 'the installed bin resolves into the active bundle', 'Core bundle layout with one active path'),
                ('C-reviewed', 'installing the active bundle onto itself succeeds', 'Core copy-then-swap policy when source and destination are the same bundle'),
                ('C-reviewed', 'the active path is unchanged after the self install', 'Core bundle layout'),
                ('C-reviewed', 'the resulting binary answers `--version` successfully', 'Core CLI exit status of the swapped binary'),
            ),
            'hc_update_downloads_checks_and_swaps': (
                ('C-reviewed', '`hc update` reports restarted true and the newer release', 'CLI updater result fields; `update` is not an OpenRPC method and these are not RPC result fields'),
                ('C-reviewed', 'the update restarts the core, so server.status pid changes', 'Core updater restart policy; the SDK decodes StatusResult.pid elsewhere'),
                ('C-reviewed', 'a damaged download is refused with kind `refused`', 'CLI updater error kind; `refused` is not an OpenRPC error kind'),
            ),
            'hc_update_never_takes_a_release_of_another_generation': (
                ('C-reviewed', 'a generation-2 latest list is refused with kind `refused`', 'Core updater generation gate and CLI error kind; `refused` is not an OpenRPC error kind'),
                ('C-reviewed', 'the error message names `generation`', 'Core CLI message wording'),
            ),
            'hc_update_to_a_version_takes_at_least_that_one': (
                ('C-reviewed', '`update --version NEWER` reports restarted true and the newer release', 'CLI updater result fields; `update` is not an OpenRPC method'),
                ('C-reviewed', '`update --version 0.0.1` reports updated false and release 0.0.1', 'Core updater version-selection policy, the no-downgrade rule'),
                ('C-reviewed', 'an unknown version is refused as `unavailable`', 'CLI updater error kind; not an OpenRPC error kind for an RPC method'),
                ('C-reviewed', 'a non-version argument is a `usage` error', 'Core CLI argument validation, not RPC invalid_params'),
            ),
            'machine_installs_keep_the_complete_bundle_and_both_aliases': (
                ('C-reviewed', 'the local `--hc-install-bundle` exits successfully', 'Core bundle installer exit status, not an SDK operation'),
                ('C-reviewed', 'the installed hc at the target is a symlink', 'Core bundle alias creation'),
                ('B', '`machine add --install` returns the requested `name` in its result', 'public machine.add result `name` field; the SDK must decode MachineAddResult (schema/hc.openrpc.json, method machine.add)'),
                ('C-reviewed', 'the remote gets `.local/share/herdr-core/current` containing Contents/Info.plist', 'Core bundle layout installed over a fake ssh, not an SDK transport claim'),
                ('C-reviewed', 'the remote hc resolves to the remote herdr-core, one bundle behind both aliases', 'Core alias policy on a remote machine'),
                ('C-reviewed', 'the alias pair still resolves together after `machine update`', 'Core update alias policy; `machine update` is not an RPC method'),
                ('C-reviewed', 'a local core without a complete bundle makes `machine update` fail with kind `install_failed`', 'CLI updater error kind from stderr JSON; `install_failed` is not an OpenRPC error kind and `machine update` is not an RPC method'),
                ('C-reviewed', 'the message names the missing `complete bundle`', 'Core CLI message wording'),
                ('C-reviewed', 'the remote binary link is unchanged after the refused update', 'Core install atomicity on a refusal'),
                ('C-reviewed', 'the remote hc alias is unchanged after the refused update', 'Core alias policy on a refusal'),
                ('C-reviewed', 'the remote binary bytes are unchanged after the refused update', 'Core install atomicity on a refusal'),
            ),
            'the_install_script_installs_and_then_updates_without_stopping_anything': (
                ('C-reviewed', 'the install script exits successfully for a fresh install', 'Core installer script exit status, not an SDK RPC result'),
                ('C-reviewed', 'the install script prints `installed`', 'installer stdout text, Core distribution output'),
                ('C-reviewed', 'the install dir gets a regular herdr-core and an hc symlink', 'Core installer layout and alias creation'),
                ('C-reviewed', 'a macOS install materializes active/Herdr Core.app with Contents/Info.plist', 'Core bundle layout, not an SDK operation'),
                ('C-reviewed', 'bin/herdr-core resolves to the active bundle executable', 'Core bundle alias target'),
                ('C-reviewed', '`hc update --from` a bare binary is refused with kind `refused`', 'CLI updater error kind from stderr JSON; `refused` is not an OpenRPC error kind and `update` is not an RPC method'),
                ('C-reviewed', 'the refusal hint names `Herdr Core.app`', 'Core CLI hint wording for the updater'),
                ('C-reviewed', '`update --from <bundle>` reports `now` as this build\'s version', 'CLI update result field `now`, not an RPC result'),
                ('C-reviewed', 'a second install prints `updated`', 'Core installer update path and stdout text'),
                ('C-reviewed', 'the update restarts the core, so server.status pid changes', 'Core updater restart policy; the SDK decodes StatusResult.pid elsewhere, and this CLI-driven test does not exercise an SDK reconnect or restart handover'),
                ('B', 'the terminal created before the update keeps running and receives `got-still`', 'public terminal.send input and terminal.read text result delivered across a Core update; Core holder adoption itself is not an SDK guarantee'),
                ('C-reviewed', 'the active bundle keeps one fixed physical path', 'Core bundle version-slot layout'),
                ('C-reviewed', 'the fixed path now holds the new image, since the inode differs', 'Core bundle swap mechanics'),
                ('C-reviewed', 'exactly one retained version slot still holds the original holder\'s bundle', 'Core versions retention policy'),
                ('C-reviewed', 'the original holder still runs from that retained slot', 'Core holder process identity and retained bundle'),
                ('C-reviewed', 'the holder\'s executable inode is the original image', 'Core holder process identity'),
                ('C-reviewed', 'a third install prints `updated`', 'Core installer update path and stdout text'),
                ('C-reviewed', 'the fixed physical path survives another update', 'Core bundle version-slot layout'),
                ('C-reviewed', 'the fixed path holds a new image again', 'Core bundle swap mechanics'),
                ('C-reviewed', 'retained slots for both earlier holders still exist', 'Core versions retention policy'),
                ('B', 'both pre-update terminals survive two further updates', 'public terminal.send input and terminal.read text result delivered across a Core update; Core holder adoption itself is not an SDK guarantee'),
                ('C-reviewed', 'a retained executable can restart the newest core, exiting 0', 'Core CLI restart through an archived executable, not an SDK restart call'),
                ('C-reviewed', 'the restarted core\'s pid runs the active holder path executable', 'Core holder process identity'),
                ('C-reviewed', 'a terminal created after the update runs under the newest core', 'Core holder selection for new terminals, not an SDK operation'),
            ),
            'the_install_script_installs_when_the_temp_dir_cannot_execute': (
                ('C-reviewed', 'the noexec TMPDIR is not misread as a wrong machine (no `does not run` diagnostic)', 'Core installer diagnostic wording on a noexec mount, not an SDK behavior'),
                ('C-reviewed', 'both install runs under the noexec mount succeed', 'Core installer exit status'),
                ('C-reviewed', 'the first run prints `installed`', 'Core installer stdout text'),
                ('C-reviewed', 'the second run prints `updated`', 'Core installer stdout text'),
                ('C-reviewed', 'herdr-core exists in the install dir', 'Core installer staging on the destination filesystem'),
                ('C-reviewed', 'the `.staged` file is cleaned up', 'Core installer staging cleanup'),
            ),
            'the_install_script_marks_only_plain_release_downloads': (
                ('C-reviewed', 'a plain release URL is fetched with `?src=install`', 'Core install script download-counter policy, not an SDK behavior'),
                ('C-reviewed', 'a plain release URL is fetched with `?src=update` when hc is installed', 'Core install script download-counter policy'),
                ('C-reviewed', 'signed, already-marked, fragment, mirror-host, and look-alike-host URLs are fetched exactly as the list gives them', 'Core install script URL policy for mirrors and signed URLs'),
            ),
        }
        names = tuple(decisions)
        source_text = "\n".join(f"#[test] fn {name}() {{}}" for name in names) + "\n"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core.joinpath(*'crates/herdr-core/tests/distribution.rs'.split("/"))
            source.parent.mkdir(parents=True)
            source.write_text(source_text, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace('28e3a7d628ae147874815ab1a0d97ffca7994f9193cbac7000f883ed5db3d10e', source_sha256),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["function"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, assertions in decisions.items():
                row = rows[name]
                self.assertEqual(row["file_sha256"], source_sha256, name)
                self.assertEqual(row["class"], "B" if any(item[0] == "B" for item in assertions) else "C-reviewed", name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", row["exclusion_or_action_reason"], name)
                self.assertIn("bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8", row["exclusion_or_action_reason"], name)
                for classification, evidence, boundary in assertions:
                    self.assertIn(f"[{classification}] {evidence}: {boundary}", row["exclusion_or_action_reason"], name)

            source.write_text(source_text + "#[test] fn changed_source() {}\n", encoding="utf-8")
            rows = generate()
            for name in names:
                self.assertEqual(rows[name]["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name]["exclusion_or_action_reason"], name)
    def test_issue3_keep_remaining_assertions_are_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        decisions = {
            'a_kept_run_timeout_retains_the_claim_until_the_holder_answers': (
                ('B', 'terminal.get reports state `live` for a terminal whose spawn timed out', 'public terminal.get state decoding of a claimed record'),
                ('B', 'terminal.get reports pid null while the spawn is pending', 'public terminal.get pid decoding; pid is null until the holder answers'),
                ('B', 'terminal.get reports reason `spawn_pending` while the spawn is pending', 'public terminal.get reason decoding (schema/README.md spawn_pending)'),
                ('B', 'terminal.send, terminal.keys, terminal.interrupt, and terminal.attach fail with kind `unavailable` while the claim is pending (assert_pending_input, called at line 312, lines 222-223)', 'public error-kind decoding for four RPC methods while a spawn is claimed'),
                ('B', 'terminal.get reports a numeric pid once the holder answers the late spawn', 'public terminal.get pid decoding after reconciliation'),
            ),
            'a_kept_terminal_lost_to_a_reboot_or_its_holder_shows_what_its_program_left_above_the_new_shell': (
                ('B', 'terminal.read places the pre-loss output before the restored shell banner and the banner before new output (shows_what_was_left assert 451)', 'public terminal.read text ordering after screen restore'),
                ('B', 'terminal.read shows the pre-loss output exactly once (shows_what_was_left assert 455)', 'public terminal.read text content after screen restore'),
                ('B', 'terminal.read shows the restored shell banner exactly once (shows_what_was_left assert 456)', 'public terminal.read text content; the banner string itself is Core-generated, not an SDK string promise'),
            ),
            'a_saved_screen_comes_back_once_not_after_a_later_loss_that_saved_nothing': (
                ('B', 'terminal.read shows the program output before the planned restart', 'public terminal.read text as the pre-restart evidence'),
                ('B', 'terminal.get reports screen `exact` after server.restart restored a saved screen', 'public terminal.get screen decoding (exact or inexact)'),
                ('B', 'terminal.get reports a new pid, so a new shell started after the power cut', 'public terminal.get pid decoding after a core loss'),
                ('B', 'terminal.read no longer holds the pre-update output after a loss that saved nothing', 'public terminal.read text; a saved screen comes back at most once'),
            ),
            'children_waits_also_end_on_program_loss': (
                ('B', 'terminal.wait with children any and all reports ended true after the kept child is lost', 'public terminal.wait children result decoding (WaitResult.ended)'),
                ('B', 'each child entry reports reason `exit` for the lost kept child', 'public WaitResult.children reason decoding'),
            ),
            'disabling_keep_during_a_failed_spawn_finishes_the_record': (
                ('B', 'terminal.get reports state `finished` after keep is disabled on a failed spawn', 'public terminal.get state decoding of the finished record'),
            ),
            'failed_shell_restart_stays_live_and_retries': (
                ('B', 'terminal.get reports state `live` while the replacement shell cannot start', 'public terminal.get state decoding for a kept terminal between retries'),
                ('B', 'terminal.get reports finished_ms null while the kept terminal is live', 'public terminal.get finished_ms decoding'),
                ('B', 'terminal.get reports a numeric pid once the retry supplies a working shell', 'public terminal.get pid decoding after a successful retry'),
                ('B', 'terminal.list returns exactly one terminal across the failed restarts', 'public terminal.list result length; retries reuse one record'),
                ('B', 'terminal.get reports reason null for the live terminal', 'public terminal.get reason decoding'),
                ('B', 'terminal.get fails with error kind `not_found` after --rm removed the record', 'public terminal.get error-kind decoding'),
            ),
            'keep_off_on_a_lost_terminal_reports_it_finished': (
                ('B', 'terminal.get reports pid null while the terminal is lost without a holder', 'public terminal.get pid decoding after holder loss'),
                ('B', 'terminal.keep with --off reports state `finished` for a lost terminal', 'public terminal.keep result state decoding'),
                ('B', 'terminal.keep with --off reports reason `holder_lost`', 'public terminal.keep result reason decoding'),
            ),
            'kept_terminal_survives_core_crash_and_recovers_if_its_holder_is_also_lost': (
                ('B', 'terminal.get returns the same pid after the core is killed, so the surviving holder is adopted', 'public terminal.get pid decoding across a core crash'),
                ('B', 'terminal.get reports state `live` and a pid different from the lost one after core and holder loss', 'public terminal.get state and pid decoding after recovery'),
                ('B', 'terminal.read exposes the restored configured shell\'s output (configured-restore)', 'public terminal.read text after holder-loss recovery'),
                ('C-reviewed', 'the pre-recovery program pid is no longer alive', 'Core and OS process cleanup after recovery, not an SDK guarantee'),
            ),
            'kept_terminals_close_only_on_exit_or_kill': (
                ('B', 'terminal.get reports state `finished` and reason `exited` for a kept shell that exits 3', 'public terminal.get state and reason decoding for an ordinary exit'),
                ('B', 'terminal.keep reports keep true for a kept terminal', 'public terminal.keep result decoding (Terminal.keep)'),
                ('B', 'terminal.keep with --off reports keep false', 'public terminal.keep result decoding (Terminal.keep)'),
                ('B', 'terminal.kill reports reason `killed`', 'public terminal.kill result decoding (Terminal.reason)'),
                ('B', 'terminal.get reports keep true for a freshly kept shell', 'public terminal.get keep decoding'),
                ('B', 'terminal.get reports a numeric pid for a live shell', 'public terminal.get pid decoding'),
            ),
            'kill_intent_wins_over_holder_loss': (
                ('C-reviewed', 'the hc kill process exits successfully while the holder dies mid-call', 'Core CLI process exit status, not an SDK RPC result'),
                ('B', 'terminal.kill reports state `finished` when kill intent wins', 'public terminal.kill result state decoding'),
                ('B', 'terminal.kill reports reason `killed` when kill intent wins', 'public terminal.kill result reason decoding'),
            ),
            'late_initial_spawn_failure_is_handled_after_timeout_even_after_keep_off': (
                ('B', 'terminal.get reports a numeric pid when kept, or state `finished` when keep was disabled, after the late spawn failure is reconciled', 'public terminal.get pid and state decoding after the holder answers'),
                ('B', 'terminal.get reports keep false or true to match the case', 'public terminal.get keep decoding'),
            ),
            'lost_kept_terminal_restarts_in_place_in_its_last_folder': (
                ('B', 'events.subscribe replies with a JSON object snapshot', 'public events.subscribe result decoding'),
                ('B', 'terminal.get foreground.cwd reaches the folder the program moved into before the loss', 'public Terminal.foreground.cwd decoding'),
                ('B', 'the attach stream closes with reason `holder_lost` on holder loss', 'attach-stream CLOSE frame reason (schema/README.md attach streams)'),
                ('B', 'the `restarted` event data.address is the same terminal address', '`restarted` event payload; data is the whole Terminal record'),
                ('B', 'terminal.get returns the terminal\'s last folder as cwd after recovery', 'public terminal.get cwd decoding'),
                ('B', 'terminal.get returns the terminal name `kept` after recovery', 'public terminal.get name decoding'),
                ('B', 'terminal.get returns identity `ghostty <version>` after recovery', 'public terminal.get identity decoding'),
                ('B', 'terminal.get returns cols 91 and rows 29 after recovery', 'public terminal.get cols and rows decoding'),
                ('B', 'terminal.get reports state `live` with a pid different from the lost one after holder loss', 'public terminal.get state and pid decoding of a recovered kept terminal'),
                ('B', 'the attach stream carries the recovered kept terminal\'s preserved environment line `kept-env:xterm-256color:truecolor:ghostty:<version>:preserved`', 'public terminal.attach stream text after holder-loss recovery; the environment values are Core state, the stream delivery is SDK-observable'),
                ('B', 'terminal.list still returns exactly one terminal after recovery', 'public terminal.list result length; the replacement reuses the record'),
                ('C-reviewed', 'the replaced program\'s old pid is no longer alive', 'Core and OS process cleanup of the replaced program, not an SDK guarantee'),
            ),
            'ordinary_exit_stays_finished_across_a_core_restart_in_the_same_boot': (
                ('B', 'terminal.get reports state `finished` for an ordinary exit both before and after the server.stop handover', 'public terminal.get state decoding across a Core restart'),
                ('B', 'terminal.get reports exit_code 1 after the restart', 'public terminal.get exit_code decoding'),
            ),
            'recovery_saves_only_client_overrides_and_refreshes_the_core_environment': (
                ('C-reviewed', 'Core\'s private state/terminals.json holds no HC_KEEP_BASE value after the run', 'Core private registry persistence behind state/herdr-core/test/terminals.json, which no SDK client reads'),
                ('C-reviewed', 'restart_env holds exactly the client\'s env overrides {HC_KEEP_OVERRIDE: saved, TERM: vt100}', 'Core-private restart_env registry field, not an SDK-visible result'),
                ('B', 'terminal.get reports a numeric pid after recovery restarts the kept program', 'public terminal.get pid decoding after a core restart'),
                ('B', 'terminal.read shows the refreshed base value with the saved overrides (recovery:fresh:saved:vt100)', 'public terminal.read text after recovery with terminal.run env overrides'),
            ),
            'screen_restore_is_opt_in_and_enabling_it_later_does_not_replay_a_discarded_screen': (
                ('B', 'with restore unset and with restore false, terminal.read shows neither the pre-loss output nor the restored banner (shows_what_was_left assert 458)', 'public terminal.read text after holder loss with screen restore off'),
                ('B', 'after enabling restore later, a loss that saved nothing still replays neither text (shows_what_was_left assert 471)', 'public terminal.read text after a second loss with no saved screen'),
            ),
            'signal_death_is_lost_only_when_kept': (
                ('B', 'the `lost` event data.reason is `signaled` for a kept program killed by SIGTERM', '`lost` event payload; reason values per schema/README.md'),
                ('B', 'terminal.send, terminal.keys, terminal.interrupt, and terminal.attach fail with kind `unavailable` and message `lost, waiting for its new shell` before the new shell starts (assert_pending_input lines 222-223)', 'public error-kind and error-message decoding for four RPC methods during recovery'),
                ('B', 'terminal.get reports a numeric pid different from the killed one once the new shell starts', 'public terminal.get pid decoding after a signaled kept loss'),
                ('B', 'a non-kept signaled terminal reports state `finished` and reason `exited`', 'public terminal.get state and reason decoding for a non-kept program'),
            ),
            'stopped_kept_terminal_returns_at_next_start': (
                ('B', 'terminal.get reports state `live` after server.stop parked the kept terminal', 'public terminal.get state decoding across a Core stop'),
                ('B', 'terminal.get reports a numeric pid once the next start gives it a fresh shell', 'public terminal.get pid decoding after the next start'),
            ),
            'waits_end_when_a_kept_program_is_lost': (
                ('B', 'terminal.run wait result reports ended true for a kept program that dies by signal', 'public terminal.run wait result decoding (WaitResult.ended)'),
                ('B', 'terminal.run wait result reports reason `exit` as on finished for a lost program', 'public WaitResult.reason decoding; waits follow the program, not the kept record'),
                ('B', 'terminal.run wait result reports signal 9', 'public WaitResult.signal decoding'),
                ('B', 'a later terminal.wait reports ended true', 'public terminal.wait result decoding'),
                ('B', 'a later terminal.wait reports reason `exit`', 'public terminal.wait result reason decoding'),
            ),
        }
        names = tuple(decisions)
        source_text = "\n".join(f"#[test] fn {name}() {{}}" for name in names) + "\n"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core.joinpath(*'crates/herdr-core/tests/keep.rs'.split("/"))
            source.parent.mkdir(parents=True)
            source.write_text(source_text, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace('471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b', source_sha256),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["function"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, assertions in decisions.items():
                row = rows[name]
                self.assertEqual(row["file_sha256"], source_sha256, name)
                self.assertEqual(row["class"], "B" if any(item[0] == "B" for item in assertions) else "C-reviewed", name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", row["exclusion_or_action_reason"], name)
                self.assertIn("bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8", row["exclusion_or_action_reason"], name)
                for classification, evidence, boundary in assertions:
                    self.assertIn(f"[{classification}] {evidence}: {boundary}", row["exclusion_or_action_reason"], name)

            source.write_text(source_text + "#[test] fn changed_source() {}\n", encoding="utf-8")
            rows = generate()
            for name in names:
                self.assertEqual(rows[name]["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name]["exclusion_or_action_reason"], name)
    def test_issue3_windows_remaining_assertions_are_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        decisions = {
            'a_cmd_shim_gets_its_arguments_literally': (
                ('C-reviewed', 'the .cmd shim prints the three arguments verbatim, ampersand and percent signs included', 'Core\'s Windows argv quoting for a .cmd shim (platform/windows_exec.rs precedent); the SDK only passes argv strings through'),
                ('C-reviewed', 'no separate INJECTED command runs out of the argument text', 'the same Core argument-quoting boundary; Windows shell splitting is not an SDK rule'),
            ),
            'a_copied_disks_restart_environment_does_not_replace_the_new_machines': (
                ('C-reviewed', '`server start` succeeds over a copied-disk restart environment', 'CLI server start process result'),
                ('C-reviewed', 'the program run exits 0', 'CLI run exit status'),
                ('C-reviewed', 'the terminal\'s HC_SESSION_VALUE is the new machine\'s, not the snapshot\'s', 'Core\'s machine_id and boot_id validation of a saved restart environment'),
            ),
            'a_core_started_from_cmd_keeps_its_environment_across_restart': (
                ('C-reviewed', '`server start` from a cmd.exe wrapper succeeds', 'CLI server start process result'),
                ('C-reviewed', '`server restart` from another caller succeeds', 'CLI restart process result'),
                ('C-reviewed', 'the program run exits 0', 'CLI run exit status'),
                ('C-reviewed', 'the new terminal sees saved-from-cmd', 'Core\'s saved-environment handoff, including cmd.exe\'s hidden drive entry (platform/windows_env.rs precedent)'),
            ),
            'a_core_that_would_die_at_ssh_logout_is_refused_not_started': (
                ('C-reviewed', '`hc ls` fails under SSH_CONNECTION inside a kill-on-close job', 'Core\'s ssh startup policy and the CLI exit status'),
                ('C-reviewed', 'the failure message mentions logging out or a desktop session', 'Core CLI error copy'),
            ),
            'a_failed_environment_handoff_still_restarts_the_core': (
                ('C-reviewed', '`server restart` exits 0 when the environment handoff cannot be written', 'CLI restart process result'),
                ('B', 'server.status reports a different core pid after the restart', 'public server.status result decoding of StatusResult.pid across a restart'),
            ),
            'a_lost_kept_terminal_shows_what_its_program_left_above_the_new_shell': (
                ('B', 'terminal.read text shows left-on-screen, then the new shell banner, then after-2 in that order', 'public terminal.read result decoding of ReadResult.text; the screen restoration that produces the order is Core\'s'),
                ('B', 'terminal.read text contains left-on-screen while the program runs', 'public terminal.read result decoding of ReadResult.text'),
                ('B', 'terminal.get reports a new pid for the kept terminal after holder loss', 'public terminal.get result decoding of Terminal.pid after holder loss'),
                ('B', 'terminal.read text contains after-2 once the replacement shell answers', 'public terminal.read result decoding of ReadResult.text'),
            ),
            'a_program_reporting_7501_has_a_status_and_send_wait_waits_for_its_turn': (
                ('B', 'terminal.send --wait reports wait.status `done`', 'public terminal.send result decoding of SendResult.wait.status'),
                ('B', 'the send\'s wait turn is 1', 'public terminal.send result decoding of SendResult.wait.turn'),
                ('B', 'terminal.read text contains answer to: hi', 'public terminal.read result decoding of ReadResult.text'),
                ('B', 'terminal.get reports status.state `idle` once the program\'s 7501 status arrives', 'public terminal.get result decoding of Terminal.status.state'),
            ),
            'a_shell_line_runs_in_cmd_quotes_and_all_and_no_program_is_powershell': (
                ('B', 'run stdout contains "hi  there" with the quotes kept', 'terminal.run output as the SDK sees it'),
                ('B', 'run reports exit code 3', 'terminal.run exit code'),
                ('B', 'machine.exec stdout is exactly `"a  b"\\r\\n`', 'public machine.exec result decoding of ExecResult.stdout bytes'),
                ('B', 'machine.exec stdout is `Windows_NT a^b C:\\dir\\ \\r\\n` under cmd\'s own rules', 'public machine.exec result decoding of ExecResult.stdout bytes'),
                ('B', 'terminal.run result argv[0] is powershell.exe or an absolute pwsh.exe that exists', 'public terminal.run result decoding of RunResult.argv for the default shell'),
            ),
            'a_terminal_started_from_inside_a_terminal_has_it_as_parent': (
                ('B', 'terminal.get reports the spawning terminal\'s address as the new terminal\'s parent', 'public terminal.get result decoding of Terminal.parent'),
            ),
            'an_implicit_windows_start_uses_the_user_environment': (
                ('C-reviewed', '`hc ls` succeeds, starting the core implicitly', 'CLI implicit-start process result'),
                ('C-reviewed', 'the `hc exec` program exits 0', 'CLI exec exit status'),
                ('C-reviewed', 'the program\'s environment has neither HC_PROCESS_ONLY nor HC_STALE_PATH', 'Core\'s Windows user-environment refresh for an implicitly started core (platform/windows_env.rs precedent)'),
                ('C-reviewed', 'the program\'s environment carries HC_SESSION for its session', 'Core\'s session environment variables'),
            ),
            'an_ssh_client_uses_an_existing_core_instead_of_starting_another': (
                ('C-reviewed', '`hc ls` succeeds when SSH_CONNECTION is set and a core already runs', 'Core\'s ssh startup policy and the CLI process result'),
                ('C-reviewed', 'server.status reports the core that was already running', 'Core\'s ssh-client reuse policy; StatusResult.pid is only the observable'),
            ),
            'configured_shell_uses_argv_and_is_read_live_for_new_and_recovered_terminals': (
                ('C-reviewed', 'a terminal run with an explicit argv shows no output from the configured shell', 'Core\'s shell-config precedence; the SDK passes argv and decodes terminal.read text, neither altered here'),
                ('C-reviewed', '`run --bg` fails with an empty shell array and with a missing shell', 'CLI run exit status for a bad shell configuration'),
                ('B', 'the failure kind is `config` for an empty shell array and `spawn_failed` for a missing shell', 'public terminal.run error decoding; both `config` and `spawn_failed` are declared terminal.run error kinds'),
            ),
            'exec_returns_exact_bytes_and_ends_what_it_started_at_its_timeout': (
                ('B', 'machine.exec stdout bytes are exactly `a\\tb\\r\\n` (`hc exec` prints the program bytes)', 'public machine.exec result decoding of `ExecResult.stdout` bytes; the CLI exit status asserted in the same statement is CLI process behavior'),
                ('C-reviewed', 'the CLI reports the timeout as process exit status 124; the partial output is ignored and not asserted', 'CLI-synthesized timeout status; the test never reads `ExecResult.timed_out` or `code`, and the discarded output is not an assertion (exec.rs precedent keeps 124 out of the RPC contract)'),
                ('C-reviewed', 'the powershell grandchild that exec started is gone at the timeout', 'Core process-tree cleanup at timeout; Windows process lifetime, not an SDK guarantee'),
                ('C-reviewed', 'the CLI exits with the program own status 3', 'CLI process exit status, not an ExecResult field'),
            ),
            'explicit_start_is_allowed_even_from_an_ssh_client': (
                ('C-reviewed', '`hc server start` succeeds with SSH_CLIENT set', 'Core\'s explicit-start policy and the CLI process result'),
            ),
            'fresh_restart_uses_the_callers_environment_and_keeps_running_programs': (
                ('C-reviewed', '`server start` succeeds with a dirty NO_COLOR and HC_SESSION_VALUE', 'CLI server start process result'),
                ('C-reviewed', '`server restart --fresh` succeeds', 'CLI restart process result'),
                ('B', 'terminal.get reports the same pid for the running terminal after a fresh restart', 'public terminal.get result decoding of Terminal.pid across a restart; the SDK must preserve this identity'),
                ('C-reviewed', 'the new program run exits 0', 'CLI run exit status'),
                ('C-reviewed', 'the new terminal\'s program sees `ENV:|fresh`', 'Core\'s caller-environment handoff on a fresh restart (platform/windows_env.rs precedent)'),
            ),
            'implicit_ssh_start_reports_desktop_conflict_or_starts_headless': (
                ('C-reviewed', 'server.status reports a numeric pid after a headless implicit start', 'Core\'s headless startup policy for an ssh-client start; only pid presence is asserted'),
                ('C-reviewed', 'the refusal error message names a desktop session', 'Core CLI error copy for the ssh start policy'),
                ('C-reviewed', 'the refusal hint names opening Herdr on that Windows machine', 'Core CLI hint copy'),
                ('C-reviewed', 'server.status fails after the refused start, so no core was left', 'Core startup policy plus CLI exit status'),
            ),
            'interrupt_is_ctrl_c_the_program_takes': (
                ('C-reviewed', 'the ping program ends after terminal.interrupt', 'Core\'s Windows console Ctrl+C delivery to a program started from a Ctrl+C-ignoring context; the outcome field is not asserted'),
            ),
            'kill_ends_what_the_program_started_too': (
                ('C-reviewed', 'the powershell grandchild pid is alive before the kill', 'Windows tasklist fixture check of a program Core started'),
                ('C-reviewed', 'terminal.kill ends the grandchild the program started', 'Core\'s job-object kill of the whole process tree on Windows'),
            ),
            'new_terminals_refresh_windows_settings_without_losing_runtime_variables': (
                ('C-reviewed', '`hc server start` succeeds with a stale PATH entry and a process-only variable', 'CLI server start process result'),
                ('C-reviewed', 'the program run exits 0', 'CLI run exit status for one program'),
                ('C-reviewed', 'the new terminal\'s PATH no longer contains HC_STALE_PATH', 'Core\'s Windows registry refresh of the user environment (platform/windows_env.rs precedent)'),
                ('C-reviewed', 'the process-only variable reaches the new terminal', 'Core\'s Windows process-environment construction'),
                ('C-reviewed', 'the new terminal\'s environment carries HC_SESSION for its session', 'Core\'s session environment variables; the SDK selects no variable name'),
            ),
            'only_this_account_may_open_the_cores_pipe': (
                ('C-reviewed', 'reading the named pipe\'s security info succeeds', 'Windows Named Pipe ACL read through Win32; the SDK ships no pipe transport adapter'),
                ('C-reviewed', 'the pipe DACL converts to SDDL text', 'the same Windows security-descriptor fixture'),
                ('C-reviewed', 'the DACL grants SYSTEM and exactly one account', 'Core\'s Named Pipe ACL construction on Windows'),
                ('C-reviewed', 'the granted account is not one of the well-known groups WD, AN, BA, BU, AU or IU', 'the same Core pipe ACL policy'),
            ),
            'pipe_shutdown_wakes_reads_even_when_none_was_pending': (
                ('C-reviewed', 'a byte written before the shutdown arrives intact', 'Core\'s platform Named Pipe read and write helpers; the test calls platform::listen and platform::connect directly, not the wire'),
                ('C-reviewed', 'after the client half-closes, a pending read returns 0 within two seconds', 'Core platform pipe shutdown semantics on Windows'),
            ),
            'planned_restarts_preserve_the_environment_for_new_terminals': (
                ('C-reviewed', '`server start` from the installed exe succeeds', 'CLI server start process result'),
                ('C-reviewed', '`server restart` and `update --from` both succeed', 'CLI restart and update process results'),
                ('B', 'server.status reports a different core pid after each restart path', 'public server.status result decoding of StatusResult.pid across restart and update'),
                ('C-reviewed', 'the new terminal\'s program exits 0', 'CLI run exit status'),
                ('C-reviewed', 'the new terminal\'s program sees the original saved environment', 'Core\'s saved-environment handoff; updater-only variables are filtered'),
                ('C-reviewed', 'the raw terminal.run env override reaches the new terminal\'s program as `ENV:1|override|`', 'Core environment handoff to the program; the test\'s other environment facts are C-reviewed'),
                ('C-reviewed', '`server start` after a stop succeeds', 'CLI server start process result'),
                ('C-reviewed', 'a fresh start gives the new terminal the caller\'s NO_COLOR', 'Core\'s caller-environment handoff on a fresh start (platform/windows_env.rs precedent)'),
                ('C-reviewed', '`server restart` succeeds', 'CLI restart process result'),
                ('C-reviewed', 'an intentional NO_COLOR survives a restart', 'Core\'s saved-environment filtering policy'),
            ),
            'programs_get_the_cores_answers_to_their_questions': (
                ('C-reviewed', 'the ConPTY fixture conpty.dll exists next to the test binary', 'test fixture presence for Core\'s ConPTY backend (scripts/fetch-conpty.ps1)'),
                ('C-reviewed', 'the program\'s output shows the answer it read, `GOT:ESC]7501;?:states=`', 'Core answers a program\'s OSC 7501 query through ConPTY; the bytes are program output, not an RPC field the SDK decodes'),
            ),
            'registry_changes_after_start_are_seen_by_each_new_terminal': (
                ('C-reviewed', 'the PowerShell fixture writes and deletes the registry value successfully', 'test fixture registry write reached through the assert inside the local `set` helper; not an SDK operation'),
                ('C-reviewed', 'the new terminal\'s program exits 0', 'CLI run exit status'),
                ('C-reviewed', 'the new terminal sees the value with SystemRoot expanded', 'Core\'s Windows registry refresh and REG_EXPAND_SZ expansion (platform/windows_env.rs precedent)'),
                ('C-reviewed', 'the value carries no literal %SystemRoot%', 'the same Core registry-expansion policy'),
            ),
            'restart_and_a_core_crash_keep_terminals_and_stop_leaves_nothing': (
                ('B', 'terminal.get reports state live after a planned restart', 'public terminal.get result decoding of Terminal.state across a restart'),
                ('B', 'server.status reports the same holder pid after the core was killed', 'public server.status result decoding of StatusResult.holder across a core crash'),
                ('B', 'terminal.get still reports state live after the core crash', 'public terminal.get result decoding of Terminal.state across a crash'),
                ('C-reviewed', 'no program, holder or core process survives `server stop`', 'Core process lifetime on Windows; the SDK owns no process cleanup'),
            ),
            'resume_helper_checks_the_account_profile_and_keeps_the_pane_environment': (
                ('C-reviewed', 'the `hc __resume` helper exits successfully for a pane launch record', 'Core\'s private `__resume` CLI helper exit status; no OpenRPC method, frame, event or byte stream is involved (platform/windows_resume.rs precedent)'),
                ('C-reviewed', 'the resumed cmd.exe prints the launch record\'s USERPROFILE override, not the account default', 'Core resume-helper environment construction for the pane program; the SDK publishes no resume contract to cover'),
            ),
            'send_types_a_line_into_a_program_waiting_for_one': (
                ('B', 'terminal.wait reports reason `exit` for the terminal', 'public terminal.wait result decoding of WaitResult.reason'),
                ('B', 'terminal.read text contains the answer got-bob', 'public terminal.read result decoding of ReadResult.text after terminal.send'),
            ),
            'sessions_select_distinct_pipes_even_with_the_same_state_home': (
                ('C-reviewed', '`hc server start` exits successfully for a session name', 'CLI server start process result, not a value the SDK decodes'),
                ('C-reviewed', 'two session names under one state home start cores with different pids', 'Windows Named Pipe naming per HC_SESSION; the pid is only the observable and the SDK chooses no pipe name'),
                ('C-reviewed', 'starting the same session again reports the first core\'s pid', 'same-session endpoint resolution and start idempotence in Core; StatusResult.pid is only the observable'),
            ),
            'ssh_auth_failure_points_to_keys_instead_of_repeating_login': (
                ('C-reviewed', '`hc machine add` reports error kind `needs_login` for a publickey failure', 'the pinned schema declares no needs_login error for machine.add; this kind is Core\'s CLI ssh-auth classification, not a typed SDK error'),
                ('C-reviewed', 'the error hint mentions keys or an agent and not `hc machine add`', 'Core CLI hint wording, a presentation rule outside the RPC contract'),
            ),
            'ssh_reaches_the_host_without_a_control_socket': (
                ('C-reviewed', '`hc machine add ssh://host:port` reaches the host over ssh', 'Core\'s ssh invocation for machine add; the listener, the target URL and the fake ssh environment are Core transport fixtures'),
            ),
            'ssh_transport_has_no_console_and_keeps_its_pipes': (
                ('C-reviewed', 'the ssh-transported program\'s hello error kind `probe` reaches machine.add', 'the probe\'s own error passed through machine.add; the pinned schema declares no such kind for machine.add'),
                ('C-reviewed', 'the ssh-transported program runs with no console window', 'Windows console attachment for Core\'s ssh child process (CreateProcess console and pipe setup)'),
            ),
            'status_does_not_start_a_core': (
                ('C-reviewed', '`hc server status` fails when no core runs', 'CLI server status process result'),
                ('C-reviewed', 'the failure names `hc server start`', 'CLI hint copy'),
                ('C-reviewed', 'no runtime state directory is created', 'Core filesystem side effect of a status query'),
            ),
            'the_exe_needs_no_visual_cpp_runtime_installed': (
                ('C-reviewed', 'herdr-core.exe contains none of the vcruntime140, msvcp140 or api-ms-win-crt- strings', 'release packaging and MSVC runtime linkage (docs/spec/release.md); not an SDK API'),
            ),
            'the_folder_a_shell_moves_to_is_seen_and_a_lost_kept_shell_returns_there': (
                ('B', 'terminal.get reports the kept shell\'s cwd as the folder it moved to after holder-loss replacement', 'public terminal.get result decoding of Terminal.cwd'),
                ('B', 'terminal.get foreground.cwd reports the folder the cmd.exe shell changed to', 'public terminal.get result decoding of Terminal.foreground.cwd'),
                ('B', 'terminal.get foreground.cwd reports the folder the kept shell changed to', 'public terminal.get result decoding of Terminal.foreground.cwd'),
                ('B', 'the kept shell is live with a new pid after the holder is killed', 'public terminal.get result decoding of Terminal.state and Terminal.pid after holder loss'),
            ),
            'update_swaps_the_whole_release_while_its_terminals_run': (
                ('C-reviewed', '`hc update --from` exits successfully', 'Core CLI updater process result, not an RPC result'),
                ('C-reviewed', 'files that are not hc\'s survive the update', 'Core updater file-ownership scope (installer behaviour)'),
                ('C-reviewed', 'a previous update\'s .old-<build> leftover is removed', 'Core updater leftover-cleanup policy'),
                ('C-reviewed', 'herdr-core.exe is replaced with the new build', 'Core updater exe-swap mechanics'),
                ('C-reviewed', 'the hard-linked hc.exe follows the swapped exe', 'Core updater hard-link handling'),
                ('B', 'terminal.get reports state live for a terminal that ran through the update', 'public terminal.get result decoding of Terminal.state across an update (tests/upgrade.rs precedent)'),
            ),
            'via_runs_without_a_console_and_passes_the_remote_line_whole': (
                ('C-reviewed', '`hc machine add --via` surfaces the via probe\'s hello error kind `probe`', 'the kind is the remote probe\'s own error passed through machine.add; the pinned schema declares only invalid_params, name_taken, already_added, unreachable, hc_missing and incompatible for machine.add'),
                ('C-reviewed', 'the via command runs with no console window (GetConsoleWindow is 0)', 'Windows CreateProcess console and pipe setup inside Core\'s via launcher (platform/windows_exec.rs precedent)'),
                ('C-reviewed', 'the remote line reaches the probe as one argument, from `sh -c \'p=$(command -v herdr-core)` to `exec "$p" connect\'`', 'Core\'s Windows via command-line construction; the SDK owns local and SSH startup of hc connect, not this argv string'),
            ),
            'what_a_shell_runs_is_in_front_until_it_ends': (
                ('B', 'terminal.interrupt reports outcome `stopped`', 'public terminal.interrupt result decoding of InterruptResult.outcome'),
                ('B', 'terminal.get foreground.name reports cmd.exe as the shell starts', 'public terminal.get result decoding of Terminal.foreground.name'),
                ('B', 'terminal.get foreground.name reports ping.exe while the shell runs it', 'public terminal.get result decoding of Terminal.foreground.name'),
                ('B', 'terminal.get foreground.name is cmd.exe again after the interrupt', 'public terminal.get result decoding of Terminal.foreground.name'),
            ),
        }
        names = tuple(decisions)
        source_text = "\n".join(f"#[test] fn {name}() {{}}" for name in names) + "\n"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core.joinpath(*'crates/herdr-core/tests/windows.rs'.split("/"))
            source.parent.mkdir(parents=True)
            source.write_text(source_text, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace('42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8', source_sha256),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["function"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, assertions in decisions.items():
                row = rows[name]
                self.assertEqual(row["file_sha256"], source_sha256, name)
                self.assertEqual(row["class"], "B" if any(item[0] == "B" for item in assertions) else "C-reviewed", name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", row["exclusion_or_action_reason"], name)
                self.assertIn("bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8", row["exclusion_or_action_reason"], name)
                for classification, evidence, boundary in assertions:
                    self.assertIn(f"[{classification}] {evidence}: {boundary}", row["exclusion_or_action_reason"], name)

            source.write_text(source_text + "#[test] fn changed_source() {}\n", encoding="utf-8")
            rows = generate()
            for name in names:
                self.assertEqual(rows[name]["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name]["exclusion_or_action_reason"], name)

    def test_issue3_keyword_b_keep_rows_are_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        decisions = {
            'pending_programs_refuse_input_and_attach_and_can_be_killed': (
                ('B', 'terminal.send, terminal.keys, terminal.interrupt, and terminal.attach fail with error kind `unavailable` while the replacement shell is still pending (assert_pending_input, called at line 230, asserts line 222)', 'public error-kind decoding for four RPC methods while a kept replacement is claimed'),
                ('C-reviewed', 'the same errors carry the message text `lost, waiting for its new shell` (assert_pending_input, called at line 230, asserts line 223)', 'Core diagnostic message text, not an SDK string promise'),
                ('B', 'terminal.kill reports state `finished`', 'public terminal.kill result state decoding'),
                ('B', 'terminal.kill reports reason `killed`', 'public terminal.kill result reason decoding'),
                ('B', 'terminal.get keeps reason `killed` after the queued replacement is resumed, so it does not revive the record', 'public terminal.get reason decoding after a kill'),
            ),
        }
        names = tuple(decisions)
        source_text = "\n".join(f"#[test] fn {name}() {{}}" for name in names) + "\n"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core.joinpath(*'crates/herdr-core/tests/keep.rs'.split("/"))
            source.parent.mkdir(parents=True)
            source.write_text(source_text, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace('471fe3ba825f337c66e604ad6ddf6119e22e141fc35a1dbe442b538129a3ed1b', source_sha256),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["function"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, assertions in decisions.items():
                row = rows[name]
                self.assertEqual(row["file_sha256"], source_sha256, name)
                self.assertEqual(row["class"], "B" if any(item[0] == "B" for item in assertions) else "C-reviewed", name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", row["exclusion_or_action_reason"], name)
                self.assertIn("bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8", row["exclusion_or_action_reason"], name)
                for classification, evidence, boundary in assertions:
                    self.assertIn(f"[{classification}] {evidence}: {boundary}", row["exclusion_or_action_reason"], name)

            source.write_text(source_text + "#[test] fn changed_source() {}\n", encoding="utf-8")
            rows = generate()
            for name in names:
                self.assertEqual(rows[name]["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name]["exclusion_or_action_reason"], name)

    def test_issue3_keyword_b_machines_rows_are_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        decisions = {
            'an_ssh_connection_failure_does_not_try_the_windows_line': (
                ('B', 'machine.add fails with public error kind `unreachable` when the SSH dial fails, for both the HC_SSH wrapper and `--via`', 'public machine.add error-kind decoding of the declared `unreachable` kind'),
                ('C-reviewed', 'the error message ends with the SSH `Connection timed out` text', 'Core diagnostic message text relayed from the SSH client, not an SDK string promise'),
                ('C-reviewed', 'the fake SSH wrapper is dialed exactly once, so Core does not retry the Windows line', 'Core SSH dial and retry policy plus test fixture file state'),
            ),
            'localized_windows_shells_connect_to_an_installed_core': (
                ('B', 'machine.add returns the remote Core public server.status core.id as the machine id for each of three localized `sh not found` messages', 'public machine.add result id and remote server.status core.id decoding'),
            ),
        }
        names = tuple(decisions)
        source_text = "\n".join(f"#[test] fn {name}() {{}}" for name in names) + "\n"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core.joinpath(*'crates/herdr-core/tests/machines.rs'.split("/"))
            source.parent.mkdir(parents=True)
            source.write_text(source_text, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace('6adb3c77d795da8c49b0447297ce84e96bddb6a4be70829a5bb1c37c08e54ca3', source_sha256),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["function"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, assertions in decisions.items():
                row = rows[name]
                self.assertEqual(row["file_sha256"], source_sha256, name)
                self.assertEqual(row["class"], "B" if any(item[0] == "B" for item in assertions) else "C-reviewed", name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", row["exclusion_or_action_reason"], name)
                self.assertIn("bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8", row["exclusion_or_action_reason"], name)
                for classification, evidence, boundary in assertions:
                    self.assertIn(f"[{classification}] {evidence}: {boundary}", row["exclusion_or_action_reason"], name)

            source.write_text(source_text + "#[test] fn changed_source() {}\n", encoding="utf-8")
            rows = generate()
            for name in names:
                self.assertEqual(rows[name]["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name]["exclusion_or_action_reason"], name)

    def test_issue3_keyword_b_windows_rows_are_source_bound_and_fail_closed(self):
        import csv
        import hashlib

        decisions = {
            'an_update_that_cannot_finish_puts_everything_back': (
                ('C-reviewed', 'the CLI update exits unsuccessfully when a file is held open', 'Core CLI `hc update` process exit status'),
                ('C-reviewed', 'herdr-core.exe is rolled back to the old build', 'Core installer file rollback'),
                ('C-reviewed', 'hc.exe is rolled back to the old build', 'Core installer file rollback'),
                ('C-reviewed', 'the conpty bundle file is restored', 'Core installer bundle layout'),
                ('C-reviewed', 'hc --version still runs after the rollback', 'Core CLI executable integrity'),
            ),
            'attach_types_into_the_program_and_detaches_on_its_key': (
                ('B', 'terminal.read of the inner terminal shows the line typed through the outer attach (wait_until condition at line 989)', 'public terminal.read text after terminal.keys into an attach terminal'),
                ('B', 'terminal.get reports the outer attach terminal state finished after ctrl+\\ (wait_until condition at line 991)', 'public terminal.get state decoding after the detach key'),
                ('B', 'terminal.read of the outer terminal contains the Core `detached` notice', 'public terminal.read text after detach; the word itself is Core-generated, not an SDK string promise'),
                ('C-reviewed', 'no terminal query reply (`[6;` or `^[`) reached the inner program', 'Core attach reply filtering and escape rendering, not an SDK guarantee'),
                ('B', 'terminal.get reports the inner terminal state live after the outer attach detaches', 'public terminal.get state decoding; detach does not end the program'),
            ),
            'attach_types_non_ascii_text_unchanged': (
                ('B', 'terminal.wait on the inner terminal reports exit_code 0 after the non-ASCII line was typed through the outer attach', 'public terminal.wait result exit_code after terminal.send of non-ASCII text'),
                ('B', 'the inner program read the sent character unchanged, observed as code page 437 byte 233', 'public terminal.send text fidelity through attach'),
                ('C-reviewed', 'the exact value is 233 because the Windows console maps é in code page 437', 'Windows console code page conversion inside Core, not an SDK encoding promise'),
            ),
            'connect_answers_a_caller_that_is_done_sending': (
                ('B', 'each request gets one reply with id 1 after the input ends', 'line-framed JSON-RPC request/reply discipline on the public session transport; the two stdin forms (pipe and file) are CLI plumbing'),
                ('B', 'the reply carries the public doc.get result version', 'public doc.get result field decoding'),
                ('B', 'no reply is written when the input ends before any request is read', 'public session behavior: no output without a request'),
                ('B', 'a notification, a blank line, and a malformed line produce ids [1, null, 2]: the notification and blank line get no reply, the malformed line gets the null-id JSON-RPC error, and the final request without a trailing newline still gets id 2', 'public JSON-RPC envelope: notification and blank-line suppression, parse error with null id, final line answered'),
                ('B', 'a subscription or a framed hello still gets its own id-3 reply', 'public JSON-RPC reply for events.subscribe and hello before the stream ends'),
                ('C-reviewed', 'the hc connect CLI process exits successfully in every case', 'Core CLI process exit status'),
            ),
            'run_waits_and_returns_the_output_and_exit_code': (
                ('B', 'the CLI run prints the program output containing `hello`', 'public terminal.run RunResult.output text, relayed on CLI stdout'),
                ('C-reviewed', 'the CLI run exits with the program\'s code 3', 'Core CLI process exit status, not the typed WaitResult.exit_code'),
            ),
        }
        names = tuple(decisions)
        source_text = "\n".join(f"#[test] fn {name}() {{}}" for name in names) + "\n"
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            core = root / "core"
            app = root / "app"
            source = core.joinpath(*'crates/herdr-core/tests/windows.rs'.split("/"))
            source.parent.mkdir(parents=True)
            source.write_text(source_text, encoding="utf-8")
            source_sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
            generator = root / "generate.py"
            generator.write_text(
                GENERATOR.read_text(encoding="utf-8").replace('42c458cefd3280c588a5626f3eaeb4bbd083eb298010774c2a66ee11ea83a4d8', source_sha256),
                encoding="utf-8",
            )
            (app / "src").mkdir(parents=True)
            (app / "src" / "hc.rs").write_text("", encoding="utf-8")
            output = root / "inventory.tsv"

            def generate():
                result = subprocess.run(
                    [sys.executable, str(generator), "--core", str(core), "--app", str(app), "--output", str(output)],
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                with output.open(encoding="utf-8", newline="") as manifest:
                    return {row["function"]: row for row in csv.DictReader(manifest, delimiter="\t")}

            rows = generate()
            for name, assertions in decisions.items():
                row = rows[name]
                self.assertEqual(row["file_sha256"], source_sha256, name)
                self.assertEqual(row["class"], "B" if any(item[0] == "B" for item in assertions) else "C-reviewed", name)
                self.assertIn("Pinned d21484342a1431b018f41e753b328ad049983649", row["exclusion_or_action_reason"], name)
                self.assertIn("bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8", row["exclusion_or_action_reason"], name)
                for classification, evidence, boundary in assertions:
                    self.assertIn(f"[{classification}] {evidence}: {boundary}", row["exclusion_or_action_reason"], name)

            source.write_text(source_text + "#[test] fn changed_source() {}\n", encoding="utf-8")
            rows = generate()
            for name in names:
                self.assertEqual(rows[name]["class"], "C-unreviewed", name)
                self.assertIn("source SHA-256 changed", rows[name]["exclusion_or_action_reason"], name)

if __name__ == "__main__":
    unittest.main()
