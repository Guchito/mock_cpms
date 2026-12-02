---
description: Exploratory QA of the dashboard with Playwright MCP, cross-checked against the cpms MCP tools
---

QA the running Mock CPMS dashboard. The app must already be running on http://localhost:8080 (`./gradlew run`); if it isn't, say so and stop.

1. Get the truth from the backend: call the `cpms` tools `list_chargers` and `list_sessions` (active: true).
2. With the `playwright` tools, open http://localhost:8080 and take a snapshot.
3. Check that the page agrees with the backend:
   - The summary line ("X of Y chargers online, Z charging") matches the tool data.
   - Every charger is listed with the right status and error code. CP-005 shows Faulted / GroundFailure.
   - Online/Offline matches the `online` flag. If the app has run for more than about 70 seconds, CP-004 must show Offline.
4. Test the remote stop flow: click Stop on one active session, wait for the reload, and confirm with
   `list_sessions` that the session now has a `stoppedAt` and is gone from the page.
5. Look for anything broken: console errors, unescaped text, layout problems.

Report a table of each check with pass/fail and evidence. Don't change code unless I ask.
