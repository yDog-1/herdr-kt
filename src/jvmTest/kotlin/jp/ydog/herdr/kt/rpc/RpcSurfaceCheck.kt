package jp.ydog.herdr.kt.rpc

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * One pinned RPC method and the public typed shape the SDK promises for it.
 *
 * This check restates the contract from the pinned OpenRPC document. It never
 * reads the generator's descriptor tables, so a mistake in the generator cannot
 * satisfy it.
 */
internal sealed interface ExpectedDeclaration {
    val method: String
    val objectName: String

    data class Callable(
        override val method: String,
        override val objectName: String,
        val functionName: String,
        val params: List<ExpectedParam>,
        val resultType: String,
    ) : ExpectedDeclaration

    data class SessionOpening(
        override val method: String,
        override val objectName: String,
        val resultType: String,
        val refusesRawCall: Boolean,
        val params: List<ExpectedParam>,
    ) : ExpectedDeclaration

    /** A method this SDK does not route, declared with a stated reason. */
    data class Refused(
        override val method: String,
        override val objectName: String,
    ) : ExpectedDeclaration
}

internal data class ExpectedParam(
    val name: String,
    val type: String,
    val required: Boolean,
)

internal data class ExpectedSurface(
    val declarations: List<ExpectedDeclaration>,
    val violations: List<String>,
)

/** What the compiled bindings declare for one generated RPC object. */
internal data class DeclaredRpc(
    val objectName: String,
    val isPublicObject: Boolean,
    val callable: DeclaredCallable?,
    val resultAccessor: DeclaredResultAccessor?,
    val wireNames: Set<String>,
    val otherFunctions: List<String>,
)

internal data class DeclaredCallable(
    val functionName: String,
    val takesSession: Boolean,
    val takesTransport: Boolean = false,
    val hasLimits: Boolean = false,
    val params: List<DeclaredParam>,
    val resultType: String,
)

internal data class DeclaredParam(
    val name: String,
    val type: String,
    val hasDefault: Boolean,
)

internal data class DeclaredResultAccessor(
    val resultType: String,
)

internal data class RpcSurface(
    val declarations: Map<String, DeclaredRpc>,
    val refusals: Map<String, String>,
)

internal val SESSION_OPENING_METHODS: Set<String> = setOf("hello")

/** Methods this SDK refuses on purpose, each with a reason the session reports. */
internal val REFUSED_METHODS: Set<String> = emptySet()

private const val COMPONENT_REF_PREFIX = "#/components/schemas/"
private const val META_SCHEMA_REF = "https://meta.open-rpc.org/"

private val INTEGER_TYPES =
    mapOf(
        "uint" to "ULong",
        "uint32" to "UInt",
        "uint64" to "ULong",
        "uint16" to "UShort",
        "uint8" to "UByte",
        "int32" to "Int",
    )

/** Schema parameter names that would collide with the generated session receiver. */
private val RENAMED_PARAMETERS = mapOf("session" to "sessionName")

private const val DECODE_HELPER = "decode"

/** Published object names that predate the derivation rule and stay as clients see them. */
private val PUBLISHED_OBJECT_NAMES = mapOf("templates.list" to "TemplatesRpc")

/** A schema shape this check does not model, reported as a violation. */
private class SurfaceError(
    val reason: String,
) : Exception(reason)

private fun fail(reason: String): Nothing = throw SurfaceError(reason)

/**
 * Derive the expected public surface from the pinned OpenRPC document.
 *
 * Failures are returned as violations, so an empty or corrupt document can
 * never compare clean.
 */
internal fun expectedRpcSurface(schemaText: String): ExpectedSurface {
    val failures = mutableListOf<String>()
    val declarations = mutableListOf<ExpectedDeclaration>()
    val methods =
        try {
            schemaMethods(schemaText)
        } catch (error: SurfaceError) {
            return ExpectedSurface(emptyList(), listOf(error.reason))
        }
    val seen = mutableSetOf<String>()
    for ((index, element) in methods.withIndex()) {
        try {
            val method = element as? JsonObject ?: fail("method $index is not an object")
            val name = method.string("name") ?: fail("method $index has no name")
            if (!seen.add(name)) {
                failures += "duplicate pinned method name: $name"
            } else {
                declarations += expectedDeclaration(name, method)
            }
        } catch (error: SurfaceError) {
            failures += error.reason
        }
    }
    return ExpectedSurface(declarations, failures)
}

