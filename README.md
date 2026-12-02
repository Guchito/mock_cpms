# Mock CPMS: OCPP + MCP in Kotlin

A small Charge Point Management System built to learn Kotlin, Micronaut and Exposed, and to explore
how an AI assistant can operate EV charging infrastructure through MCP.

```
 simulated chargers ──OCPP 1.6J / WebSocket──▶  Micronaut CSMS ──Exposed──▶ H2
 (CP-001 … CP-005)                                   │
                                          REST API + HTML dashboard
                                             ▲                ▲
                                   Kotlin MCP server    Playwright MCP
                                             ▲                ▲
                                             └── Claude Code ─┘
```

## What it does

- **CSMS:** accepts OCPP-J connections at `/ocpp/{chargerId}` (subprotocol `ocpp1.6`) and handles
  BootNotification, Heartbeat, StatusNotification, Authorize, Start/StopTransaction and MeterValues.
  It can push RemoteStartTransaction and RemoteStopTransaction back down the open socket.
- **Offline detection:** every message updates `last_seen`. A charger is offline when it's
  disconnected or silent for 3 heartbeat intervals, which catches half-open sockets that never close.
- **Simulator:** five chargers on the JDK WebSocket client. CP-004 goes silent after 40 s without
  closing its socket, and CP-005 reports `Faulted / GroundFailure`. Chargers start and end sessions
  on their own. After a remote stop a charger stays idle (the driver has left), so the stop is visible.
  A remote start is accepted only by an idle, healthy charger; faulted or busy chargers reject it.
  The idTag `BLOCKED` is refused at Authorize, so a remote start with it never becomes a session.
- **REST API:**
  - `GET /api/chargers?offline=true|false`
  - `GET /api/sessions?active=true|false`
  - `POST /api/chargers/{id}/start?idTag=…`
  - `POST /api/chargers/{id}/sessions/{tx}/stop`

  Remote commands return the charger's reply (`Accepted`, `Rejected`), or `NotConnected` / `Timeout`.
  `Accepted` means the charger will try: the session starts or ends when it sends Start/StopTransaction.
- **Dashboard:** server-rendered operator view at `/` with live status, offline flags and a Stop button
  per session. Charger IDs come from the charger itself, so all output is escaped and the Stop button
  reads its URL from a `data-path` attribute instead of building JavaScript from charger data.
- **MCP server** (`list_chargers`, `list_offline_chargers`, `list_sessions`, `remote_start_session`, `remote_stop_session`):
  a thin adapter over the REST API, so the AI sees what operators see and goes through the same rules.
  The stop tool is marked destructive, so the client asks a human before running it.
  After changing the MCP server, rebuild with `./gradlew shadowJar` and reconnect `cpms` from `/mcp`.

## Run it

Requires Java 25 (Micronaut 5).

```sh
./gradlew test        # OCPP flow, remote start/stop and dashboard escaping, over a real WebSocket
./gradlew shadowJar   # jar used by the MCP server
./gradlew run         # CSMS + simulator + dashboard on http://localhost:8080
```

Then open Claude Code in this folder. `.mcp.json` registers both MCP servers. Try:

- "Which chargers are offline or faulted, and do any of them have an active session?"
- "How much energy has each active session delivered so far?"
- "Start a session on CP-002 with tag DEMO-1." then "Stop it." (stop asks for confirmation first)
- `/qa`: exploratory QA of the dashboard with Playwright MCP, cross-checked against the backend tools

![Dashboard](.playwright-mcp/qa-dashboard.png)

## AI workflow in this repo

- `CLAUDE.md`: commands, layout and rules for the assistant (e.g. stdout belongs to MCP)
- `.claude/commands/qa.md`: a repeatable QA routine combining two MCP servers
- `.claude/settings.json`: a Stop hook that runs the tests, so the assistant can't finish with failing tests

The first `/qa` run passed every check against the backend and also flagged a stored XSS: a charger ID
with a quote could break out of the Stop button's inline script. It's fixed, and `DashboardTest`
connects a charger named `Q'X` to keep it fixed.
