# API entry points

Generate the local API reference from the repository root with JDK 17 or later:

```sh
./gradlew dokkaGeneratePublicationHtml
```

Open `build/dokka/html/index.html` in a browser. The repository does not track the generated files. Dokka 2.1.0 is pinned in the version catalog. Source KDoc coverage is incomplete.

Maven Central includes static documentation in `javadoc` classifier JARs for the `0.2.0` root, JVM, and Android artifacts. The project does not host an API reference site.

The [Maven consumer sample](../scripts/release/consumer/README.md) demonstrates an end-to-end session. The source links below follow the current branch, not the `0.2.0` artifact.

| Task | Entry point | Source |
| --- | --- | --- |
| Open a JVM local process | `LocalProcessTransport` | [LocalProcessTransport.kt](../src/jvmMain/kotlin/jp/ydog/herdr/kt/transport/LocalProcessTransport.kt) |
| Open an SSH connection | `SshExecTransport` and `SshExecConfig` | [SshExecTransport.kt](../src/jvmAndroidMain/kotlin/jp/ydog/herdr/kt/transport/ssh/SshExecTransport.kt), [SshExecConfig.kt](../src/jvmAndroidMain/kotlin/jp/ydog/herdr/kt/transport/ssh/SshExecConfig.kt), and [SSH setup](../README.md#connect-over-ssh) |
| Open a remote Unix domain socket over SSH | `openResolvedSshStreamLocal` and `SshStreamLocalConfig` | [StreamLocal setup](../README.md#connect-to-a-remote-unix-domain-socket) |
| Supply another transport | `ByteStreamTransport` | [ByteStreamTransport.kt](../src/commonMain/kotlin/jp/ydog/herdr/kt/transport/ByteStreamTransport.kt) |
| Connect and call RPC methods | `HerdrSession`, `HelloRpc`, and generated method objects such as `ServerStatusRpc` | [session API](../src/commonMain/kotlin/jp/ydog/herdr/kt/session/HerdrSession.kt), [generated calls](../src/commonMain/kotlin/jp/ydog/herdr/kt/rpc/generated/RpcCalls.kt), and [generated models and codecs](../src/commonMain/kotlin/jp/ydog/herdr/kt/rpc/generated/TemplatesRpc.kt) |
| Try candidate Core management calls | Opt in with `PreviewManagementRpc` | [Experimental management bindings](../src/commonMain/kotlin/jp/ydog/herdr/kt/rpc/preview/ManagementRpc.kt) and [compatibility limits](compatibility.md#experimental-management-rpcs) |
| List terminals by Herdr App space and tab | `HerdrAppLayout` | [Read-only layout sample](herdr-app-layout.md) |
| Subscribe to events | `Events` and `EventSubscription` | [EventSubscription.kt](../src/commonMain/kotlin/jp/ydog/herdr/kt/events/EventSubscription.kt) |
| Attach a terminal and handle stream events | Connect with `framed = true`, call `TerminalAttachRpc.attach`, then look up the stream with `session.stream(attached.channel)`, which returns `ChannelStream?` | [generated calls](../src/commonMain/kotlin/jp/ydog/herdr/kt/rpc/generated/RpcCalls.kt) and [ChannelStream.kt](../src/commonMain/kotlin/jp/ydog/herdr/kt/session/ChannelStream.kt) |
| Handle errors and disconnect | `RpcException`, `SessionException`, and `HerdrSession.close()` | [HerdrSession.kt](../src/commonMain/kotlin/jp/ydog/herdr/kt/session/HerdrSession.kt) |

The [README](../README.md) describes framed sessions, event resynchronization, SSH trust, and build commands. The [compatibility table](compatibility.md) limits the environments and behavior established by tests.
