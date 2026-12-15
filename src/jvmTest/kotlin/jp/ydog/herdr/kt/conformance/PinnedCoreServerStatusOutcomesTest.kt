package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.LocalProcessConfig
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import kotlin.test.Test
import kotlin.test.assertEquals

class PinnedCoreServerStatusOutcomesTest {
    @Test
    fun homebrewInstallOriginIsReportedInBothModes() {
        for (framed in listOf(false, true)) {
            PinnedCoreFixture.start().use { core ->
                runBlocking {
                    withTimeout(25_000) {
                        val config = core.transportConfig()
                        val directory = Files.createDirectories(core.scratch.resolve("Cellar/herdr-core/0.1.23/bin"))
                        val executable =
                            Files.copy(
                                Path.of(config.executable).toRealPath(),
                                directory.resolve("hc"),
                                COPY_ATTRIBUTES,
                            )
                        val transport =
                            LocalProcessTransport.start(
                                LocalProcessConfig(executable.toString(), config.arguments, config.environment),
                            )
                        val session = HerdrSession.connect(transport, framed = framed)
                        try {
                            val status = ServerStatusRpc.status(session)
                            assertEquals(OptionalNullable.Value("homebrew"), status.installedBy)
                        } finally {
                            session.close()
                        }
                    }
                }
            }
        }
    }
}
