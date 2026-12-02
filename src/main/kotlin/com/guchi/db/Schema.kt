package com.guchi.db

import io.micronaut.context.annotation.Context
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.timestamp
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import javax.sql.DataSource

object Chargers : Table("chargers") {
    val id = varchar("id", 64)                 // OCPP charge point identity, from the WebSocket URL
    val vendor = varchar("vendor", 64).nullable()
    val model = varchar("model", 64).nullable()
    val status = varchar("status", 32).default("Unknown")
    val errorCode = varchar("error_code", 64).default("NoError")
    val connected = bool("connected").default(false)
    val lastSeen = timestamp("last_seen").nullable()  // updated on EVERY message, not only Heartbeats
    override val primaryKey = PrimaryKey(id)
}

object ChargingSessions : Table("charging_sessions") {
    val id = integer("id").autoIncrement()     // doubles as the OCPP 1.6 transactionId
    val chargerId = varchar("charger_id", 64).references(Chargers.id)
    val idTag = varchar("id_tag", 32)
    val meterStartWh = integer("meter_start_wh")
    val meterLastWh = integer("meter_last_wh")
    val meterStopWh = integer("meter_stop_wh").nullable()
    val startedAt = timestamp("started_at")
    val stoppedAt = timestamp("stopped_at").nullable()
    override val primaryKey = PrimaryKey(id)
}

/** Connects Exposed to Micronaut's Hikari pool and creates the tables at startup. */
@Context
class Db(dataSource: DataSource) {
    init {
        Database.connect(dataSource)
        transaction { SchemaUtils.create(Chargers, ChargingSessions) }
    }
}
