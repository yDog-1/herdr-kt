# herdr-kt

herdr-kt is an unofficial Kotlin SDK project for Herdr-core on JVM and Android.
See the [project roadmap](docs/progress/README.md) for implementation status.

## Set up the development environment

On x86-64 Linux, ARM64 Linux, or Apple silicon macOS, enable Nix flakes and run:

```sh
nix develop
```

The shell provides JDK 17, Git, OpenSSH, pre-commit, nixfmt, and Statix. Nix
pins these tools in [flake.lock](flake.lock). Use the Gradle Wrapper instead
of installing Gradle or Kotlin globally. Gradle verifies its distribution
checksum and resolves the Kotlin compiler, runtime, and quality plugins from
the pinned versions in [gradle/libs.versions.toml](gradle/libs.versions.toml).

Without Nix, install a JDK 17 and point `JAVA_HOME` to it. Run the same
Gradle commands. On Windows, use `gradlew.bat` instead of `./gradlew`.

## Run the development checks

From the repository root, run these commands inside the Nix shell:

```sh
./gradlew check
pre-commit run --all-files
```

Gradle runs the JVM tests, ktlint, and Detekt. Pre-commit runs the Gradle
check and verifies Actions lockfile coverage on every commit, including commits
without Kotlin changes. It also checks repository files and runs nixfmt and
Statix on Nix changes. Install the GitHub CLI and its `actions-lock` extension
as described below, then run `pre-commit install` once to enable the Git hook.
Commit from the Nix shell so the hook can find the other tools. The offline
lockfile check does not verify action provenance; CI verifies it online.

To format Kotlin and Nix, run:

```sh
./gradlew ktlintFormat
nix fmt -- flake.nix
```

Run `nix flake check` to check the flake and its Nix style without running Gradle.

## Update GitHub Actions dependencies

GitHub Actions dependencies are pinned in `.github/workflows/actions.lock`.
After changing workflow action references, install the authenticated
[GitHub CLI extension](https://github.com/github/gh-actions-lock) and run:

```sh
gh extension install github/gh-actions-lock --pin v0.5.1
gh actions-lock
gh actions-lock --verify
```

Review both the workflow and lockfile changes. CI verifies the lockfile online.
Reusable workflows and container images are not covered by this lockfile; pin
those separately. See the extension's documentation for its other limitations.

## Use the Android tools

On x86-64 Linux, review the [Android SDK terms](https://developer.android.com/studio/terms).
Enter the Android shell only if you accept them:

```sh
nix develop .#android
adb version
emulator -version
```

The shell adds Android API 36, Build Tools 36.0.0, `adb`, the emulator, and an
API 36 x86-64 system image. The first download is large. The shell sets
`ANDROID_HOME` and uses the SDK's `aapt2` for Gradle. The SDK is read-only;
change [flake.nix](flake.nix) to add SDK components. To run the emulator,
make sure your account can access `/dev/kvm`.

Use Android Studio's SDK Manager on other hosts or when working without Nix.
The Gradle project currently configures the JVM target only. The Android
library target and Android device tests are tracked in the
[roadmap](docs/progress/README.md).

## Run isolated Core checks

On Linux x86-64, run the fake-process checks and the pinned Core check from the
repository root:

```sh
python3 scripts/build-03/test_lifecycle.py
python3 scripts/build-03/lifecycle.py --ready-timeout 15 --command-timeout 60 -- --version
```

The second command downloads Core v0.1.23, checks its archive SHA-256 against
`upstream.lock`, verifies `hello` readiness, runs the bounded workload, then
checks the PID reported by `server.status` in an independent session through a
Linux pidfd after requesting shutdown. It requires Python 3.10 or later, Linux
pidfd support, and a trusted system `curl`. BUILD-03 remains open: the latest
real-Core run returned success from `server stop` but the observed PID did not
exit before the five-second deadline. The runner records that as failure and
preserves diagnostics. See the [BUILD-03 checklist](docs/progress/00-build.md).
