#!/usr/bin/env sh
# Restarts EBX Observability from the project folder (Linux / macOS): stop, rebuild when the sources changed
# ("mvn clean install" with the tests; OBS_SKIP_TESTS=1 skips them), then start. Options are those of start.sh.
# Without --port / --home it starts again with what it ran with.
OBS_REBUILD="$(cd "$(dirname "$0")" && pwd)/rebuild-if-changed.sh"; export OBS_REBUILD
. "$(dirname "$0")/build-if-needed.sh" || exit 1
OBS_BASE="$ROOT"; export OBS_BASE ROOT
exec sh "$ROOT/src/main/dist/restart.sh" "$@"
