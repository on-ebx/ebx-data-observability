# Shared by start.sh, stop.sh, restart.sh, status.sh and encrypt.sh. Not meant to be run on its own.
#
# APP_HOME: the package folder (the jar and jre/ in the release package); the scripts are in its scripts/ folder.
# BASE:     the folder of the installation: settings file, start-options.properties (launch/ in the
#           project folder), data folder (a relative home= is inside BASE).
#           The same folder in the release package. OBS_BASE sets another one: the project's
#           developer scripts (scripts/) use the project folder, with the jar built in target/.
BASE="${OBS_BASE:-$APP_HOME}"

# ---- Java 17+: ./jre, then JAVA_HOME, then the PATH, then the usual install folders (a PATH java older than 17, or
# macOS's /usr/bin/java stub without a Java installed, does not stop the search)
java_major() {
  JAVA_VERSION="$("$1" -version 2>&1 | sed -n 's/.*version "\([^"]*\)".*/\1/p' | head -1)"
  m="$(echo "$JAVA_VERSION" | cut -d. -f1)"
  case "$m" in ''|*[!0-9]*) m=0 ;; esac
  echo "$m"
}
java_candidates() {
  for j in "$APP_HOME/jre/bin/java" "$APP_HOME/jre/Contents/Home/bin/java" "${JAVA_HOME:+$JAVA_HOME/bin/java}" "$(command -v java 2>/dev/null)"; do
    [ -n "$j" ] && echo "$j"
  done
  # macOS: the Java of java_home, then the installed JDKs; Linux: the JDKs of the package manager and of SDKMAN
  if [ -x /usr/libexec/java_home ]; then
    h="$(/usr/libexec/java_home -v 17+ 2>/dev/null)" && [ -n "$h" ] && echo "$h/bin/java"
  fi
  for j in /Library/Java/JavaVirtualMachines/*/Contents/Home/bin/java /opt/homebrew/opt/openjdk*/bin/java /usr/local/opt/openjdk*/bin/java \
           /usr/lib/jvm/*/bin/java /usr/java/*/bin/java /opt/java/*/bin/java "$HOME"/.sdkman/candidates/java/*/bin/java; do
    [ -x "$j" ] && echo "$j"
  done
}
find_java() {
  JAVA=""
  first=""
  cands="$(java_candidates)"
  # one candidate per line: a folder name with spaces stays whole
  old_ifs="$IFS"; IFS='
'
  for j in $cands; do
    [ -x "$j" ] || continue
    [ -z "$first" ] && first="$j"
    if [ "$(java_major "$j")" -ge 17 ]; then JAVA="$j"; break; fi
  done
  IFS="$old_ifs"
  if [ -z "$JAVA" ]; then
    if [ -z "$first" ]; then
      echo "Java was not found. Install Java 17 or later (Java 21 recommended, for example Eclipse Temurin 21),"
    elif [ "$(java_major "$first")" -eq 0 ]; then
      echo "$first did not run (on macOS, /usr/bin/java only asks to install Java). Install Java 17 or later (Java 21 recommended),"
    else
      echo "Java $(java_major "$first") found at $first, but Java 17 or later is needed. Install Java 17 or later (21 recommended),"
    fi
    echo "set JAVA_HOME, or copy a Java runtime into $APP_HOME/jre."
    return 1
  fi
  JAVA_VERSION="$("$JAVA" -version 2>&1 | sed -n 's/.*version "\([^"]*\)".*/\1/p' | head -1)"
  # Java options: OBS_JAVA_OPTS, else java-options= of start-options.properties, else the default.
  # Out of memory: exit (the service manager restarts it) rather than run on half-broken.
  OPT_JAVA="$(opt java-options)"
  JAVA_OPTS="${OBS_JAVA_OPTS:-${OPT_JAVA:--Xms256m -Xmx1g}} -XX:+ExitOnOutOfMemoryError"
}

# ---- the application: next to the scripts (package), or a build in target/ (source checkout)
find_jar() {
  JAR="$APP_HOME/ebx-data-observability.jar"
  [ -f "$JAR" ] || JAR="$BASE/target/ebx-data-observability.jar"
  [ -f "$JAR" ] || JAR="$APP_HOME/../../../target/ebx-data-observability.jar"
  if [ ! -f "$JAR" ]; then
    echo "ebx-data-observability.jar is missing from $APP_HOME."
    echo "Use the release zip (target/ebx-data-observability-<version>.zip), or build the project with 'mvn package'."
    return 1
  fi
}

# ---- settings that the scripts need: data folder and the dashboard address
prop() { [ -f "$OBS_CONFIG" ] && grep -E "^[[:space:]]*$1[[:space:]]*=" "$OBS_CONFIG" | tail -1 | cut -d= -f2- | sed 's/^[[:space:]]*//;s/[[:space:]]*$//'; }
# port and data folder: --port / --home (or OBS_PORT / OBS_HOME) for one run (ARG_*), else
# start-options.properties of the installation (OPT_*), else the settings file
# (next to the scripts in the release package; in launch/ of the project folder)
START_OPTIONS="$BASE/start-options.properties"
[ -f "$START_OPTIONS" ] || START_OPTIONS="$BASE/launch/start-options.properties"
[ -f "$START_OPTIONS" ] || START_OPTIONS=""
opt() { [ -n "$START_OPTIONS" ] && grep -E "^[[:space:]]*$1[[:space:]]*=" "$START_OPTIONS" | tail -1 | cut -d= -f2- | tr -d '\r' | sed 's/^[[:space:]]*//;s/[[:space:]]*$//'; }
RUNFILE="$BASE/ebx-data-observability.run"
ARG_HOME="${OBS_HOME:-}"
ARG_PORT="${OBS_PORT:-}"
read_settings() {
  OBS_CONFIG="${OBS_CONFIG:-$BASE/ebx-data-observability.properties}"
  OPT_HOME="$(opt home)"; OPT_PORT="$(opt port)"
  OBS_HOME="${ARG_HOME:-${OPT_HOME:-$(prop obs.home)}}"; OBS_HOME="${OBS_HOME:-observability-data}"
  case "$OBS_HOME" in /*) ;; *) OBS_HOME="$BASE/$OBS_HOME" ;; esac
  case "$OBS_HOME" in */) OBS_HOME="${OBS_HOME%/}" ;; esac
  PIDFILE="$OBS_HOME/ebx-data-observability.pid"
  PORT="${ARG_PORT:-${OPT_PORT:-$(prop obs.server.port)}}"; PORT="${PORT:-48090}"
  HTTPS_PORT="$(prop obs.server.https.port)"; HTTPS_PORT="${HTTPS_PORT:-8443}"
  context_path
  URL="http://localhost:$PORT$CTX/"
  if [ "$(prop obs.server.https.enabled)" = true ] && [ "$(prop obs.server.http.enabled)" = false ]; then
    URL="https://localhost:$HTTPS_PORT$CTX/"
  fi
}
# the path of the dashboard (obs.server.context-path) as the service takes it: /ebx-observability when the settings
# file does not set it; /a or /a/b; empty for the root of the port (blank, /, or a value that is not a valid path: the
# service then stays at the root too)
context_path() {
  if [ -f "$OBS_CONFIG" ] && grep -Eq "^[[:space:]]*obs\.server\.context-path[[:space:]]*=" "$OBS_CONFIG"; then
    CTX="$(prop obs.server.context-path | tr -d '\r')"
  else
    CTX=/ebx-observability
  fi
  CTX="/${CTX#/}"
  while [ "${CTX%/}" != "$CTX" ]; do CTX="${CTX%/}"; done
  case "$CTX" in *[!A-Za-z0-9._~/-]*|*//*|*/.*) CTX="" ;; esac
}

# ---- --port / --home
check_port() {
  case "$PORT" in ''|0*|*[!0-9]*) echo "The port must be a number, for example 9090 (got \"$PORT\" from --port, OBS_PORT, start-options.properties or the settings file)"; return 2 ;; esac
}
# stop, status and restart without --home / --port find the service where start put it
read_runfile() { [ -z "$ARG_HOME$ARG_PORT" ] && [ -f "$RUNFILE" ] && . "$RUNFILE"; return 0; }
# start notes the --home / --port it was given (removed when it was given none)
write_runfile() {
  rm -f "$RUNFILE"
  [ -z "$ARG_HOME$ARG_PORT" ] && return 0
  echo "# written by start.sh: where the service runs, for stop, status and restart" > "$RUNFILE"
  [ -n "$ARG_HOME" ] && echo "ARG_HOME='$OBS_HOME'" >> "$RUNFILE"
  [ -n "$ARG_PORT" ] && echo "ARG_PORT='$PORT'" >> "$RUNFILE"
  return 0
}

# running: the process of the pid file is alive and is this service (a pid file left by a crash may name a pid the
# system has since given to another program: that one is neither "already running" nor stopped by stop.sh)
is_running() {
  [ -f "$PIDFILE" ] || return 1
  pid="$(tr -dc '0-9' < "$PIDFILE" 2>/dev/null)"
  [ -n "$pid" ] || return 1
  kill -0 "$pid" 2>/dev/null || return 1
  if [ -r "/proc/$pid/cmdline" ]; then
    tr '\000' ' ' < "/proc/$pid/cmdline" 2>/dev/null | grep -q 'ebx-data-observability'
    return $?
  fi
  args="$(ps -p "$pid" -o args= 2>/dev/null)" || return 0
  [ -z "$args" ] && return 0
  echo "$args" | grep -q 'ebx-data-observability'
}

# the dashboard's health over HTTP, never through a proxy (http_proxy / https_proxy would send localhost to it);
# without curl or wget: "started" once the log says the service started, "failed" when it says it did not
health_code() {
  if command -v curl >/dev/null 2>&1; then
    curl -k -s --noproxy '*' --max-time 5 -o /dev/null -w '%{http_code}' "${URL}actuator/health" 2>/dev/null
  elif command -v wget >/dev/null 2>&1; then
    wget -q -S --no-proxy --no-check-certificate -T 5 -t 1 -O /dev/null "${URL}actuator/health" 2>&1 | sed -n 's/^ *HTTP\/[0-9.]* \([0-9][0-9][0-9]\).*/\1/p' | tail -1
  elif grep -q 'STARTED .* edition) on' "$OBS_HOME/logs/console.log" 2>/dev/null; then echo started
  elif grep -q 'APPLICATION FAILED TO START' "$OBS_HOME/logs/console.log" 2>/dev/null; then echo failed
  else echo 000; fi
}

# waits until the dashboard answers (at most $1 seconds). 0: it answers; 1: the service stopped; 2: no answer in time.
# HEALTH is what it answered last: 200 (all well), 503 (it runs but reports a problem), started (seen in its log).
wait_healthy() {
  i=0
  while [ "$i" -lt "$1" ]; do
    HEALTH="$(health_code)"
    # an answer counts only while this service runs: another program on the port does not make it started
    case "$HEALTH" in
      200|503|started) is_running && return 0; return 1 ;;
      failed) return 1 ;;
    esac
    is_running || return 1
    sleep 2; i=$((i + 2)); [ "${QUIET_WAIT:-}" = yes ] || printf '.'
  done
  return 2
}

