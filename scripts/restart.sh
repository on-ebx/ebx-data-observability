#!/usr/bin/env sh
# Restarts EBX Observability from the project folder (Linux / macOS). Options are those of start.sh.
# Without --port / --home it starts again with what it ran with.
. "$(dirname "$0")/build-if-needed.sh" || exit 1
OBS_BASE="$ROOT"; export OBS_BASE
exec sh "$ROOT/src/main/dist/restart.sh" "$@"
