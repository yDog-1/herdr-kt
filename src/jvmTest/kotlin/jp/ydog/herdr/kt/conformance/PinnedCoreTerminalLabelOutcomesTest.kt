package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalLabelRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PinnedCoreTerminalLabelOutcomesTest {
    @Test
    fun labelResolvesSelfAndRejectsMalformedTargets() =
        withLabelCore { _, session ->
            val address = session.startWorker()
            val self = HelloRpc.result(session).core
            val labels = mapOf("team" to "opérations")
            val changed = TerminalLabelRpc.label(session, labels, "${self.id}/worker")
            assertEquals(address, changed.address)
            assertEquals("live", changed.state)
            assertEquals(labels, changed.labels)

            for (malformed in listOf("", "${self.id}/", "${self.name}/nested/$address")) {
                assertLabelError("invalid_params", -32602) { TerminalLabelRpc.label(session, emptyMap(), malformed) }
            }
            val unmodified = TerminalLabelRpc.label(session, emptyMap(), "${self.name}/$address")
            assertEquals(address, unmodified.address)
            assertEquals(labels, unmodified.labels)
        }

    @Test
    fun labelSeparatesBareLocalAndQualifiedPeerTargets() =
        withTerminalPeers {
            val there = remote.startWorker()
            val qualified = "$TERMINAL_PEER/$there"
            val labels = mapOf("team" to "peer")
            assertLabelError("not_found") { TerminalLabelRpc.label(local, labels, "worker") }
            assertLabelError("not_found") { TerminalLabelRpc.label(local, labels, "$TERMINAL_PEER/missing") }
            assertLabelError("invalid_params", -32602) { TerminalLabelRpc.label(local, labels, "$TERMINAL_PEER/") }
            assertEquals(emptyMap(), TerminalGetRpc.get(remote, there).labels)

            val here = local.startWorker()
            val localLabels = mapOf("team" to "local")
            assertEquals(here, TerminalLabelRpc.label(local, localLabels, "worker").address)
            val changed = TerminalLabelRpc.label(local, labels, "$machineId/worker")
            assertEquals(qualified, changed.address)
            assertEquals(labels, changed.labels)

            assertLabelError("invalid_params", -32602) {
                TerminalLabelRpc.label(local, mapOf("team" to "wrong", "z=invalid" to "value"), qualified)
            }
            assertEquals(labels, TerminalGetRpc.get(remote, there).labels)
            assertEquals(localLabels, TerminalGetRpc.get(local, here).labels)
        }

    @Test
    fun routedLabelAndGetRewriteValuesForAddressAndParentLabels() =
        withTerminalPeers {
            val address = remote.startWorker()
            val qualified = "$TERMINAL_PEER/$address"
            val storedLabels = mapOf("address" to "literal", "parent" to "non-address", "team" to "control")
            val routedLabels =
                mapOf(
                    "address" to "$TERMINAL_PEER/literal",
                    "parent" to "$TERMINAL_PEER/non-address",
                    "team" to "control",
                )

            assertEquals(routedLabels, TerminalLabelRpc.label(local, storedLabels, qualified).labels)
            assertEquals(routedLabels, TerminalGetRpc.get(local, qualified).labels)
            assertEquals(storedLabels, TerminalGetRpc.get(remote, address).labels)

            peer.stopServer()
            peer.connect().use { assertTrue(it.callJson(1, "hello", """{"generation":1}""").containsKey("result")) }
            peer.withTerminalPeerSession { replacement ->
                assertEquals(storedLabels, TerminalGetRpc.get(replacement, address).labels)
            }
        }

    @Test
    fun labelReportsLocalAndForwardedPersistenceErrorsAfterChangingLabels() =
        withTerminalPeers {
            val here = local.startWorker()
            val there = remote.startWorker()
            val labels = mapOf("saved" to "pending")
            core.withBlockedTerminalSave {
                assertSaveFailure { TerminalLabelRpc.label(local, labels, here) }
                assertEquals(labels, TerminalGetRpc.get(local, here).labels)
            }
            peer.withBlockedTerminalSave {
                assertSaveFailure { TerminalLabelRpc.label(local, labels, "$TERMINAL_PEER/$there") }
                assertEquals(labels, TerminalGetRpc.get(remote, there).labels)
            }
        }

    @Test
    fun labelDeniesReverseOnlyPeerEvenAfterDisconnect() =
        withTerminalPeers {
            val there = local.startWorker()
            val reverse = "${HelloRpc.result(local).core.id}/$there"
            val labels = mapOf("blocked" to "yes")
            assertLabelError("denied") { TerminalLabelRpc.label(remote, labels, reverse) }
            assertEquals(emptyMap(), TerminalGetRpc.get(local, there).labels)

            core.stopServer()
            withTimeout(10_000) {
                while (true) {
                    val failure = assertFailsWith<RpcException> { TerminalGetRpc.get(remote, reverse) }
                    if (failure.message.endsWith(" is not connected")) break
                    delay(25)
                }
            }
            assertLabelError("denied") { TerminalLabelRpc.label(remote, labels, reverse) }
        }

    @Test
    fun labelReportsUnavailableAndIncompatiblePeerWithoutLosingSavedLabels() =
        withTerminalPeers {
            val address = remote.startWorker()
            val qualified = "$TERMINAL_PEER/$address"
            val saved = mapOf("team" to "on-call")
            assertEquals(saved, TerminalLabelRpc.label(local, saved, qualified).labels)

            val mode = peer.scratch.resolve("route-mode")
            val refused = mapOf("team" to "wrong")
            publishTerminalPeerMode(mode, "offline")
            peer.stopServer()
            awaitTerminalPeerState(local, "unreachable")
            assertLabelError("unavailable") { TerminalLabelRpc.label(local, refused, qualified) }

            peer.connect().use { assertTrue(it.callJson(1, "hello", """{"generation":1}""").containsKey("result")) }
            peer.withTerminalPeerSession { replacement ->
                assertEquals(saved, TerminalGetRpc.get(replacement, address).labels)
                publishTerminalPeerMode(mode, "generation")
                awaitTerminalPeerState(local, "needs_update")
                val failure = assertLabelError("needs_update") { TerminalLabelRpc.label(local, refused, qualified) }
                assertTrue(failure.message.contains("another protocol generation"), failure.message)
                assertEquals(saved, TerminalGetRpc.get(replacement, address).labels)
            }

            publishTerminalPeerMode(mode, "normal")
            awaitTerminalPeerState(local, "connected")
            assertEquals(saved, TerminalGetRpc.get(local, qualified).labels)
            assertEquals(emptyMap(), TerminalLabelRpc.label(local, mapOf("team" to ""), qualified).labels)
        }

    @Test
    fun labelReportsNeedsUpdateWhenConnectedPeerLacksMethod() =
        withLabelCore { core, session ->
            val script = core.scratch.resolve("missing-method.py")
            checkNotNull(javaClass.getResourceAsStream("/doc-missing-peer.py")).use { Files.copy(it, script) }
            connectTerminalPeer(session, "python3 -I ${quotePeerCommand(script.toString())}")
            val failure =
                assertLabelError("needs_update") {
                    TerminalLabelRpc.label(session, mapOf("team" to "ops"), "$TERMINAL_PEER/t1")
                }
            assertEquals("$TERMINAL_PEER's hc is older and has no terminal.label", failure.message)
            assertEquals(JsonPrimitive("hc machine update $TERMINAL_PEER"), failure.data?.jsonObject?.get("hint"))
        }
}

