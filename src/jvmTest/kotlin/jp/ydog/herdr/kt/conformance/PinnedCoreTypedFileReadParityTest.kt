package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.protocol.JsonLineLimits
import jp.ydog.herdr.kt.rpc.generated.FileReadResult
import jp.ydog.herdr.kt.rpc.generated.FileReadRpc
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.SessionLimits
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

class PinnedCoreTypedFileReadParityTest {
    @Test
    fun escapedControlLineAfterShortLineIsCutAtTheRealCap() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(60_000) {
                    val session =
                        HerdrSession.connect(
                            LocalProcessTransport.start(core.transportConfig()),
                            limits = SessionLimits(jsonLine = JsonLineLimits(maxLineBytes = 9 * 1024 * 1024)),
                        )
                    try {
                        val path = core.scratch.resolve("escaped.txt")
                        val controlLine = "\u0001".repeat(1_398_100) + "\n"
                        Files.writeString(path, "1\n" + controlLine)
                        assertEquals(FileReadResult("1\n", 1u, 1u, 2u), FileReadRpc.read(session, path.toString()))
                        assertEquals(
                            FileReadResult(controlLine, 2u, 2u, 2u),
                            FileReadRpc.read(session, path.toString(), offset = OptionalNullable.Value(2u)),
                        )
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }
}
