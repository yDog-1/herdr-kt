package jp.ydog.herdr.kt.events

import jp.ydog.herdr.kt.rpc.generated.Foreground
import jp.ydog.herdr.kt.rpc.generated.Status
import jp.ydog.herdr.kt.rpc.generated.Terminal
import jp.ydog.herdr.kt.rpc.generated.decodeForeground
import jp.ydog.herdr.kt.rpc.generated.decodeStatus
import jp.ydog.herdr.kt.rpc.generated.decodeTerminal
import jp.ydog.herdr.kt.session.SessionException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Turns one JSON-RPC notification envelope from Core into a typed [EventNotification].
 *
 * The shapes follow Core `schema/README.md`'s Events table at the pinned revision. A field this SDK
 * models is decoded strictly: a wrong type fails the session rather than becoming a quiet null. A
 * type or method name it does not model is kept whole.
 */
internal class EventNotificationDecoder {
    fun decode(envelope: JsonObject): EventNotification {
        if (envelope["jsonrpc"] != JSON_RPC_VERSION) fail("expected JSON-RPC 2.0")
        if ("id" in envelope || "result" in envelope || "error" in envelope) fail("expected a notification envelope")

        val method =
            (envelope["method"] as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
                ?.takeIf { it.isNotBlank() }
                ?: fail("a notification names no method")
        val params = envelope["params"]
        return when (method) {
            EVENT_METHOD -> decodeEvent(params.objectParams(method))
            HEARTBEAT_METHOD -> decodeHeartbeat(params.objectParams(method))
            MISSED_METHOD -> decodeMissed(params.objectParams(method))
            else -> decodeUnknown(method, params)
        }
    }

    private fun decodeHeartbeat(params: JsonObject): HeartbeatNotification =
        HeartbeatNotification(
            params.requiredULong("seq"),
            params,
        )

    private fun decodeMissed(params: JsonObject): MissedNotification {
        val seq = params.requiredULong("seq")
        return MissedNotification(seq, EventSnapshot(seq, params.requiredTerminals()), params)
    }

    private fun decodeUnknown(
        method: String,
        params: JsonElement?,
    ): UnknownNotification =
        when (params) {
            is JsonObject -> UnknownNotification(method, params.readableSequence(), params)
            is JsonArray, null -> UnknownNotification(method, null, params)
            else -> fail("$method params must be an object or array")
        }

    @Suppress("CyclomaticComplexMethod", "LongMethod")
    private fun decodeEvent(params: JsonObject): EventNotification {
        val type = params.requiredString("type")
        val seq = params.requiredULong("seq")
        val data = params["data"]
        return when (type) {
            "created" -> {
                CreatedEvent(seq, params.requiredTerminalAddress(), params.recordData(type), params)
            }

            "restarted" -> {
                RestartedEvent(seq, params.requiredTerminalAddress(), params.recordData(type), params)
            }

            "lost" -> {
                val end = params.objectData(type)
                if (end.requiredField("finished_ms") != JsonNull) fail("lost finished_ms is not null")
                LostEvent(
                    seq,
                    params.requiredTerminalAddress(),
                    end.requiredString("reason"),
                    end.requiredNullableInt("exit_code"),
                    end.requiredNullableInt("signal"),
                    finishedMs = null,
                    params,
                )
            }

            "finished" -> {
                val end = params.objectData(type)
                FinishedEvent(
                    seq,
                    params.requiredTerminalAddress(),
                    end.requiredString("reason"),
                    end.requiredNullableInt("exit_code"),
                    end.requiredNullableInt("signal"),
                    end.requiredULong("finished_ms"),
                    params,
                )
            }

            "removed" -> {
                params.objectData(type)
                RemovedEvent(seq, params.requiredTerminalAddress(), params)
            }

            "keep" -> {
                KeepEvent(
                    seq,
                    params.requiredTerminalAddress(),
                    params.objectData(type).requiredBoolean("keep"),
                    params,
                )
            }

            "status" -> {
                val statusData = params.objectData(type)
                StatusEvent(
                    seq,
                    params.requiredTerminalAddress(),
                    status = statusData.requiredField("status").decodeNullable("status", ::decodeStatus),
                    records = statusData.requiredRecords(),
                    reported = statusData.requiredBoolean("reported"),
                    statusMs = statusData.optionalULong("status_ms"),
                    params = params,
                )
            }

            "turn" -> {
                val turnData = params.objectData(type)
                TurnEvent(
                    seq,
                    params.requiredTerminalAddress(),
                    turn = turnData.requiredULong("turn"),
                    state = turnData.requiredField("state").nullableString("state"),
                    params = params,
                )
            }

            "title" -> {
                TitleEvent(
                    seq,
                    params.requiredTerminalAddress(),
                    params.objectData(type).requiredString("title"),
                    params,
                )
            }

            "labels" -> {
                val labelsData = params.objectData(type)
                LabelsEvent(
                    seq,
                    params.requiredTerminalAddress(),
                    labels = labelsData.requiredLabels(),
                    record = labelsData["record"]?.let { typed("labels record") { decodeTerminal(it) } },
                    params = params,
                )
            }

            "size" -> {
                val sizeData = params.objectData(type)
                SizeEvent(
                    seq,
                    params.requiredTerminalAddress(),
                    cols = sizeData.requiredUShort("cols"),
                    rows = sizeData.requiredUShort("rows"),
                    params = params,
                )
            }

            "foreground" -> {
                ForegroundEvent(
                    seq,
                    params.requiredTerminalAddress(),
                    foreground = params.requiredField("data").decodeNullable("foreground data", ::decodeForeground),
                    params = params,
                )
            }

            "doc" -> {
                val docData = params.objectData(type)
                DocEvent(
                    seq,
                    machine = params.optionalString("machine"),
                    name = docData.requiredString("name"),
                    version = docData.requiredULong("version"),
                    params = params,
                )
            }

            else -> {
                UnknownEvent(
                    type,
                    seq,
                    params.optionalString("terminal"),
                    params.optionalString("machine"),
                    data,
                    params,
                )
            }
        }
    }
}

private fun JsonElement?.objectParams(method: String): JsonObject {
    if (this == null) fail("$method params is missing")
    return this as? JsonObject ?: fail("$method params is not an object")
}

private fun JsonObject.recordData(type: String): Terminal = typed("$type data") { decodeTerminal(objectData(type)) }

private fun JsonObject.objectData(type: String): JsonObject =
    when (val data = this["data"]) {
        is JsonObject -> data
        else -> fail("$type data is not an object")
    }

private fun JsonObject.requiredTerminalAddress(): String = requiredString("terminal")

private fun JsonObject.requiredTerminals(): List<Terminal> {
    val terminals = this["terminals"] as? JsonArray ?: fail("missed terminals is not an array")
    return terminals.map { typed("missed terminal") { decodeTerminal(it) } }
}

private fun JsonObject.requiredRecords(): Map<String, Status> {
    val records = this["records"] as? JsonObject ?: fail("status records is not an object")
    return records.mapValues { (key, value) -> typed("status record $key") { decodeStatus(value) } }
}

private fun <T> JsonElement.decodeNullable(
    name: String,
    decode: (JsonElement) -> T,
): T? = if (this is JsonNull) null else typed(name) { decode(this) }

private fun JsonObject.requiredLabels(): Map<String, String> {
    val labels = this["labels"] as? JsonObject ?: fail("labels is not an object")
    return labels.mapValues { (name, value) ->
        val primitive = value as? JsonPrimitive ?: fail("label $name is not a scalar")
        if (!primitive.isString) fail("label $name is not a string")
        primitive.content
    }
}

private const val EVENT_METHOD = "event"
private const val HEARTBEAT_METHOD = "heartbeat"
private const val MISSED_METHOD = "missed"
private val JSON_RPC_VERSION = JsonPrimitive("2.0")

internal inline fun <T> typed(
    location: String,
    decode: () -> T,
): T =
    try {
        decode()
    } catch (error: IllegalArgumentException) {
        fail("$location is not the pinned shape: ${error.message}")
    }

internal fun fail(reason: String): Nothing = throw SessionException("Core sent an invalid event notification: $reason")
