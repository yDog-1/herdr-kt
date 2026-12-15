package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.Status
import jp.ydog.herdr.kt.rpc.generated.Terminal
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals

class PinnedCoreOfficialM3StatusProofTest {
    @Test
    fun typedStatusKeepsWordsAndTurnsAndResetsOnExit(): Unit =
        runBlocking {
            withCore { core, session ->
                val terminal =
                    core.runShell(
                        session,
                        STATUS_SCRIPT +
                            "r state=idle; w a; r state=working:app=fake:progress=40; w b; " +
                            "r state=done:msg=QWxsIGRvbmU=; w c; r state=working; w d; exit 3",
                    )
                val idle = session.awaitTerminal(terminal) { it.statusWord() == "idle" }
                assertEquals(OptionalNullable.Value(Status("idle")), idle.status)
                assertEquals(Optional.Value(0uL), idle.turn, "idle did not start a turn")
                assertEquals(Optional.Value(true), idle.reported, "the program reported a status")

                core.touch("a")
                val working = session.awaitTerminal(terminal) { it.statusWord() == "working" }
                assertEquals(
                    OptionalNullable.Value(
                        Status(
                            "working",
                            app = Optional.Value("fake"),
                            progress = OptionalNullable.Value(40u.toUByte()),
                        ),
                    ),
                    working.status,
                    "working preserves the app and percentage",
                )

                core.touch("b")
                val done = session.awaitTerminal(terminal) { it.statusWord() == "done" }
                assertEquals(
                    OptionalNullable.Value(Status("done", msg = Optional.Value("All done"))),
                    done.status,
                    "done decodes the message and replaces the previous report",
                )
                assertEquals(Optional.Value(1uL), done.turn, "done ended the first turn")

                core.touch("c")
                val secondWorking = session.awaitTerminal(terminal) { it.statusWord() == "working" }
                assertEquals(OptionalNullable.Value(Status("working")), secondWorking.status)
                assertEquals(Optional.Value(1uL), secondWorking.turn)
                core.touch("d")
                val finished = session.awaitTerminal(terminal) { it.state == "finished" }
                assertEquals(OptionalNullable.Null, finished.status, "exit resets status to explicit null")
                assertEquals(Optional.Value(2uL), finished.turn, "exit ended the second turn")
                assertEquals(OptionalNullable.Value(3), finished.exitCode, "the program exited with code 3")
            }
        }

    private companion object {
        const val DEADLINE_MS = 45_000L
        const val STATUS_SCRIPT =
            """r(){ printf '\033]7501;%s\033\\' "$1"; }; w(){ while [ ! -f "$1" ]; do sleep 0.02; done; }; """

        suspend fun withCore(
            environment: Map<String, String> = emptyMap(),
            block: suspend (PinnedCoreFixture, HerdrSession) -> Unit,
        ) {
            PinnedCoreFixture.start(environment).use { core ->
                core.withFramedSession { session -> block(core, session) }
            }
        }

        suspend fun <T> PinnedCoreFixture.withFramedSession(block: suspend (HerdrSession) -> T): T {
            val transport = LocalProcessTransport.start(transportConfig())
            return try {
                withTimeout(DEADLINE_MS) {
                    val session = HerdrSession.connect(transport, framed = true)
                    try {
                        block(session)
                    } finally {
                        session.close()
                    }
                }
            } finally {
                transport.close()
            }
        }

        suspend fun PinnedCoreFixture.runShell(
            session: HerdrSession,
            script: String,
        ): String =
            TerminalRunRpc
                .run(
                    session,
                    argv = Optional.Value(listOf("/bin/sh", "-c", script)),
                    cwd = OptionalNullable.Value(scratch.toString()),
                ).address

        fun Terminal.statusWord(): String? = (status as? OptionalNullable.Value)?.value?.state

        suspend fun HerdrSession.awaitTerminal(
            terminal: String,
            reached: (Terminal) -> Boolean,
        ): Terminal {
            var record = TerminalGetRpc.get(this, terminal)
            while (!reached(record)) {
                delay(20)
                record = TerminalGetRpc.get(this, terminal)
            }
            return record
        }
    }
}
