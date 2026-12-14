package jp.ydog.herdr.kt.rpc

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.OptionalNullableString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.reflect.KClass
import kotlin.reflect.KProperty1
import kotlin.reflect.KType
import kotlin.reflect.KVisibility
import kotlin.reflect.full.declaredMemberProperties
import kotlin.reflect.full.primaryConstructor
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private const val MODEL_PACKAGE = "jp.ydog.herdr.kt.rpc.generated"
private const val REF_PREFIX = "#/components/schemas/"
private val EXTRA_FIELDS = DeclaredParam("additionalProperties", "Map<String, JsonElement>", hasDefault = true)
private val FIELD_KEYWORDS =
    setOf(
        "type",
        "description",
        "title",
        "format",
        "default",
        "minimum",
        "maximum",
        "minItems",
        "maxItems",
        "\$ref",
        "items",
        "additionalProperties",
        "anyOf",
        "oneOf",
    )

private sealed interface ModelExpectation {
    data class Object(
        val fields: Map<String, DeclaredParam>,
    ) : ModelExpectation

    data class Enum(
        val cases: Set<String>,
    ) : ModelExpectation
}

class ModelContractTest {
    @Test
    fun allPinnedModelDeclarationsMatch() {
        val violations = expectedModels(pinnedComponents()).flatMap { (name, model) -> compareModel(name, model) }
        assertEquals(emptyList(), violations, violations.joinToString("\n"))
    }

    @Test
    fun rejectsMissingReferencesAndUnsupportedShapes() {
        val invalid =
            mapOf(
                "unresolved reference" to """{"${'$'}ref":"#/components/schemas/Missing"}""",
                "unsupported schema keyword" to """{"type":"string","allOf":[]}""",
            )
        for ((reason, field) in invalid) {
            val schema = parseObject("""{"X":{"type":"object","properties":{"x":$field}}}""")
            val failure = assertFailsWith<IllegalArgumentException> { expectedModels(schema) }
            assertContains(failure.message.orEmpty(), "X.x: $reason")
        }
    }

    @Test
    fun detectsFieldAndEnumDrift() {
        val expected = expectedModels(pinnedComponents())
        val status = expected.getValue("StatusResult") as ModelExpectation.Object
        val pid = status.fields.getValue("pid")
        for (fields in listOf(
            status.fields - "pid",
            status.fields + ("pid" to pid.copy(type = "String")),
            status.fields + ("pid" to pid.copy(hasDefault = true)),
        )) {
            val violations = compareModel("StatusResult", ModelExpectation.Object(fields))
            assertTrue(violations.any { "StatusResult field pid" in it }, violations.toString())
        }
        val children = expected.getValue("Children") as ModelExpectation.Enum
        assertTrue(compareModel("Children", children.copy(cases = children.cases + "Missing")).isNotEmpty())
    }
}

