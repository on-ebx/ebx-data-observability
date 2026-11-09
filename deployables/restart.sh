#!/usr/bin/env sh
# EBX Data Observability - restart (Linux / macOS). Options are passed to start.sh.
APP_HOME="$(cd "$(dirname "$0")" && pwd)"
"$APP_HOME/stop.sh" && exec "$APP_HOME/start.sh" "$@"
