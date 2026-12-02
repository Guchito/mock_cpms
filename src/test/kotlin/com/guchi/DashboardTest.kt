package com.guchi

import com.guchi.api.Dashboard
import com.guchi.ocpp.now
import com.guchi.ocpp.obj
import com.guchi.sim.OcppClient
import io.micronaut.context.annotation.Property
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

@MicronautTest
@Property(name = "simulator.enabled", value = "false")
class DashboardTest(private val server: EmbeddedServer) {

    @Test
    fun `a charger ID with a quote cannot break out of the Stop button script`() {
        val id = "Q'X"
        val charger = OcppClient("ws://localhost:${server.port}/ocpp/$id") { _, _ -> obj("status" to "Accepted") }
        charger.call("BootNotification", obj("chargePointVendor" to "Test", "chargePointModel" to "T1"))
        charger.call("StartTransaction", obj("connectorId" to 1, "idTag" to "TAG-1", "meterStart" to 0, "timestamp" to now()))

        val html = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI("http://localhost:${server.port}/")).build(),
            HttpResponse.BodyHandlers.ofString(),
        ).body()
        charger.close()

        // The ID is rendered (escaped), so the session row and its Stop button exist.
        assertTrue(html.contains("Q&#39;X"), html)
        assertFalse(html.contains(id), "raw charger ID in HTML")
        // Every inline script is the fixed constant: the browser decodes entities in attributes
        // before running them, so charger data must never appear inside one.
        val scripts = Regex("""onclick="([^"]*)"""").findAll(html).map { it.groupValues[1] }.toList()
        assertTrue(scripts.isNotEmpty(), "no Stop button rendered")
        scripts.forEach { assertEquals(Dashboard.STOP_JS, it) }
        assertFalse(html.contains("<script"), "unexpected <script> block")
    }
}