# the last lines of the logs, for a start that failed
show_last_lines() {
  for f in "$OBS_HOME/logs/console.log" "$OBS_HOME/logs/ebx-data-observability.log"; do
    [ -s "$f" ] || continue
    echo "---- last lines of $f"
    tail -n 25 "$f"
    return 0
  done
  echo "(no log was written: Java may not have started; try scripts/start.sh --foreground to see why)"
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
  echo "  on this machine:      ${URL}setup"
  echo "  from another machine: $(echo "$URL" | sed "s#localhost#$host#")setup?token=$OBS_SETUP_TOKEN"
  echo "  (the token works only until the setup is saved)"
}

# first start: what the service found when it looked for EBX on this machine (setup/FirstStartCheck writes one line
# starting with "First start: " in console.log a few seconds after the start), shown under the setup address
show_ebx_search() {
  i=0; line=""
  while [ "$i" -lt 15 ]; do
    line="$(grep -h 'First start: ' "$OBS_HOME/logs/console.log" 2>/dev/null | tail -1)"
    [ -n "$line" ] && break
    is_running || return 0
    sleep 1; i=$((i + 1))
  done
  echo
  echo "EBX on this machine (what the guided setup can pick):"
  if [ -z "$line" ]; then
    echo "  still looking; the result will be in $OBS_HOME/logs/console.log"
    return 0
  fi
  case "$line" in *WARN*) tag="WARNING: " ;; *) tag="" ;; esac
  printf '%s%s\n' "$tag" "${line#*First start: }" | fold -s -w 100 | sed 's/ *$//; s/^/  /'
}

