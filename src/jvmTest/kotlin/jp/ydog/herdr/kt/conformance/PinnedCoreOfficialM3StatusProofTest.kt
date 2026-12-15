package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.Status
import jp.ydog.herdr.kt.rpc.generated.Terminal
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.nextEvent
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PinnedCoreOfficialM3StatusProofTest {
    @Test
    fun unchangedRootWordKeepsStatusTimestampAcrossReports(): Unit =
        runBlocking {
            withCore { core, session ->
                val terminal =
                    core.runShell(
                        session,
                        STATUS_SCRIPT +
                            "w first; r state=working; w second; r state=working:app=fake; " +
                            "w child; r state=done:id=job; w finish",
                    )
                val initial = TerminalGetRpc.get(session, terminal)
                assertEquals(OptionalNullable.Null, initial.statusMs)

                core.touch("first")
                val first = session.awaitTerminal(terminal) { it.statusWord() == "working" }
                val timestamp = assertIs<OptionalNullable.Value<ULong>>(first.statusMs).value

                withTimeout(5_000) {
                    while (System.currentTimeMillis().toULong() <= timestamp) delay(1)
                }
                core.touch("second")
                val second =
                    session.awaitTerminal(terminal) {
                        (it.status as? OptionalNullable.Value)?.value?.app == Optional.Value("fake")
                    }
                assertEquals(OptionalNullable.Value(timestamp), second.statusMs)

                withTimeout(5_000) {
                    while (System.currentTimeMillis().toULong() <= timestamp) delay(1)
                }
                core.touch("child")
                val child =
                    session.awaitTerminal(terminal) {
                        (it.records as? Optional.Value)?.value?.containsKey("job") == true
                    }
                assertEquals(OptionalNullable.Value(timestamp), child.statusMs)
                core.touch("finish")
            }
        }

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

    @Test
    fun clearNamedStatusRemovesOnlyItsRecordAndChildren(): Unit =
        runBlocking {
            withCore { core, session ->
                val before = listOf("build", "build/test", "buildx", "deploy").associateWith { Status("working") }
                val after = mapOf("buildx" to Status("working"), "deploy" to Status("working"))
                val terminal =
                    core.runShell(
                        session,
                        STATUS_SCRIPT +
                            "r state=working:id=build; r state=working:id=build/test; " +
                            "r state=working:id=buildx; r state=working:id=deploy; " +
                            "w clear; r state=clear:id=build; w finish",
                    )
                val initial = session.awaitTerminal(terminal) { it.records == Optional.Value(before) }
                assertEquals("live", initial.state)
                core.touch("clear")
                val cleared = session.awaitTerminal(terminal) { it.records == Optional.Value(after) }
                assertEquals("live", cleared.state)
                assertEquals(Optional.Value(after), cleared.records)
            }
        }

    @Test
    fun newViewerReceivesExistingRootAndNamedStatus(): Unit =
        runBlocking {
            withCore { core, session ->
                val terminal =
                    core.runShell(
                        session,
                        STATUS_SCRIPT +
                            "r state=working:app=fake:id=job:msg=aGk=; r state=blocked:kind=question; " +
                            "w query; exec python3 -c '$PTY_QUERY'",
                    )
                session.awaitTerminal(terminal) { it.statusWord() == "blocked" }
                val attached = TerminalAttachRpc.attach(session, 80u, 24u, terminal)
                val stream = assertNotNull(session.stream(attached.channel))
                val data = ByteArrayOutputStream()
                val root = "\u001b]7501;state=blocked:kind=question\u001b\\"
                val named = "\u001b]7501;state=working:id=job:app=fake:msg=aGk=\u001b\\"
                while (root !in data.toString(Charsets.UTF_8.name()) ||
                    named !in data.toString(Charsets.UTF_8.name())
                ) {
                    data.write(assertIs<ChannelEvent.Data>(stream.nextEvent()).bytes)
                    assertTrue(data.size() < 1_000_000, "initial viewer data exceeded the limit")
                }
                core.touch("query")
                while ("PTY-END" !in data.toString(Charsets.UTF_8.name())) {
                    data.write(assertIs<ChannelEvent.Data>(stream.nextEvent()).bytes)
                    assertTrue(data.size() < 1_000_000, "viewer data exceeded the limit")
                }
                val received = data.toString(Charsets.UTF_8.name())
                val hex = assertNotNull(Regex("PTY-RESPONSE:([0-9a-f]*):PTY-END").find(received)).groupValues[1]
                val answer =
                    hex
                        .chunked(2)
                        .map { it.toInt(16).toByte() }
                        .toByteArray()
                        .toString(Charsets.ISO_8859_1)
                assertEquals(1, Regex(Regex.escape("\u001b]7501;?")).findAll(answer).count(), answer)
                assertTrue("\u001b]7501;?\u001b\\" !in received, "query reached the viewer")
            }
        }

    private companion object {
        const val PTY_QUERY = """
import os, select, time, tty
tty.setraw(0)
os.write(1, b"\x1b]7501;?\x1b\\")
end = time.monotonic() + 1.0
answer = b""
while time.monotonic() < end:
    ready, _, _ = select.select([0], [], [], max(0, end - time.monotonic()))
    if ready:
        answer += os.read(0, 4096)
os.write(1, b"PTY-RESPONSE:" + answer.hex().encode() + b":PTY-END\r\n")
time.sleep(100)
"""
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
