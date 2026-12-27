#!/usr/bin/env sh
# Starts EBX Observability from the project folder (Linux / macOS) and opens the dashboard.
# Usage: scripts/start.sh [--port 9090] [--home /data/obs] [--no-browser] [--logs] [--foreground]
# Builds target/ebx-data-observability.jar first when it is missing, then runs the start script of
# the release package (src/main/dist/scripts/start.sh) on the project folder: its settings file,
# start-options.properties (port=, home=) and data folder. --port / --home (or OBS_PORT / OBS_HOME)
# win over start-options.properties for one run.
. "$(dirname "$0")/build.sh" || exit 1
OBS_BASE="$ROOT"; export OBS_BASE
exec sh "$ROOT/src/main/dist/scripts/start.sh" "$@"
