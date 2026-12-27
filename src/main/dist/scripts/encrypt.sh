#!/usr/bin/env sh
# EBX Data Observability - password tools, without starting the service.
#   scripts/encrypt.sh encrypt          asks for a password, prints ENC(...)
#   scripts/encrypt.sh genkey FILE      creates a master key file
#   scripts/encrypt.sh verify           checks every ENC(...) in the settings file
set -u
# the scripts are in the scripts/ folder of the package; APP_HOME is the package (the jar, jre/)
SCRIPTS="$(cd "$(dirname "$0")" && pwd)"
APP_HOME="$(dirname "$SCRIPTS")"
. "$SCRIPTS/lib/common.sh"
find_java || exit 1
find_jar || exit 1
read_settings
export OBS_CONFIG
cd "$BASE" && exec "$JAVA" -jar "$JAR" "$@"