# runs a browser launcher; it counts when it is still running after 3 s, or ended without an error
try_launcher() {
  "$@" >/dev/null 2>&1 &
  lp=$!
  n=0
  while [ "$n" -lt 3 ]; do
    kill -0 "$lp" 2>/dev/null || { wait "$lp"; return $?; }
    sleep 1; n=$((n + 1))
  done
  return 0
}

# opens the dashboard in a browser: BROWSER when set; macOS open; on Windows' Linux (WSL) the Windows browser; on a
# Linux desktop xdg-open, gio, sensible-browser... Says how to open it when no browser can be opened from here (SSH,
# a server without desktop, none of those programs), instead of failing silently.
open_browser() {
  [ "${NO_BROWSER:-}" = yes ] && return 0
  # the browser the user chose (BROWSER, as many tools read it)
  if [ -n "${BROWSER:-}" ] && command -v "${BROWSER%% *}" >/dev/null 2>&1 && try_launcher ${BROWSER} "$1"; then return 0; fi
  if [ "$(uname -s 2>/dev/null)" = Darwin ]; then
    open "$1" >/dev/null 2>&1 && return 0
    echo "Open EBX Observability in your browser: $1"; return 0
  fi
  # Windows Subsystem for Linux: the browser of Windows
  if [ -n "${WSL_DISTRO_NAME:-}" ] || grep -qi microsoft /proc/version 2>/dev/null; then
    command -v wslview >/dev/null 2>&1 && try_launcher wslview "$1" && return 0
    for c in cmd.exe /mnt/c/Windows/System32/cmd.exe; do
      if command -v "$c" >/dev/null 2>&1; then (cd /mnt/c 2>/dev/null; try_launcher "$c" /c start '""' "$1") && return 0; fi
    done
    echo "Open EBX Observability in your Windows browser: $1"; return 0
  fi
  if [ -z "${DISPLAY:-}${WAYLAND_DISPLAY:-}" ]; then
    echo "Open EBX Observability in your browser: $1"
    echo "  (no desktop session in this terminal, as over SSH or on a server: no browser is opened here)"
    return 0
  fi
  for l in xdg-open "gio open" sensible-browser x-www-browser gnome-open kde-open firefox google-chrome chromium chromium-browser; do
    command -v "${l%% *}" >/dev/null 2>&1 || continue
    # shellcheck disable=SC2086
    try_launcher $l "$1" && return 0
  done
  echo "Open EBX Observability in your browser: $1"
  echo "  (no browser could be opened from this terminal: install xdg-utils, or set BROWSER)"
  return 0
}
