package jp.ydog.herdr.kt.rpc

import jp.ydog.herdr.kt.session.HerdrSession
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * RPC-02: the public typed surface must match the pinned schema method for
 * method, with the same wire names, parameters, and result types.
 */
class RpcSurfaceContractTest {
    @Test
    fun everyPinnedMethodHasItsTypedPublicBinding() {
        val violations = violationsFor(pinnedSchema(), compiledRpcSurface())
        assertEquals(emptyList(), violations, violations.joinToString("\n"))
    }

    @Test
    fun detectsMissingTypedBinding() {
        val actual = compiledRpcSurface()
        val violations =
            violationsFor(pinnedSchema(), actual.copy(declarations = actual.declarations - "TerminalGetRpc"))
        assertViolation(violations, "TerminalGetRpc", "terminal.get")
    }

    @Test
    fun detectsWrongWireName() {
        val actual = compiledRpcSurface()
        val declared = actual.declaration("TerminalGetRpc").copy(wireNames = setOf("terminal.fetch"))
        val violations = violationsFor(pinnedSchema(), actual.withDeclaration(declared))
        assertViolation(violations, "TerminalGetRpc", "terminal.get")
        assertViolation(violations, "TerminalGetRpc", "terminal.fetch")
    }

    @Test
    fun detectsWrongParameterType() {
        val violations =
            violationsFor(
                pinnedSchema(),
                compiledRpcSurface().withCallable("TerminalGetRpc") { callable ->
                    callable.copy(
                        params = callable.params.map { if (it.name == "terminal") it.copy(type = "ULong") else it },
                    )
                },
            )
        assertViolation(violations, "terminal.get", "parameter terminal")
    }

    @Test
    fun detectsMissingParameterDefault() {
        val violations =
            violationsFor(
                pinnedSchema(),
                compiledRpcSurface().withCallable("TerminalGetRpc") { callable ->
                    callable.copy(
                        params = callable.params.map { if (it.name == "caller") it.copy(hasDefault = false) else it },
                    )
                },
            )
        assertViolation(violations, "terminal.get", "parameter caller")
    }

    @Test
    fun detectsWrongResultType() {
        val violations =
            violationsFor(
                pinnedSchema(),
                compiledRpcSurface().withCallable("ServerStatusRpc") { callable ->
                    callable.copy(resultType = "StopResult")
                },
            )
        assertViolation(violations, "server.status", "StopResult")
    }

    @Test
    fun detectsUnexpectedPublicBinding() {
        val actual = compiledRpcSurface()
        val stray = actual.declaration("TerminalGetRpc").copy(objectName = "TerminalFetchRpc")
        val violations = violationsFor(pinnedSchema(), actual.withDeclaration(stray))
        assertViolation(violations, "TerminalFetchRpc", "not a pinned schema method")
    }

    @Test
    fun detectsNewPinnedMethodWithoutABinding() {
        val extended = schemaWithMethods { methods -> methods + unpinnedMethod() }
        val violations = violationsFor(extended, compiledRpcSurface())
        assertViolation(violations, "TerminalFetchRpc", "terminal.fetch")
    }

    @Test
    fun rejectsEmptyOrCorruptSchema() {
        assertViolation(expectedRpcSurface("not a document").violations, "not valid JSON")
        assertViolation(expectedRpcSurface("{}").violations, "methods")
        assertViolation(expectedRpcSurface("""{"methods":[]}""").violations, "no methods")
    }

    @Test
    fun rejectsDuplicatePinnedMethodName() {
        val duplicated = schemaWithMethods { methods -> methods + methods.first { it.named("terminal.get") } }
        assertViolation(expectedRpcSurface(duplicated).violations, "duplicate pinned method name", "terminal.get")
    }

    @Test
    fun detectsReorderedParameters() {
        val violations =
            violationsFor(
                pinnedSchema(),
                compiledRpcSurface().withCallable("TerminalGetRpc") { callable ->
                    callable.copy(params = callable.params.reversed())
                },
            )
        assertViolation(violations, "terminal.get", "declares parameters")
    }

    @Test
    fun detectsUnexpectedPublicFunction() {
        val actual = compiledRpcSurface()
        val declared = actual.declaration("TerminalGetRpc")
        val violations =
            violationsFor(
                pinnedSchema(),
                actual.withDeclaration(declared.copy(otherFunctions = declared.otherFunctions + "convenience")),
            )
        assertViolation(violations, "TerminalGetRpc", "convenience")
    }

    @Test
    fun detectsCallableThatSkipsTheSession() {
        val violations =
            violationsFor(
                pinnedSchema(),
                compiledRpcSurface().withCallable("TerminalGetRpc") { callable ->
                    callable.copy(takesSession = false)
                },
            )
        assertViolation(violations, "TerminalGetRpc", "does not take a HerdrSession")
    }

