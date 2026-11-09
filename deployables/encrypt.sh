#!/usr/bin/env sh
# EBX Data Observability - password tools, without starting the service.
#   ./encrypt.sh encrypt          asks for a password, prints ENC(...)
#   ./encrypt.sh genkey FILE      creates a master key file
#   ./encrypt.sh verify           checks every ENC(...) in the settings file
set -u
APP_HOME="$(cd "$(dirname "$0")" && pwd)"
. "$APP_HOME/bin/common.sh"
find_java || exit 1
find_jar || exit 1
read_settings
export OBS_CONFIG
cd "$APP_HOME" && exec "$JAVA" -jar "$JAR" "$@"
