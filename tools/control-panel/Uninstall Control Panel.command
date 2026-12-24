#!/usr/bin/env sh
# Double-click in Finder (macOS) to remove the control panel. Same as uninstall.sh.
cd "$(dirname "$0")" || exit 1
sh uninstall.sh
