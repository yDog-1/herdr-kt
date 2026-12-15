# Changelog

## Unreleased

- Added Kotlin SDK bindings for the pinned Core 0.1.23 OpenRPC contract, plus plain and framed sessions, events, and stream operations.
- Added a JVM local process transport and an SSH transport for JVM and Android. Android builds use compileSdk 36 and minSdk 26.
- Verified a framed SSH `server.status` call on an API 36 x86-64 Android emulator against the pinned Core.
- Added local preview bundles with an unsigned integrity manifest and separate consumer verification. No artifact has been published.
- Independently consumed a local `0.1.0-alpha.1` candidate on Linux x86-64: the JVM sample exercised pinned Core, and the Android API 36 x86-64 emulator exercised the packaged AAR's codec, changed-host-key rejection, and SSH `server.status`. This is not full release conformance.

The SDK is unpublished. Full conformance and release checks remain open. See the [compatibility table](docs/compatibility.md) and [release checklist](docs/progress/07-release.md).
