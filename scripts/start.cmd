@echo off
rem Starts EBX Observability from the project folder (Windows) and opens the dashboard.
rem Usage: scripts\start.cmd [--port 9090] [--home D:\obs-data] [--no-browser] [--logs] [--foreground]
rem   (from any folder, or double-click "Start EBX Observability.cmd" in launch\)
rem Builds target\ebx-data-observability.jar first when it is missing, then runs the start script of
rem the release package (src\main\dist\scripts\start.bat) on the project folder: its settings file,
rem start-options.properties (port=, home=) and data folder. --port / --home (or OBS_PORT / OBS_HOME)
rem win over start-options.properties for one run.
setlocal
call "%~dp0build.cmd" --if-missing || exit /b 1
set "OBS_BASE=%ROOT%"
call "%ROOT%\src\main\dist\scripts\start.bat" %*
exit /b %errorlevel%
