package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PinnedCoreChildEnvironmentTest {
    @Test
    fun childDoesNotInheritCoreSshLogin() {
        PinnedCoreFixture.start().use { core ->
            core.startServer(
                mapOf(
                    "SSH_CONNECTION" to "100.1.1.1 1 100.2.2.2 22",
                    "SSH_CLIENT" to "100.1.1.1 1 22",
                    "SSH_TTY" to "/dev/synthetic-tty",
                    "HERDR_TEST_ORDINARY" to "fixture-control-7921",
                ),
            )
            runBlocking {
                withTimeout(30_000) {
                    val session = HerdrSession.connect(core.connectTransport(), framed = false)
                    try {
                        val script =
                            """printf 'ssh=%s client=%s tty=%s control=[%s]\n' """ +
                                """"${'$'}{SSH_CONNECTION+set}" "${'$'}{SSH_CLIENT+set}" """ +
                                """"${'$'}{SSH_TTY+set}" "${'$'}HERDR_TEST_ORDINARY"; sleep 100"""
                        val address =
                            TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", script))).address
                        val text =
                            withTimeout(10_000) {
                                while (true) {
                                    val output = TerminalReadRpc.read(session, address).text
                                    if (output.contains(" control=[")) return@withTimeout output
                                    delay(25)
                                }
                                error("unreachable")
                            }
                        assertTrue(text.contains("ssh= client= tty= control=[fixture-control-7921]"), text)
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }

    @Test
    fun childReceivesCoreEnvironmentIdentityCwdAndAddress() {
        PinnedCoreFixture.start(mapOf("FOO" to "core-value", "TERM_PROGRAM" to "WezTerm")).use { core ->
            runBlocking {
                withTimeout(30_000) {
                    val session = HerdrSession.connect(core.connectTransport(), framed = false)
                    try {
                        val script =
                            """printf 'id=%s foo=%s tp=%s version=%s pwd=%s\n' "${'$'}HC_TERMINAL_ID" "${'$'}FOO" """ +
                                """"${'$'}TERM_PROGRAM" "${'$'}TERM_PROGRAM_VERSION" "${'$'}PWD"; sleep 100"""
                        val cwd = core.scratch.toString()
                        val first =
                            TerminalRunRpc
                                .run(
                                    session,
                                    argv = Optional.Value(listOf("sh", "-c", script)),
                                    cwd = OptionalNullable.Value(cwd),
                                ).address
                        val firstText = awaitChildText(session, first)
                        assertTrue(firstText.contains("id=$first foo= tp=ghostty version="), firstText)
                        assertTrue(firstText.contains(" pwd=$cwd"), firstText)
                        val firstRecord = TerminalGetRpc.get(session, first)
                        assertEquals(cwd, firstRecord.cwd)
                        assertEquals(first, firstRecord.address)

                        val second =
                            TerminalRunRpc
                                .run(
                                    session,
                                    argv = Optional.Value(listOf("sh", "-c", script)),
                                    cwd = OptionalNullable.Value(cwd),
                                    env =
                                        Optional.Value(
                                            mapOf(
                                                "FOO" to "request-value",
                                                "TERM_PROGRAM" to "herdr",
                                                "TERM_PROGRAM_VERSION" to "0.9.3",
                                            ),
                                        ),
                                ).address
                        val text = awaitChildText(session, second)
                        val match =
                            Regex("id=([^ ]+) foo=([^ ]+) tp=([^ ]+) version=([^ ]+) pwd=([^\\r\\n]+)").find(text)
                        assertTrue(match != null, text)
                        val (id, foo, program, version, pwd) = match.groupValues.drop(1)
                        assertEquals(second, id)
                        assertEquals("request-value", foo)
                        assertEquals("ghostty", program)
                        assertTrue(version.isNotEmpty() && version != "0.9.3", text)
                        assertEquals(cwd, pwd)
                        assertEquals(Optional.Value("ghostty $version"), TerminalGetRpc.get(session, second).identity)
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }

    private suspend fun awaitChildText(
        session: HerdrSession,
        address: String,
    ): String =
        withTimeout(10_000) {
            while (true) {
                val text = TerminalReadRpc.read(session, address).text
                if (text.contains(" pwd=")) return@withTimeout text
                delay(25)
            }
            error("unreachable")
        }
}
