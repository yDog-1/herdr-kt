# Changelog

## Unreleased

- Added Kotlin SDK bindings for the pinned Core 0.1.23 OpenRPC contract, plus plain and framed sessions, events, and stream operations.
- Added a JVM local process transport and an SSH transport for JVM and Android. Android builds use compileSdk 36 and minSdk 26.
- Verified a framed SSH `server.status` call on an API 36 x86-64 Android emulator against the pinned Core.
- Verified a JVM consumer from a temporary Maven repository. An Android consumer resolved the AAR and ran a codec assertion on an API 36 x86-64 emulator.

The SDK is unpublished. Full conformance and release checks remain open. See the [compatibility table](docs/compatibility.md) and [release checklist](docs/progress/07-release.md).
