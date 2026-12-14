#!/usr/bin/env bash
# Dev helper: restart the backend on :8080 (kills the old one BY PID, never by name) and wait until it is healthy.
# Usage: scripts/restart-backend.sh [logfile]      Extra env (APP_TIME_SCALE=30 ..., JAVA_OPTS=-Xmx192m) is passed through.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
LOG="${1:-/tmp/visitor-tracker-backend.log}"
PID="$(ss -ltnp 2>/dev/null | grep ':8080 ' | sed -n 's/.*pid=\([0-9]*\).*/\1/p' | head -1 || true)"
if [ -n "$PID" ]; then kill "$PID"; for _ in $(seq 1 20); do kill -0 "$PID" 2>/dev/null || break; sleep 0.5; done; fi
cd "$ROOT"
APP_BOOTSTRAP_SEED_DEMO="${APP_BOOTSTRAP_SEED_DEMO:-true}" nohup java ${JAVA_OPTS:-} -jar backend/target/visitor-tracker.jar > "$LOG" 2>&1 &
for _ in $(seq 1 60); do curl -sf localhost:8080/actuator/health >/dev/null && { echo "backend up (log: $LOG)"; exit 0; }; sleep 2; done
echo "backend did not become healthy, see $LOG" >&2; exit 1
