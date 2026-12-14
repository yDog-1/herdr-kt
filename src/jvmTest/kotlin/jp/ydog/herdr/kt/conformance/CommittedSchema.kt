package jp.ydog.herdr.kt.conformance

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path

/** The OpenRPC document committed for the pinned Core, read from the repository root. */
internal object CommittedSchema {
    fun document(): JsonElement {
        val path = repositoryRoot().resolve("schema/hc.openrpc.json")
        check(Files.isRegularFile(path)) { "committed schema missing at $path" }
        return Json.parseToJsonElement(Files.readString(path))
    }

    private fun repositoryRoot(): Path {
        var current: Path? = Path.of(System.getProperty("user.dir")).toAbsolutePath()
        while (current != null) {
            if (Files.isRegularFile(current.resolve("schema/hc.openrpc.json"))) return current
            current = current.parent
        }
        error("schema/hc.openrpc.json not found above ${System.getProperty("user.dir")}")
    }
}

internal fun JsonObject.intValue(name: String): Int? = numberValue(name)?.toInt()

internal fun JsonObject.longValue(name: String): Long? = numberValue(name)

private fun JsonObject.numberValue(name: String): Long? =
    this[name]
        ?.jsonPrimitive
        ?.takeIf { !it.isString }
        ?.content
        ?.toLongOrNull()

internal fun JsonObject.textValue(name: String): String? = this[name]?.jsonPrimitive?.content

internal fun JsonObject.objectValue(name: String): JsonObject? = this[name]?.jsonObject

internal fun JsonObject.arrayValue(name: String): JsonArray? = this[name]?.jsonArray

internal fun JsonObject.errorCode(): Int? = objectValue("error")?.intValue("code")

internal fun JsonObject.errorKind(): String? = objectValue("error")?.objectValue("data")?.textValue("kind")
