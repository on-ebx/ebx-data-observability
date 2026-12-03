#!/usr/bin/env sh
# =====================================================================
# EBX Data Observability (ON EBX accelerator) - start (Linux / macOS)
# =====================================================================
#   ./start.sh                 start in the background and open the report
#   ./start.sh --no-browser    start in the background, do not open a browser
#   ./start.sh --foreground    run in this terminal (for systemd, launchd, containers)
#   ./start.sh --logs          start in the background and show the log live
#                              (Ctrl+C stops showing it; the service keeps running)
#   ./start.sh --port 9090     for this run, the report on this port
#   ./start.sh --home /data/obs  for this run, data and logs in this folder
#   (options can be combined; stop, status and restart then find the service by themselves)
#
# Port and data folder: start-options.properties next to this script (port=, home=),
# over obs.server.port and obs.home of the settings file. --port / --home win over both.
#
# Needs Java 17 or later (21 recommended). Looked for in this order: ./jre (a runtime copied
# next to this script), $JAVA_HOME, then java on the PATH.
# Optional environment variables:
#   OBS_CONFIG      settings file   (default: ./ebx-data-observability.properties)
#   OBS_JAVA_OPTS   JVM options     (default: java-options= of start-options.properties, else -Xms256m -Xmx2g)
#   OBS_MASTER_KEY  master key for ENC(...) passwords, when used
#   OBS_PORT, OBS_HOME  the same as --port and --home
# =====================================================================
set -u
APP_HOME="$(cd "$(dirname "$0")" && pwd)"
. "$APP_HOME/bin/common.sh"

MODE=background
LOGS=no
while [ $# -gt 0 ]; do
  case "$1" in
    --foreground) MODE=foreground ;;
    --no-browser) NO_BROWSER=yes ;;
    --logs) LOGS=yes ;;
    --port) ARG_PORT="${2:-}"; [ $# -gt 0 ] && shift ;;
    --port=*) ARG_PORT="${1#--port=}" ;;
    --home) ARG_HOME="${2:-}"; [ $# -gt 0 ] && shift ;;
    --home=*) ARG_HOME="${1#--home=}" ;;
    -h|--help) sed -n '2,25p' "$0"; exit 0 ;;
    *) echo "Unknown option: $1 (try --help)"; exit 2 ;;
  esac
  shift
done

find_java || exit 1
find_jar || exit 1
read_settings
check_port || exit 2

if is_running; then
  echo "Already running (PID $(cat "$PIDFILE")): $URL"
  [ "$MODE" = background ] && open_browser "$URL"
  if [ "$LOGS" = yes ]; then
    start_following recent "$OBS_HOME/logs/console.log"
    keep_following
  fi
  exit 0
fi

mkdir -p "$OBS_HOME/logs"
rm -f "$OBS_HOME/ebx-data-observability.stop"

if [ ! -f "$OBS_CONFIG" ]; then
  # first start: a one-time token lets a browser on another machine run the setup
  OBS_SETUP_TOKEN="${OBS_SETUP_TOKEN:-$(new_token)}"
  export OBS_SETUP_TOKEN
  FIRST=yes
fi

export OBS_CONFIG
write_runfile
cd "$BASE" || exit 1
set -- $JAVA_OPTS
[ -n "$START_OPTIONS" ] && set -- "$@" "-Dobs.start-options=$START_OPTIONS"
[ -n "$ARG_PORT$OPT_PORT" ] && set -- "$@" "-Dobs.server.port=$PORT"
[ -n "$ARG_HOME$OPT_HOME" ] && set -- "$@" "-Dobs.home=$OBS_HOME"
set -- "$@" -jar "$JAR" "--spring.pid.file=$PIDFILE"
# OBS_HOME / OBS_PORT from the environment went in as -D above; not again for Java
unset OBS_HOME OBS_PORT 2>/dev/null || true
OBS_HOME="$(dirname "$PIDFILE")"

if [ "$MODE" = foreground ]; then
  echo "Starting EBX Data Observability in the foreground: $URL"
  [ "${FIRST:-}" = yes ] && print_setup
  exec "$JAVA" "$@"
fi

echo "Starting EBX Data Observability"
echo "  settings: $OBS_CONFIG"
[ -n "$START_OPTIONS" ] && echo "  start options: $START_OPTIONS"
echo "  port:     $PORT"
echo "  data:     $OBS_HOME"
echo "  java:     $JAVA ($JAVA_VERSION)"
nohup "$JAVA" "$@" > "$OBS_HOME/logs/console.log" 2>&1 &
echo $! > "$PIDFILE"

if [ "$LOGS" = yes ]; then
  QUIET_WAIT=yes
  start_following from-start "$OBS_HOME/logs/console.log"
fi
if wait_healthy 120; then
  echo
  echo "Running: $URL"
  echo "  history: $OBS_HOME/data    logs: $OBS_HOME/logs"
  [ "${FIRST:-}" = yes ] && print_setup
  open_browser "$URL"
  [ "$LOGS" = yes ] && keep_following
  exit 0
fi
sleep 1; stop_following
echo
if is_running; then
  echo "The service did not answer within 2 minutes. See $OBS_HOME/logs/console.log"
else
  echo "The service stopped while starting. Last lines of $OBS_HOME/logs/console.log:"
  [ "$LOGS" = yes ] || tail -n 20 "$OBS_HOME/logs/console.log"
fi
exit 1
