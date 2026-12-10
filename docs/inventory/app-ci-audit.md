# Pinned Herdr App communication tests and CI audit

Sources: Herdr App `4e6c8b3b3a146925aeae9069d4c06d328c2c44a1` (`v0.1.21`). `src/hc.rs` SHA-256 is `fb4ec4c2986c93e47838cfc5d366ee6cb7bbb87d16c33e12c85a358371b09e1d`. CI source is `.github/workflows/ci.yml` at the same commit. Test-by-test decisions and their reasons are recorded in [`official-tests.tsv`](official-tests.tsv). `generate.py` applies these App decisions only when the full `src/hc.rs` SHA-256 matches this value. A changed file moves every App case to `C-unreviewed` until assertion-level review is repeated.

## Communication cases

Reviewed all 13 individually named tests in `src/hc.rs`. Five are class A SDK-port candidates: event snapshot/application, disconnect failure, initial size/display RPC parameters, attach fallback when size-control confirmation is absent, and capability-dependent automatic-input frame selection. `document_and_missed_events_survive_arbitrary_frame_boundaries` is class B because it tests a public line-stream contract. `two_app_viewers_answer_queries_without_idle_size_theft` is class B but ignored upstream; it covers multiple viewers, automatic replies, and size ownership and requires isolated `HC_SESSION=test-*`, `XDG_STATE_HOME`, and a running `hc`. Six are individually classified `C-reviewed` with per-test reasons in the TSV: startup stderr presentation, App-derived agent timestamps, label read tracking, machine parent-name normalization, and the two App/Core compatibility gates. These are App process or model policies rather than the SDK wire/API promise. This is an inventory classification, not proof that any SDK equivalent passes.

## CI observations

At the pinned revision, `.github/workflows/ci.yml` defines a dependency check and a `platform-tests` matrix for Linux x86_64, macOS arm64, and Windows x86_64. The `Tests` step runs `cargo test --locked` for `herdr-app` on all three platforms; Linux additionally includes `herdr-shell` and sets four test threads. On non-macOS, the test command filters out `shot_pixels`; macOS runs `shot_pixels` separately with `HERDR_SHOT_NATIVE_TEST=1`. Linux also runs the vendored `gpui-base` tests, distribution Python tests, Bun script tests, and documentation checks. The stable `test` job requires both `platform-tests` and `dependencies` to succeed.

The App unit tests in `src/hc.rs` are part of the package tests selected by this command. The ignored two-viewer integration test is not proven to run by this workflow. These CI jobs are upstream Rust baseline evidence only; they do not execute the Kotlin SDK and do not establish Kotlin conformance.

## Core CI observations

Core `.github/workflows/ci.yml` at `d21484342a1431b018f41e753b328ad049983649` runs `cargo test --locked --no-fail-fast --target <matrix target> ... -- --test-threads <matrix threads>` for Linux x86_64 musl (4 threads), macOS arm64 (2), and Windows x86_64 MSVC (2). The macOS job filters out the `stitch` integration target and runs library and binaries instead. Each platform job also runs clippy; the workflow includes a separate upgrade job. The test command is broad across workspace targets, so inventorying test functions is not equivalent to proving every conditional or ignored test executes on every platform. The pinned CI source is the evidence for the command and platform exclusions, not a record of successful CI runs.
