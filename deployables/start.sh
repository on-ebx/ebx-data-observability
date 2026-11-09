#!/usr/bin/env sh
# =====================================================================
# EBX Data Observability (ON EBX accelerator) - start (Linux / macOS)
# =====================================================================
#   ./start.sh                 start in the background and open the report
#   ./start.sh --no-browser    start in the background, do not open a browser
#   ./start.sh --foreground    run in this terminal (for systemd, launchd, containers)
#
# Needs Java 21 or later. Looked for in this order: ./jre (a runtime copied
# next to this script), $JAVA_HOME, then java on the PATH.
# Optional environment variables:
#   OBS_CONFIG      settings file   (default: ./ebx-data-observability.properties)
#   OBS_JAVA_OPTS   JVM options     (default: -Xms256m -Xmx1g)
#   OBS_MASTER_KEY  master key for ENC(...) passwords, when used
# =====================================================================
set -u
APP_HOME="$(cd "$(dirname "$0")" && pwd)"
. "$APP_HOME/bin/common.sh"

MODE=background
for a in "$@"; do
  case "$a" in
    --foreground) MODE=foreground ;;
    --no-browser) NO_BROWSER=yes ;;
    -h|--help) sed -n '2,16p' "$0"; exit 0 ;;
    *) echo "Unknown option: $a (try --help)"; exit 2 ;;
  esac
done

find_java || exit 1
find_jar || exit 1
read_settings

if is_running; then
  echo "Already running (PID $(cat "$PIDFILE")): $URL"
  [ "$MODE" = background ] && open_browser "$URL"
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
cd "$APP_HOME" || exit 1
set -- $JAVA_OPTS -jar "$JAR" "--spring.pid.file=$PIDFILE"

if [ "$MODE" = foreground ]; then
  echo "Starting EBX Data Observability in the foreground: $URL"
  [ "${FIRST:-}" = yes ] && print_setup
  exec "$JAVA" "$@"
fi

echo "Starting EBX Data Observability"
echo "  settings: $OBS_CONFIG"
echo "  java:     $JAVA ($JAVA_VERSION)"
nohup "$JAVA" "$@" > "$OBS_HOME/logs/console.log" 2>&1 &
echo $! > "$PIDFILE"

if wait_healthy 120; then
  echo
  echo "Running: $URL"
  echo "  history: $OBS_HOME/data    logs: $OBS_HOME/logs"
  [ "${FIRST:-}" = yes ] && print_setup
  open_browser "$URL"
  exit 0
fi
echo
echo "The service did not answer within 2 minutes. See $OBS_HOME/logs/console.log"
exit 1
