#!/usr/bin/env sh
# Stops ebx-data-observability (Linux / macOS).
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OBS_CONFIG="${OBS_CONFIG:-$ROOT/ebx-data-observability.properties}"
OBS_HOME="$(grep -E '^obs.home=' "$OBS_CONFIG" | cut -d= -f2-)"; OBS_HOME="${OBS_HOME:-$ROOT/observability-data}"
PIDFILE="$OBS_HOME/ebx-data-observability.pid"
[ -f "$PIDFILE" ] || { echo "Not running (no PID file)"; exit 0; }
PID="$(cat "$PIDFILE")"
kill "$PID" 2>/dev/null
for i in 1 2 3 4 5 6 7 8 9 10; do kill -0 "$PID" 2>/dev/null || break; sleep 1; done
kill -0 "$PID" 2>/dev/null && kill -9 "$PID"
echo "Stopped."
