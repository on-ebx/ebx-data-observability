#!/usr/bin/env sh
# Removes the control panel of EBX Observability (macOS launchd agent or Linux systemd user service).
# EBX Observability itself keeps running, or stays stopped. install.sh puts the panel back.
LABEL="com.onebx.ebx-observability-control"
case "$(uname -s)" in
  Darwin)
    PLIST="$HOME/Library/LaunchAgents/$LABEL.plist"
    launchctl bootout "gui/$(id -u)/$LABEL" 2>/dev/null || launchctl unload "$PLIST" 2>/dev/null
    rm -f "$PLIST" ;;
  *)
    systemctl --user disable --now ebx-observability-control.service 2>/dev/null
    rm -f "$HOME/.config/systemd/user/ebx-observability-control.service"
    systemctl --user daemon-reload 2>/dev/null ;;
esac
echo "Control panel removed. tools/control-panel/install.sh puts it back."