internal fun compareRpcSurface(
    expected: ExpectedSurface,
    actual: RpcSurface,
): List<String> {
    val violations = expected.violations.toMutableList()
    for (declaration in expected.declarations) {
        when (declaration) {
            is ExpectedDeclaration.Callable -> compareCallable(declaration, actual, violations)
            is ExpectedDeclaration.SessionOpening -> compareSessionOpening(declaration, actual, violations)
            is ExpectedDeclaration.Refused -> compareRefused(declaration, actual, violations)
        }
    }
    compareUnexpectedBindings(expected, actual, violations)
    compareRefusals(expected, actual, violations)
    return violations
}

private fun compareUnexpectedBindings(
    expected: ExpectedSurface,
    actual: RpcSurface,
    violations: MutableList<String>,
) {
    val expectedObjects = expected.declarations.map { it.objectName }.toSet()
    for (objectName in actual.declarations.keys.sorted()) {
        if (objectName !in expectedObjects) {
            violations += "public binding $objectName is not a pinned schema method"
        }
    }
}

private fun refusedMethods(expected: ExpectedSurface): Set<String> {
    val refused = expected.declarations.filterIsInstance<ExpectedDeclaration.Refused>().map { it.method }
    val negotiated =
        expected.declarations
            .filterIsInstance<ExpectedDeclaration.SessionOpening>()
            .filter { it.refusesRawCall }
            .map { it.method }
    return refused.toSet() + negotiated
}

private fun compareRefusals(
    expected: ExpectedSurface,
    actual: RpcSurface,
    violations: MutableList<String>,
) {
    val refused = refusedMethods(expected)
    for ((method, reason) in actual.refusals.toSortedMap()) {
        if (method !in refused) {
            violations += "refused method $method is not a documented refusal"
        }
        if (reason.isBlank()) {
            violations += "refused method $method states no reason"
        }
    }
    for (method in refused - actual.refusals.keys) {
        violations += "method $method refuses no raw call and states no reason"
    }
}

private fun compareCallable(
    expected: ExpectedDeclaration.Callable,
    actual: RpcSurface,
    violations: MutableList<String>,
) {
    val declared = actual.declarations[expected.objectName]
    if (declared == null) {
        violations += "missing public typed binding ${expected.objectName} for ${expected.method}"
        return
    }
    if (!declared.isPublicObject) {
        violations += "${expected.objectName} is not a public object"
    }
    compareCallableDeclaration(expected, declared, violations)
    compareWireNames(expected.method, declared, violations)
}

private fun compareCallableDeclaration(
    expected: ExpectedDeclaration.Callable,
    declared: DeclaredRpc,
    violations: MutableList<String>,
) {
    val callable = declared.callable
    if (callable == null) {
        violations += "${declared.objectName} declares no callable function for ${expected.method}"
        return
    }
    if (callable.functionName != expected.functionName) {
        violations += "${declared.objectName} calls ${callable.functionName} instead of ${expected.functionName}"
    }
    if (!callable.takesSession) {
        violations += "${declared.objectName}.${callable.functionName} does not take a HerdrSession"
    }
    compareParams(expected, callable, violations)
    if (callable.resultType != expected.resultType) {
        violations += "${expected.method} returns ${callable.resultType} instead of the pinned ${expected.resultType}"
    }
    compareOtherFunctions(declared, emptySet(), violations)
}

private fun compareParams(
    expected: ExpectedDeclaration.Callable,
    callable: DeclaredCallable,
    violations: MutableList<String>,
) {
    val declaredParams = callable.params.associateBy { it.name }
    for (param in expected.params) {
        val declared = declaredParams[param.name]
        if (declared == null) {
            violations += "${expected.method} is missing parameter ${param.name}"
        } else {
            compareParam(expected.method, param, declared, violations)
        }
    }
    for (name in declaredParams.keys - expected.params.map { it.name }.toSet()) {
        violations += "${expected.method} declares unexpected parameter $name"
    }
    val expectedOrder = requiredThenOptional(expected.params).map { it.name }
    val declaredOrder = callable.params.map { it.name }
    if (declaredOrder != expectedOrder) {
        violations += "${expected.method} declares parameters $declaredOrder instead of $expectedOrder"
    }
}

