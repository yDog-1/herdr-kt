package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.rpc.generated.CoreInfo
import jp.ydog.herdr.kt.rpc.generated.ExecResult
import jp.ydog.herdr.kt.rpc.generated.HolderInfo
import jp.ydog.herdr.kt.rpc.generated.Machine
import jp.ydog.herdr.kt.rpc.generated.MachineAddRpc
import jp.ydog.herdr.kt.rpc.generated.MachineConnectRpc
import jp.ydog.herdr.kt.rpc.generated.MachineExecRpc
import jp.ydog.herdr.kt.rpc.generated.MachineListResult
import jp.ydog.herdr.kt.rpc.generated.MachineListRpc
import jp.ydog.herdr.kt.rpc.generated.MachineRenameRpc
import jp.ydog.herdr.kt.rpc.generated.MachineRmRpc
import jp.ydog.herdr.kt.rpc.generated.MachineView
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.RemoveResult
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.rpc.generated.StatusResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MachinePayloadContractTest {
    private val fixtures =
        parse(checkNotNull(javaClass.getResource("/contracts/machine-rpc.json")).readText()).jsonObject
    private val nil = OptionalNullable.Null
    private val peer = Machine("peer", "box", "id-a", "remote", "0.1.23")
    private val connected = MachineView("peer", "box", "id-a", "remote", "0.1.23", "connected")
    private val notVia = Optional.Value(false)
    private val via = Optional.Value(true)
    private val route = "/fixture/route"
    private val work = OptionalNullable.Value("work")
    private val runner = OptionalNullable.Value("runner")
    private val routed =
        peer.copy(
            target = route,
            session = work,
            keepsRunningAfterLogout = OptionalNullable.Value(true),
            logoutLingerUser = runner,
            temporary = via,
            via = via,
            additionalProperties = extension("""{"tags":[null,"café"]}"""),
        )
    private val unreachable =
        connected.copy(
            target = route,
            state = "unreachable",
            session = work,
            keepsRunningAfterLogout = OptionalNullable.Value(false),
            logoutLingerUser = runner,
            sinceMs = OptionalNullable.Value(ULong.MAX_VALUE),
            why = OptionalNullable.Value("pipe closed"),
            temporary = via,
            via = via,
            additionalProperties = extension("[true,null]"),
        )

    @Test
    fun machineAddPayload() =
        contract("machine.add", { MachineAddRpc.add(it) }) {
            verify("omitted", peer) { MachineAddRpc.add(it) }
            val withNulls =
                peer.copy(
                    session = nil,
                    keepsRunningAfterLogout = nil,
                    logoutLingerUser = nil,
                    temporary = notVia,
                    via = notVia,
                )
            verify("nulls", withNulls) { MachineAddRpc.add(it, nil, nil, nil, notVia, nil) }
            val target = "fixture@127.0.0.1:2222"
            verify("target", peer.copy(name = "127.0.0.1", target = "ssh://$target")) {
                MachineAddRpc.add(it, target = OptionalNullable.Value(target))
            }
            verify("via", routed) {
                MachineAddRpc.add(
                    it,
                    name = OptionalNullable.Value("peer"),
                    sessionName = work,
                    temporary = via,
                    via = OptionalNullable.Value(route),
                )
            }
        }

    @Test
    fun machineConnectPayload() =
        contract("machine.connect", { MachineConnectRpc.connect(it, "peer") }) {
            verify("omitted", connected) { MachineConnectRpc.connect(it, "peer") }
            val withNulls =
                connected.copy(
                    state = "connecting",
                    session = nil,
                    keepsRunningAfterLogout = nil,
                    logoutLingerUser = nil,
                    sinceMs = nil,
                    why = nil,
                    temporary = notVia,
                    via = notVia,
                )
            verify("nulls", withNulls) { MachineConnectRpc.connect(it, "peer") }
            verify("unreachable", unreachable) { MachineConnectRpc.connect(it, "peer") }
            verify("futureState", connected.copy(state = "future", sinceMs = OptionalNullable.Value(0u))) {
                MachineConnectRpc.connect(it, "peer")
            }
        }

    @Test
    fun machineExecPayload() =
        contract("machine.exec", { MachineExecRpc.exec(it) }) {
            verify("omitted", ExecResult("", "", false, false, 0u)) { MachineExecRpc.exec(it) }
            verify("nulls", ExecResult("", "", false, false, 1u, nil, nil)) {
                MachineExecRpc.exec(
                    it,
                    Optional.Value(emptyList()),
                    nil,
                    Optional.Value(emptyMap()),
                    nil,
                    nil,
                    nil,
                    nil,
                )
            }
            val captured =
                ExecResult(
                    "AAD/",
                    "ZQo=",
                    true,
                    false,
                    ULong.MAX_VALUE,
                    OptionalNullable.Value(Int.MAX_VALUE),
                    nil,
                    extension("""[{"ok":true}]"""),
                )
            verify("argv", captured) {
                MachineExecRpc.exec(
                    it,
                    argv = Optional.Value(listOf("/fixture/program", "a b", "café", "")),
                    cwd = work,
                    env = Optional.Value(mapOf("A" to "café", "EMPTY" to "")),
                    input = OptionalNullable.Value("AAD/"),
                    on = OptionalNullable.Value("peer"),
                    timeout = OptionalNullable.Value(0.25),
                )
            }
            val line = OptionalNullable.Value("printf x")
            verify("line", ExecResult("eA==", "", false, true, 600000u, nil, OptionalNullable.Value(Int.MIN_VALUE))) {
                MachineExecRpc.exec(it, line = line, timeout = OptionalNullable.Value(600.0))
            }
            val minimum = OptionalNullable.Value(Int.MIN_VALUE)
            val maximum = OptionalNullable.Value(Int.MAX_VALUE)
            verify("zeroTimeout", ExecResult("eA==", "", false, false, 0u, minimum, maximum)) {
                MachineExecRpc.exec(it, line = line, timeout = OptionalNullable.Value(0.0))
            }
        }

    @Test
    fun machineListPayload() =
        contract("machine.list", MachineListRpc::list) {
            verify("omitted", MachineListResult(emptyList()), MachineListRpc::list)
            val trace = mapOf("trace" to parse("""{"steps":[]}"""))
            val populated = MachineListResult(listOf(connected, unreachable), trace)
            verify("populated", populated, MachineListRpc::list)
        }

    @Test
    fun machineRenamePayload() =
        contract("machine.rename", { MachineRenameRpc.rename(it, "peer", "renamed") }) {
            val renamed = peer.copy(name = "renamed")
            verify("omitted", renamed) { MachineRenameRpc.rename(it, "peer", "renamed") }
            val withNulls =
                renamed.copy(
                    session = nil,
                    keepsRunningAfterLogout = nil,
                    logoutLingerUser = nil,
                    temporary = notVia,
                    via = notVia,
                )
            verify("nulls", withNulls) { MachineRenameRpc.rename(it, "renamed", "renamed") }
            verify("via", routed.copy(name = "renamed")) { MachineRenameRpc.rename(it, "peer", "renamed") }
        }

    @Test
    fun machineRmPayload() =
        contract("machine.rm", { MachineRmRpc.rm(it, "peer") }) {
            verify("omitted", RemoveResult("peer")) { MachineRmRpc.rm(it, "peer") }
            val removed = RemoveResult("renamed", mapOf("keep" to parse("""{"terminals":["t1",null]}""")))
            verify("extension", removed) { MachineRmRpc.rm(it, "renamed") }
        }

    @Test
    fun serverStatusPayload() =
        contract("server.status", ServerStatusRpc::status) {
            val minimal = StatusResult(CoreInfo("core-a", "host"), "0.1.23", 1u, 0u, emptyList(), 0u, 0u)
            verify("omitted", minimal, ServerStatusRpc::status)
            val withNulls =
                minimal.copy(
                    pid = 0u,
                    holder = nil,
                    installedBy = nil,
                    keepsRunningAfterLogout = nil,
                    logoutLingerUser = nil,
                )
            verify("nulls", withNulls, ServerStatusRpc::status)
            val current = HolderInfo(UInt.MAX_VALUE, "new", true, ULong.MAX_VALUE, extension("false"))
            val full =
                StatusResult(
                    core = CoreInfo("core-a", "host", mapOf("labels" to parse("""["a",null]"""))),
                    version = "0.1.23",
                    pid = UInt.MAX_VALUE,
                    uptimeMs = ULong.MAX_VALUE,
                    holders = listOf(current, HolderInfo(0u, "old", false, 0u)),
                    live = ULong.MAX_VALUE,
                    finished = ULong.MAX_VALUE,
                    holder = OptionalNullable.Value(current),
                    installedBy = OptionalNullable.Value("nix"),
                    keepsRunningAfterLogout = OptionalNullable.Value(true),
                    logoutLingerUser = runner,
                    additionalProperties = extension("[null]"),
                )
            verify("full", full, ServerStatusRpc::status)
        }

    private fun <T> contract(
        method: String,
        callMinimal: suspend (HerdrSession) -> T,
        verify: suspend Contract<T>.() -> Unit,
    ) = runBlocking {
        val row = fixtures.getValue(method).jsonObject
        val contract = Contract<T>(method, row.getValue("valid").jsonObject)
        contract.verify()
        contract.reject(invalidResults(method), callMinimal)
    }

    private fun invalidResults(method: String): List<JsonElement> {
        val row = fixtures.getValue(method).jsonObject
        val baseline =
            row
                .getValue("valid")
                .jsonObject
                .getValue("omitted")
                .jsonObject
                .getValue("result")
                .jsonObject
        val overrides = row.getValue("invalidResults").jsonArray
        val extra =
            if (method == "machine.connect" || method == "machine.rename") {
                fixtures
                    .getValue("machine.add")
                    .jsonObject
                    .getValue("invalidResults")
                    .jsonArray
            } else {
                emptyList()
            }
        val invalid =
            baseline.keys.map { JsonObject(baseline - it) } +
                (overrides + extra).map { if (it is JsonObject) JsonObject(baseline + it) else it }
        return if (method == "machine.list") {
            invalid + invalidResults("machine.connect").map { JsonObject(mapOf("machines" to JsonArray(listOf(it)))) }
        } else {
            invalid
        }
    }

    private fun extension(json: String) = mapOf("extension" to parse(json))

    private fun parse(json: String) = Json.parseToJsonElement(json)

    private class Contract<T>(
        private val method: String,
        private val valid: JsonObject,
    ) {
        private val visited = mutableSetOf<String>()

        suspend fun verify(
            id: String,
            expected: T,
            call: suspend (HerdrSession) -> T,
        ) {
            assertTrue(visited.add(id), "duplicate $method/$id")
            val case = valid.getValue(id).jsonObject
            reply(case.getValue("params"), case.getValue("result")) { session ->
                assertEquals(expected, call(session), "$method/$id")
            }
        }

        suspend fun reject(
            results: List<JsonElement>,
            call: suspend (HerdrSession) -> T,
        ) {
            assertEquals(valid.keys, visited, "$method positive case coverage")
            val params = valid.getValue("omitted").jsonObject.getValue("params")
            for (bad in results) {
                reply(params, bad) { session ->
                    assertFailsWith<IllegalArgumentException>("$method accepted $bad") { call(session) }
                }
            }
        }

        private suspend fun reply(
            params: JsonElement,
            result: JsonElement,
            call: suspend (HerdrSession) -> Unit,
        ) {
            val transport =
                ScriptedTransport { request, _ ->
                    val id = request.getValue("id").jsonPrimitive.long
                    if (request.getValue("method") == JsonPrimitive("hello")) {
                        plainResult(id, helloResult())
                    } else {
                        val expected = """{"jsonrpc":"2.0","id":$id,"method":"$method","params":$params}"""
                        assertEquals(Json.parseToJsonElement(expected), request)
                        plainResult(id, result.toString())
                    }
                }
            val session = HerdrSession.connect(transport)
            try {
                call(session)
            } finally {
                session.close()
            }
        }
    }
}
