# Shared by start.sh, stop.sh, restart.sh and status.sh. Not meant to be run on its own.

# ---- Java 21+: ./jre, then JAVA_HOME, then the PATH
find_java() {
  JAVA=""
  for j in "$APP_HOME/jre/bin/java" "$APP_HOME/jre/Contents/Home/bin/java" "${JAVA_HOME:+$JAVA_HOME/bin/java}"; do
    [ -n "$j" ] && [ -x "$j" ] && { JAVA="$j"; break; }
  done
  [ -z "$JAVA" ] && JAVA="$(command -v java 2>/dev/null || true)"
  if [ -z "$JAVA" ]; then
    echo "Java was not found. Install Java 21 or later (for example Eclipse Temurin 21),"
    echo "set JAVA_HOME, or copy a Java runtime into $APP_HOME/jre."
    return 1
  fi
  JAVA_VERSION="$("$JAVA" -version 2>&1 | sed -n 's/.*version "\([^"]*\)".*/\1/p' | head -1)"
  major="$(echo "$JAVA_VERSION" | cut -d. -f1)"
  case "$major" in ''|*[!0-9]*) major=0 ;; esac
  if [ "$major" -lt 21 ]; then
    echo "Java $JAVA_VERSION found at $JAVA, but Java 21 or later is needed."
    echo "Install Java 21, set JAVA_HOME, or copy a Java 21 runtime into $APP_HOME/jre."
    return 1
  fi
  # out of memory: exit (the service manager restarts it) rather than run on half-broken
  JAVA_OPTS="${OBS_JAVA_OPTS:--Xms256m -Xmx1g} -XX:+ExitOnOutOfMemoryError"
}

# ---- the application: next to the scripts (package), or a build in ../target (source checkout)
find_jar() {
  JAR="$APP_HOME/ebx-data-observability.jar"
  [ -f "$JAR" ] || JAR="$APP_HOME/../target/ebx-data-observability.jar"
  if [ ! -f "$JAR" ]; then
    echo "ebx-data-observability.jar is missing from $APP_HOME."
    echo "Use the release zip (target/ebx-data-observability-<version>.zip), or build the project with 'mvn package'."
    return 1
  fi
}

# ---- settings that the scripts need: data folder and the report address
prop() { [ -f "$OBS_CONFIG" ] && grep -E "^[[:space:]]*$1[[:space:]]*=" "$OBS_CONFIG" | tail -1 | cut -d= -f2- | sed 's/^[[:space:]]*//;s/[[:space:]]*$//'; }
read_settings() {
  OBS_CONFIG="${OBS_CONFIG:-$APP_HOME/ebx-data-observability.properties}"
  OBS_HOME="$(prop obs.home)"; OBS_HOME="${OBS_HOME:-observability-data}"
  case "$OBS_HOME" in /*) ;; *) OBS_HOME="$APP_HOME/$OBS_HOME" ;; esac
  PIDFILE="$OBS_HOME/ebx-data-observability.pid"
  PORT="$(prop obs.server.port)"; PORT="${PORT:-48090}"
  HTTPS_PORT="$(prop obs.server.https.port)"; HTTPS_PORT="${HTTPS_PORT:-8443}"
  URL="http://localhost:$PORT/"
  if [ "$(prop obs.server.https.enabled)" = true ] && [ "$(prop obs.server.http.enabled)" = false ]; then
    URL="https://localhost:$HTTPS_PORT/"
  fi
}

is_running() { [ -f "$PIDFILE" ] && kill -0 "$(cat "$PIDFILE")" 2>/dev/null; }

health_code() {
  if command -v curl >/dev/null 2>&1; then curl -k -s -o /dev/null -w '%{http_code}' "${URL}actuator/health" 2>/dev/null
  elif command -v wget >/dev/null 2>&1; then wget -q --no-check-certificate -O /dev/null "${URL}actuator/health" 2>/dev/null && echo 200
  else echo unknown; fi
}

wait_healthy() {
  i=0
  while [ "$i" -lt "$1" ]; do
    code="$(health_code)"
    [ "$code" = 200 ] && return 0
    [ "$code" = unknown ] && { sleep 15; return 0; }
    is_running || return 1
    sleep 2; i=$((i + 2)); [ "${QUIET_WAIT:-}" = yes ] || printf '.'
  done
  return 1
}

# --logs: show the log live while the service starts ($1 = from-start | recent).
# Ctrl+C stops showing it; the service runs on (it was started in the background,
# where Ctrl+C does not reach it).
start_following() {
  if [ "$1" = recent ]; then tail -n 40 -F "$2" 2>/dev/null &
  else tail -n +1 -F "$2" 2>/dev/null & fi
  TAIL_PID=$!
  echo "Showing the log: $2   (Ctrl+C stops showing it; the service keeps running)"
}

keep_following() {
  trap 'kill "$TAIL_PID" 2>/dev/null; echo; echo "Stopped showing the log; the service keeps running."; exit 0' INT TERM
  while kill -0 "$TAIL_PID" 2>/dev/null; do
    if ! is_running; then
      sleep 1; kill "$TAIL_PID" 2>/dev/null
      echo; echo "The service stopped."
      exit 1
    fi
    sleep 2
  done
}

stop_following() { [ -n "${TAIL_PID:-}" ] && kill "$TAIL_PID" 2>/dev/null; return 0; }

new_token() {
  if command -v openssl >/dev/null 2>&1; then openssl rand -hex 16
  else od -An -N16 -tx1 /dev/urandom | tr -d ' \n'; fi
}

print_setup() {
  host="$(hostname 2>/dev/null || echo this-server)"
  echo
  echo "First start: open the guided setup"
  echo "  on this machine:      ${URL}setup.html"
  echo "  from another machine: $(echo "$URL" | sed "s#localhost#$host#")setup.html?token=$OBS_SETUP_TOKEN"
  echo "  (the token works only until the setup is saved)"
}

open_browser() {
  [ "${NO_BROWSER:-}" = yes ] && return 0
  case "$(uname -s 2>/dev/null)" in
    Darwin) open "$1" >/dev/null 2>&1 ;;
    *) if [ -n "${DISPLAY:-}${WAYLAND_DISPLAY:-}" ] && command -v xdg-open >/dev/null 2>&1; then xdg-open "$1" >/dev/null 2>&1 & fi ;;
  esac
  return 0
}
