#!/bin/sh
# Stop hook: Claude can't finish a turn while tests fail.
# Exit 2 sends stderr back to Claude so it keeps fixing; one retry max, to avoid loops.
input=$(cat)
echo "$input" | grep -q '"stop_hook_active": *true' && exit 0

cd "$CLAUDE_PROJECT_DIR" || exit 0
if ! JAVA_HOME=/opt/homebrew/opt/openjdk@25 ./gradlew test -q >/tmp/mock-cpms-test.log 2>&1; then
  echo "Tests are failing. Fix them before finishing:" >&2
  tail -40 /tmp/mock-cpms-test.log >&2
  exit 2
fi
