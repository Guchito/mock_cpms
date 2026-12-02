package com.guchi.ocpp

import io.micronaut.websocket.WebSocketSession
import jakarta.inject.Singleton
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Open WebSocket per charger, plus server-initiated calls waiting for a reply.
 * The connection is persistent, so the CSMS can push commands (RemoteStop) at any time.
 */
@Singleton
class ChargerConnections {
    private val sessions = ConcurrentHashMap<String, WebSocketSession>()
    private val pending = ConcurrentHashMap<String, CompletableFuture<JsonArray>>()

    fun register(chargerId: String, session: WebSocketSession) {
        sessions[chargerId] = session
    }

    // Remove only if it's still the same socket: a quick reconnect may already have replaced it.
    fun unregister(chargerId: String, session: WebSocketSession) {
        sessions.remove(chargerId, session)
    }

    /** Called when a CALLRESULT or CALLERROR arrives for a call we initiated. */
    fun complete(uniqueId: String, frame: JsonArray) {
        pending.remove(uniqueId)?.complete(frame)
    }

    /** Sends a CALL to the charger and blocks until it answers. Returns the payload or a status. */
    fun call(chargerId: String, action: String, payload: JsonObject): JsonObject {
        val session = sessions[chargerId] ?: return obj("status" to "NotConnected")
        val uniqueId = UUID.randomUUID().toString()
        val reply = CompletableFuture<JsonArray>().also { pending[uniqueId] = it }
        session.sendSync(callFrame(uniqueId, action, payload).toString())
        return try {
            val frame = reply.get(10, TimeUnit.SECONDS)
            if (frame[0].jsonPrimitive.content.toInt() == CALLRESULT) frame[2].jsonObject
            else obj("status" to "Error", "errorCode" to frame[2].jsonPrimitive.content)
        } catch (e: TimeoutException) {
            pending.remove(uniqueId)
            obj("status" to "Timeout")
        }
    }

    fun remoteStart(chargerId: String, idTag: String): JsonObject =
        call(chargerId, "RemoteStartTransaction", obj("connectorId" to 1, "idTag" to idTag))

    fun remoteStop(chargerId: String, transactionId: Int): JsonObject =
        call(chargerId, "RemoteStopTransaction", obj("transactionId" to transactionId))
}
