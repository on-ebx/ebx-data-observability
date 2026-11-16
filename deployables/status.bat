@echo off
rem EBX Data Observability - is it running, and does the report answer? Exit code 0 when healthy.
setlocal
set "APP_HOME=%~dp0"
set "APP_HOME=%APP_HOME:~0,-1%"
rem --home / --port: as given to start.bat (without them: where start.bat put it); other start options are ignored
set "ARG_PORT=%OBS_PORT%"
set "ARG_HOME=%OBS_HOME%"
:args
if "%~1"=="" goto argsdone
if /i "%~1"=="--port" (set "ARG_PORT=%~2" & shift & shift & goto args)
if /i "%~1"=="--home" (set "ARG_HOME=%~2" & shift & shift & goto args)
shift
goto args
:argsdone
call "%APP_HOME%\bin\common.cmd" :read_runfile
call "%APP_HOME%\bin\common.cmd" :read_settings
call "%APP_HOME%\bin\common.cmd" :is_running
if errorlevel 1 (
  echo Not running.   settings: %OBS_CONFIG%
  exit /b 3
)
call "%APP_HOME%\bin\common.cmd" :health
echo Running ^(PID %PID%^): %URL%   health: %CODE%
echo   settings: %OBS_CONFIG%
echo   data:     %OBS_HOME%
if "%CODE%"=="200" exit /b 0
exit /b 1
