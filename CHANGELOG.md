# Changelog

## 0.1.0-alpha.1

First public early-access preview on [Maven Central](https://central.sonatype.com/artifact/jp.ydog.herdr-kt/herdr-kt/0.1.0-alpha.1). The API can change, and full conformance has not been established.

- Includes typed RPC bindings for the pinned Core `0.1.23` schema, plain and framed sessions, events, and stream operations.
- Includes a JVM local process transport and an SSH transport for JVM and Android. The Android AAR requires `compileSdk` 36 or later and declares `minSdk` 26.
- A fresh Gradle consumer resolved the JVM JAR and Android AAR through the root coordinate. The JVM codec sample ran, and the Android consumer compiled against SDK 36.
- Separate runtime checks against Core `0.1.23` used the same artifact bytes. The JVM sample ran over a local process on Linux x86-64. The API 36 x86-64 Android emulator used strict SSH for a framed handshake and typed `server.status`.

See the [installation instructions](README.md#install-from-maven-central) and the [compatibility table](docs/compatibility.md) for the preview's limits.
