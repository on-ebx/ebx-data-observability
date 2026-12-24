# Control panel

An always-on page at **http://localhost:48099/** to start, stop, restart and update EBX Observability on this
machine. The page stays there whether or not the service runs, so a bookmark or a pinned tab is enough.

- **Stopped:** one **Start** button.
- **Running:** **Stop** first, then **Restart** and **Open dashboard**.
- While a button works, its spinner shows and the output of the script is shown live (a build with tests takes a few
  minutes). The last output is also in `out/action.log`.
- **Details:** health, how long it has been up, process, edition, the git version, settings file and data folder.
- **Updates from GitHub:** every 15 minutes it looks for new commits on `main` (`git fetch`); when there are, it lists
  them and offers **Update and restart** (`git pull --ff-only origin main`, then `scripts/restart`, which rebuilds with
  the tests because the sources changed).
- **Recent service log:** the end of `console.log`.

The buttons run the project's own scripts (`scripts/status`, `start --no-browser`, `stop`, `restart --no-browser`:
`.sh`, or `.cmd` on Windows), so the panel does exactly what the double-click files in `launch/` do.

## Install

Java 17 or later. From this folder:

| System | Install | Remove | Starts it at login |
|---|---|---|---|
| macOS | Double-click **Install Control Panel.command** (or `sh install.sh`) | **Uninstall Control Panel.command** | launchd agent `com.onebx.ebx-observability-control`, started again if it stops |
| Linux | `sh install.sh` | `sh uninstall.sh` | systemd user service `ebx-observability-control`, started again if it stops (`loginctl enable-linger` to keep it without a session) |
| Windows | `install.cmd` | `uninstall.cmd` | a file in the Startup folder (not started again if it stops: run `install.cmd`) |

The installer opens the page. Another port: `PANEL_PORT=48100 sh install.sh` (`set PANEL_PORT=48100` on Windows).
By hand, without installing: `java -Dpanel.port=48099 ControlPanel.java` from this folder.

The service started from the panel keeps running when the panel stops or restarts.

## Safety

- Listens on 127.0.0.1 only, and answers only to `localhost` and `127.0.0.1` (a page that renames itself into this
  address cannot use it).
- Buttons are POST calls that carry a header other sites cannot send, from this page's own origin; anything else is
  refused (403). The page has a strict content security policy: no inline scripts.
- It reads no secret and changes no setting: it only runs the start, stop, restart and status scripts and `git`.

## Files

| File | What |
|---|---|
| `ControlPanel.java` | The control service, one source file, no dependencies (run as a source file) |
| `index.html`, `panel.js`, `panel.css` | The page; changes show on reload, no restart needed |
| `install.sh`, `uninstall.sh`, `install.cmd`, `uninstall.cmd` | Install or remove it (macOS and Linux; Windows) |
| `Install Control Panel.command`, `Uninstall Control Panel.command` | The same from Finder (macOS) |
| `out/` | `panel.log` and `action.log` (not in Git) |

`ControlPanelToolTest` (in `src/test`) compiles it for Java 17 with all warnings as errors and checks the page, the
status, a button and the refused calls against a fake project folder.