    @Test
    fun detectsHelloGainingACallable() {
        val actual = compiledRpcSurface()
        val callable = checkNotNull(actual.declaration("TerminalGetRpc").callable)
        val hello = actual.declaration("HelloRpc").copy(callable = callable)
        val violations = violationsFor(pinnedSchema(), actual.withDeclaration(hello))
        assertViolation(violations, "HelloRpc", "hello")
    }

    @Test
    fun detectsAMethodExpectedToBeRefusedButBoundAndUnlisted() {
        val expected = expectedRpcSurface(pinnedSchema())
        val declared = expected.declarations.first { it.method == "events.subscribe" }
        val refused = ExpectedDeclaration.Refused("events.subscribe", declared.objectName)
        val violations =
            compareRpcSurface(
                expected.copy(declarations = expected.declarations - declared + refused),
                compiledRpcSurface(),
            )
        assertViolation(violations, "events.subscribe", "still exposes")
        assertViolation(violations, "events.subscribe", "neither bound nor refused")
    }

    @Test
    fun theSessionRoutesExactlyTheBoundMethodsThatNameAChannel() {
        // A pinned reply that names a channel opens a stream the session must route. When a method
        // stops being refused, this fails until the session's channel table lists it too.
        val fromSchema = channelNamingMethods(pinnedSchema())
        assertEquals(fromSchema - REFUSED_METHODS, HerdrSession.STREAM_METHODS.keys)
    }

    @Test
    fun detectsRefusalOfABoundMethod() {
        val actual = compiledRpcSurface()
        val violations =
            violationsFor(
                pinnedSchema(),
                actual.copy(refusals = actual.refusals + ("terminal.get" to "not wired here")),
            )
        assertViolation(violations, "terminal.get", "not a documented refusal")
    }

    private fun assertViolation(
        violations: List<String>,
        vararg fragments: String,
    ) {
        val rendered = violations.joinToString("\n")
        assertTrue(
            violations.any { violation -> fragments.all { fragment -> fragment in violation } },
            "expected a violation holding $fragments, got:\n$rendered",
        )
    }
}

private fun violationsFor(
    schemaText: String,
    surface: RpcSurface,
): List<String> = compareRpcSurface(expectedRpcSurface(schemaText), surface)

private fun RpcSurface.declaration(objectName: String): DeclaredRpc =
    checkNotNull(declarations[objectName]) { "the compiled surface has no $objectName" }

private fun RpcSurface.withDeclaration(declared: DeclaredRpc): RpcSurface =
    copy(declarations = declarations + (declared.objectName to declared))

private fun RpcSurface.withCallable(
    objectName: String,
    edit: (DeclaredCallable) -> DeclaredCallable,
): RpcSurface {
    val declared = declaration(objectName)
    val callable = checkNotNull(declared.callable) { "$objectName declares no callable function" }
    return withDeclaration(declared.copy(callable = edit(callable)))
}

private fun JsonElement.named(method: String): Boolean = (this as? JsonObject)?.get("name").toString() == "\"$method\""

private fun unpinnedMethod(): JsonElement =
    Json.parseToJsonElement(
        """{"name":"terminal.fetch","params":[],"result":{"schema":{"${'$'}ref":"#/components/schemas/ReadResult"}}}""",
    )

private fun channelNamingMethods(schemaText: String): Set<String> {
    val root = Json.parseToJsonElement(schemaText).jsonObject
    val schemas =
        root
            .getValue("components")
            .jsonObject
            .getValue("schemas")
            .jsonObject
    return root
        .getValue("methods")
        .jsonArray
        .map { element ->
            val method = element.jsonObject
            val result =
                method
                    .getValue("result")
                    .jsonObject
                    .getValue("schema")
                    .jsonObject
            val reference = result["\u0024ref"]?.jsonPrimitive?.content
            val model =
                when {
                    reference == null -> {
                        result
                    }

                    reference.startsWith("#/components/schemas/") -> {
                        schemas.getValue(reference.removePrefix("#/components/schemas/")).jsonObject
                    }

                    // rpc.discover answers with the external OpenRPC meta-schema, which names no channel.
                    else -> {
                        JsonObject(emptyMap())
                    }
                }
            method.getValue("name").jsonPrimitive.content to
                (model["properties"]?.jsonObject?.containsKey("channel") == true)
        }.filter { (_, names) -> names }
        .map { (method, _) -> method }
        .toSet()
}

private fun pinnedSchema(): String {
    val path = Path.of("schema", "hc.openrpc.json")
    check(Files.isRegularFile(path)) {
        "pinned schema is missing at ${path.toAbsolutePath()}; run the tests from the project directory"
    }
    return Files.readString(path)
}

private fun schemaWithMethods(edit: (List<JsonElement>) -> List<JsonElement>): String {
    val root = Json.parseToJsonElement(pinnedSchema()).jsonObject
    val methods = root.getValue("methods").jsonArray.toList()
    return JsonObject(root + ("methods" to JsonArray(edit(methods)))).toString()
}
