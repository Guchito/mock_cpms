package com.guchi.sim

import com.guchi.ocpp.OcppError
import com.guchi.ocpp.now
import com.guchi.ocpp.obj
import io.micronaut.context.annotation.Requires
import io.micronaut.context.annotation.Value
import io.micronaut.context.event.ApplicationEventListener
import io.micronaut.runtime.server.event.ServerStartupEvent
import jakarta.inject.Singleton
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import kotlin.random.Random

/** Starts N fake chargers that connect to this server over real OCPP-J WebSockets. */
@Singleton
@Requires(property = "simulator.enabled", value = "true")
class ChargerSimulator(
    @Value("\${simulator.chargers:5}") private val count: Int,
) : ApplicationEventListener<ServerStartupEvent> {

    override fun onApplicationEvent(event: ServerStartupEvent) {
        val port = event.source.port
        repeat(count) { i ->
            val id = "CP-%03d".format(i + 1)
            // Two chargers misbehave on purpose so there is something to find.
            val behaviour = when (i) {
                3 -> Behaviour.GOES_SILENT
                4 -> Behaviour.FAULTED
                else -> Behaviour.NORMAL
            }
            Thread.ofVirtual().name(id).start { SimulatedCharger(id, "ws://localhost:$port/ocpp/$id", behaviour).run() }
        }
    }
}

enum class Behaviour {
    NORMAL,
    GOES_SILENT, // stops talking after a while but never closes the socket, like a dead 4G link
    FAULTED,     // reports a fault and never charges
}

class SimulatedCharger(private val id: String, url: String, private val behaviour: Behaviour) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Volatile private var stopRequested = false
    @Volatile private var startRequested: String? = null // idTag from RemoteStartTransaction
    private var remotelyStopped = false // a remotely stopped charger stays idle, so the stop is visible in demos
    private var transactionId: Int? = null
    private var meterWh = Random.nextInt(100_000, 900_000)

    private val client = OcppClient(url) { action, payload ->
        when (action) {
            "RemoteStartTransaction" ->
                if (behaviour == Behaviour.FAULTED || transactionId != null || startRequested != null) {
                    obj("status" to "Rejected")
                } else {
                    startRequested = payload["idTag"]!!.jsonPrimitive.content
                    obj("status" to "Accepted")
                }
            "RemoteStopTransaction" ->
                if (payload["transactionId"]?.jsonPrimitive?.int == transactionId) {
                    stopRequested = true
                    obj("status" to "Accepted")
                } else {
                    obj("status" to "Rejected")
                }
            else -> throw OcppError("NotImplemented", action)
        }
    }

    fun run() = try {
        val boot = client.call("BootNotification", obj("chargePointVendor" to "MockVendor", "chargePointModel" to "Sim-22kW"))
        val heartbeatInterval = boot["interval"]!!.jsonPrimitive.int

        if (behaviour == Behaviour.FAULTED) status("Faulted", "GroundFailure") else status("Available")

        var second = 0
        while (true) {
            Thread.sleep(1000)
            second++

            if (behaviour == Behaviour.GOES_SILENT && second > 40) continue // socket stays open, nothing is sent
            if (second % heartbeatInterval == 0) client.call("Heartbeat", obj())
            if (behaviour == Behaviour.FAULTED) continue

            val tx = transactionId
            if (tx == null) {
                val remoteTag = startRequested
                if (remoteTag != null) {
                    startRequested = null
                    startSession(remoteTag)
                } else if (!remotelyStopped && Random.nextInt(15) == 0) {
                    startSession()
                }
            } else {
                meterWh += 6 // ~22 kW is about 6 Wh per second
                if (second % 5 == 0) meterValues(tx)
                if (stopRequested || Random.nextInt(60) == 0) stopSession(tx, if (stopRequested) "Remote" else "Local")
            }
        }
    } catch (e: Exception) {
        log.error("{} crashed", id, e)
    }

    private fun startSession(idTag: String = "TAG-" + Random.nextInt(1000, 9999)) {
        status("Preparing")
        val auth = client.call("Authorize", obj("idTag" to idTag))
        if (auth["idTagInfo"]?.jsonObject?.get("status")?.jsonPrimitive?.content != "Accepted") return
        val result = client.call(
            "StartTransaction",
            obj("connectorId" to 1, "idTag" to idTag, "meterStart" to meterWh, "timestamp" to now()),
        )
        transactionId = result["transactionId"]!!.jsonPrimitive.int
        status("Charging")
    }

    private fun meterValues(tx: Int) = client.call(
        "MeterValues",
        obj(
            "connectorId" to 1,
            "transactionId" to tx,
            "meterValue" to buildJsonArray {
                add(obj("timestamp" to now(), "sampledValue" to buildJsonArray {
                    add(obj("value" to meterWh.toString(), "measurand" to "Energy.Active.Import.Register", "unit" to "Wh"))
                }))
            },
        ),
    )

    private fun stopSession(tx: Int, reason: String) {
        client.call("StopTransaction", obj("transactionId" to tx, "meterStop" to meterWh, "timestamp" to now(), "reason" to reason))
        transactionId = null
        remotelyStopped = reason == "Remote"
        stopRequested = false
        status("Finishing")
        status("Available")
    }

    private fun status(status: String, errorCode: String = "NoError") =
        client.call("StatusNotification", obj("connectorId" to 1, "status" to status, "errorCode" to errorCode))
}
