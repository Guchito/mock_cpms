package com.guchi.ocpp

import com.guchi.db.Chargers
import com.guchi.db.ChargingSessions
import io.micronaut.context.annotation.Value
import io.micronaut.websocket.WebSocketSession
import io.micronaut.websocket.annotation.OnClose
import io.micronaut.websocket.annotation.OnMessage
import io.micronaut.websocket.annotation.OnOpen
import io.micronaut.websocket.annotation.ServerWebSocket
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.jdbc.upsert
import org.slf4j.LoggerFactory
import java.time.Instant

/**
 * The CSMS side of OCPP 1.6J. Chargers open a WebSocket to /ocpp/{chargerId}
 * with the "ocpp1.6" subprotocol and exchange CALL / CALLRESULT / CALLERROR frames.
 */
// ponytail: JDBC runs on the WebSocket event loop. Fine for in-memory H2; move to a blocking executor for a real DB.
@ServerWebSocket("/ocpp/{chargerId}", subprotocols = "ocpp1.6")
class OcppServer(
    private val connections: ChargerConnections,
    @Value("\${ocpp.heartbeat-interval:10}") private val heartbeatInterval: Int,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @OnOpen
    fun onOpen(chargerId: String, session: WebSocketSession) {
        connections.register(chargerId, session)
        markSeen(chargerId, connected = true)
        log.info("{} connected", chargerId)
    }

    @OnClose
    fun onClose(chargerId: String, session: WebSocketSession) {
        connections.unregister(chargerId, session)
        markSeen(chargerId, connected = false)
        log.info("{} disconnected", chargerId)
    }

    @OnMessage
    fun onMessage(chargerId: String, message: String, session: WebSocketSession) {
        // Any message proves the charger is alive, not only Heartbeats.
        markSeen(chargerId, connected = true)

        val frame = try {
            Json.parseToJsonElement(message).jsonArray
        } catch (e: Exception) {
            log.warn("{} sent an unparseable frame: {}", chargerId, message)
            return // no uniqueId to answer to
        }
        val uniqueId = frame[1].jsonPrimitive.content

        when (frame[0].jsonPrimitive.content.toInt()) {
            CALL -> {
                val reply = try {
                    resultFrame(uniqueId, handle(chargerId, frame[2].jsonPrimitive.content, frame[3].jsonObject))
                } catch (e: OcppError) {
                    errorFrame(uniqueId, e.code, e.message ?: "")
                } catch (e: Exception) {
                    log.error("{} failed to handle {}", chargerId, message, e)
                    errorFrame(uniqueId, "InternalError", "unexpected error")
                }
                session.sendSync(reply.toString())
            }
            CALLRESULT, CALLERROR -> connections.complete(uniqueId, frame)
            else -> session.sendSync(errorFrame(uniqueId, "ProtocolError", "unknown message type").toString())
        }
    }

    private fun handle(cp: String, action: String, p: JsonObject): JsonObject = transaction {
        when (action) {
            "BootNotification" -> {
                Chargers.update({ Chargers.id eq cp }) {
                    it[vendor] = p.str("chargePointVendor")
                    it[model] = p.str("chargePointModel")
                }
                // The CSMS decides the heartbeat interval here.
                obj("status" to "Accepted", "currentTime" to now(), "interval" to heartbeatInterval)
            }

            "Heartbeat" -> obj("currentTime" to now()) // also lets the charger sync its clock

            "StatusNotification" -> {
                Chargers.update({ Chargers.id eq cp }) {
                    it[status] = p.str("status")
                    it[errorCode] = p.str("errorCode")
                }
                obj()
            }

            "Authorize" -> obj("idTagInfo" to idTagInfo(p.str("idTag")))

            "StartTransaction" -> {
                val meterStart = p.int("meterStart")
                val transactionId = ChargingSessions.insert {
                    it[chargerId] = cp
                    it[idTag] = p.str("idTag")
                    it[meterStartWh] = meterStart
                    it[meterLastWh] = meterStart
                    it[startedAt] = Instant.parse(p.str("timestamp"))
                }[ChargingSessions.id]
                obj("transactionId" to transactionId, "idTagInfo" to idTagInfo(p.str("idTag")))
            }

            "MeterValues" -> {
                val transactionId = p["transactionId"]?.jsonPrimitive?.content?.toInt()
                val energyWh = latestEnergyWh(p)
                if (transactionId != null && energyWh != null) {
                    ChargingSessions.update({ ChargingSessions.id eq transactionId }) { it[meterLastWh] = energyWh }
                }
                obj()
            }

            "StopTransaction" -> {
                val meterStop = p.int("meterStop")
                ChargingSessions.update({ ChargingSessions.id eq p.int("transactionId") }) {
                    it[meterStopWh] = meterStop
                    it[meterLastWh] = meterStop
                    it[stoppedAt] = Instant.parse(p.str("timestamp"))
                }
                obj()
            }

            else -> throw OcppError("NotImplemented", "action '$action' is not supported")
        }
    }

    // Demo rule: one blocked card so the Authorize flow has a negative path.
    private fun idTagInfo(idTag: String) = obj("status" to if (idTag == "BLOCKED") "Blocked" else "Accepted")

    /** Reads Energy.Active.Import.Register (the default measurand) from a MeterValues payload, in Wh. */
    private fun latestEnergyWh(p: JsonObject): Int? = p["meterValue"]?.jsonArray
        ?.flatMap { it.jsonObject["sampledValue"]?.jsonArray ?: emptyList() }
        ?.map { it.jsonObject }
        ?.lastOrNull { (it["measurand"]?.jsonPrimitive?.content ?: "Energy.Active.Import.Register") == "Energy.Active.Import.Register" }
        ?.let { sample ->
            val value = sample.str("value").toDouble()
            if (sample["unit"]?.jsonPrimitive?.content == "kWh") (value * 1000).toInt() else value.toInt()
        }

    private fun markSeen(cp: String, connected: Boolean) = transaction {
        Chargers.upsert {
            it[id] = cp
            it[lastSeen] = Instant.now()
            it[Chargers.connected] = connected
        }
    }
}
