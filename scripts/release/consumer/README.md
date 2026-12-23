# Published SDK usage sample

## Local preview bundle

To install the published SDK, use the [Maven Central instructions](../../../README.md#install-from-maven-central). The procedures below use a local test repository and do not upload artifacts.

Build once into a new directory, then consume the retained repository in a separate invocation. Use an unpublished non-SNAPSHOT version, such as `0.0.0-alpha.0`.

```sh
bundle=/tmp/herdr-preview-candidate
nix develop --offline -c bash scripts/release/verify-maven.sh build "$bundle" 0.0.0-alpha.0 --offline
nix develop --offline -c bash scripts/release/verify-maven.sh consume "$bundle" --offline
scripts/release/tests/bundle.sh
```

The destination must not exist. Remove or choose a different destination after a failed build. The bundle contains the Maven repository and `manifest.json` with the version, Android setting, and SHA-256 for each repository file. Consumption rejects missing, changed, and extra files before Gradle runs. The unsigned manifest provides integrity checks only, not authenticity: anyone who can change the bundle can rewrite its manifest. Keep the bundle trusted and do not mutate it during consumption. Gradle uses a temporary consumer and project cache, with the SDK group resolved exclusively from the bundle. Other dependencies still require Gradle's cache or configured repositories. The default `scripts/release/verify-maven.sh` still builds and consumes a temporary SNAPSHOT repository.

For Android artifact resolution and compilation without starting a device, build a separate Android-enabled candidate and consume that same bundle:

```sh
ANDROID_HOME="$HOME/Android/Sdk" ANDROID_RELEASE_SMOKE=true nix develop --offline -c bash scripts/release/verify-maven.sh build /tmp/herdr-android-candidate 0.0.0-alpha.0 --offline
ANDROID_HOME="$HOME/Android/Sdk" ANDROID_RELEASE_DEVICE=false nix develop --offline -c bash scripts/release/verify-maven.sh consume /tmp/herdr-android-candidate --offline
```

Omit `ANDROID_RELEASE_DEVICE=false` to run the packaged AAR on a private Android emulator. The smoke verifies codec behavior, rejects a changed SSH host key, and uses strict SSH to call `server.status` on checksum-verified Core 0.1.23. The SSH fixture downloads the pinned Core binary and requires OpenSSH tools. Compilation alone does not verify Android runtime or SSH behavior.

`src/jvmMain/kotlin/UsageSample.kt` uses the published JVM artifact, not project dependencies. It opens a framed session, reads a typed hello, subscribes to events, starts and attaches to a scripted terminal, sends input, checks output, handles a rejected RPC, and disconnects. The fixture owns the Core daemon and the terminal. The sample does not use your terminal or your Core session.

Run these commands from the repository root on Linux x86-64 with JDK 17, Python 3, user and PID namespaces, and network access for the pinned Core download. The lifecycle fixture checks the archive checksum in `upstream.lock`, uses a private home and session, bounds the workload, and verifies daemon shutdown. See `scripts/build-03/lifecycle.py` for its isolation requirements.

```sh
repo=$(mktemp -d)
project_cache=$(mktemp -d)
trap 'rm -rf "$repo" "$project_cache"' EXIT
./gradlew -PreleaseRepository="$repo" publishAllPublicationsToReleaseTestRepository
./gradlew -p scripts/release/consumer --project-cache-dir "$project_cache" -PreleaseRepository="$repo" usageSampleDistribution
TMPDIR=/tmp python3 scripts/build-03/lifecycle.py --workload-command \
  "$JAVA_HOME/bin/java" -cp "$(pwd)/scripts/release/consumer/build/usage-sample/classes:$(pwd)/scripts/release/consumer/build/usage-sample/lib/*" \
  example.usage.UsageSampleKt
```

Set `JAVA_HOME` to your JDK 17 installation. `TMPDIR=/tmp` keeps the Core fixture's Unix socket path short. The SDK group resolves exclusively from the specified local Maven repository. Gradle resolves other dependencies from its configured repositories or cache. The sample runs only when invoked explicitly; the JVM Maven smoke does not start Core. Successful output includes `Terminal input and output received`, `RPC rejected as expected`, and `Disconnected`.

`RpcException` means Core returned an error. A connection failure or `RpcOutcomeUnknownException` is different: the request may have run without a reply, so do not retry it blindly. On disconnect, create a new session and event subscription and apply its new snapshot. This sample does not implement a reconnect loop or terminal rendering.
