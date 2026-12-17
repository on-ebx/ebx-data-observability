@echo off
rem Double-click to stop EBX Observability. Same as scripts\stop.cmd.
title Stop EBX Observability
call "%~dp0..\scripts\stop.cmd" %*
if errorlevel 1 (echo. & pause & exit /b 1)
timeout /t 5
