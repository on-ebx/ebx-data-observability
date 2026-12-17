@echo off
rem Double-click to restart EBX Observability: stop, rebuild with "mvn clean install" when the sources changed, start. Options such as --port 9090 or --home D:\obs-data can follow (from a command prompt or a shortcut). Same as scripts\restart.cmd.
title Restart EBX Observability
call "%~dp0..\scripts\restart.cmd" %*
if errorlevel 1 (echo. & pause & exit /b 1)
timeout /t 5