private fun parseObject(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

private fun pinnedComponents(): JsonObject =
    parseObject(Files.readString(Path.of("schema/hc.openrpc.json")))
        .getValue("components")
        .jsonObject
        .getValue("schemas")
        .jsonObject

private fun expectedModels(components: JsonObject): Map<String, ModelExpectation> {
    require(components.isNotEmpty()) { "no component schemas" }
    return components.mapValues { (name, element) ->
        val schema = element.jsonObject
        when (schema["type"]?.jsonPrimitive?.content) {
            "object" -> expectedObject(name, schema, components.keys)
            "string" -> expectedEnum(name, schema)
            else -> error("$name: unsupported component shape")
        }
    }
}

private fun expectedObject(
    name: String,
    schema: JsonObject,
    components: Set<String>,
): ModelExpectation.Object {
    schema.requireKnownKeywords(name, setOf("type", "description", "properties", "required"))
    val properties = schema["properties"]?.jsonObject.orEmpty()
    val required = schema["required"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
    require(required.distinct().size == required.size && properties.keys.containsAll(required)) {
        "$name: invalid required fields $required"
    }
    val fields =
        properties
            .map { (wireName, value) ->
                val field = fieldName(wireName)
                val location = "$name.$wireName"
                val isRequired = wireName in required
                validateField(value, location, components)
                val type = expectedParamType(value as? JsonObject ?: JsonObject(emptyMap()), location, isRequired)
                val publishedType =
                    if (location == "TemplateInfo.error" && type == "OptionalNullable<String>") {
                        "OptionalNullableString"
                    } else {
                        type
                    }
                field to DeclaredParam(field, publishedType, hasDefault = !isRequired)
            }.toMap()
    require(fields.size == properties.size && EXTRA_FIELDS.name !in fields) { "$name: colliding field names" }
    return ModelExpectation.Object(fields + (EXTRA_FIELDS.name to EXTRA_FIELDS))
}

private fun validateField(
    value: JsonElement,
    location: String,
    components: Set<String>,
) {
    if (value == JsonPrimitive(true)) return
    val schema = value.jsonObject
    schema.requireKnownKeywords(location, FIELD_KEYWORDS)
    schema["\$ref"]?.jsonPrimitive?.content?.let { ref ->
        require(ref.startsWith(REF_PREFIX) && ref.removePrefix(REF_PREFIX) in components) {
            "$location: unresolved reference $ref"
        }
    }
    for (key in listOf("items", "additionalProperties")) {
        schema[key]?.let { validateField(it, "$location.$key", components) }
    }
    for (key in listOf("anyOf", "oneOf")) {
        schema[key]?.jsonArray?.forEach { validateField(it, "$location.$key", components) }
    }
}

private fun JsonObject.requireKnownKeywords(
    location: String,
    known: Set<String>,
) {
    val unsupported = keys - known
    require(unsupported.isEmpty()) { "$location: unsupported schema keyword $unsupported" }
}

private fun expectedEnum(
    name: String,
    schema: JsonObject,
): ModelExpectation.Enum {
    schema.requireKnownKeywords(name, setOf("type", "description", "enum"))
    val cases =
        schema.getValue("enum").jsonArray.map {
            fieldName(it.jsonPrimitive.content).replaceFirstChar(Char::uppercaseChar)
        }
    require(cases.isNotEmpty() && cases.distinct().size == cases.size && "Unknown" !in cases) {
        "$name: invalid enum cases"
    }
    return ModelExpectation.Enum(cases.toSet() + "Unknown")
}

private fun fieldName(wireName: String): String {
    val parts = wireName.split('_')
    require(parts.all { it.isNotEmpty() }) { "invalid field name $wireName" }
    return parts.first() + parts.drop(1).joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }
}

private fun compareModel(
    name: String,
    expected: ModelExpectation,
): List<String> {
    val type =
        try {
            Class.forName("$MODEL_PACKAGE.$name").kotlin
        } catch (_: ClassNotFoundException) {
            null
        }
    return when {
        type == null -> listOf("missing model $name")
        type.visibility != KVisibility.PUBLIC -> listOf("model $name is not public")
        expected is ModelExpectation.Object -> compareObject(name, type, expected.fields)
        expected is ModelExpectation.Enum -> compareEnum(name, type, expected.cases)
        else -> error("$name: unexpected model expectation")
    }
}

private fun compareEnum(
    name: String,
    type: KClass<*>,
    expected: Set<String>,
): List<String> =
    buildList {
        val cases = type.sealedSubclasses.mapNotNull { it.simpleName }.toSet()
        if (cases != expected) add("$name cases $cases, expected $expected")
        for (variant in type.sealedSubclasses) {
            val public = variant.visibility == KVisibility.PUBLIC
            if (variant.simpleName == "Unknown") {
                val payload = variant.declaredMemberProperties.singleOrNull { it.name == "value" }
                if (!public || payload?.visibility != KVisibility.PUBLIC || payload.returnType.render() != "String") {
                    add("$name.Unknown must be public and carry a String value")
                }
            } else if (!public || variant.objectInstance == null) {
                add("$name.${variant.simpleName} is not a public object")
            }
        }
    }

private fun compareObject(
    name: String,
    type: KClass<*>,
    expected: Map<String, DeclaredParam>,
): List<String> {
    val constructor = type.primaryConstructor ?: return listOf("$name missing primary constructor")
    val actual =
        constructor.parameters.associate { parameter ->
            val field = checkNotNull(parameter.name)
            field to DeclaredParam(field, parameter.type.render(), parameter.isOptional)
        }
    val properties =
        type.declaredMemberProperties.filter { it.visibility == KVisibility.PUBLIC }.associateBy { it.name }
    val violations =
        buildList {
            if (constructor.visibility != KVisibility.PUBLIC) add("$name constructor is not public")
            for (field in expected.keys + actual.keys + properties.keys) {
                val wanted = expected[field]
                val declared = actual[field]
                val propertyType = properties[field]?.returnType?.render()
                if (wanted != declared) add("$name field $field constructor is $declared, expected $wanted")
                if (propertyType != wanted?.type) {
                    add("$name field $field property is $propertyType, expected ${wanted?.type}")
                }
            }
        }
    return if (violations.isEmpty()) {
        val defaulted = expected.values.filter { it.hasDefault }.map { properties.getValue(it.name) }
        compareDefaults(name, sampleModel(type), defaulted)
    } else {
        violations
    }
}

private fun compareDefaults(
    name: String,
    instance: Any,
    defaulted: List<KProperty1<out Any, *>>,
): List<String> =
    defaulted.mapNotNull { property ->
        val value = property.getter.call(instance)
        val omitted = omittedValue(property.returnType)
        if (value == omitted) null else "$name field ${property.name} default is $value, expected $omitted"
    }

private fun omittedValue(type: KType): Any =
    when (type.classifier) {
        Map::class -> emptyMap<String, JsonElement>()
        Optional::class -> Optional.Omitted
        OptionalNullable::class -> OptionalNullable.Omitted
        OptionalNullableString::class -> OptionalNullableString.Omitted
        else -> error("no omission value for $type")
    }

private val scalarSamples: Map<KClass<*>, Any> =
    mapOf(
        String::class to "",
        Boolean::class to false,
        Int::class to 0,
        UInt::class to 0u,
        ULong::class to 0uL,
        UShort::class to 0.toUShort(),
        UByte::class to 0.toUByte(),
        Double::class to 0.0,
        List::class to emptyList<Any>(),
        Map::class to emptyMap<String, Any>(),
        JsonElement::class to JsonNull,
    )

private fun sample(type: KType): Any? =
    if (type.isMarkedNullable) {
        null
    } else {
        val klass = type.classifier as? KClass<*> ?: error("unsupported sample type $type")
        scalarSamples[klass] ?: sampleModel(klass)
    }

private fun sampleModel(type: KClass<*>): Any {
    if (type.isSealed) {
        return type.sealedSubclasses.firstNotNullOfOrNull { it.objectInstance } ?: error("no sample variant for $type")
    }
    val constructor = type.primaryConstructor ?: error("no sample constructor for $type")
    return constructor.callBy(constructor.parameters.filterNot { it.isOptional }.associateWith { sample(it.type) })
}
