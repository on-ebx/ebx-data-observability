@echo off
rem EBX Data Observability - is it running, and does the report answer? Exit code 0 when healthy.
setlocal
set "APP_HOME=%~dp0"
set "APP_HOME=%APP_HOME:~0,-1%"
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
