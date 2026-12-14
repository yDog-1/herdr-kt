# API entry points

Build and verify the local API reference from the repository root with JDK 17 and Python 3.9 or later:

```sh
python3 scripts/release/verify_release_docs.py
```

Use `python` if that is your Python 3 executable. Pass `--offline` when the Gradle distribution and dependencies are already cached. The release verification workflow runs the same command.

Open [the generated API reference](../build/dokka/html/index.html). The reference uses one JVM documentation source set for common, shared JVM and Android, and JVM declarations. This keeps both concrete transport links on the `ByteStreamTransport` page navigable without changing the Kotlin API. `LocalProcessTransport` is JVM-only. `SshExecTransport` is available on JVM and Android. No API reference is published externally.

The check requires key API pages and validates local HTML links, assets, and fragments. It also requires the README, compatibility table, changelog, license, notice, and consumer sample guide. It checks local inline links in these guides, including heading fragments for Markdown targets. It does not fetch external links or assess the quality of KDoc.

To list public declarations that Dokka reports as undocumented, run:

```sh
./gradlew dokkaGeneratePublicationHtml --rerun-tasks -PdocsReportUndocumented=true
```

Dokka reports handwritten and schema-generated declarations. `Undocumented` warnings identify declarations, not missing pages. A clean link check does not imply complete KDoc.

The [Maven consumer sample](../scripts/release/consumer/README.md) demonstrates an end-to-end session. This index identifies entry points in the source.

| Task | Entry point | Source |
| --- | --- | --- |
| Open a JVM local process | `LocalProcessTransport` | [LocalProcessTransport.kt](../src/jvmMain/kotlin/jp/ydog/herdr/kt/transport/LocalProcessTransport.kt) |
| Open an SSH connection | `SshExecTransport` and `SshExecConfig` | [SshExecTransport.kt](../src/jvmAndroidMain/kotlin/jp/ydog/herdr/kt/transport/ssh/SshExecTransport.kt), [SshExecConfig.kt](../src/jvmAndroidMain/kotlin/jp/ydog/herdr/kt/transport/ssh/SshExecConfig.kt), and [SSH setup](../README.md#connect-over-ssh) |
| Supply another transport | `ByteStreamTransport` | [ByteStreamTransport.kt](../src/commonMain/kotlin/jp/ydog/herdr/kt/transport/ByteStreamTransport.kt) |
| Connect and call RPC methods | `HerdrSession`, `HelloRpc`, and generated method objects such as `ServerStatusRpc` | [HerdrSession.kt](../src/commonMain/kotlin/jp/ydog/herdr/kt/session/HerdrSession.kt) and [generated bindings](../src/commonMain/kotlin/jp/ydog/herdr/kt/rpc/generated/TemplatesRpc.kt) |
| Subscribe to events | `Events` and `EventSubscription` | [EventSubscription.kt](../src/commonMain/kotlin/jp/ydog/herdr/kt/events/EventSubscription.kt) |
| Attach a terminal and handle stream events | `TerminalAttachRpc` and `ChannelStream` | [generated bindings](../src/commonMain/kotlin/jp/ydog/herdr/kt/rpc/generated/TemplatesRpc.kt) and [ChannelStream.kt](../src/commonMain/kotlin/jp/ydog/herdr/kt/session/ChannelStream.kt) |
| Handle errors and disconnect | `RpcException`, `SessionException`, and `HerdrSession.close()` | [HerdrSession.kt](../src/commonMain/kotlin/jp/ydog/herdr/kt/session/HerdrSession.kt) |

The [README](../README.md) describes framed sessions, event resynchronization, SSH trust, and build commands. The [compatibility table](compatibility.md) limits the environments and behavior established by tests.
