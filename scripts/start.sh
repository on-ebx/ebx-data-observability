#!/usr/bin/env sh
# Starts ebx-data-observability in the background (Linux / macOS).
# Usage: scripts/start.sh [--port 9090] [--home /data/obs] [--logs]
#   --logs   show the log live; Ctrl+C stops showing it, the service keeps running
# The port and the folder for the history and the logs come from start-options.properties in
# the project folder (port=, home=), over obs.server.port and obs.home of the settings file.
# For one run, --port / --home (or the environment variables OBS_PORT / OBS_HOME) win over it.
# Builds the application first when target/ebx-data-observability.jar is missing.
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OBS_CONFIG="${OBS_CONFIG:-$ROOT/ebx-data-observability.properties}"
export OBS_CONFIG
JAR="$ROOT/target/ebx-data-observability.jar"
ARG_PORT="${OBS_PORT:-}"
ARG_HOME="${OBS_HOME:-}"
LOGS=no
while [ $# -gt 0 ]; do
  case "$1" in
    --logs) LOGS=yes ;;
    --port) ARG_PORT="${2:-}"; shift ;;
    --port=*) ARG_PORT="${1#--port=}" ;;
    --home) ARG_HOME="${2:-}"; shift ;;
    --home=*) ARG_HOME="${1#--home=}" ;;
    *) echo "Unknown option: $1 (use --port N, --home folder, --logs)"; exit 2 ;;
  esac
  shift
done
# given for this run (noted for stop and restart), else start-options.properties
GIVEN_PORT="$ARG_PORT"; GIVEN_HOME="$ARG_HOME"
START_OPTIONS="$ROOT/start-options.properties"
[ -f "$START_OPTIONS" ] || START_OPTIONS=""
opt() { [ -n "$START_OPTIONS" ] && grep -E "^[[:space:]]*$1[[:space:]]*=" "$START_OPTIONS" | tail -1 | cut -d= -f2- | tr -d '\r' | sed 's/^[[:space:]]*//;s/[[:space:]]*$//'; }
ARG_PORT="${ARG_PORT:-$(opt port)}"
ARG_HOME="${ARG_HOME:-$(opt home)}"
case "$ARG_PORT" in ''|[1-9]|[1-9][0-9]|[1-9][0-9][0-9]|[1-9][0-9][0-9][0-9]|[1-9][0-9][0-9][0-9][0-9]) ;; *) echo "The port must be a number, for example 9090 (got \"$ARG_PORT\" from --port, OBS_PORT or start-options.properties)"; exit 2 ;; esac
prop() { [ -f "$OBS_CONFIG" ] && grep -E "^[[:space:]]*$1[[:space:]]*=" "$OBS_CONFIG" | tail -1 | cut -d= -f2- | sed 's/^[[:space:]]*//;s/[[:space:]]*$//'; }
OBS_HOME="${ARG_HOME:-$(prop obs.home)}"; OBS_HOME="${OBS_HOME:-observability-data}"
case "$OBS_HOME" in /*) ;; *) OBS_HOME="$ROOT/$OBS_HOME" ;; esac
OBS_HOME="${OBS_HOME%/}"
PORT="${ARG_PORT:-$(prop obs.server.port)}"; PORT="${PORT:-48090}"
PIDFILE="$OBS_HOME/ebx-data-observability.pid"
LOG="$OBS_HOME/logs/console.log"
running() { [ -f "$PIDFILE" ] && kill -0 "$(cat "$PIDFILE")" 2>/dev/null; }
follow() {   # $1 = tail start (+1 = first line, 40 = last lines)
  tail -n "$1" -F "$LOG" 2>/dev/null &
  T=$!
  echo "Showing the log: $LOG   (Ctrl+C stops showing it; the service keeps running)"
  trap 'kill $T 2>/dev/null; echo; echo "Stopped showing the log; the service keeps running."; exit 0' INT TERM
  sleep 3
  while kill -0 "$T" 2>/dev/null; do
    running || { sleep 1; kill $T 2>/dev/null; echo; echo "The service stopped."; exit 1; }
    sleep 2
  done
}
if running; then
  echo "Already running, PID $(cat "$PIDFILE"): http://localhost:$PORT/"
  [ "$LOGS" = yes ] && follow 40
  exit 0
fi
if [ ! -f "$JAR" ]; then
  command -v mvn >/dev/null 2>&1 || { echo "Not built yet, and Maven (mvn) is not on the PATH: build with mvn -f $ROOT/pom.xml package"; exit 1; }
  echo "The application is not built yet; building it now (a few minutes the first time)..."
  mvn -q -f "$ROOT/pom.xml" -DskipTests package || { echo "Build failed; run mvn -f $ROOT/pom.xml package to see why."; exit 1; }
fi
mkdir -p "$OBS_HOME/logs"
cd "$ROOT" || exit 1
# port and data folder from the start options win over the settings file
set --
[ -n "$START_OPTIONS" ] && set -- "$@" "-Dobs.start-options=$START_OPTIONS"
[ -n "$ARG_PORT" ] && set -- "$@" "-Dobs.server.port=$PORT"
[ -n "$ARG_HOME" ] && set -- "$@" "-Dobs.home=$OBS_HOME"
[ -n "$ARG_PORT" ] && echo "  port: $PORT"
[ -n "$ARG_HOME" ] && echo "  data: $OBS_HOME"
# OBS_HOME / OBS_PORT went in as -D when given; not again for Java (they would pin the file values)
nohup env -u OBS_HOME -u OBS_PORT java $OBS_JAVA_OPTS "$@" -XX:+ExitOnOutOfMemoryError -jar "$JAR" > "$LOG" 2>&1 &   # out of memory: exit rather than run on half-broken
echo $! > "$PIDFILE"
# given for this run (--port / --home): noted, so stop.sh and restart.sh find it without the options again
RUNFILE="$ROOT/ebx-data-observability.run"
rm -f "$RUNFILE"
[ -n "$GIVEN_HOME" ] && echo "OBS_HOME='$OBS_HOME'" >> "$RUNFILE"
[ -n "$GIVEN_PORT" ] && echo "OBS_PORT='$PORT'" >> "$RUNFILE"
echo "Started, PID $!: http://localhost:$PORT/   Log: $OBS_HOME/logs/ebx-data-observability.log"
[ "$LOGS" = yes ] && follow +1
exit 0
