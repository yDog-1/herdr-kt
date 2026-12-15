package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.Children
import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PinnedCoreTerminalQueryTest {
    @Test
    fun getResolvesNamesAndReportsMissingTargets() =
        withCore { session ->
            val argv = listOf("sleep", "60")
            val labels = mapOf("team" to "ops")
            val run =
                TerminalRunRpc.run(
                    session,
                    argv = Optional.Value(argv),
                    name = OptionalNullable.Value("worker"),
                    labels = Optional.Value(labels),
                )
            val live = TerminalGetRpc.get(session, "worker", OptionalNullable.Null)
            assertEquals(run.address, live.address)
            assertEquals(OptionalNullable.Value("worker"), live.name)
            assertEquals("live", live.state)
            assertEquals(argv, live.argv)
            assertEquals(labels, live.labels)
            assertEquals(run.address, TerminalGetRpc.get(session, run.address).address)

            assertRpcError(-32000, "not_found") { TerminalGetRpc.get(session, "no-such-terminal") }
            assertRpcError(-32000, "machine_unknown") { TerminalGetRpc.get(session, "no-such-machine/t7") }
            val self = HelloRpc.result(session).core.name
            assertRpcError(-32000, "not_found") { TerminalGetRpc.get(session, "$self/t7") }
            session
                .assertInvalidParams(
                    "terminal.get",
                    "{}",
                    """{"terminal":7}""",
                    """{"terminal":null}""",
                    """{"terminal":"worker","caller":false}""",
                )
            assertEquals(run.address, TerminalGetRpc.get(session, "worker").address)
        }

    @Test
    fun getOnlyAcknowledgesChildNewsForItsParent() =
        withCore { session ->
            val parent = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "60"))).address
            val seen = runChild(session, parent, 3)
            val unseen = runChild(session, parent, 5)
            awaitFinished(session, seen)
            awaitFinished(session, unseen)

            val readByParent = TerminalGetRpc.get(session, seen, OptionalNullable.Value(parent))
            assertEquals("finished", readByParent.state)
            assertEquals(OptionalNullable.Value("exited"), readByParent.reason)
            assertEquals(OptionalNullable.Value(3), readByParent.exitCode)
            assertEquals(OptionalNullable.Value(parent), readByParent.parent)
            val readBySibling = TerminalGetRpc.get(session, unseen, OptionalNullable.Value(seen))
            assertEquals(OptionalNullable.Value(5), readBySibling.exitCode)

            val news =
                TerminalWaitRpc.wait(
                    session,
                    caller = OptionalNullable.Value(parent),
                    children = OptionalNullable.Value(Children.Any),
                    timeout = OptionalNullable.Value(2.0),
                )
            assertEquals("children", news.reason)
            assertEquals(listOf(unseen), news.children.map { it.terminal })
            assertEquals(OptionalNullable.Value(5), news.children.single().exitCode)
        }

    @Test
    fun listFiltersLiveAndFinishedAndCountsOnlyHiddenMatches() =
        withCore { session ->
            assertEquals(emptyList(), TerminalListRpc.list(session).terminals)
            val matching = mapOf("team" to "ops", "scope" to "night")
            val other = mapOf("team" to "ops", "scope" to "day")
            val live = runLabeled(session, listOf("sleep", "60"), matching)
            val liveOther = runLabeled(session, listOf("sleep", "60"), other)
            val finished = runLabeled(session, listOf("sh", "-c", "exit 7"), matching)
            val finishedOther = runLabeled(session, listOf("sh", "-c", "exit 8"), other)
            awaitFinished(session, finished)
            awaitFinished(session, finishedOther)

            val defaults = TerminalListRpc.list(session)
            assertEquals(setOf(live, liveOther), defaults.terminals.map { it.address }.toSet())
            assertEquals(2uL, defaults.hiddenFinished)
            assertTrue(defaults.machines.isEmpty())
            val explicit = TerminalListRpc.list(session, Optional.Value(false), Optional.Value(emptyMap()))
            assertEquals(defaults.terminals.map { it.address }, explicit.terminals.map { it.address })
            assertEquals(defaults.hiddenFinished, explicit.hiddenFinished)

            val filtered = TerminalListRpc.list(session, labels = Optional.Value(matching))
            assertEquals(listOf(live), filtered.terminals.map { it.address })
            assertEquals(matching, filtered.terminals.single().labels)
            assertEquals("live", filtered.terminals.single().state)
            assertEquals(1uL, filtered.hiddenFinished)

            val allMatches = TerminalListRpc.list(session, Optional.Value(true), Optional.Value(matching))
            val states = allMatches.terminals.associate { it.address to it.state }
            assertEquals(mapOf(live to "live", finished to "finished"), states)
            assertEquals(OptionalNullable.Value(7), allMatches.terminals.single { it.address == finished }.exitCode)
            assertEquals(0uL, allMatches.hiddenFinished)
            val all = TerminalListRpc.list(session, all = Optional.Value(true))
            assertEquals(setOf(live, liveOther, finished, finishedOther), all.terminals.map { it.address }.toSet())
            assertEquals(0uL, all.hiddenFinished)
            val noMatch = TerminalListRpc.list(session, labels = Optional.Value(mapOf("team" to "missing")))
            assertTrue(noMatch.terminals.isEmpty())
            assertEquals(0uL, noMatch.hiddenFinished)
        }

    @Test
    fun listRejectsMalformedFiltersWithoutClosingTheSession() =
        withCore { session ->
            session.assertInvalidParams(
                "terminal.list",
                """{"all":null}""",
                """{"all":"true"}""",
                """{"labels":null}""",
                """{"labels":[]}""",
                """{"labels":{"team":7}}""",
            )
            val list = TerminalListRpc.list(session)
            assertTrue(list.terminals.isEmpty())
            assertTrue(list.machines.isEmpty())
            assertEquals(0uL, list.hiddenFinished)
        }

    private suspend fun runChild(
        session: HerdrSession,
        parent: String,
        exit: Int,
    ): String =
        TerminalRunRpc
            .run(
                session,
                argv = Optional.Value(listOf("sh", "-c", "exit $exit")),
                parent = OptionalNullable.Value(parent),
                noNotify = Optional.Value(true),
            ).address

    private suspend fun runLabeled(
        session: HerdrSession,
        argv: List<String>,
        labels: Map<String, String>,
    ): String = TerminalRunRpc.run(session, argv = Optional.Value(argv), labels = Optional.Value(labels)).address

    private suspend fun awaitFinished(
        session: HerdrSession,
        address: String,
    ) = withTimeout(10_000) {
        while (TerminalGetRpc.get(session, address).state != "finished") delay(20)
    }

    private suspend fun HerdrSession.assertInvalidParams(
        method: String,
        vararg params: String,
    ) {
        for (value in params) {
            assertRpcError(-32602, "invalid_params") { call(method, Json.parseToJsonElement(value).jsonObject) }
        }
    }

    private suspend fun assertRpcError(
        code: Int,
        kind: String,
        call: suspend () -> Unit,
    ) {
        val error = assertFailsWith<RpcException> { call() }
        assertEquals(code, error.code)
        assertEquals(
            kind,
            error.data
                ?.jsonObject
                ?.getValue("kind")
                ?.jsonPrimitive
                ?.content,
        )
    }

    private fun withCore(block: suspend (HerdrSession) -> Unit) {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(30_000) {
                    val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                    try {
                        block(session)
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }
}
