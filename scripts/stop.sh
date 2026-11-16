#!/usr/bin/env sh
# Stops ebx-data-observability (Linux / macOS).
# Usage: scripts/stop.sh [--home /data/obs]   (the data folder it was started with, when not the
# one of start-options.properties or the settings file; found by itself when started with --home)
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OBS_CONFIG="${OBS_CONFIG:-$ROOT/ebx-data-observability.properties}"
RUNFILE="$ROOT/ebx-data-observability.run"
[ -z "${OBS_HOME:-}" ] && [ -f "$RUNFILE" ] && . "$RUNFILE"
ARG_HOME="${OBS_HOME:-}"
while [ $# -gt 0 ]; do
  case "$1" in
    --home) ARG_HOME="${2:-}"; shift ;;
    --home=*) ARG_HOME="${1#--home=}" ;;
    --port) shift ;;   # start options (from restart.sh) are not for stop
  esac
  shift
done
if [ -z "$ARG_HOME" ] && [ -f "$ROOT/start-options.properties" ]; then
  ARG_HOME="$(grep -E '^[[:space:]]*home[[:space:]]*=' "$ROOT/start-options.properties" | tail -1 | cut -d= -f2- | tr -d '\r' | sed 's/^[[:space:]]*//;s/[[:space:]]*$//')"
fi
OBS_HOME="${ARG_HOME:-$(grep -E '^obs.home=' "$OBS_CONFIG" 2>/dev/null | tail -1 | cut -d= -f2-)}"; OBS_HOME="${OBS_HOME:-observability-data}"
case "$OBS_HOME" in /*) ;; *) OBS_HOME="$ROOT/$OBS_HOME" ;; esac
OBS_HOME="${OBS_HOME%/}"
PIDFILE="$OBS_HOME/ebx-data-observability.pid"
[ -f "$PIDFILE" ] || { echo "Not running (no PID file in $OBS_HOME)"; exit 0; }
PID="$(cat "$PIDFILE")"
kill "$PID" 2>/dev/null
for i in 1 2 3 4 5 6 7 8 9 10; do kill -0 "$PID" 2>/dev/null || break; sleep 1; done
kill -0 "$PID" 2>/dev/null && kill -9 "$PID"
rm -f "$PIDFILE"
echo "Stopped."
