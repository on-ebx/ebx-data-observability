#!/usr/bin/env sh
# Starts ebx-data-observability in the background (Linux / macOS).
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OBS_CONFIG="${OBS_CONFIG:-$ROOT/ebx-data-observability.properties}"
export OBS_CONFIG
JAR="$ROOT/target/ebx-data-observability.jar"
[ -f "$JAR" ] || { echo "Jar not found: $JAR. Build it with: mvn -f $ROOT/pom.xml package"; exit 1; }
OBS_HOME="$(grep -E '^obs.home=' "$OBS_CONFIG" | cut -d= -f2-)"; OBS_HOME="${OBS_HOME:-$ROOT/observability-data}"; case "$OBS_HOME" in /*) ;; *) OBS_HOME="$ROOT/$OBS_HOME" ;; esac
PIDFILE="$OBS_HOME/ebx-data-observability.pid"
if [ -f "$PIDFILE" ] && kill -0 "$(cat "$PIDFILE")" 2>/dev/null; then echo "Already running, PID $(cat "$PIDFILE")"; exit 0; fi
mkdir -p "$OBS_HOME/logs"
cd "$ROOT" && nohup java $OBS_JAVA_OPTS -jar "$JAR" > "$OBS_HOME/logs/console.log" 2>&1 &
echo "Started, PID $!. Log: $OBS_HOME/logs/ebx-data-observability.log"
