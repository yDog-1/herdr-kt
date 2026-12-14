package jp.ydog.herdr.kt.rpc

import jp.ydog.herdr.kt.rpc.generated.WaitResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import java.nio.file.Path
import kotlin.reflect.full.primaryConstructor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WaitModelContractTest {
    private val schema =
        Json
            .parseToJsonElement(Files.readString(Path.of("schema/hc.openrpc.json")))
            .jsonObject
            .getValue("components")
            .jsonObject
            .getValue("schemas")
            .jsonObject
            .getValue("WaitResult")
            .jsonObject

    private val fields =
        checkNotNull(WaitResult::class.primaryConstructor).parameters.associate { parameter ->
            val name = checkNotNull(parameter.name)
            name to DeclaredParam(name, parameter.type.render(), parameter.isOptional)
        }

    @Test
    fun recursiveResultDeclarationMatchesPinnedSchema() {
        val violations = modelViolations("WaitResult", schema, fields)
        assertEquals(emptyList(), violations, violations.joinToString("\n"))
    }

    @Test
    fun detectsMissingWrongTypeAndDefault() {
        for (changed in listOf(
            fields - "children",
            fields + ("children" to fields.getValue("children").copy(type = "List<String>")),
            fields + ("children" to fields.getValue("children").copy(hasDefault = true)),
        )) {
            val violations = modelViolations("WaitResult", schema, changed)
            assertTrue(violations.any { "children" in it }, violations.toString())
        }
    }
}
