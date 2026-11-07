@echo off
rem Double-click to restart EBX Observability. Same as scripts\restart.cmd.
title Restart EBX Observability
call "%~dp0scripts\restart.cmd"
if errorlevel 1 (echo. & pause & exit /b 1)
timeout /t 5
