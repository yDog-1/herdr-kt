# Published SDK usage sample

`src/jvmMain/kotlin/UsageSample.kt` uses the published JVM artifact, not project dependencies. It opens a framed session, reads a typed hello, subscribes to events, starts and attaches to a scripted terminal, sends input, checks output, handles a rejected RPC, and disconnects. The fixture owns the Core daemon and the terminal. The sample does not use your terminal or your Core session.

Run these commands from the repository root on Linux x86-64 with JDK 17, Python 3, user and PID namespaces, and network access for the pinned Core download. The lifecycle fixture checks the archive checksum in `upstream.lock`, uses a private home and session, bounds the workload, and verifies daemon shutdown. See `scripts/build-03/lifecycle.py` for its isolation requirements.

```sh
repo=$(mktemp -d)
project_cache=$(mktemp -d)
trap 'rm -rf "$repo" "$project_cache"' EXIT
./gradlew -PreleaseRepository="$repo" publishAllPublicationsToReleaseTestRepository
./gradlew -p scripts/release/consumer --project-cache-dir "$project_cache" -PreleaseRepository="$repo" usageSampleDistribution
python3 scripts/build-03/lifecycle.py --workload-command \
  "$JAVA_HOME/bin/java" -cp "$(pwd)/scripts/release/consumer/build/usage-sample/classes:$(pwd)/scripts/release/consumer/build/usage-sample/lib/*" \
  example.usage.UsageSampleKt
```

Set `JAVA_HOME` to your JDK 17 installation. The SDK group resolves exclusively from the specified local Maven repository. Gradle resolves other dependencies from its configured repositories or cache. The sample runs only when invoked explicitly; the lightweight Maven smoke does not start Core. Successful output includes `Terminal input and output received`, `RPC rejected as expected`, and `Disconnected`.

`RpcException` means Core returned an error. A connection failure or `RpcOutcomeUnknownException` is different: the request may have run without a reply, so do not retry it blindly. On disconnect, create a new session and event subscription and apply its new snapshot. This sample does not implement a reconnect loop or terminal rendering.
