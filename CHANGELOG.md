# Changelog

## 0.4.0

Published on [Maven Central](https://repo.maven.apache.org/maven2/jp/ydog/herdr-kt/herdr-kt/0.4.0/). See the [compatibility results](docs/compatibility.md#040) for tested environments and limits.

- Added [`probeSshHostKey`](README.md#show-a-servers-host-key-before-trusting-it) on Android and JVM. It returns the untrusted server key before user authentication so an application can request approval before pinning it. See [#224](https://github.com/yDog-1/herdr-kt/issues/224).

- Added [`HerdrAppLayout.watch`](docs/herdr-app-layout.md#watch-the-local-inventory-and-layout) to follow local terminal inventory and the shared layout without periodic polling. See [#222](https://github.com/yDog-1/herdr-kt/issues/222).

## 0.3.0

- Added a read-only [Herdr App layout reader](docs/herdr-app-layout.md) for JVM and Android. It lists terminals by space and tab without changing the Core API. See [#218](https://github.com/yDog-1/herdr-kt/issues/218).

## 0.2.0

Published on [Maven Central](https://repo.maven.apache.org/maven2/jp/ydog/herdr-kt/herdr-kt/0.2.0/). See the [compatibility results](docs/compatibility.md#020) for tested environments and limits.

- Added an SSH byte-stream transport for existing remote Unix domain sockets on JVM and Android. It uses OpenSSH StreamLocal forwarding without running a remote command. See [#212](https://github.com/yDog-1/herdr-kt/issues/212).

## 0.1.1

- Resolved SSH exec opens now clear loaded private-key identities when authentication ends or setup fails, without delaying credential lease release. See [#208](https://github.com/yDog-1/herdr-kt/issues/208) and the [release notes](https://github.com/yDog-1/herdr-kt/releases/tag/v0.1.1).

## 0.1.0

- Added 11 opt-in typed management RPCs in `jp.ydog.herdr.kt.rpc.preview`. They use a candidate Core schema and are not supported by Core v0.1.23. The official pin is unchanged. The `stream.check` and `stream.open` RPCs are not included. See the [release notes](https://github.com/yDog-1/herdr-kt/releases/tag/v0.1.0).

## 0.1.0-alpha.2

Published on [Maven Central](https://repo.maven.apache.org/maven2/jp/ydog/herdr-kt/herdr-kt/0.1.0-alpha.2/) on 2026-12-17. This is an unofficial early-access preview. The API can change, and full conformance has not been established.

- Added a bounded, caller-resolved SSH open API in `jp.ydog.herdr.kt.transport.ssh.resolved`. It keeps the configured host and port as the host-key identity, uses one deadline through transport delivery, and supports scoped credentials. The existing `SshExecTransport.open(config)` remains available. See [#191](https://github.com/yDog-1/herdr-kt/issues/191).

See the [installation instructions](README.md#install-from-maven-central) and [compatibility results](docs/compatibility.md#published-preview) for the tested environments and limits.

## 0.1.0-alpha.1

First public early-access preview on [Maven Central](https://central.sonatype.com/artifact/jp.ydog.herdr-kt/herdr-kt/0.1.0-alpha.1). The API can change, and full conformance has not been established.

- Includes typed RPC bindings for the pinned Core `0.1.23` schema, plain and framed sessions, events, and stream operations.
- Includes a JVM local process transport and an SSH transport for JVM and Android. The Android AAR requires `compileSdk` 36 or later and declares `minSdk` 26.
- A fresh Gradle consumer resolved the JVM JAR and Android AAR through the root coordinate. The JVM codec sample ran, and the Android consumer compiled against SDK 36.
- Separate runtime checks against Core `0.1.23` used the same artifact bytes. The JVM sample ran over a local process on Linux x86-64. The API 36 x86-64 Android emulator used strict SSH for a framed handshake and typed `server.status`.

See the [installation instructions](README.md#install-from-maven-central) and the [compatibility table](docs/compatibility.md) for the preview's limits.
