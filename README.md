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
check for Kotlin and Gradle changes. It also checks repository files and runs
nixfmt and Statix on Nix changes. Run `pre-commit install` once to enable the
Git hook. Commit from the Nix shell so the hook can find the same tools.

To format Kotlin and Nix, run:

```sh
./gradlew ktlintFormat
nix fmt -- flake.nix
```

Run `nix flake check` to check the flake and its Nix style without running Gradle.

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
library target, Herdr-core binary, and integration tests are tracked in the
[roadmap](docs/progress/README.md).
