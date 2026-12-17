#!/usr/bin/env sh
# Double-click in Finder (macOS) to start EBX Observability. Same as scripts/start.sh.
# Downloaded from the internet, macOS may refuse it the first time: right-click it, then Open (once).
cd "$(dirname "$0")/.." || exit 1
sh "scripts/start.sh" "$@"
rc=$?
if [ "$rc" -ne 0 ]; then printf '\nPress Enter to close this window. '; read -r _; fi
exit $rc
