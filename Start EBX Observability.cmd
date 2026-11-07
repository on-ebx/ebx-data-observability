@echo off
rem Double-click to start EBX Observability. Same as scripts\start.cmd.
title Start EBX Observability
call "%~dp0scripts\start.cmd"
if errorlevel 1 (echo. & pause & exit /b 1)
timeout /t 5
