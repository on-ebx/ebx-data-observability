@echo off
rem Restarts EBX Observability from the project folder (Windows): stop, then start and open the dashboard.
rem Usage: scripts\restart.cmd [--port 9090] [--home D:\obs-data] [--no-browser] [--logs]
rem   (or double-click "Restart EBX Observability.cmd")
rem Without --port / --home it starts again with what it ran with.
setlocal
call "%~dp0build-if-needed.cmd" || exit /b 1
set "OBS_BASE=%ROOT%"
call "%ROOT%\src\main\dist\restart.bat" %*
exit /b %errorlevel%
