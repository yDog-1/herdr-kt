package example.usage

import jp.ydog.herdr.kt.events.CreatedEvent
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.InitialSize
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessConfig
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

fun main() = runBlocking {
    val environment = System.getenv()
    val executable = checkNotNull(environment["HERDR_CORE_EXECUTABLE"]) { "Run through the isolated lifecycle fixture" }
    val forwarded = environment.filterKeys {
        it in setOf("PATH", "HOME", "HC_SESSION", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME", "XDG_CACHE_HOME", "XDG_DATA_HOME")
    }
    val transport = LocalProcessTransport.start(LocalProcessConfig(executable, listOf("connect"), forwarded))
    val session = HerdrSession.connect(transport, framed = true)
    var terminal: String? = null
    try {
        println("Core: ${HelloRpc.result(session).version}")
        val events = Events.subscribe(session)
        println("Snapshot sequence: ${events.snapshot.seq}")
        terminal = TerminalRunRpc.run(
            session,
            argv = Optional.Value(listOf("sh", "-c", "printf '|ready|'; IFS= read -r line; printf '|got:%s|' \"\$line\"; IFS= read -r line")),
            size = OptionalNullable.Value(InitialSize(80u, 24u)),
        ).address
        val address = terminal
        withTimeout(10_000) {
            while (true) {
                val event = events.receive()
                if (event is CreatedEvent && event.terminal == address) break
            }
        }
        println("Created: $address")
        val attached = TerminalAttachRpc.attach(session, cols = 80u, rows = 24u, terminal = address)
        val stream = checkNotNull(session.stream(attached.channel))
        suspend fun readUntil(marker: String) = withTimeout(10_000) {
            val text = StringBuilder()
            while (!text.contains(marker)) {
                when (val event = stream.receive()) {
                    is ChannelEvent.Data -> text.append(event.bytes.decodeToString())
                    is ChannelEvent.Resize -> Unit
                    is ChannelEvent.Closed -> error("Terminal closed before $marker")
                }
            }
        }
        readUntil("|ready|")
        stream.write("sample\n".encodeToByteArray())
        readUntil("|got:sample|")
        println("Terminal input and output received")
        stream.close()
        events.close()
        try {
            TerminalGetRpc.get(session, terminal = "nonexistent-sample-terminal")
            error("Expected a rejected RPC")
        } catch (failure: RpcException) {
            println("RPC rejected as expected: ${failure.code}")
        }
    } finally {
        withContext(NonCancellable) {
            try {
                terminal?.let { runCatching { TerminalKillRpc.kill(session, it) } }
            } finally {
                session.close()
                println("Disconnected")
            }
        }
    }
}
