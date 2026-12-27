@echo off
rem EBX Data Observability - stop (Windows). It finishes writing its data first.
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
  del "%PIDFILE%" >nul 2>&1
  echo Not running ^(data: %OBS_HOME%^).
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