private fun requiredThenOptional(params: List<ExpectedParam>): List<ExpectedParam> =
    params.filter { it.required } + params.filter { !it.required }

private fun compareParam(
    method: String,
    expected: ExpectedParam,
    declared: DeclaredParam,
    violations: MutableList<String>,
) {
    if (declared.type != expected.type) {
        violations += "$method parameter ${expected.name} is ${declared.type} instead of the pinned ${expected.type}"
    }
    if (declared.hasDefault == expected.required) {
        val detail = if (expected.required) "must not default" else "must default to an omitted value"
        violations += "$method parameter ${expected.name} $detail"
    }
}

private fun compareSessionOpening(
    expected: ExpectedDeclaration.SessionOpening,
    actual: RpcSurface,
    violations: MutableList<String>,
) {
    val declared = actual.declarations[expected.objectName]
    if (declared == null) {
        violations += "missing public typed opening binding ${expected.objectName} for ${expected.method}"
        return
    }
    if (!declared.isPublicObject) {
        violations += "${expected.objectName} is not a public object"
    }
    val callable = declared.callable
    if (callable == null) {
        violations += "${expected.objectName} declares no opening callable for ${expected.method}"
    } else {
        if (callable.functionName != "connect" || !callable.takesTransport || !callable.hasLimits) {
            violations += "${expected.objectName} opening callable must take a transport and limits"
        }
        if (callable.resultType != "HerdrSession") {
            violations += "${expected.objectName} opening callable must return HerdrSession"
        }
        compareParams(
            ExpectedDeclaration.Callable(
                expected.method,
                expected.objectName,
                "connect",
                expected.params,
                "HerdrSession",
            ),
            callable,
            violations,
        )
    }
    if (declared.wireNames.isNotEmpty()) {
        violations +=
            "${expected.objectName} carries an RPC name for ${expected.method}, whose wire call is owned by the session"
    }
    val accessor = declared.resultAccessor
    if (accessor == null) {
        violations += "${expected.objectName} exposes no result accessor for ${expected.method}"
    } else if (accessor.resultType != expected.resultType) {
        violations += "${expected.method} result is ${accessor.resultType} instead of the pinned ${expected.resultType}"
    }
    // Decoding a negotiated result is the one public helper the SDK publishes beside the accessor.
    compareOtherFunctions(declared, setOf(DECODE_HELPER), violations)
}

private fun compareOtherFunctions(
    declared: DeclaredRpc,
    allowed: Set<String>,
    violations: MutableList<String>,
) {
    for (name in declared.otherFunctions) {
        if (name !in allowed) {
            violations += "${declared.objectName} declares public function $name, which is outside the pinned contract"
        }
    }
}

private fun compareRefused(
    expected: ExpectedDeclaration.Refused,
    actual: RpcSurface,
    violations: MutableList<String>,
) {
    if (expected.objectName in actual.declarations) {
        violations += "refused method ${expected.method} still exposes ${expected.objectName}"
    }
    if (expected.method !in actual.refusals) {
        violations += "${expected.method} is neither bound nor refused, so it has no typed outcome"
    }
}

private fun compareWireNames(
    method: String,
    declared: DeclaredRpc,
    violations: MutableList<String>,
) {
    if (method !in declared.wireNames) {
        violations += "${declared.objectName} carries no $method wire name"
    }
    for (extra in declared.wireNames - setOf(method)) {
        violations += "${declared.objectName} carries unexpected wire name $extra"
    }
}

private fun schemaMethods(schemaText: String): JsonArray {
    val root =
        runCatching { Json.parseToJsonElement(schemaText) }.getOrNull()
            ?: fail("pinned schema is not valid JSON")
    if (root !is JsonObject) {
        fail("pinned schema is not a JSON object")
    }
    val methods = root["methods"] as? JsonArray ?: fail("pinned schema has no methods array")
    if (methods.isEmpty()) {
        fail("pinned schema declares no methods")
    }
    return methods
}

