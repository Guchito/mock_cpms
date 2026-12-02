package com.guchi

import com.guchi.ocpp.CALLERROR
import com.guchi.ocpp.OcppError
import com.guchi.ocpp.callFrame
import com.guchi.ocpp.now
import com.guchi.ocpp.obj
import com.guchi.sim.OcppClient
import io.micronaut.context.annotation.Property
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

@MicronautTest
@Property(name = "simulator.enabled", value = "false")
class OcppFlowTest(private val server: EmbeddedServer) {

    private val http = HttpClient.newHttpClient()

    @Test
    fun `a charger boots, charges, is stopped remotely, and unknown actions are rejected`() {
        var remoteStopFor: Int? = null
        val charger = OcppClient("ws://localhost:${server.port}/ocpp/TEST-1") { action, payload ->
            if (action != "RemoteStopTransaction") throw OcppError("NotImplemented", action)
            remoteStopFor = payload["transactionId"]!!.jsonPrimitive.int
            obj("status" to "Accepted")
        }

        // Boot: the CSMS accepts and sets the heartbeat interval.
        val boot = charger.call("BootNotification", obj("chargePointVendor" to "Test", "chargePointModel" to "T1"))
        assertEquals("Accepted", boot["status"]!!.jsonPrimitive.content)
        assertEquals(10, boot["interval"]!!.jsonPrimitive.int)

        // Start a transaction at 1000 Wh, then report 1500 Wh.
        val tx = charger.call(
            "StartTransaction",
            obj("connectorId" to 1, "idTag" to "TAG-1", "meterStart" to 1000, "timestamp" to now()),
        )["transactionId"]!!.jsonPrimitive.int
        charger.call("MeterValues", Json.parseToJsonElement(
            """{"connectorId":1,"transactionId":$tx,"meterValue":[{"timestamp":"${now()}","sampledValue":[{"value":"1.5","unit":"kWh"}]}]}""",
        ).jsonObject)

        val active = Json.parseToJsonElement(get("/api/sessions?active=true")).jsonArray.single().jsonObject
        assertEquals(tx, active["transactionId"]!!.jsonPrimitive.int)
        assertEquals(500, active["energyWh"]!!.jsonPrimitive.int)

        // The CSMS pushes RemoteStopTransaction down the same socket; the charger accepts.
        val stop = post("/api/chargers/TEST-1/sessions/$tx/stop")
        assertEquals("Accepted", Json.parseToJsonElement(stop).jsonObject["status"]!!.jsonPrimitive.content)
        assertEquals(tx, remoteStopFor)

        // Unknown actions get a CALLERROR, not a crash.
        val reply = charger.send(callFrame("x-1", "DoSomethingWeird", obj()))
        assertEquals(CALLERROR, reply[0].jsonPrimitive.int)
        assertEquals("NotImplemented", reply[2].jsonPrimitive.content)

        charger.close()
    }

    @Test
    fun `the CSMS can start a session remotely`() {
        var startFor: String? = null
        val charger = OcppClient("ws://localhost:${server.port}/ocpp/TEST-2") { action, payload ->
            if (action != "RemoteStartTransaction") throw OcppError("NotImplemented", action)
            startFor = payload["idTag"]!!.jsonPrimitive.content
            obj("status" to "Accepted")
        }
        charger.call("BootNotification", obj("chargePointVendor" to "Test", "chargePointModel" to "T1"))

        val start = post("/api/chargers/TEST-2/start?idTag=TAG-9")
        assertEquals("Accepted", Json.parseToJsonElement(start).jsonObject["status"]!!.jsonPrimitive.content)
        assertEquals("TAG-9", startFor)

        // A charger that isn't connected can't be reached.
        val missing = post("/api/chargers/NOPE/start")
        assertEquals("NotConnected", Json.parseToJsonElement(missing).jsonObject["status"]!!.jsonPrimitive.content)

        charger.close()
    }

    private fun get(path: String) = http.send(
        HttpRequest.newBuilder(URI("http://localhost:${server.port}$path")).build(),
        HttpResponse.BodyHandlers.ofString(),
    ).body()

    private fun post(path: String) = http.send(
        HttpRequest.newBuilder(URI("http://localhost:${server.port}$path")).POST(HttpRequest.BodyPublishers.noBody()).build(),
        HttpResponse.BodyHandlers.ofString(),
    ).body()
}
