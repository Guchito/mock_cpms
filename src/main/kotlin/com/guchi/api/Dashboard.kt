package com.guchi.api

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Server-rendered status page. data-testid attributes give Playwright stable selectors. */
object Dashboard {

    fun render(chargers: List<JsonObject>, activeSessions: List<JsonObject>): String = """
        <!doctype html>
        <html lang="en">
        <head>
          <meta charset="utf-8">
          <meta http-equiv="refresh" content="5">
          <title>Mock CPMS</title>
          <style>
            body { font: 14px system-ui, sans-serif; margin: 2rem; color: #1a1a1a; }
            table { border-collapse: collapse; margin-bottom: 2rem; }
            th, td { padding: .4rem .8rem; border-bottom: 1px solid #ddd; text-align: left; }
            .online { color: #13795b; } .offline { color: #b3261e; font-weight: 600; }
          </style>
        </head>
        <body>
          <h1>Mock CPMS</h1>
          <p data-testid="summary">${chargers.count { it.s("online") == "true" }} of ${chargers.size} chargers online, ${activeSessions.size} charging</p>

          <h2>Chargers</h2>
          <table data-testid="chargers">
            <tr><th>ID</th><th>Model</th><th>Status</th><th>Error</th><th>Connection</th><th>Last seen</th></tr>
            ${chargers.joinToString("") { c ->
                val online = c.s("online") == "true"
                """<tr data-testid="charger-${esc(c.s("id"))}">
                     <td>${esc(c.s("id"))}</td><td>${esc(c.s("model"))}</td><td>${esc(c.s("status"))}</td>
                     <td>${esc(c.s("errorCode"))}</td>
                     <td class="${if (online) "online" else "offline"}">${if (online) "Online" else "Offline"}</td>
                     <td>${esc(c.s("secondsSinceLastSeen"))}s ago</td>
                   </tr>"""
            }}
          </table>

          <h2>Active sessions</h2>
          <table data-testid="sessions">
            <tr><th>Transaction</th><th>Charger</th><th>ID tag</th><th>Energy</th><th></th></tr>
            ${activeSessions.joinToString("") { s ->
                val path = "/api/chargers/${esc(s.s("chargerId"))}/sessions/${esc(s.s("transactionId"))}/stop"
                """<tr data-testid="session-${esc(s.s("transactionId"))}">
                     <td>${esc(s.s("transactionId"))}</td><td>${esc(s.s("chargerId"))}</td><td>${esc(s.s("idTag"))}</td>
                     <td>${esc(s.s("energyWh"))} Wh</td>
                     <td><button data-path="$path" onclick="$STOP_JS">Stop</button></td>
                   </tr>"""
            }}
          </table>
        </body>
        </html>
    """.trimIndent()

    // Constant script: the path is read from data-path, so charger data never becomes JS source.
    const val STOP_JS = "fetch(this.dataset.path, {method: 'POST'}).then(() => location.reload())"

    private fun JsonObject.s(key: String) = this[key]?.jsonPrimitive?.content ?: ""

    // Charger IDs come from the WebSocket URL, i.e. from outside: escape before rendering.
    private fun esc(value: String) = value
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&#39;")
}
