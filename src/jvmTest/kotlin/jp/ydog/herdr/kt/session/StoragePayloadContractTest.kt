package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.rpc.generated.DocGetResult
import jp.ydog.herdr.kt.rpc.generated.DocGetRpc
import jp.ydog.herdr.kt.rpc.generated.DocSetResult
import jp.ydog.herdr.kt.rpc.generated.DocSetRpc
import jp.ydog.herdr.kt.rpc.generated.Edit
import jp.ydog.herdr.kt.rpc.generated.FileEditRpc
import jp.ydog.herdr.kt.rpc.generated.FileReadResult
import jp.ydog.herdr.kt.rpc.generated.FileReadRpc
import jp.ydog.herdr.kt.rpc.generated.FileResult
import jp.ydog.herdr.kt.rpc.generated.FileWriteRpc
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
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

class StoragePayloadContractTest {
    private val fixtures =
        json(checkNotNull(javaClass.getResource("/contracts/storage-rpc.json")).readText()).jsonObject
    private val peer = OptionalNullable.Value("peer")
    private val cwd = OptionalNullable.Value("/work")
    private val nil = OptionalNullable.Null
    private val nested = json("""{"items":[1,true,null]}""")
    private val notes = "notes.txt"
    private val absoluteNotes = "/work/notes.txt"
    private val edits = listOf(Edit("a", "b"))

    @Test
    fun docGetPayload() =
        contract("doc.get", { DocGetRpc.get(it, "notes") }) {
            verify("omitted", DocGetResult(JsonNull, 0u)) { DocGetRpc.get(it, "notes") }
            verify("explicitNull", DocGetResult(JsonPrimitive(false), 3u)) { DocGetRpc.get(it, "notes", nil) }
            val opaque = json("""{"nested":[1,true,null,{"address":"t3"}]}""")
            verify("remote", DocGetResult(opaque, ULong.MAX_VALUE, mapOf("extension" to json("[null]")))) {
                DocGetRpc.get(it, "notes", peer)
            }
            verify("array", DocGetResult(json("""["café",{"active":false}]"""), 2u)) { DocGetRpc.get(it, "array") }
            verify("number", DocGetResult(JsonPrimitive(-12.5), 4u)) { DocGetRpc.get(it, "number") }
            verify("string", DocGetResult(JsonPrimitive("café"), 5u)) { DocGetRpc.get(it, "string") }
        }

    @Test
    fun docSetPayload() =
        contract("doc.set", { DocSetRpc.set(it, "notes", nested, 0u) }) {
            verify("omitted", DocSetResult(1u)) { DocSetRpc.set(it, "notes", nested, 0u) }
            verify("explicitNull", DocSetResult(2u)) { DocSetRpc.set(it, "notes", JsonNull, 1u, nil) }
            verify("remote", DocSetResult(ULong.MAX_VALUE, mapOf("extension" to json("""{"ok":true}""")))) {
                DocSetRpc.set(it, "notes", json("""["x",{"active":false}]"""), ULong.MAX_VALUE - 1u, peer)
            }
            verify("maxVersion", DocSetResult(0u)) { DocSetRpc.set(it, "notes", JsonPrimitive(false), ULong.MAX_VALUE) }
            verify("number", DocSetResult(3u)) { DocSetRpc.set(it, "notes", JsonPrimitive(-12.5), 2u) }
            verify("string", DocSetResult(4u)) { DocSetRpc.set(it, "notes", JsonPrimitive("café"), 3u) }
        }