private fun withLabelCore(test: suspend (PinnedCoreFixture, HerdrSession) -> Unit) =
    PinnedCoreFixture.start().use { core ->
        runBlocking {
            withTimeout(20_000) {
                core.withTerminalPeerSession { session -> test(core, session) }
            }
        }
    }

private suspend fun HerdrSession.startWorker(): String =
    TerminalRunRpc
        .run(this, argv = Optional.Value(listOf("sleep", "60")), name = OptionalNullable.Value("worker"))
        .address

private suspend fun assertSaveFailure(action: suspend () -> Unit) {
    val failure = assertLabelError("unavailable", action = action)
    assertTrue(failure.message.startsWith("cannot save terminals:"), failure.message)
    assertTrue(failure.message.endsWith("the operation may already have completed"), failure.message)
    assertEquals(JsonPrimitive("check the terminal and disk before retrying"), failure.data?.jsonObject?.get("hint"))
}

private suspend fun assertLabelError(
    kind: String,
    code: Int = -32000,
    action: suspend () -> Unit,
): RpcException {
    val failure = assertFailsWith<RpcException> { action() }
    assertEquals(code, failure.code, failure.message)
    assertEquals(JsonPrimitive(kind), failure.data?.jsonObject?.get("kind"), failure.message)
    return failure
}
