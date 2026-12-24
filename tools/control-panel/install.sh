#!/usr/bin/env sh
# Installs the control panel of EBX Observability: an always-on page at http://localhost:48099/ with Start, Stop,
# Restart and Update. It starts at login and starts again if it stops: a launchd agent on macOS, a systemd user
# service on Linux. Run it again after a change to reinstall. uninstall.sh removes it.
# Usage: tools/control-panel/install.sh   (PANEL_PORT=48100 for another port)
set -u
DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$DIR/../.." && pwd)"
PORT="${PANEL_PORT:-48099}"
LABEL="com.onebx.ebx-observability-control"
fail() { echo; echo "$1"; exit 1; }

[ -f "$ROOT/scripts/status.sh" ] || fail "Not inside the ebx-data-observability project: $ROOT"
case "$(uname -s)" in
  Darwin) JH="$(/usr/libexec/java_home -v 17+ 2>/dev/null)"; JAVA="$JH/bin/java" ;;
  *) JAVA="$(command -v java)"; [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ] && JAVA="$JAVA_HOME/bin/java" ;;
esac
[ -n "$JAVA" ] && [ -x "$JAVA" ] || fail "Java 17 or later was not found. Install it (or set JAVA_HOME), then run this again."
"$JAVA" -version 2>&1 | head -1 | grep -Eq '"(1[7-9]|[2-9][0-9])' || fail "$JAVA is older than Java 17. Install Java 17 or later."
mkdir -p "$DIR/out"
echo "Project: $ROOT"
echo "Java:    $JAVA"

install_macos() {
  PLIST="$HOME/Library/LaunchAgents/$LABEL.plist"
  mkdir -p "$HOME/Library/LaunchAgents"
  cat > "$PLIST" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>$LABEL</string>
  <key>ProgramArguments</key>
  <array>
    <string>$JAVA</string><string>-Xmx64m</string><string>-Djava.awt.headless=true</string>
    <string>-Dobs.root=$ROOT</string><string>-Dpanel.port=$PORT</string><string>$DIR/ControlPanel.java</string>
  </array>
  <key>WorkingDirectory</key><string>$DIR</string>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><true/>
  <key>ThrottleInterval</key><integer>10</integer>
  <key>AbandonProcessGroup</key><true/>
  <key>ProcessType</key><string>Background</string>
  <key>EnvironmentVariables</key>
  <dict><key>PATH</key><string>/opt/homebrew/bin:/opt/homebrew/sbin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin</string></dict>
  <key>StandardOutPath</key><string>$DIR/out/panel.log</string>
  <key>StandardErrorPath</key><string>$DIR/out/panel.log</string>
</dict>
</plist>
EOF
  launchctl bootout "gui/$(id -u)/$LABEL" 2>/dev/null
  sleep 1
  launchctl bootstrap "gui/$(id -u)" "$PLIST" 2>/dev/null || launchctl load -w "$PLIST" || fail "launchctl could not load $PLIST"
}

install_linux() {
  command -v systemctl >/dev/null 2>&1 || fail "systemd was not found. Start the panel by hand: cd $DIR && $JAVA -Dpanel.port=$PORT ControlPanel.java"
  UNIT="$HOME/.config/systemd/user/ebx-observability-control.service"
  mkdir -p "$(dirname "$UNIT")"
  cat > "$UNIT" <<EOF
[Unit]
Description=EBX Observability control panel (http://localhost:$PORT/)

[Service]
WorkingDirectory=$DIR
ExecStart="$JAVA" -Xmx64m -Djava.awt.headless=true "-Dobs.root=$ROOT" -Dpanel.port=$PORT "$DIR/ControlPanel.java"
Restart=always
RestartSec=10
# EBX Observability started from the panel keeps running when the panel stops or restarts
KillMode=process
StandardOutput=append:$DIR/out/panel.log
StandardError=append:$DIR/out/panel.log

[Install]
WantedBy=default.target
EOF
  systemctl --user daemon-reload && systemctl --user enable ebx-observability-control.service >/dev/null 2>&1 \
    && systemctl --user restart ebx-observability-control.service || fail "systemctl --user could not start the panel."
  echo "To keep it running when you are logged out: loginctl enable-linger $(id -un)"
}

case "$(uname -s)" in
  Darwin) install_macos ;;
  *) install_linux ;;
esac

printf 'Starting the control panel'
code=""; i=0
while [ $i -lt 40 ]; do
  code="$(curl -s --noproxy '*' --max-time 2 -o /dev/null -w '%{http_code}' "http://localhost:$PORT/api/status" 2>/dev/null)"
  [ "$code" = 200 ] && break
  printf '.'; sleep 1; i=$((i + 1))
done
echo
[ "$code" = 200 ] || { tail -20 "$DIR/out/panel.log" 2>/dev/null; fail "The control panel did not answer on port $PORT (log above: $DIR/out/panel.log)."; }
echo "Control panel running: http://localhost:$PORT/  (starts at login)"
case "$(uname -s)" in
  Darwin) open "http://localhost:$PORT/" ;;
  *) command -v xdg-open >/dev/null 2>&1 && xdg-open "http://localhost:$PORT/" >/dev/null 2>&1 & ;;
esac
exit 0
