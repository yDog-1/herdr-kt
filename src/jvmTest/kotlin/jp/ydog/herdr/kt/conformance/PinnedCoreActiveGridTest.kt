package jp.ydog.herdr.kt.conformance

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class PinnedCoreActiveGridTest {
    @Test
    fun gridFollowsActiveViewersAndReturnsHeadless() {
        PinnedCoreFixture.start().use { core ->
            val control = core.connect()
            val address =
                control
                    .callJson(1, "terminal.run", """{"argv":["sleep","100"]}""")
                    .objectValue("result")!!
                    .textValue("address")!!
            var id = 2

            fun awaitGrid(
                cols: Int,
                rows: Int,
            ) {
                val deadline = System.nanoTime() + 5_000_000_000L
                var actual: Pair<Int?, Int?>
                do {
                    val record =
                        control
                            .callJson(id++, "terminal.get", """{"terminal":"$address"}""")
                            .objectValue("result")!!
                    actual = record.intValue("cols") to record.intValue("rows")
                    if (actual == (cols to rows)) return
                    Thread.sleep(20)
                } while (System.nanoTime() < deadline)
                assertEquals(cols to rows, actual)
            }

            fun attach(
                cols: Int,
                rows: Int,
                observe: Boolean = false,
            ): Pair<PinnedCoreFixture.Connection, Int> {
                val connection = core.connect()
                connection.callJson(1, "hello", """{"framed":true}""")
                val result =
                    connection
                        .callFramed(
                            2,
                            "terminal.attach",
                            """{"terminal":"$address","cols":$cols,"rows":$rows,"observe":$observe}""",
                        ).objectValue("result")!!
                return connection to assertNotNull(result.intValue("channel"))
            }

            awaitGrid(200, 120)
            val (a, aChannel) = attach(100, 30)
            awaitGrid(100, 30)
            val (b, bChannel) = attach(80, 24)
            awaitGrid(80, 24)
            a.sendFocus(aChannel, true)
            awaitGrid(100, 30)
            attach(50, 10, observe = true)
            awaitGrid(100, 30)
            b.sendResize(bChannel, 90, 20)
            awaitGrid(90, 20)
            a.sendData(aChannel, "x".toByteArray())
            awaitGrid(100, 30)
            b.sendData(bChannel, "y".toByteArray())
            awaitGrid(90, 20)
            a.sendClose(aChannel)
            b.sendClose(bChannel)
            awaitGrid(200, 120)
        }
    }
}
