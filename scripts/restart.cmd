@echo off
rem Restarts ebx-data-observability (Windows): stop, then start and open the report.
rem Usage: scripts\restart.cmd [--no-browser] [--logs]   (or double-click "Restart EBX Observability.cmd")
call "%~dp0stop.cmd"
call "%~dp0start.cmd" %*
