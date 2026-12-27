@echo off
rem EBX Data Observability - is it running, and does the dashboard answer? Exit code 0 when healthy.
setlocal
rem the scripts are in the scripts\ folder of the package; APP_HOME is the package (the jar, jre\)
set "SCRIPTS=%~dp0"
set "SCRIPTS=%SCRIPTS:~0,-1%"
for %%I in ("%SCRIPTS%\..") do set "APP_HOME=%%~fI"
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
call "%SCRIPTS%\lib\common.cmd" :read_runfile
call "%SCRIPTS%\lib\common.cmd" :read_settings
call "%SCRIPTS%\lib\common.cmd" :is_running
if errorlevel 1 (
  echo Not running.   settings: %OBS_CONFIG%
  exit /b 3
)
call "%SCRIPTS%\lib\common.cmd" :health
echo Running ^(PID %PID%^): %URL%   health: %CODE%
echo   settings: %OBS_CONFIG%
echo   data:     %OBS_HOME%
if "%CODE%"=="200" exit /b 0
exit /b 1
