# API entry points

Generate the local API reference from the repository root with JDK 17 or later:

```sh
./gradlew dokkaGeneratePublicationHtml
```

Open [the generated API reference](../build/dokka/html/index.html). Dokka 2.1.0 is pinned in the version catalog. Source KDoc coverage is incomplete.

Maven Central includes static documentation in `javadoc` classifier JARs for the `0.1.0-alpha.2` root, JVM, and Android artifacts. The project does not host an API reference site.

The [Maven consumer sample](../scripts/release/consumer/README.md) demonstrates an end-to-end session. This index identifies entry points in the source.

| Task | Entry point | Source |
| --- | --- | --- |
| Open a JVM local process | `LocalProcessTransport` | [LocalProcessTransport.kt](../src/jvmMain/kotlin/jp/ydog/herdr/kt/transport/LocalProcessTransport.kt) |
| Open an SSH connection | `SshExecTransport` and `SshExecConfig` | [SshExecTransport.kt](../src/jvmAndroidMain/kotlin/jp/ydog/herdr/kt/transport/ssh/SshExecTransport.kt), [SshExecConfig.kt](../src/jvmAndroidMain/kotlin/jp/ydog/herdr/kt/transport/ssh/SshExecConfig.kt), and [SSH setup](../README.md#connect-over-ssh) |
| Supply another transport | `ByteStreamTransport` | [ByteStreamTransport.kt](../src/commonMain/kotlin/jp/ydog/herdr/kt/transport/ByteStreamTransport.kt) |
| Connect and call RPC methods | `HerdrSession`, `HelloRpc`, and generated method objects such as `ServerStatusRpc` | [HerdrSession.kt](../src/commonMain/kotlin/jp/ydog/herdr/kt/session/HerdrSession.kt) and [generated bindings](../src/commonMain/kotlin/jp/ydog/herdr/kt/rpc/generated/TemplatesRpc.kt) |
| Try candidate Core management calls | Opt in with `PreviewManagementRpc` | [Experimental management bindings](../src/commonMain/kotlin/jp/ydog/herdr/kt/rpc/preview/ManagementRpc.kt) and [compatibility limits](compatibility.md#experimental-management-rpcs) |
| Subscribe to events | `Events` and `EventSubscription` | [EventSubscription.kt](../src/commonMain/kotlin/jp/ydog/herdr/kt/events/EventSubscription.kt) |
| Attach a terminal and handle stream events | `TerminalAttachRpc` and `ChannelStream` | [generated bindings](../src/commonMain/kotlin/jp/ydog/herdr/kt/rpc/generated/TemplatesRpc.kt) and [ChannelStream.kt](../src/commonMain/kotlin/jp/ydog/herdr/kt/session/ChannelStream.kt) |
| Handle errors and disconnect | `RpcException`, `SessionException`, and `HerdrSession.close()` | [HerdrSession.kt](../src/commonMain/kotlin/jp/ydog/herdr/kt/session/HerdrSession.kt) |

The [README](../README.md) describes framed sessions, event resynchronization, SSH trust, and build commands. The [compatibility table](compatibility.md) limits the environments and behavior established by tests.
