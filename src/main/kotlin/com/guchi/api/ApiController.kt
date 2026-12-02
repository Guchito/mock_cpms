package com.guchi.api

import com.guchi.db.Chargers
import com.guchi.db.ChargingSessions
import com.guchi.ocpp.ChargerConnections
import com.guchi.ocpp.obj
import io.micronaut.context.annotation.Value
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.QueryValue
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.Duration
import java.time.Instant

@Controller
@ExecuteOn(TaskExecutors.BLOCKING) // JDBC and waiting on chargers are blocking: keep them off the event loop
class ApiController(
    private val connections: ChargerConnections,
    @Value("\${ocpp.heartbeat-interval:10}") heartbeatInterval: Long,
) {
    // Offline after missing ~3 heartbeats: one missed beat on a flaky 4G link is normal.
    private val offlineAfter = Duration.ofSeconds(heartbeatInterval * 3)

    @Get("/api/chargers", produces = [MediaType.APPLICATION_JSON])
    fun chargers(@QueryValue(defaultValue = "false") offline: Boolean): String =
        JsonArray(chargerRows().filter { !offline || it["online"]?.jsonPrimitive?.content == "false" }).toString()

    @Get("/api/sessions", produces = [MediaType.APPLICATION_JSON])
    fun sessions(@QueryValue(defaultValue = "false") active: Boolean): String =
        JsonArray(sessionRows(active)).toString()

    // Accepted only means the charger will try: the session exists once it sends StartTransaction.
    @Post("/api/chargers/{chargerId}/start", produces = [MediaType.APPLICATION_JSON])
    fun start(chargerId: String, @QueryValue(defaultValue = "REMOTE") idTag: String): String =
        connections.remoteStart(chargerId, idTag).toString()

    @Post("/api/chargers/{chargerId}/sessions/{transactionId}/stop", produces = [MediaType.APPLICATION_JSON])
    fun stop(chargerId: String, transactionId: Int): String =
        connections.remoteStop(chargerId, transactionId).toString()

    @Get("/", produces = [MediaType.TEXT_HTML])
    fun dashboard(): String = Dashboard.render(chargerRows(), sessionRows(activeOnly = true))

    private fun chargerRows(): List<JsonObject> = transaction {
        val cutoff = Instant.now().minus(offlineAfter)
        Chargers.selectAll().orderBy(Chargers.id).map { r ->
            val lastSeen = r[Chargers.lastSeen]
            // Connected but silent = a half-open socket (e.g. dead 4G link). Heartbeats catch it.
            val online = r[Chargers.connected] && lastSeen != null && lastSeen.isAfter(cutoff)
            obj(
                "id" to r[Chargers.id],
                "vendor" to r[Chargers.vendor],
                "model" to r[Chargers.model],
                "status" to r[Chargers.status],
                "errorCode" to r[Chargers.errorCode],
                "online" to online,
                "lastSeen" to lastSeen?.toString(),
                "secondsSinceLastSeen" to lastSeen?.let { Duration.between(it, Instant.now()).seconds },
            )
        }
    }

    private fun sessionRows(activeOnly: Boolean): List<JsonObject> = transaction {
        val all = ChargingSessions.selectAll().orderBy(ChargingSessions.id, SortOrder.DESC)
        val query = if (activeOnly) all.where { ChargingSessions.stoppedAt.isNull() } else all
        query.map { r ->
            obj(
                "transactionId" to r[ChargingSessions.id],
                "chargerId" to r[ChargingSessions.chargerId],
                "idTag" to r[ChargingSessions.idTag],
                "energyWh" to r[ChargingSessions.meterLastWh] - r[ChargingSessions.meterStartWh],
                "startedAt" to r[ChargingSessions.startedAt].toString(),
                "stoppedAt" to r[ChargingSessions.stoppedAt]?.toString(),
                "active" to (r[ChargingSessions.stoppedAt] == null),
            )
        }
    }
}
