#!/usr/bin/env sh
# Stops EBX Observability started from the project folder (Linux / macOS). It finishes writing its data first.
# Usage: scripts/stop.sh [--home /data/obs]   (only when started with another data folder that was not noted)
# Runs the stop script of the release package (src/main/dist/scripts/stop.sh) on the project folder.
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OBS_BASE="$ROOT"; export OBS_BASE
exec sh "$ROOT/src/main/dist/scripts/stop.sh" "$@"
