#!/usr/bin/env sh
# EBX Data Observability - is it running, and does the dashboard answer? Exit code 0 when healthy.
set -u
APP_HOME="$(cd "$(dirname "$0")" && pwd)"
. "$APP_HOME/bin/common.sh"
# --home / --port: as given to start.sh (without them: where start.sh put it); other start options are ignored
while [ $# -gt 0 ]; do
  case "$1" in
    --port) ARG_PORT="${2:-}"; [ $# -gt 0 ] && shift ;;
    --port=*) ARG_PORT="${1#--port=}" ;;
    --home) ARG_HOME="${2:-}"; [ $# -gt 0 ] && shift ;;
    --home=*) ARG_HOME="${1#--home=}" ;;
  esac
  shift
done
read_runfile
read_settings
if is_running; then
  code="$(health_code)"
  echo "Running (PID $(cat "$PIDFILE")): $URL   health: $code"
  echo "  settings: $OBS_CONFIG"
  echo "  data:     $OBS_HOME"
  [ "$code" = 200 ] && exit 0 || exit 1
fi
echo "Not running.   settings: $OBS_CONFIG"
exit 3
