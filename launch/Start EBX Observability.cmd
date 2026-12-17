@echo off
rem Double-click to start EBX Observability. Options such as --port 9090 or --home D:\obs-data can follow (from a command prompt or a shortcut). Same as scripts\start.cmd.
title Start EBX Observability
call "%~dp0..\scripts\start.cmd" %*
if errorlevel 1 (echo. & pause & exit /b 1)
timeout /t 5