    @Test
    fun fileReadPayload() =
        contract("file.read", { FileReadRpc.read(it, notes) }) {
            verify("omitted", FileReadResult("a\n", 1u, 1u, 1u)) { FileReadRpc.read(it, notes) }
            verify("explicitNull", FileReadResult("", 1u, 0u, 0u)) {
                FileReadRpc.read(it, notes, cwd = nil, limit = nil, offset = nil, on = nil)
            }
            val remoteResult = FileReadResult("café\nd\n", 3u, 4u, 5u, mapOf("extension" to json("""{"lines":[]}""")))
            verify("remote", remoteResult) {
                FileReadRpc.read(
                    it,
                    notes,
                    cwd,
                    limit = OptionalNullable.Value(2u),
                    offset = OptionalNullable.Value(3u),
                    on = peer,
                )
            }
            verify("zeroLimit", FileReadResult("", 1u, 0u, 3u)) {
                FileReadRpc.read(it, notes, limit = OptionalNullable.Value(0u), offset = OptionalNullable.Value(1u))
            }
            val max = ULong.MAX_VALUE
            verify("unsignedBounds", FileReadResult("", max - 2u, max - 1u, max)) {
                FileReadRpc.read(it, notes, limit = OptionalNullable.Value(max), offset = OptionalNullable.Value(0u))
            }
            verify("maxOffset", FileReadResult("x", 0u, 0u, 0u)) {
                FileReadRpc.read(it, notes, offset = OptionalNullable.Value(max))
            }
        }

    @Test
    fun fileWritePayload() =
        contract("file.write", { FileWriteRpc.write(it, "AAH/", notes) }) {
            verify("omitted", FileResult(absoluteNotes, 3u)) { FileWriteRpc.write(it, "AAH/", notes) }
            verify("explicitNull", FileResult(absoluteNotes, 0u)) {
                FileWriteRpc.write(it, "", absoluteNotes, nil, nil)
            }
            verify("remote", FileResult(absoluteNotes, ULong.MAX_VALUE, mapOf("extension" to json("[1,null]")))) {
                FileWriteRpc.write(it, "YQ==", notes, cwd, peer)
            }
        }

    @Test
    fun fileEditPayload() =
        contract("file.edit", { FileEditRpc.edit(it, edits, notes) }) {
            verify("omitted", FileResult(absoluteNotes, 1u)) { FileEditRpc.edit(it, edits, notes) }
            verify("explicitNull", FileResult(absoluteNotes, 0u)) {
                FileEditRpc.edit(it, listOf(Edit("a", "")), absoluteNotes, nil, nil)
            }
            val remoteEdits =
                listOf(
                    Edit("a\n", "café\n"),
                    Edit("b", "a", mapOf("extension" to json("""{"ok":true}"""))),
                )
            verify("remote", FileResult(absoluteNotes, ULong.MAX_VALUE, mapOf("extension" to JsonNull))) {
                FileEditRpc.edit(it, remoteEdits, notes, cwd, peer)
            }
            verify("emptyEdits", FileResult(absoluteNotes, 2u)) { FileEditRpc.edit(it, emptyList(), notes) }
            verify("emptyOld", FileResult(absoluteNotes, 3u)) { FileEditRpc.edit(it, listOf(Edit("", "a")), notes) }
        }

    private fun <T> contract(
        method: String,
        callMinimal: suspend (HerdrSession) -> T,
        verify: suspend StorageContract<T>.() -> Unit,
    ) = runBlocking {
        val contract = StorageContract<T>(method, fixtures.getValue(method).jsonObject)
        contract.verify()
        contract.checkInvalidResults(callMinimal)
    }
}

private class StorageContract<T>(
    private val method: String,
    private val fixture: JsonObject,
) {
    private val valid = fixture.getValue("valid").jsonObject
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

    suspend fun checkInvalidResults(call: suspend (HerdrSession) -> T) {
        assertEquals(valid.keys, visited, "$method positive case coverage")
        val base = valid.getValue("omitted").jsonObject
        val result = base.getValue("result").jsonObject
        val missing = result.keys.map { JsonObject(result - it) }
        val malformed =
            fixture.getValue("invalidResults").jsonArray.map {
                if (it is JsonObject) JsonObject(result + it) else it
            }
        for (bad in missing + malformed) {
            reply(base.getValue("params"), bad) { session ->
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
                    assertEquals(
                        json("""{"jsonrpc":"2.0","id":$id,"method":"$method","params":$params}"""),
                        request,
                    )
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

private fun json(text: String): JsonElement = Json.parseToJsonElement(text)
