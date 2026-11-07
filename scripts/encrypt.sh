#!/usr/bin/env sh
# Encrypts a password for ebx-data-observability.properties (obs.secrets.mode=encrypted).
#   scripts/encrypt.sh               asks for the password (hidden) and prints ENC(...)
#   scripts/encrypt.sh genkey FILE   creates a new master key file
#   scripts/encrypt.sh verify 'ENC(...)'  checks a value decrypts with this host's key
# The master key comes from obs.secrets.master-key (default: the OBS_MASTER_KEY variable).
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
: "${OBS_CONFIG:=$ROOT/ebx-data-observability.properties}"
export OBS_CONFIG
JAR="$ROOT/target/ebx-data-observability.jar"
[ -f "$JAR" ] || { echo "Jar not found: $JAR (build with: mvn package)"; exit 1; }
case "$1" in
  "") exec java -jar "$JAR" encrypt ;;
  genkey|verify) exec java -jar "$JAR" "$@" ;;
  *) exec java -jar "$JAR" encrypt "$@" ;;
esac
