#!/usr/bin/env sh
# EBX Data Observability - is it running, and does the report answer? Exit code 0 when healthy.
set -u
APP_HOME="$(cd "$(dirname "$0")" && pwd)"
. "$APP_HOME/bin/common.sh"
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
