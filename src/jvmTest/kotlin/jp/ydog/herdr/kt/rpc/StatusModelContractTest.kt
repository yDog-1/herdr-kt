package jp.ydog.herdr.kt.rpc

import jp.ydog.herdr.kt.rpc.generated.StatusResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.reflect.full.primaryConstructor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StatusModelContractTest {
    @Test
    fun statusResultFieldsMatchPinnedSchema() {
        val violations = modelViolations("StatusResult", schema(), fields())
        assertEquals(emptyList(), violations, violations.joinToString("\n"))
    }

    @Test
    fun detectsMissingAndIncorrectFields() {
        val fields = fields()
        val missing = modelViolations("StatusResult", schema(), fields - "pid")
        assertTrue(missing.any { "pid" in it }, missing.toString())
        val wrongType =
            modelViolations("StatusResult", schema(), fields + ("pid" to fields.getValue("pid").copy(type = "String")))
        assertTrue(wrongType.any { "pid" in it }, wrongType.toString())
        val wrongDefault =
            modelViolations(
                "StatusResult",
                schema(),
                fields + ("pid" to fields.getValue("pid").copy(hasDefault = true)),
            )
        assertTrue(wrongDefault.any { "pid" in it }, wrongDefault.toString())
    }

    private fun schema(): JsonObject =
        Json
            .parseToJsonElement(Files.readString(Path.of("schema/hc.openrpc.json")))
            .jsonObject
            .getValue("components")
            .jsonObject
            .getValue("schemas")
            .jsonObject
            .getValue("StatusResult")
            .jsonObject

    private fun fields(): Map<String, DeclaredParam> =
        checkNotNull(StatusResult::class.primaryConstructor).parameters.associate { parameter ->
            val name = checkNotNull(parameter.name)
            name to DeclaredParam(name, parameter.type.render(), parameter.isOptional)
        }
}

internal fun modelViolations(
    modelName: String,
    schema: JsonObject,
    fields: Map<String, DeclaredParam>,
): List<String> {
    val required =
        schema
            .getValue("required")
            .jsonArray
            .map { it.jsonPrimitive.content }
            .toSet()
    val properties = schema.getValue("properties").jsonObject
    val expectedNames = mutableSetOf("additionalProperties")
    val violations = mutableListOf<String>()
    for ((wireName, property) in properties) {
        val name = checkNotNull(kotlinParamName(wireName))
        expectedNames += name
        val type = expectedParamType(property.jsonObject, "$modelName.$wireName", wireName in required)
        val field = fields[name]
        if (field == null) {
            violations += "$modelName missing field $name"
        } else {
            if (field.type != type) violations += "$modelName field $name is ${field.type}, expected $type"
            if (field.hasDefault == (wireName in required)) violations += "$modelName field $name has wrong default"
        }
    }
    for (name in fields.keys - expectedNames) violations += "$modelName has unexpected field $name"
    return violations
}
