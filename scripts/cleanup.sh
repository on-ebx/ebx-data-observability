#!/usr/bin/env sh
# Cleans up what ebx-data-observability writes in its service folder (obs.home).
#   scripts/cleanup.sh logs      deletes the log files          (obs.home/logs)
#   scripts/cleanup.sh history   deletes the monitoring history (obs.home/data)
#   scripts/cleanup.sh all       both
# Settings (the properties file) and secrets (obs.home/secrets) are never touched.
# Stop the service first: scripts/stop.sh
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OBS_CONFIG="${OBS_CONFIG:-$ROOT/ebx-data-observability.properties}"
OBS_HOME="$(grep -E '^obs.home=' "$OBS_CONFIG" 2>/dev/null | cut -d= -f2-)"; OBS_HOME="${OBS_HOME:-$ROOT/observability-data}"
case "$1" in logs|history|all) ;; *) echo "Usage: scripts/cleanup.sh logs | history | all   (service folder: $OBS_HOME)"; exit 1 ;; esac
PIDFILE="$OBS_HOME/ebx-data-observability.pid"
if [ -f "$PIDFILE" ] && kill -0 "$(cat "$PIDFILE")" 2>/dev/null; then echo "The service is running. Stop it first: scripts/stop.sh"; exit 1; fi
if [ "$1" = logs ] || [ "$1" = all ]; then rm -f "$OBS_HOME"/logs/* && echo "Deleted log files in $OBS_HOME/logs"; fi
if [ "$1" = history ] || [ "$1" = all ]; then rm -f "$OBS_HOME"/data/observability.duckdb* && echo "Deleted the history in $OBS_HOME/data"; fi
