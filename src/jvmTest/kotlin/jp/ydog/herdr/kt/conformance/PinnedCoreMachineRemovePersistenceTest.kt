package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.MachineAddRpc
import jp.ydog.herdr.kt.rpc.generated.MachineListRpc
import jp.ydog.herdr.kt.rpc.generated.MachineRmRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.session.HerdrSession
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PinnedCoreMachineRemovePersistenceTest {
    @Test
    fun removingKeptMachineSurvivesDaemonRestart() =
        runBlocking {
            withTimeout(45_000) {
                PinnedCoreFixture.start().use { peer ->
                    peer.connect().close()
                    PinnedCoreFixture.start().use { core ->
                        val config = peer.transportConfig()
                        val route = core.scratch.resolve("peer-route")
                        val exports =
                            listOf("HOME", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME", "HC_SESSION")
                                .joinToString("\n") { "export $it=${shellQuote(config.environment.getValue(it))}" }
                        Files.writeString(
                            route,
                            """#!/bin/sh
                            |$exports
                            |exec ${shellQuote(config.executable)} connect
                            |
                            """.trimMargin(),
                        )
                        Files.setPosixFilePermissions(route, PosixFilePermissions.fromString("rwx------"))
                        val quotedRoute = shellQuote(route.toString())
                        val alias = "kept-peer"

                        suspend fun session(block: suspend (HerdrSession) -> Unit) {
                            val session = HerdrSession.connect(core.connectTransport())
                            try {
                                block(session)
                            } finally {
                                session.close()
                            }
                        }

                        session { local ->
                            val added =
                                MachineAddRpc.add(
                                    local,
                                    name = OptionalNullable.Value(alias),
                                    via = OptionalNullable.Value(quotedRoute),
                                )
                            assertEquals(Optional.Value(false), added.temporary)
                            assertEquals(listOf(alias), MachineListRpc.list(local).machines.map { it.name })
                        }
                        core.stopServer()
                        session { local ->
                            assertEquals(listOf(alias), MachineListRpc.list(local).machines.map { it.name })
                            assertEquals(alias, MachineRmRpc.rm(local, alias).removed)
                            assertTrue(MachineListRpc.list(local).machines.isEmpty())
                        }
                        core.stopServer()
                        session { local -> assertTrue(MachineListRpc.list(local).machines.isEmpty()) }
                    }
                }
            }
        }
}
