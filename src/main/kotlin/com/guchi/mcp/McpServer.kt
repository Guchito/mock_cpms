package com.guchi.mcp

import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.StdioServerTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.net.ConnectException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * MCP server over stdio. A thin adapter: every tool calls the CPMS REST API,
 * so the AI sees exactly what the dashboard sees and can't bypass the API's rules.
 */
fun main() {
    // stdout is the MCP channel: stop the SDK's logger from printing its banner there.
    System.setProperty("kotlin-logging.logStartupMessage", "false")
    val baseUrl = System.getenv("CPMS_URL") ?: "http://localhost:8080"
    val http = HttpClient.newHttpClient()

    fun request(method: String, path: String): CallToolResult = try {
        val req = HttpRequest.newBuilder(URI(baseUrl + path)).method(method, HttpRequest.BodyPublishers.noBody()).build()
        val res = http.send(req, HttpResponse.BodyHandlers.ofString())
        CallToolResult(listOf(TextContent(res.body())), isError = res.statusCode() >= 400)
    } catch (e: ConnectException) {
        CallToolResult(listOf(TextContent("The CPMS is not running at $baseUrl. Start it with ./gradlew run.")), isError = true)
    }

    fun error(message: String) = CallToolResult(listOf(TextContent(message)), isError = true)

    val server = Server(
        Implementation(name = "mock-cpms", version = "0.1"),
        ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false))),
    )

    server.addTool(
        name = "list_chargers",
        description = "List all chargers with status (OCPP StatusNotification), error code, online flag and seconds since last message.",
        toolAnnotations = ToolAnnotations(readOnlyHint = true),
    ) { request("GET", "/api/chargers") }

    server.addTool(
        name = "list_offline_chargers",
        description = "List chargers considered offline: disconnected, or connected but silent for more than 3 heartbeat intervals.",
        toolAnnotations = ToolAnnotations(readOnlyHint = true),
    ) { request("GET", "/api/chargers?offline=true") }

    server.addTool(
        name = "list_sessions",
        description = "List charging sessions (OCPP transactions) with energy delivered in Wh. Newest first.",
        inputSchema = ToolSchema(
            properties = buildJsonObject {
                putJsonObject("active") {
                    put("type", "boolean")
                    put("description", "Only sessions that are still charging")
                }
            },
        ),
        toolAnnotations = ToolAnnotations(readOnlyHint = true),
    ) { call ->
        val active = call.arguments?.get("active")?.jsonPrimitive?.booleanOrNull ?: false
        request("GET", "/api/sessions?active=$active")
    }

    server.addTool(
        name = "remote_start_session",
        description = "Start a charging session by sending OCPP RemoteStartTransaction. The charger answers Accepted or " +
            "Rejected (e.g. faulted or already charging); the session appears in list_sessions a moment after Accepted.",
        inputSchema = ToolSchema(
            properties = buildJsonObject {
                putJsonObject("charger_id") { put("type", "string") }
                putJsonObject("id_tag") {
                    put("type", "string")
                    put("description", "RFID tag to charge on. Defaults to REMOTE.")
                }
            },
            required = listOf("charger_id"),
        ),
        toolAnnotations = ToolAnnotations(readOnlyHint = false, destructiveHint = false),
    ) { call ->
        val chargerId = call.arguments?.get("charger_id")?.jsonPrimitive?.content
        val idTag = call.arguments?.get("id_tag")?.jsonPrimitive?.content ?: "REMOTE"
        if (chargerId == null) {
            error("charger_id (string) is required")
        } else {
            val enc = { v: String -> URLEncoder.encode(v, Charsets.UTF_8) }
            request("POST", "/api/chargers/${enc(chargerId)}/start?idTag=${enc(idTag)}")
        }
    }

    server.addTool(
        name = "remote_stop_session",
        description = "Stop a charging session by sending OCPP RemoteStopTransaction to the charger. This affects a real driver.",
        inputSchema = ToolSchema(
            properties = buildJsonObject {
                putJsonObject("charger_id") { put("type", "string") }
                putJsonObject("transaction_id") { put("type", "integer") }
            },
            required = listOf("charger_id", "transaction_id"),
        ),
        toolAnnotations = ToolAnnotations(destructiveHint = true),
    ) { call ->
        val chargerId = call.arguments?.get("charger_id")?.jsonPrimitive?.content
        val transactionId = call.arguments?.get("transaction_id")?.jsonPrimitive?.intOrNull
        if (chargerId == null || transactionId == null) {
            error("charger_id (string) and transaction_id (integer) are required")
        } else {
            request("POST", "/api/chargers/${URLEncoder.encode(chargerId, Charsets.UTF_8)}/sessions/$transactionId/stop")
        }
    }

    runBlocking {
        val transport = StdioServerTransport(System.`in`.asSource().buffered(), System.out.asSink().buffered())
        val session = server.createSession(transport)
        val closed = Job()
        session.onClose { closed.complete() }
        closed.join()
    }
}
