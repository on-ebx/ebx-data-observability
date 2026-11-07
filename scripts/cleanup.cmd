@echo off
rem Cleans up what ebx-data-observability writes in its service folder (obs.home).
rem   scripts\cleanup.cmd logs      deletes the log files          (obs.home\logs)
rem   scripts\cleanup.cmd history   deletes the monitoring history (obs.home\data)
rem   scripts\cleanup.cmd all       both
rem Settings (the properties file) and secrets (obs.home\secrets) are never touched.
rem Stop the service first: scripts\stop.cmd
setlocal
set "ROOT=%~dp0.."
if "%OBS_CONFIG%"=="" set "OBS_CONFIG=%ROOT%\ebx-data-observability.properties"
set "OBS_HOME=%ROOT%\observability-data"
for /f "usebackq tokens=1,* delims==" %%a in (`findstr /b /c:"obs.home=" "%OBS_CONFIG%" 2^>nul`) do set "OBS_HOME=%%b"
set "OBS_HOME=%OBS_HOME:/=\%"
if "%OBS_HOME:~1,1%"==":" goto abs
if "%OBS_HOME:~0,2%"=="\\" goto abs
set "OBS_HOME=%ROOT%\%OBS_HOME%"
:abs
set "WHAT=%~1"
if /i not "%WHAT%"=="logs" if /i not "%WHAT%"=="history" if /i not "%WHAT%"=="all" (
  echo Usage: scripts\cleanup.cmd logs ^| history ^| all
  echo Service folder: %OBS_HOME%
  exit /b 1
)
if not exist "%OBS_HOME%\ebx-data-observability.pid" goto stopped
set /p PID=<"%OBS_HOME%\ebx-data-observability.pid"
tasklist /FI "PID eq %PID%" 2>nul | find "%PID%" >nul
if not errorlevel 1 (echo The service is running. Stop it first: scripts\stop.cmd & exit /b 1)
:stopped
if /i "%WHAT%"=="logs" goto logs
if /i "%WHAT%"=="history" goto history
:logs
if exist "%OBS_HOME%\logs" (del /q "%OBS_HOME%\logs\*" & echo Deleted log files in %OBS_HOME%\logs)
if /i "%WHAT%"=="logs" exit /b 0
:history
if exist "%OBS_HOME%\data" (del /q "%OBS_HOME%\data\observability.duckdb*" & echo Deleted the history in %OBS_HOME%\data)
exit /b 0
