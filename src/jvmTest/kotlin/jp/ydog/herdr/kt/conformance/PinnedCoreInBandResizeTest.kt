package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.readTextUntil
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class PinnedCoreInBandResizeTest {
    @Test
    fun resizeChangesTheGridWithoutInjectingAnInBandReport(): Unit =
        runBlocking {
            PinnedCoreFixture.start().use { core ->
                withTimeout(20_000) {
                    val session = HerdrSession.connect(core.connectTransport(), framed = true)
                    try {
                        verifyResize(core, session)
                    } finally {
                        session.close()
                    }
                }
            }
        }

    private suspend fun verifyResize(
        core: PinnedCoreFixture,
        session: HerdrSession,
    ) {
        val terminal =
            TerminalRunRpc
                .run(
                    session,
                    argv = Optional.Value(listOf("sh", "-c", PROBE)),
                    cwd = OptionalNullable.Value(core.scratch.toString()),
                ).address
        val attach = TerminalAttachRpc.attach(session, 100u, 30u, terminal)
        val viewer = assertNotNull(session.stream(attach.channel))
        core.touch("enable")
        assertContains(viewer.readTextUntil("|READY|"), "\u001b[?2048h|READY|")

        val before = TerminalGetRpc.get(session, terminal)
        assertEquals(100u.toUShort() to 30u.toUShort(), before.cols to before.rows, "attached grid")
        viewer.resize(90u, 20u)
        val after = TerminalGetRpc.get(session, terminal)
        assertEquals(90u.toUShort() to 20u.toUShort(), after.cols to after.rows, "grid after RESIZE")

        // Observe the child after the resize, without sending any viewer input.
        core.touch("resized")
        val output = viewer.readTextUntil("|END|")
        assertContains(output, "|INPUT|")
        assertEquals("", output.substringAfter("|INPUT|").substringBefore("|END|").trim(), "PTY input hex")
    }

    private companion object {
        val PROBE =
            """
            w() { while [ ! -f "${'$'}1" ]; do sleep 0.02; done; }
            stty raw -echo min 0 time 2 || exit 1
            w enable
            printf '\033[?2048h|READY|'
            w resized
            # Match the upstream three timed reads without truncating at one expected reply.
            {
                dd bs=256 count=1 2>/dev/null || exit 1
                dd bs=256 count=1 2>/dev/null || exit 1
                dd bs=256 count=1 2>/dev/null || exit 1
            } > input.bin
            printf '|INPUT|'
            od -An -tx1 -v input.bin || exit 1
            printf '|END|'
            """.trimIndent()
    }
}
