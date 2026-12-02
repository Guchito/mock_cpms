package com.guchi.ocpp

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.temporal.ChronoUnit

// OCPP-J frames are JSON arrays whose first element is the message type.
const val CALL = 2        // [2, uniqueId, action, payload]
const val CALLRESULT = 3  // [3, uniqueId, payload]
const val CALLERROR = 4   // [4, uniqueId, errorCode, errorDescription, details]

/** Thrown by a handler to answer with a CALLERROR instead of a CALLRESULT. */
class OcppError(val code: String, message: String) : RuntimeException(message)

fun callFrame(uniqueId: String, action: String, payload: JsonObject) =
    buildJsonArray { add(CALL); add(uniqueId); add(action); add(payload) }

fun resultFrame(uniqueId: String, payload: JsonObject) =
    buildJsonArray { add(CALLRESULT); add(uniqueId); add(payload) }

fun errorFrame(uniqueId: String, code: String, description: String) =
    buildJsonArray { add(CALLERROR); add(uniqueId); add(code); add(description); add(JsonObject(emptyMap())) }

/** Small builder so payloads read like the spec: obj("status" to "Accepted"). */
fun obj(vararg pairs: Pair<String, Any?>) = JsonObject(
    pairs.filter { it.second != null }.associate { (key, value) ->
        key to when (value) {
            is JsonElement -> value
            is Number -> JsonPrimitive(value)
            is Boolean -> JsonPrimitive(value)
            else -> JsonPrimitive(value.toString())
        }
    }
)

fun now(): String = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()

// Missing required fields are a FormationViolation in OCPP terms.
fun JsonObject.str(key: String): String =
    this[key]?.jsonPrimitive?.content ?: throw OcppError("FormationViolation", "missing '$key'")

fun JsonObject.int(key: String): Int =
    this[key]?.jsonPrimitive?.int ?: throw OcppError("FormationViolation", "missing '$key'")
