#!/usr/bin/env sh
# EBX Data Observability - restart (Linux / macOS). Options are passed to start.sh.
# It stops the service where it runs now, then starts it with the options given;
# without --port / --home it starts again with what it ran with.
APP_HOME="$(cd "$(dirname "$0")" && pwd)"
"$APP_HOME/stop.sh" || exit 1
case " $* " in
  *" --port"*|*" --home"*) ;;
  *) if [ -f "${OBS_BASE:-$APP_HOME}/ebx-data-observability.run" ]; then
       . "${OBS_BASE:-$APP_HOME}/ebx-data-observability.run"
       [ -n "${ARG_HOME:-}" ] && { OBS_HOME="$ARG_HOME"; export OBS_HOME; }
       [ -n "${ARG_PORT:-}" ] && { OBS_PORT="$ARG_PORT"; export OBS_PORT; }
     fi ;;
esac
exec "$APP_HOME/start.sh" "$@"
