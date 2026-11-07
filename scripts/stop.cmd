@echo off
rem Stops ebx-data-observability (Windows). It finishes writing its data first.
rem Usage: scripts\stop.cmd   (or double-click "Stop EBX Observability.cmd")
setlocal
set "ROOT=%~dp0.."
for %%r in ("%ROOT%") do set "ROOT=%%~fr"
if "%OBS_CONFIG%"=="" set "OBS_CONFIG=%ROOT%\ebx-data-observability.properties"
set "OBS_HOME=%ROOT%\observability-data"
for /f "usebackq tokens=1,* delims==" %%a in (`findstr /b /c:"obs.home=" "%OBS_CONFIG%" 2^>nul`) do set "OBS_HOME=%%b"
set "OBS_HOME=%OBS_HOME:/=\%"
if "%OBS_HOME:~1,1%"==":" goto abs
if "%OBS_HOME:~0,2%"=="\\" goto abs
set "OBS_HOME=%ROOT%\%OBS_HOME%"
:abs
set "PIDFILE=%OBS_HOME%\ebx-data-observability.pid"
if not exist "%PIDFILE%" (echo Not running. & exit /b 0)
set /p PID=<"%PIDFILE%"
tasklist /FI "PID eq %PID%" 2>nul | find "%PID%" >nul
if errorlevel 1 (echo Not running ^(stale PID file removed^). & del "%PIDFILE%" >nul 2>&1 & exit /b 0)

echo Stopping ebx-data-observability ^(PID %PID%^)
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
echo It did not stop within 30 seconds; ending it.
taskkill /F /PID %PID% >nul 2>&1

:stopped
del "%OBS_HOME%\ebx-data-observability.stop" >nul 2>&1
del "%PIDFILE%" >nul 2>&1
echo.
echo Stopped.
exit /b 0
