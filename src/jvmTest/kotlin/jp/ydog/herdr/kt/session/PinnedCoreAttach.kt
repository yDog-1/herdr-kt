package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.protocol.requireIsolatedCoreExecutable
import jp.ydog.herdr.kt.rpc.generated.InitialSize
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.transport.LocalProcessConfig
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue

internal const val ATTACH_READ_DEADLINE_MILLIS: Long = 10_000

/** Shared pinned-Core setup for the attach stream tests, run through `scripts/build-03/lifecycle.py`. */
internal object PinnedCoreAttach {
    fun requireIsolatedRun() {
        assumeTrue(
            "Run this test through scripts/build-03/lifecycle.py",
            "HERDR_CORE_EXECUTABLE" in System.getenv(),
        )
    }

    suspend fun connect(framed: Boolean = true): HerdrSession = HerdrSession.connect(transport(), framed)

    /** A new transport to the pinned Core, for a test that wraps it (a delayed read, say). */
    fun transport(): LocalProcessTransport {
        requireIsolatedRun()
        val environment = System.getenv()
        val forwarded =
            environment.filterKeys { key ->
                key in
                    setOf(
                        "HOME",
                        "HC_SESSION",
                        "XDG_RUNTIME_DIR",
                        "XDG_STATE_HOME",
                        "XDG_CONFIG_HOME",
                        "XDG_CACHE_HOME",
                        "XDG_DATA_HOME",
                    )
            }
        return LocalProcessTransport.start(
            LocalProcessConfig(
                executable = requireIsolatedCoreExecutable(environment),
                arguments = listOf("connect"),
                environment = forwarded,
            ),
        )
    }

    /** Starts a terminal that runs [script] under `sh` and returns its address. */
    suspend fun run(
        session: HerdrSession,
        script: String,
        cols: UShort = 80u.toUShort(),
        rows: UShort = 24u.toUShort(),
    ): String =
        TerminalRunRpc
            .run(
                session,
                argv = Optional.Value(listOf("sh", "-c", script)),
                size = OptionalNullable.Value(InitialSize(cols = cols, rows = rows)),
            ).address
}

/** The next stream event, bounded by the shared attach read deadline. */
internal suspend fun ChannelStream.nextEvent(): ChannelEvent = withTimeout(ATTACH_READ_DEADLINE_MILLIS) { receive() }

/** Reads output until [needle] arrives, treating a grid announcement as no output. */
internal suspend fun ChannelStream.readTextUntil(needle: String): String =
    withTimeout(ATTACH_READ_DEADLINE_MILLIS) {
        val text = StringBuilder()
        while (!text.contains(needle)) {
            when (val event = receive()) {
                is ChannelEvent.Data -> text.append(event.bytes.decodeToString())
                is ChannelEvent.Resize -> Unit
                is ChannelEvent.Closed -> error("Core closed the stream before '$needle': ${event.reason?.reason}")
            }
        }
        text.toString()
    }
