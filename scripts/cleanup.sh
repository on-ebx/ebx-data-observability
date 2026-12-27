#!/usr/bin/env sh
# Cleans up what EBX Observability writes in its data folder (obs.home, or home= of start-options.properties).
#   scripts/cleanup.sh logs      deletes the log files          (data folder/logs)
#   scripts/cleanup.sh history   deletes the monitoring history (data folder/data)
#   scripts/cleanup.sh all       both
# Settings (the properties file) and secrets (data folder/secrets) are never touched.
# Stop the service first: scripts/stop.sh
set -u
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OBS_BASE="$ROOT"
APP_HOME="$ROOT/src/main/dist"
. "$APP_HOME/scripts/lib/common.sh"
read_runfile
read_settings
case "${1:-}" in logs|history|all) ;; *) echo "Usage: scripts/cleanup.sh logs | history | all   (data folder: $OBS_HOME)"; exit 1 ;; esac
if is_running; then echo "The service is running. Stop it first: scripts/stop.sh"; exit 1; fi
if [ "$1" = logs ] || [ "$1" = all ]; then rm -f "$OBS_HOME"/logs/* && echo "Deleted log files in $OBS_HOME/logs"; fi
if [ "$1" = history ] || [ "$1" = all ]; then rm -f "$OBS_HOME"/data/observability.duckdb* && echo "Deleted the history in $OBS_HOME/data"; fi
