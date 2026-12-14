package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.MachineAddRpc
import jp.ydog.herdr.kt.rpc.generated.MachineListRpc
import jp.ydog.herdr.kt.rpc.generated.MachineRenameRpc
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private val expectedNames =
    listOf(
        "build-runner-staging-eu-west-3-n",
        "build-runner-staging-eu-west-3-2",
        "build-runner-staging-eu-west-3-3",
    )

private fun host(index: Int) = "alice@build-runner-staging-eu-west-3-node-0${index + 7}.example.com"

private fun fakeSsh(peers: List<PinnedCoreFixture>): Path {
    val ssh = peers.first().scratch.resolve("fake-ssh")
    val routes =
        peers
            .mapIndexed { index, peer ->
                val config = peer.transportConfig()
                val exports =
                    listOf("HOME", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME", "HC_SESSION")
                        .joinToString(" ") { "$it='${config.environment.getValue(it)}'" }
                "${host(index)}) exec env $exports '${config.executable}' connect ;;"
            }.joinToString("\n")
    Files.writeString(
        ssh,
        """#!/bin/sh
            |case "${'$'}1" in
            |$routes
            |*) exit 255 ;;
            |esac
            |
        """.trimMargin(),
    )
    Files.setPosixFilePermissions(ssh, PosixFilePermissions.fromString("rwx------"))
    return ssh
}

private fun assertError(
    error: RpcException,
    code: Int,
    kind: String,
) {
    assertEquals(code, error.code)
    assertEquals(
        kind,
        error.data!!
            .jsonObject
            .getValue("kind")
            .jsonPrimitive.content,
    )
}

private suspend fun assertNames(session: HerdrSession) {
    val names = MachineListRpc.list(session).machines.map { it.name }
    assertEquals(expectedNames.size, names.size)
    assertEquals(expectedNames.toSet(), names.toSet())
}

private suspend fun addLongHosts(session: HerdrSession) {
    expectedNames.forEachIndexed { index, expected ->
        val target = host(index)
        val added =
            MachineAddRpc.add(
                session,
                target = OptionalNullable.Value(target),
                sessionName = OptionalNullable.Value("test"),
            )
        assertEquals(expected, added.name)
        assertEquals(target, added.target)
        assertEquals(OptionalNullable.Value("test"), added.session)
    }
    assertNames(session)
    val collision =
        assertFailsWith<RpcException> {
            MachineAddRpc.add(
                session,
                target = OptionalNullable.Value("other"),
                name = OptionalNullable.Value(expectedNames.first()),
            )
        }
    assertError(collision, -32000, "name_taken")
}

private suspend fun renameErrors(session: HerdrSession) {
    val collision =
        assertFailsWith<RpcException> {
            MachineRenameRpc.rename(session, expectedNames[0], expectedNames[1])
        }
    assertError(collision, -32000, "name_taken")
    val missing = assertFailsWith<RpcException> { MachineRenameRpc.rename(session, "missing", "new") }
    assertError(missing, -32000, "machine_unknown")
    val invalid = assertFailsWith<RpcException> { MachineRenameRpc.rename(session, expectedNames[0], "bad name") }
    assertError(invalid, -32602, "invalid_params")
    assertNames(session)
}

class PinnedCoreMachineNamingParityTest {
    @Test
    fun longHostNamesAndRenameErrors() {
        PinnedCoreFixture.start().use { first ->
            PinnedCoreFixture.start().use { second ->
                PinnedCoreFixture.start().use { third ->
                    val peers = listOf(first, second, third)
                    peers.forEach { it.connect() }
                    PinnedCoreFixture.start(mapOf("HC_SSH" to fakeSsh(peers).toString())).use { core ->
                        runBlocking {
                            withTimeout(30_000) {
                                val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                                try {
                                    addLongHosts(session)
                                    renameErrors(session)
                                } finally {
                                    session.close()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
