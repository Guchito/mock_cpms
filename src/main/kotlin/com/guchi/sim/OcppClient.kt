package com.guchi.sim

import com.guchi.ocpp.CALL
import com.guchi.ocpp.CALLERROR
import com.guchi.ocpp.CALLRESULT
import com.guchi.ocpp.OcppError
import com.guchi.ocpp.callFrame
import com.guchi.ocpp.errorFrame
import com.guchi.ocpp.resultFrame
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * The charger side of an OCPP-J connection, on the JDK's built-in WebSocket client.
 * Used by the simulator and by the tests.
 */
class OcppClient(
    url: String,
    private val onCall: (action: String, payload: JsonObject) -> JsonObject = { action, _ ->
        throw OcppError("NotImplemented", action)
    },
) : WebSocket.Listener {
    private val pending = ConcurrentHashMap<String, CompletableFuture<JsonArray>>()
    private val incoming = StringBuilder()
    private val ws: WebSocket = HttpClient.newHttpClient().newWebSocketBuilder()
        .subprotocols("ocpp1.6")
        .buildAsync(URI(url), this)
        .join()

    /** Sends a CALL and returns the CALLRESULT payload. Fails on CALLERROR. */
    fun call(action: String, payload: JsonObject): JsonObject {
        val reply = send(callFrame(UUID.randomUUID().toString(), action, payload))
        check(reply[0].jsonPrimitive.content.toInt() == CALLRESULT) { "$action failed: $reply" }
        return reply[2].jsonObject
    }

    /** Sends any frame and returns the reply frame (CALLRESULT or CALLERROR). */
    fun send(frame: JsonArray): JsonArray {
        val reply = CompletableFuture<JsonArray>().also { pending[frame[1].jsonPrimitive.content] = it }
        write(frame.toString())
        return reply.get(10, TimeUnit.SECONDS)
    }

    fun close() {
        ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").join()
    }

    // The JDK client allows one outstanding send at a time.
    @Synchronized
    private fun write(text: String) {
        ws.sendText(text, true).join()
    }

    override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
        incoming.append(data)
        if (last) {
            dispatch(Json.parseToJsonElement(incoming.toString()).jsonArray)
            incoming.clear()
        }
        webSocket.request(1)
        return null
    }

    private fun dispatch(frame: JsonArray) {
        val uniqueId = frame[1].jsonPrimitive.content
        when (frame[0].jsonPrimitive.content.toInt()) {
            CALL -> {
                // Answer on another thread so a slow handler never blocks the receive loop.
                Thread.ofVirtual().start {
                    val reply = try {
                        resultFrame(uniqueId, onCall(frame[2].jsonPrimitive.content, frame[3].jsonObject))
                    } catch (e: OcppError) {
                        errorFrame(uniqueId, e.code, e.message ?: "")
                    }
                    write(reply.toString())
                }
            }
            CALLRESULT, CALLERROR -> pending.remove(uniqueId)?.complete(frame)
        }
    }
}
