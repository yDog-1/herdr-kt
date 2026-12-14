package jp.ydog.herdr.kt.events

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun JsonObject.requiredString(name: String): String = optionalString(name) ?: fail("$name is missing")

internal fun JsonObject.optionalString(name: String): String? = this[name]?.nullableString(name)

internal fun JsonObject.requiredField(name: String): JsonElement = this[name] ?: fail("$name is missing")

internal fun JsonElement.nullableString(name: String): String? {
    if (this is JsonNull) return null
    val primitive = this as? JsonPrimitive ?: fail("$name is not a scalar")
    if (!primitive.isString) fail("$name is not a string")
    return primitive.content
}

internal fun JsonObject.requiredBoolean(name: String): Boolean {
    val element = requiredField(name)
    if (element is JsonNull) fail("$name is null")
    val primitive = element as? JsonPrimitive ?: fail("$name is not a scalar")
    if (primitive.isString) fail("$name is not a boolean")
    return when (primitive.content) {
        "true" -> true
        "false" -> false
        else -> fail("$name is not a boolean")
    }
}

internal fun JsonObject.requiredULong(name: String): ULong = optionalULong(name) ?: fail("$name is missing")

internal fun JsonObject.optionalULong(name: String): ULong? {
    val number = this[name]?.integer(name) ?: return null
    return number.toULongOrNull() ?: fail("$name is not an unsigned integer")
}

internal fun JsonObject.requiredNullableInt(name: String): Int? {
    val number = requiredField(name).integer(name) ?: return null
    return number.toIntOrNull() ?: fail("$name is not an integer")
}

internal fun JsonObject.requiredUShort(name: String): UShort {
    val number = requiredField(name).integer(name) ?: fail("$name is null")
    return number.toUShortOrNull() ?: fail("$name is not an unsigned 16-bit integer")
}

/** A field this SDK does not model: an unsigned sequence, when one is present and well formed. */
internal fun JsonObject.readableSequence(): ULong? {
    val seq = this["seq"] as? JsonPrimitive
    val readable = seq?.takeUnless { it.isString || !JSON_INTEGER.matches(it.content) }
    return readable?.content?.toULongOrNull()
}

private fun JsonElement.integer(name: String): String? {
    if (this is JsonNull) return null
    val primitive = this as? JsonPrimitive ?: fail("$name is not a scalar")
    if (primitive.isString || !JSON_INTEGER.matches(primitive.content)) fail("$name is not an integer")
    return primitive.content
}

private val JSON_INTEGER = Regex("-?(0|[1-9][0-9]*)")
