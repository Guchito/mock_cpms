# Mock CPMS

A small Charge Point Management System: simulated chargers speak OCPP 1.6J over WebSocket to a
Micronaut + Exposed backend, and a Kotlin MCP server lets an AI query and operate it.

## Commands

Gradle needs Java 25 (Micronaut 5): prefix with `JAVA_HOME=/opt/homebrew/opt/openjdk@25`.

- Test: `./gradlew test`
- Run (CSMS + 5 simulated chargers + dashboard on :8080): `./gradlew run`
- Build the jar the MCP server runs from: `./gradlew shadowJar`. Stop the running app first; replacing the jar under a running JVM breaks class loading.

## Layout

- `ocpp/OcppServer.kt`: WebSocket endpoint `/ocpp/{chargerId}`, one handler per OCPP action
- `ocpp/ChargerConnections.kt`: open sockets plus server-initiated calls (RemoteStopTransaction)
- `db/Schema.kt`: Exposed tables `chargers`, `charging_sessions`
- `api/`: REST API (`/api/chargers`, `/api/sessions`, remote stop) and the HTML dashboard at `/`
- `sim/`: simulated chargers. CP-004 goes silent after 40 s (socket stays open), CP-005 is Faulted.
- `mcp/McpServer.kt`: MCP server over stdio. Every tool calls the REST API, never the database.

## Rules

- Never write to stdout from anything the MCP server loads: stdout is the MCP protocol channel. Logs go to stderr.
- A charger counts as offline when it is disconnected or has sent nothing for 3 heartbeat intervals. Any message counts as a sign of life.
- Anything rendered in the dashboard that came from a charger must be HTML-escaped.
- New OCPP actions get a case in `OcppServer.handle` and a step in `OcppFlowTest`.
- Run `./gradlew test` before saying a change is done. A Stop hook enforces this.
