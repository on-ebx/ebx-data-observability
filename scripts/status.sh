#!/usr/bin/env sh
# Is EBX Observability (started from the project folder) running, and does the dashboard answer?
# Usage: scripts/status.sh   (exit code 0 when healthy)
# Runs the status script of the release package (src/main/dist/scripts/status.sh) on the project folder.
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OBS_BASE="$ROOT"; export OBS_BASE
exec sh "$ROOT/src/main/dist/scripts/status.sh" "$@"
