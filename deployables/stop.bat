@echo off
rem EBX Data Observability - stop (Windows). It finishes writing its data first.
setlocal
set "APP_HOME=%~dp0"
set "APP_HOME=%APP_HOME:~0,-1%"
call "%APP_HOME%\bin\common.cmd" :read_settings
call "%APP_HOME%\bin\common.cmd" :is_running
if errorlevel 1 (
  del "%PIDFILE%" >nul 2>&1
  echo Not running.
  exit /b 0
)
echo Stopping EBX Data Observability ^(PID %PID%^)
rem polite stop: the service sees this file, saves what it holds and exits
echo stop> "%OBS_HOME%\ebx-data-observability.stop"
set /a TRIES=0
:wait
timeout /t 1 /nobreak >nul
tasklist /FI "PID eq %PID%" 2>nul | find "%PID%" >nul
if errorlevel 1 goto stopped
set /a TRIES+=1
if %TRIES% lss 30 (<nul set /p "=." & goto wait)
echo.
echo Still running after 30 seconds; ending it.
taskkill /F /PID %PID% >nul 2>&1
:stopped
del "%OBS_HOME%\ebx-data-observability.stop" >nul 2>&1
del "%PIDFILE%" >nul 2>&1
echo.
echo Stopped.
exit /b 0
