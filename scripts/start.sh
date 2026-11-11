#!/usr/bin/env sh
# Starts ebx-data-observability in the background (Linux / macOS).
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OBS_CONFIG="${OBS_CONFIG:-$ROOT/ebx-data-observability.properties}"
export OBS_CONFIG
JAR="$ROOT/target/ebx-data-observability.jar"
[ -f "$JAR" ] || { echo "Jar not found: $JAR. Build it with: mvn -f $ROOT/pom.xml package"; exit 1; }
OBS_HOME="$(grep -E '^obs.home=' "$OBS_CONFIG" | cut -d= -f2-)"; OBS_HOME="${OBS_HOME:-$ROOT/observability-data}"; case "$OBS_HOME" in /*) ;; *) OBS_HOME="$ROOT/$OBS_HOME" ;; esac
PIDFILE="$OBS_HOME/ebx-data-observability.pid"
LOG="$OBS_HOME/logs/console.log"
LOGS=no
for a in "$@"; do
  case "$a" in
    --logs) LOGS=yes ;;   # show the log live; Ctrl+C stops showing it, the service keeps running
    *) echo "Unknown option: $a (use --logs)"; exit 2 ;;
  esac
done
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
  echo "Already running, PID $(cat "$PIDFILE")"
  [ "$LOGS" = yes ] && follow 40
  exit 0
fi
mkdir -p "$OBS_HOME/logs"
cd "$ROOT" || exit 1
nohup java $OBS_JAVA_OPTS -XX:+ExitOnOutOfMemoryError -jar "$JAR" > "$LOG" 2>&1 &   # out of memory: exit rather than run on half-broken
echo $! > "$PIDFILE"
echo "Started, PID $!. Log: $OBS_HOME/logs/ebx-data-observability.log"
[ "$LOGS" = yes ] && follow +1
exit 0
