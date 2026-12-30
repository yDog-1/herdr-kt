# `0.4.0` early-access publication

The annotated `v0.4.0` tag peels to SDK commit [`16bb36a83a1ab57fbc242a248b9f46b5d455d2c6`](https://github.com/yDog-1/herdr-kt/commit/16bb36a83a1ab57fbc242a248b9f46b5d455d2c6). The release uses Core `v0.1.23` at `d21484342a1431b018f41e753b328ad049983649`. Its Linux x86-64 archive SHA-256 is `c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d`, as recorded in [`upstream.lock` at the release tag](https://github.com/yDog-1/herdr-kt/blob/v0.4.0/upstream.lock).

## Hosted evidence at the release commit

| Run | What passed |
| --- | --- |
| [Main CI 51789065115](https://github.com/yDog-1/herdr-kt/actions/runs/51789065115) | Build, JVM Core, SSH E2E, and Android SSH from source. |
| [Unsigned rehearsal 51789257500](https://github.com/yDog-1/herdr-kt/actions/runs/51789257500) | Protected `main` gate, CI, and packaged JVM and Android consumers. The [rehearsal record](07-android-ssh-ci.md#unsigned-v040-rehearsal-and-release-cross-check) verifies its retained unsigned artifact separately. |
| [Tag dispatcher 51791062701](https://github.com/yDog-1/herdr-kt/actions/runs/51791062701/job/160112295906) | Validated the annotated tag against the then-current `main` tip and dispatched the release run below. |
| [Publish SDK release 51791078703, attempt 1](https://github.com/yDog-1/herdr-kt/actions/runs/51791078703) | Protected `main` gate, CI, a separate [packaged candidate](https://github.com/yDog-1/herdr-kt/actions/runs/51791078703/job/160114075712), signing, Central validation and promotion, [public byte verification](https://github.com/yDog-1/herdr-kt/actions/runs/51791078703/job/160328189027), and [GitHub Release creation](https://github.com/yDog-1/herdr-kt/actions/runs/51791078703/job/160328314351). The [normal GitHub Release](https://github.com/yDog-1/herdr-kt/releases/tag/v0.4.0) links to Maven Central and has no Maven assets attached. |

## Independent public checks

Compared all 16 payloads and 16 detached signatures from the Maven Central [root](https://repo.maven.apache.org/maven2/jp/ydog/herdr-kt/herdr-kt/0.4.0/), [JVM](https://repo.maven.apache.org/maven2/jp/ydog/herdr-kt/herdr-kt-jvm/0.4.0/), and [Android](https://repo.maven.apache.org/maven2/jp/ydog/herdr-kt/herdr-kt-android/0.4.0/) publications byte for byte against `central.zip` from the [signed release artifact](https://github.com/yDog-1/herdr-kt/actions/runs/51791078703/artifacts/17875829385). The ZIP SHA-256 was `1296f4c58d25446d5d87e45e3c98cc8f50ba4d9895a2df7f773316e17ace09c9`, matching the hosted `verify-public` job. This was a read-only check, independent of the earlier workflow.

The consumer checks used temporary standalone builds and fresh Gradle user homes, with the SDK group restricted to Maven Central and no `mavenLocal()`, project or composite-build fallback. Tooling: Linux x86-64, JDK 17, Gradle 9.6.1, Kotlin 2.4.21, AGP 9.2.0, and Android SDK 36.

- **Root with Gradle metadata:** The release-tag consumer resolved `herdr-kt:0.4.0` to the JVM JAR and Android AAR. `runSample`, `verifyAndroidArtifact`, `compileAndroidMain`, and `usageSampleDistribution` passed. The public JVM JAR then ran `UsageSampleKt` against the checksum-verified Core in the disposable lifecycle fixture. It exchanged synthetic terminal input and output, received the expected `-32000` RPC rejection, disconnected, and the fixture verified Core shutdown.
- **Explicit JVM with POM only:** A Kotlin/JVM application resolved `herdr-kt-jvm:0.4.0`, compiled the codec and usage examples, and ran the codec sample (`{"jsonrpc":"2.0"}`).
- **Explicit Android with POM only:** An Android library resolved `herdr-kt-android:0.4.0` and `assembleDebug` compiled the codec example. The AAR metadata requires `compileSdk` 36 and its manifest declares `minSdk` 26. AGP 9.2.0's default built-in Kotlin compiler alone could not read the SDK's Kotlin 2.4 metadata; the successful build supplied KGP 2.4.21.

### Reproduce the consumer checks

Extract the trusted `v0.4.0` paths `scripts/release/consumer`, `scripts/build-03`, `upstream.lock`, `gradlew`, and `gradle/wrapper` into a temporary directory. From there, with JDK 17 and Android SDK 36 configured, run:

```sh
export GRADLE_USER_HOME=$(mktemp -d)
./gradlew -p scripts/release/consumer \
  -PreleaseRepository=https://repo.maven.apache.org/maven2 -PreleaseVersion=0.4.0 \
  -Pandroid=true runSample verifyAndroidArtifact compileAndroidMain usageSampleDistribution
sample="$PWD/scripts/release/consumer/build/usage-sample"
TMPDIR=/tmp python3 scripts/build-03/lifecycle.py --workload-command \
  "$JAVA_HOME/bin/java" -cp "$sample/classes:$sample/lib/*" example.usage.UsageSampleKt
```

The lifecycle check needs Linux x86-64 with user and PID namespaces enabled. It downloads the pinned archive, uses a private home and Core session, and does not touch an existing daemon.

For the explicit-coordinate checks, create separate Gradle projects and copy `Sample.kt` from the release consumer's `src/commonMain/kotlin` into each project's `src/main/kotlin`. In each project, copy the consumer's `settings.gradle.kts`, replacing the exclusive SDK repository declaration with:

```kotlin
forRepository {
    maven {
        url = uri("https://repo.maven.apache.org/maven2")
        metadataSources { mavenPom(); ignoreGradleMetadataRedirection() }
    }
}
```

- **JVM:** Apply `kotlin("jvm") version "2.4.21"` and `application`, use `kotlin { jvmToolchain(17) }`, and set `application { mainClass = "MainKt" }`. Copy `Main.kt` and `UsageSample.kt` from `src/jvmMain/kotlin` into `src/main/kotlin`. Declare `implementation("jp.ydog.herdr-kt:herdr-kt-jvm:0.4.0")` and `implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")` (used directly by the usage sample). Run `run`.
- **Android:** Apply `id("com.android.library") version "9.2.0"` and declare `kotlin("jvm") version "2.4.21" apply false` in the same `plugins` block to supply the newer compiler to AGP. Set a namespace, `compileSdk = 36`, and `defaultConfig { minSdk = 26 }`. Declare `implementation("jp.ydog.herdr-kt:herdr-kt-android:0.4.0")` and run `assembleDebug`.

## Remaining checks

The independent Android build did not run on a device or emulator. The hosted packaged runtime evidence is limited to strict SSH on an API 36 x86-64 emulator against pinned Core. No Kelpi device validation or other Android runtime matrix was run here. The successful hosted path does not exercise every release-pipeline failure path. [Full conformance](06-conformance.md), the [stable evidence backlog (#32)](https://github.com/yDog-1/herdr-kt/issues/32), and [1.0 acceptance](../spec/release.md#final-acceptance) remain separate and open.
