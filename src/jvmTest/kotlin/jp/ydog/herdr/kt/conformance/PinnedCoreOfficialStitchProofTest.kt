package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeysRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.ChannelStream
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import jp.ydog.herdr.kt.rpc.generated.TerminalReadRpc as ReadRpc

class PinnedCoreOfficialStitchProofTest {
    @Test
    fun wholeReadRestoresViewAndRepeatRead() =
        scenario("50") {
            assertFalse(screen().contains("line 001"))
            val result = read()
            assertEquals("stitched", result.how)
            assertTrue(result.complete)
            assertWhole(result.text, 50)
            await { screen().contains("line 050") }
            val before = screen().substringAfter("wheels=").substringBefore(' ')
            assertEquals(result.text, read().text)
            assertEquals(before, screen().substringAfter("wheels=").substringBefore(' '))
        }

    @Test
    fun exitedFullScreenHistoryIsIncomplete() =
        scenario("50") {
            TerminalKeysRpc.keys(session, terminal = terminal, keys = listOf("q"))
            await { TerminalGetRpc.get(session, terminal).state == "finished" }
            assertFalse(read().complete)
        }

    @Test
    fun headersScrollbarLoadingAndSynchronizedOutput() =
        scenario("40", "header", "scrollbar", "loading", "sync") {
            val result = read()
            assertEquals("stitched", result.how)
            assertTrue(result.complete)
            val text = result.text.lines().joinToString("\n") { it.trimEnd('│', '┃') }
            assertWhole(text, 40)
            assertTrue(text.split("pinned header").size - 1 <= 1)
            assertFalse(text.contains("loading"))
        }

    @Test
    fun blockedAndErrorPromptsDoNotReceiveInput() {
        for (state in listOf("blocked", "error")) {
            scenario("10", state, "fixed", "blink", cols = 200, rows = 120) {
                val firstClock = screen().substringAfter("clock=").substringBefore(' ')
                await { screen().substringAfter("clock=").substringBefore(' ') != firstClock }
                val status = TerminalGetRpc.get(session, terminal).status as OptionalNullable.Value
                assertEquals(state, status.value.state)
                val result = withTimeout(3_000) { read(30u) }
                assertEquals("screen", result.how)
                assertFalse(result.complete)
                assertEquals(OptionalNullable.Value(state), result.why)
                assertWhole(result.text, 10)
                val after = screen()
                assertWhole(after, 10)
                assertTrue(after.contains("wheels=0 keys= clock="), after)
                val current = TerminalGetRpc.get(session, terminal).status as OptionalNullable.Value
                assertEquals(state, current.value.state)
            }
        }
    }

    @Test
    fun slowRedrawStillStitches() =
        scenario("30", "slow=60") {
            val result = read()
            assertTrue(result.complete)
            assertWhole(result.text, 30)
        }

    @Test
    fun verySlowRedrawNeverClaimsIncompleteTextIsCompleteAndRestoresView() =
        scenario("20", "slow=200") {
            val viewer = attach()
            viewer.readUntil("line 020")
            val result = read()
            if (result.complete) assertWhole(result.text, 20)
            viewer.write("x".encodeToByteArray())
            await { screen().contains("keys=x") }
            assertTrue(screen().contains("line 020"))
        }

    @Test
    fun shortReadDoesNotAnswerLongRead() =
        scenario("50") {
            val short = read(1u)
            assertTrue(short.complete)
            assertFalse(short.text.contains("line 001"))
            val long = read()
            assertTrue(long.complete)
            assertWhole(long.text, 50)
        }

    @Test
    fun uncertaintyReturnsIncompleteScreen() {
        for (flag in listOf("no-mouse", "working", "chatty")) {
            scenario("50", flag, limit = "1500") {
                val result = read()
                assertEquals("screen", result.how)
                assertFalse(result.complete)
                assertTrue(result.text.contains("line 050"))
                if (flag == "working") {
                    assertEquals(OptionalNullable.Value("working"), result.why)
                } else {
                    assertTrue(result.why is OptionalNullable.Omitted || result.why is OptionalNullable.Null)
                }
                await { screen().contains("line 050") }
            }
        }
    }

    @Test
    fun userScrolledViewsAreLeftAlone() {
        for ((notches, last) in listOf(6 to "line 044", 1 to "line 049")) {
            scenario("50") {
                val viewer = attach()
                viewer.readUntil("line 050")
                viewer.write("\u001b[<64;5;5M".repeat(notches).encodeToByteArray())
                await { screen().lines().filter { it.startsWith("line ") }.lastOrNull() == last }
                val before = screen().lines().filter { it.startsWith("line ") }
                val result = withTimeout(4_000) { read() }
                assertEquals("screen", result.how)
                assertFalse(result.complete)
                viewer.write("x".encodeToByteArray())
                await { screen().contains("keys=x") }
                assertEquals(before, screen().lines().filter { it.startsWith("line ") })
            }
        }
    }

    @Test
    fun viewerDoesNotSeeProbeAndUserInputWins() {
        scenario("50") {
            val viewer = attach()
            viewer.readUntil("line 050")
            assertTrue(read().complete)
            viewer.write("x".encodeToByteArray())
            val after = viewer.readUntil("keys=x")
            assertFalse(after.contains("line 001"), after)
            assertTrue(after.contains("line 050"), after)
        }
        scenario("50", "slow=60") {
            val viewer = attach()
            viewer.readUntil("line 050")
            coroutineScope {
                val pending = async { read() }
                await { !screen().contains("line 050") }
                viewer.write("x".encodeToByteArray())
                assertFalse(pending.await().complete)
                val after = viewer.readUntil("keys=x")
                assertTrue(after.contains("line 050"), after)
            }
        }
    }

