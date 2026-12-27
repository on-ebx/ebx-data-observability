#!/usr/bin/env sh
# EBX Data Observability - restart (Linux / macOS). Options are passed to start.sh.
# It stops the service where it runs now, then starts it with the options given;
# without --port / --home it starts again with what it ran with. Run through sh: works even where the
# scripts lost their execute permission (copied from Windows, unpacked by some tools).
# the scripts are in the scripts/ folder of the package; APP_HOME is the package (the jar, jre/)
SCRIPTS="$(cd "$(dirname "$0")" && pwd)"
APP_HOME="$(dirname "$SCRIPTS")"
sh "$SCRIPTS/stop.sh" || exit 1
# from the project folder (scripts/restart.sh): rebuild when the sources changed, once nothing runs from the jar
if [ -n "${OBS_REBUILD:-}" ]; then sh "$OBS_REBUILD" || exit 1; fi
case " $* " in
  *" --port"*|*" --home"*) ;;
  *) if [ -f "${OBS_BASE:-$APP_HOME}/ebx-data-observability.run" ]; then
       . "${OBS_BASE:-$APP_HOME}/ebx-data-observability.run"
       [ -n "${ARG_HOME:-}" ] && { OBS_HOME="$ARG_HOME"; export OBS_HOME; }
       [ -n "${ARG_PORT:-}" ] && { OBS_PORT="$ARG_PORT"; export OBS_PORT; }
     fi ;;
esac
exec sh "$SCRIPTS/start.sh" "$@"
