#!/usr/bin/env sh
# Password tools for ebx-data-observability.properties (obs.secrets.mode=encrypted).
#   scripts/encrypt.sh               asks for the password (hidden) and prints ENC(...)
#   scripts/encrypt.sh genkey FILE   creates a new master key file
#   scripts/encrypt.sh verify 'ENC(...)'  checks a value decrypts with this host's key
# The master key comes from obs.secrets.master-key (default: the OBS_MASTER_KEY variable).
. "$(dirname "$0")/build-if-needed.sh" || exit 1
OBS_BASE="$ROOT"; export OBS_BASE
case "${1:-}" in
  "") exec sh "$ROOT/src/main/dist/encrypt.sh" encrypt ;;
  encrypt|genkey|verify) exec sh "$ROOT/src/main/dist/encrypt.sh" "$@" ;;
  *) exec sh "$ROOT/src/main/dist/encrypt.sh" encrypt "$@" ;;
esac
