#!/usr/bin/env sh
# Restarts ebx-data-observability (Linux / macOS). Options are those of start.sh.
# It stops the service where it runs now, then starts it with the options given; without
# --port / --home it starts again with what it ran with (noted by start.sh).
DIR="$(cd "$(dirname "$0")" && pwd)"
RUNFILE="$DIR/../ebx-data-observability.run"
"$DIR/stop.sh"
case " $* " in *" --port"*|*" --home"*) ;; *) [ -f "$RUNFILE" ] && { . "$RUNFILE"; export OBS_HOME OBS_PORT; } ;; esac
"$DIR/start.sh" "$@"
