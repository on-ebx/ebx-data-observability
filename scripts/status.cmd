@echo off
rem Is EBX Observability (started from the project folder) running, and does the dashboard answer?
rem Usage: scripts\status.cmd   (exit code 0 when healthy)
setlocal
set "ROOT=%~dp0.."
for %%r in ("%ROOT%") do set "ROOT=%%~fr"
set "OBS_BASE=%ROOT%"
call "%ROOT%\src\main\dist\scripts\status.bat" %*
exit /b %errorlevel%