private fun expectedDeclaration(
    name: String,
    method: JsonObject,
): ExpectedDeclaration {
    val objectName = rpcObjectName(name)
    return when {
        name in REFUSED_METHODS -> {
            ExpectedDeclaration.Refused(name, objectName)
        }

        name in SESSION_OPENING_METHODS -> {
            ExpectedDeclaration.SessionOpening(
                name,
                objectName,
                expectedResultType(name, method),
                refusesRawCall = true,
                params = expectedParams(name, method),
            )
        }

        else -> {
            ExpectedDeclaration.Callable(
                method = name,
                objectName = objectName,
                functionName = rpcFunctionName(name),
                params = expectedParams(name, method),
                resultType = expectedResultType(name, method),
            )
        }
    }
}

private fun expectedParams(
    name: String,
    method: JsonObject,
): List<ExpectedParam> {
    val elements = method["params"] as? JsonArray ?: fail("$name: params is not an array")
    val params = elements.mapIndexed { index, element -> expectedParam(name, index, element) }
    val names = params.map { it.name }
    if (names.size != names.toSet().size) {
        fail("$name: duplicate Kotlin parameter name in $names")
    }
    return params
}

private fun expectedParam(
    name: String,
    index: Int,
    element: JsonElement,
): ExpectedParam {
    val param = element as? JsonObject ?: fail("$name: params[$index] is not an object")
    val wireName = param.string("name") ?: fail("$name: params[$index] has no name")
    val kotlinName =
        kotlinParamName(wireName)
            ?: fail("$name: parameter $wireName has no representable Kotlin name")
    val schema = param["schema"] as? JsonObject ?: fail("$name.$wireName: schema is missing")
    val required = (param["required"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() == true
    return ExpectedParam(kotlinName, expectedParamType(schema, "$name.$wireName", required), required)
}

internal fun expectedParamType(
    schema: JsonObject,
    location: String,
    required: Boolean,
): String {
    val type = schemaType(schema, location)
    return when {
        required -> if (type.nullable) "${type.name}?" else type.name
        type.nullable -> "OptionalNullable<${type.name}>"
        else -> "Optional<${type.name}>"
    }
}

private fun expectedResultType(
    name: String,
    method: JsonObject,
): String {
    val result = method["result"] as? JsonObject ?: fail("$name: result is not an object")
    val schema = result["schema"] as? JsonObject ?: fail("$name: result has no schema")
    val type =
        if (schema.string("\$ref") == META_SCHEMA_REF) {
            SchemaType("JsonElement", false)
        } else {
            schemaType(schema, "$name.result")
        }
    if (type.nullable) {
        fail("$name: a nullable result is outside this contract shape")
    }
    return type.name
}

private data class SchemaType(
    val name: String,
    val nullable: Boolean,
)

private fun schemaType(
    schema: JsonObject,
    location: String,
): SchemaType =
    when {
        "\$ref" in schema -> referenceType(schema, location)
        "anyOf" in schema -> nullableType(schema, "anyOf", location)
        "oneOf" in schema -> nullableType(schema, "oneOf", location)
        schema["type"] is JsonArray -> unionType(schema, location)
        else -> declaredType(schema, location)
    }

private fun referenceType(
    schema: JsonObject,
    location: String,
): SchemaType {
    val reference = schema.string("\$ref") ?: fail("$location: reference is not a string")
    if (!reference.startsWith(COMPONENT_REF_PREFIX)) {
        fail("$location: reference $reference is not a component schema")
    }
    return SchemaType(reference.removePrefix(COMPONENT_REF_PREFIX), false)
}

private fun nullableType(
    schema: JsonObject,
    combinator: String,
    location: String,
): SchemaType {
    val alternatives = schema[combinator] as? JsonArray ?: fail("$location: $combinator is not an array")
    val nulls = alternatives.filter { it is JsonObject && it["type"] == JsonPrimitive("null") }
    val values = alternatives.filter { it is JsonObject && it["type"] != JsonPrimitive("null") }
    if (alternatives.size != 2 || nulls.size != 1 || values.size != 1) {
        fail("$location: $combinator must offer exactly one value and null")
    }
    val value = values.single() as? JsonObject ?: fail("$location: $combinator value is not an object")
    return schemaType(value, location).asNullable(location)
}

private fun unionType(
    schema: JsonObject,
    location: String,
): SchemaType {
    val declared = schema["type"] as? JsonArray ?: fail("$location: type is not an array")
    val words = declared.mapNotNull { (it as? JsonPrimitive)?.content }
    if (words.size != 2 || words.count { it == "null" } != 1) {
        fail("$location: unsupported type union $declared")
    }
    val narrowed = JsonObject(schema + ("type" to JsonPrimitive(words.first { it != "null" })))
    return schemaType(narrowed, location).asNullable(location)
}

private fun SchemaType.asNullable(location: String): SchemaType {
    if (nullable) {
        fail("$location: nested nullability is outside this contract shape")
    }
    return copy(nullable = true)
}

private fun declaredType(
    schema: JsonObject,
    location: String,
): SchemaType {
    val word = schema.string("type") ?: return inlineJsonType(schema, location)
    return when (word) {
        "string" -> SchemaType("String", false)
        "boolean" -> SchemaType("Boolean", false)
        "integer" -> integerType(schema, location)
        "number" -> numberType(schema, location)
        "array" -> arrayType(schema, location)
        "object" -> objectType(schema, location)
        else -> fail("$location: unsupported schema type $word")
    }
}

private fun inlineJsonType(
    schema: JsonObject,
    location: String,
): SchemaType {
    if ("properties" in schema) {
        fail("$location: inline object schemas are outside this contract shape")
    }
    return SchemaType("JsonElement", false)
}

private fun integerType(
    schema: JsonObject,
    location: String,
): SchemaType {
    val format = schema.string("format")
    val kotlin = INTEGER_TYPES[format] ?: fail("$location: unsupported integer format $format")
    return SchemaType(kotlin, false)
}

private fun numberType(
    schema: JsonObject,
    location: String,
): SchemaType {
    val format = schema.string("format")
    if (format != "double") {
        fail("$location: unsupported number format $format")
    }
    return SchemaType("Double", false)
}

private fun arrayType(
    schema: JsonObject,
    location: String,
): SchemaType {
    val items = schema["items"] as? JsonObject ?: fail("$location: array has no items schema")
    val item = schemaType(items, "$location[]")
    if (item.nullable) {
        fail("$location: nullable array items are outside this contract shape")
    }
    return SchemaType("List<${item.name}>", false)
}

private fun objectType(
    schema: JsonObject,
    location: String,
): SchemaType {
    val additional =
        schema["additionalProperties"] as? JsonObject
            ?: fail("$location: object needs a dictionary value schema")
    val value = schemaType(additional, "$location.additionalProperties")
    if (value.nullable) {
        fail("$location: nullable dictionary values are outside this contract shape")
    }
    return SchemaType("Map<String, ${value.name}>", false)
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.content

/** `terminal.put_begin` becomes `TerminalPutBeginRpc`. */
internal fun rpcObjectName(method: String): String =
    PUBLISHED_OBJECT_NAMES[method] ?: (
        method
            .split('.')
            .joinToString("") { camelName(it).replaceFirstChar { character -> character.uppercaseChar() } } +
            "Rpc"
    )

/** `terminal.put_begin` becomes `putBegin`. */
internal fun rpcFunctionName(method: String): String = camelName(method.substringAfterLast('.'))

/**
 * The Kotlin name for one wire parameter.
 *
 * Reflection reports backticked keywords without the backticks, so `if` stays
 * `if` here.
 */
internal fun kotlinParamName(wireName: String): String? {
    val camel = camelName(wireName)
    if (camel == "params") return null
    return RENAMED_PARAMETERS[camel] ?: camel
}

private fun camelName(name: String): String {
    val parts = name.split('_')
    return parts.first() +
        parts.drop(1).joinToString("") { it.replaceFirstChar { character -> character.uppercaseChar() } }
}
