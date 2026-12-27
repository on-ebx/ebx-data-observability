@echo off
rem Stops EBX Observability started from the project folder (Windows). It finishes writing its data first.
rem Usage: scripts\stop.cmd [--home D:\obs-data]   (or double-click "Stop EBX Observability.cmd" in launch\)
rem   --home: only when it was started with another data folder and that was not noted
rem Runs the stop script of the release package (src\main\dist\scripts\stop.bat) on the project folder.
setlocal
set "ROOT=%~dp0.."
for %%r in ("%ROOT%") do set "ROOT=%%~fr"
set "OBS_BASE=%ROOT%"
call "%ROOT%\src\main\dist\scripts\stop.bat" %*
exit /b %errorlevel%
