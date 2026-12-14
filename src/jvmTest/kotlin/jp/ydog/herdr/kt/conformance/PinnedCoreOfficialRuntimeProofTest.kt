package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.MachineExecRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalSendRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import jp.ydog.herdr.kt.rpc.generated.WaitResult
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PinnedCoreOfficialRuntimeProofTest {
    @Test
    fun exitedAndQuietTerminalsReturnDistinctWaitReasons() =
        withSession { session ->
            val ended =
                TerminalRunRpc.run(
                    session,
                    argv = Optional.Value(listOf("sh", "-c", "exit 0")),
                    wait = Optional.Value(true),
                )
            val quiet = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", "exec cat")))
            val exited =
                TerminalWaitRpc.wait(
                    session,
                    terminal = OptionalNullable.Value(ended.address),
                    output = OptionalNullable.Value("never"),
                    timeout = OptionalNullable.Value(0.0),
                )
            val timedOut =
                TerminalWaitRpc.wait(
                    session,
                    terminal = OptionalNullable.Value(quiet.address),
                    output = OptionalNullable.Value("never"),
                    timeout = OptionalNullable.Value(0.0),
                )
            assertEquals("exit", exited.reason)
            assertEquals("timeout", timedOut.reason)
        }

    // Platform-independent byte fidelity from windows.rs; this does not test cmd.exe or ConPTY.
    @Test
    fun execPreservesTabAndCrLfBytes() =
        withSession { session ->
            val result =
                MachineExecRpc.exec(
                    session,
                    argv = Optional.Value(listOf("sh", "-c", """printf 'a\tb\r\n'""")),
                )
            assertEquals(OptionalNullable.Value(0), result.code)
            assertContentEquals("a\tb\r\n".encodeToByteArray(), Base64.getDecoder().decode(result.stdout))
        }

    // Linux analogue of the Windows 7501 send-and-wait case, not a ConPTY proof.
    @Test
    fun sendWaitReportsDoneAndTurnAfterInput() =
        withSession { session ->
            val script =
                """stty -echo; r(){ printf '\033]7501;%s\033\\' "${'$'}1"; }; """ +
                    """r state=idle; read -r line; r state=working; """ +
                    """printf 'answer to: %s\n' "${'$'}line"; r state=done; exec cat"""
            val terminal = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", script))).address
            withTimeout(5_000) {
                while (true) {
                    val status = TerminalGetRpc.get(session, terminal).status as? OptionalNullable.Value
                    if (status?.value?.state == "idle") break
                    delay(25)
                }
            }
            val sent =
                TerminalSendRpc.send(
                    session,
                    terminal,
                    "hi",
                    wait = Optional.Value(true),
                    timeout = OptionalNullable.Value(10.0),
                )
            val result = assertIs<OptionalNullable.Value<WaitResult>>(sent.wait).value
            assertEquals(OptionalNullable.Value("done"), result.status)
            assertEquals(1uL, result.turn)
            assertTrue(TerminalReadRpc.read(session, terminal).text.contains("answer to: hi"))
        }

    @Test
    fun viewerKeyFollowsPasteSubmit() {
        PinnedCoreFixture.start(mapOf("HC_SETTLE_MS" to "0", "HC_QUIET_MS" to "0")).use { core ->
            val program = core.scratch.resolve("input.py")
            Files.writeString(
                program,
                """
                import os, tty
                tty.setraw(0)
                os.write(1, b'READY')
                while True:
                    b = os.read(0, 1)
                    if not b: break
                    os.write(1, ('[%02x]' % b[0]).encode())
                """.trimIndent(),
            )
            val templates = Files.createDirectories(core.scratch.resolve("config/herdr-core/templates"))
            Files.writeString(
                templates.resolve("ordered.md"),
                """
                ---
                paste_gap_ms: 2000
                command: python3 -u $program
                ---

                """.trimIndent(),
            )
            runBlocking {
                withTimeout(30_000) {
                    val viewer =
                        HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                    val sender = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                    try {
                        val terminal = TerminalRunRpc.run(viewer, argv = Optional.Value(listOf("ordered"))).address
                        val attach = TerminalAttachRpc.attach(viewer, 80u, 24u, terminal)
                        val stream = assertNotNull(viewer.stream(attach.channel))
                        awaitText(viewer, terminal, "READY")
                        coroutineScope {
                            val pending = async { TerminalSendRpc.send(sender, terminal, "abc") }
                            awaitText(viewer, terminal, "[61][62][63]")
                            assertFalse(pending.isCompleted, "paste must still be waiting for submit")
                            stream.write("Z".encodeToByteArray())
                            pending.await()
                            val text = awaitText(viewer, terminal, "[5a]")
                            assertTrue(text.contains("[61][62][63][0d][5a]"), text)
                        }
                    } finally {
                        sender.close()
                        viewer.close()
                    }
                }
            }
        }
    }

    private suspend fun awaitText(
        session: HerdrSession,
        terminal: String,
        marker: String,
    ): String =
        withTimeout(10_000) {
            while (true) {
                val text = TerminalReadRpc.read(session, terminal).text
                if (text.contains(marker)) return@withTimeout text
            }
            error("unreachable")
        }

    private fun withSession(test: suspend (HerdrSession) -> Unit) {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(30_000) {
                    val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                    try {
                        test(session)
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }
}
