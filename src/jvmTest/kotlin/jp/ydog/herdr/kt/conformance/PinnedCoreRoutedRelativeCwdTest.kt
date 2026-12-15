package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.MachineAddRpc
import jp.ydog.herdr.kt.rpc.generated.MachineConnectRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.WaitResult
import jp.ydog.herdr.kt.session.HerdrSession
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PinnedCoreRoutedRelativeCwdTest {
    @Test
    fun routedRelativeCwdUsesPeerHomeWithCaller() {
        PinnedCoreFixture.start().use { peer ->
            val home = peer.scratch.resolve("home")
            val homeApp = Files.createDirectories(home.resolve("app"))
            val launchApp = Files.createDirectories(peer.scratch.resolve("app"))
            Files.writeString(homeApp.resolve("marker"), "home-marker")
            Files.writeString(launchApp.resolve("marker"), "launch-marker")
            peer.startServer(emptyMap())
            PinnedCoreFixture.start().use { core ->
                val config = peer.transportConfig()
                val route = core.scratch.resolve("route")
                val exports =
                    listOf("HOME", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME", "HC_SESSION")
                        .joinToString("\n") { "export $it='${config.environment.getValue(it)}'" }
                Files.writeString(
                    route,
                    """#!/bin/sh
                        |$exports
                        |cd '$home' || exit 1
                        |exec '${config.executable}' connect
                        |
                    """.trimMargin(),
                )
                Files.setPosixFilePermissions(route, PosixFilePermissions.fromString("rwx------"))
                runBlocking {
                    withTimeout(30_000) {
                        val session = HerdrSession.connect(core.connectTransport())
                        try {
                            MachineAddRpc.add(
                                session,
                                name = OptionalNullable.Value("rohan"),
                                via = OptionalNullable.Value(route.toString()),
                            )
                            MachineConnectRpc.connect(session, "rohan")
                            val caller = TerminalRunRpc.run(session, argv = Optional.Value(listOf("cat")))
                            val child =
                                TerminalRunRpc.run(
                                    session,
                                    caller = OptionalNullable.Value(caller.address),
                                    argv = Optional.Value(listOf("sh", "-c", "pwd; cat marker; exit 3")),
                                    cwd = OptionalNullable.Value("app"),
                                    on = OptionalNullable.Value("rohan"),
                                    wait = Optional.Value(true),
                                )
                            val wait = assertIs<OptionalNullable.Value<WaitResult>>(child.wait).value
                            assertTrue(wait.ended)
                            assertEquals(OptionalNullable.Value(3), wait.exitCode)
                            assertEquals(OptionalNullable.Value("$homeApp\nhome-marker"), child.output)
                            assertEquals(homeApp.toString(), TerminalGetRpc.get(session, child.address).cwd)
                        } finally {
                            session.close()
                        }
                    }
                }
            }
        }
    }
}