    private fun scenario(
        vararg flags: String,
        cols: Int = 40,
        rows: Int = 12,
        limit: String = "8000",
        block: suspend Case.() -> Unit,
    ) {
        PinnedCoreFixture.start(mapOf("HC_STITCH_MS" to limit)).use { core ->
            val config = core.scratch.resolve("config/herdr-core/config.toml")
            Files.createDirectories(config.parent)
            Files.writeString(config, """headless = "${cols}x$rows"""")
            val script = core.scratch.resolve("tui.py")
            Files.writeString(script, TUI)
            runBlocking {
                withTimeout(45_000) {
                    val session =
                        HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                    try {
                        val terminal =
                            TerminalRunRpc
                                .run(
                                    session,
                                    argv = Optional.Value(listOf("python3", script.toString()) + flags),
                                ).address
                        val case = Case(session, terminal)
                        case.await { case.screen().contains("status wheels=") }
                        case.block()
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }

    private class Case(
        val session: HerdrSession,
        val terminal: String,
    ) {
        suspend fun read(n: ULong = 200u) = ReadRpc.read(session, terminal, lines = Optional.Value(n))

        suspend fun screen(): String = ReadRpc.read(session, terminal).text

        suspend fun attach(): ChannelStream {
            val attached = TerminalAttachRpc.attach(session, 40u, 12u, terminal)
            return assertNotNull(session.stream(attached.channel))
        }

        suspend fun await(predicate: suspend () -> Boolean) {
            withTimeout(10_000) {
                while (!predicate()) delay(20)
            }
        }
    }

    private suspend fun ChannelStream.readUntil(marker: String): String =
        withTimeout(10_000) {
            val text = StringBuilder()
            while (!text.contains(marker)) {
                when (val event = receive()) {
                    is ChannelEvent.Data -> text.append(event.bytes.decodeToString())
                    is ChannelEvent.Resize -> Unit
                    is ChannelEvent.Closed -> error("viewer closed before $marker: ${event.reason}")
                }
            }
            text.toString()
        }

    private fun assertWhole(
        text: String,
        count: Int,
    ) {
        val actual = text.lines().filter { it.startsWith("line ") }.map { it.trimEnd() }
        val expected = (1..count).map { "line ${it.toString().padStart(3, '0')}" }
        assertEquals(expected, actual)
    }

    private companion object {
        val TUI =
            """
            import os, re, select, sys, time, tty
            args = sys.argv[1:]
            count = int(args[0])
            flags = set(args[1:])
            slow = next((int(x[5:]) / 1000 for x in flags if x.startswith('slow=')), 0)
            cols, rows = os.get_terminal_size()
            view = rows - 1
            offset = 0
            wheels = 0
            keys = ''
            tty.setraw(0)
            def out(s):
                os.write(1, s.encode())
            def draw():
                top = max(0, count - view - offset)
                shown = [f'line {i:03}' for i in range(top + 1, min(count, top + view) + 1)]
                if 'header' in flags and offset > 0 and top > 0:
                    shown[0] = '== pinned header =='
                body = []
                for i, text in enumerate(shown):
                    row = text.ljust(cols - 1)[:cols - 1]
                    if 'scrollbar' in flags:
                        thumb = int((top / max(1, count - view)) * (view - 3))
                        row += '┃' if thumb <= i < thumb + 3 else '│'
                    body.append(row)
                if 'loading' in flags:
                    out('\x1b[H\x1b[2Jloading...')
                frame = '\x1b[H\x1b[2J' + '\r\n'.join(body)
                frame += f'\x1b[{rows};1Hstatus wheels={wheels} keys={keys}'
                if 'blink' in flags:
                    frame += f' clock={time.monotonic():.2f}'
                out('\x1b[?2026h' + frame + '\x1b[?2026l' if 'sync' in flags else frame)
            out('\x1b[?1049h')
            if 'no-mouse' not in flags:
                out('\x1b[?1000h\x1b[?1006h')
            state = next((s for s in ('working', 'blocked', 'error') if s in flags), 'idle')
            out('\x1b]7501;state=' + state + '\x1b\\')
            draw()
            pending = b''
            last_blink = time.monotonic()
            while True:
                ready, _, _ = select.select([0], [], [], 0.004 if 'chatty' in flags else 0.02)
                if 'chatty' in flags:
                    out(f'\x1b]2;tick {time.monotonic()}\x07')
                if 'blink' in flags and time.monotonic() - last_blink >= 0.6:
                    last_blink = time.monotonic()
                    draw()
                if not ready:
                    continue
                pending += os.read(0, 1024)
                while pending:
                    match = re.match(rb'\x1b\[<(\d+);\d+;\d+[Mm]', pending)
                    if match:
                        pending = pending[match.end():]
                        button = int(match.group(1))
                        if button in (64, 65):
                            wheels += 1
                            if 'fixed' not in flags:
                                offset = min(max(0, offset + (1 if button == 64 else -1)), max(0, count - view))
                            if slow:
                                time.sleep(slow)
                            draw()
                        continue
                    if pending.startswith(b'\x1b') and len(pending) < 12 and b'M' not in pending and b'm' not in pending:
                        break
                    char, pending = pending[:1], pending[1:]
                    if char == b'q':
                        sys.exit(0)
                    keys += char.decode(errors='replace')
                    draw()
            """.trimIndent()
    }
}
