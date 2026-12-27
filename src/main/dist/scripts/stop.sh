#!/usr/bin/env sh
# EBX Data Observability - stop (Linux / macOS). It finishes writing its data first.
set -u
# the scripts are in the scripts/ folder of the package; APP_HOME is the package (the jar, jre/)
SCRIPTS="$(cd "$(dirname "$0")" && pwd)"
APP_HOME="$(dirname "$SCRIPTS")"
. "$SCRIPTS/lib/common.sh"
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
if ! is_running; then rm -f "$PIDFILE"; echo "Not running (data: $OBS_HOME)."; exit 0; fi
PID="$(cat "$PIDFILE")"
echo "Stopping EBX Data Observability (PID $PID)"
# polite stop: the service sees this file, saves what it holds and exits
echo stop > "$OBS_HOME/ebx-data-observability.stop"
i=0
while kill -0 "$PID" 2>/dev/null && [ "$i" -lt 30 ]; do sleep 1; i=$((i + 1)); printf '.'; done
if kill -0 "$PID" 2>/dev/null; then
  echo; echo "Still running after 30 seconds; asking it to end."
  kill "$PID" 2>/dev/null; sleep 10
  kill -0 "$PID" 2>/dev/null && kill -9 "$PID" 2>/dev/null
fi
rm -f "$OBS_HOME/ebx-data-observability.stop" "$PIDFILE"
echo; echo "Stopped."
