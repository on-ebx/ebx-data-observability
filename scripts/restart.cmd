@echo off
rem Restarts ebx-data-observability (Windows): stop, then start and open the report.
rem Usage: scripts\restart.cmd [--port 9090] [--home D:\obs-data] [--no-browser] [--logs]
rem   (or double-click "Restart EBX Observability.cmd")
setlocal
rem stop it where it runs now (stop.cmd finds a --home given at start by itself)
call "%~dp0stop.cmd"
rem without --port / --home: start again with what it ran with (noted by start.cmd)
set "HASOVR="
echo.%*| findstr /i /c:"--home" /c:"--port" >nul && set "HASOVR=1"
if not defined HASOVR if exist "%~dp0..\ebx-data-observability.run.cmd" call "%~dp0..\ebx-data-observability.run.cmd"
call "%~dp0start.cmd" %*
