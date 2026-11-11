#!/usr/bin/env sh
# Restarts ebx-data-observability (Linux / macOS).
DIR="$(cd "$(dirname "$0")" && pwd)"
"$DIR/stop.sh"; "$DIR/start.sh" "$@"
