@echo off
rem Restarts EBX Observability from the project folder (Windows): stop, rebuild when the sources changed
rem ("mvn clean install" with the tests; OBS_SKIP_TESTS=1 skips them), then start and open the dashboard.
rem Usage: scripts\restart.cmd [--port 9090] [--home D:\obs-data] [--no-browser] [--logs]
rem   (or double-click "Restart EBX Observability.cmd" in launch\)
rem Without --port / --home it starts again with what it ran with.
setlocal
rem rebuilt below, once stopped: no "older than the sources" note now
set "OBS_REBUILD=%~dp0build.cmd"
call "%~dp0build.cmd" --if-missing || exit /b 1
set "OBS_BASE=%ROOT%"
call "%ROOT%\src\main\dist\scripts\restart.bat" %*
exit /b %errorlevel%
