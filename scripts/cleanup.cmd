@echo off
rem Cleans up what EBX Observability writes in its data folder (obs.home, or home= of start-options.properties).
rem   scripts\cleanup.cmd logs      deletes the log files          (data folder\logs)
rem   scripts\cleanup.cmd history   deletes the monitoring history (data folder\data)
rem   scripts\cleanup.cmd all       both
rem Settings (the properties file) and secrets (data folder\secrets) are never touched.
rem Stop the service first: scripts\stop.cmd
setlocal
set "ROOT=%~dp0.."
for %%r in ("%ROOT%") do set "ROOT=%%~fr"
set "OBS_BASE=%ROOT%"
set "APP_HOME=%ROOT%\src\main\dist"
set "ARG_PORT=" & set "ARG_HOME=%OBS_HOME%"
call "%APP_HOME%\scripts\lib\common.cmd" :read_runfile
call "%APP_HOME%\scripts\lib\common.cmd" :read_settings
set "WHAT=%~1"
if /i not "%WHAT%"=="logs" if /i not "%WHAT%"=="history" if /i not "%WHAT%"=="all" (
  echo Usage: scripts\cleanup.cmd logs ^| history ^| all
  echo Data folder: %OBS_HOME%
  exit /b 1
)
call "%APP_HOME%\scripts\lib\common.cmd" :is_running
if not errorlevel 1 (echo The service is running. Stop it first: scripts\stop.cmd & exit /b 1)
if /i "%WHAT%"=="history" goto history
if exist "%OBS_HOME%\logs" (del /q "%OBS_HOME%\logs\*" & echo Deleted log files in %OBS_HOME%\logs)
if /i "%WHAT%"=="logs" exit /b 0
:history
if exist "%OBS_HOME%\data" (del /q "%OBS_HOME%\data\observability.duckdb*" & echo Deleted the history in %OBS_HOME%\data)
exit /b 0
