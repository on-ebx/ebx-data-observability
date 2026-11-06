@echo off
rem Stops ebx-data-observability (Windows).
setlocal
set "ROOT=%~dp0.."
if "%OBS_CONFIG%"=="" set "OBS_CONFIG=%ROOT%\ebx-data-observability.properties"
set "OBS_HOME=%ROOT%\observability-data"
for /f "usebackq tokens=1,* delims==" %%a in (`findstr /b /c:"obs.home=" "%OBS_CONFIG%"`) do set "OBS_HOME=%%b"
set "OBS_HOME=%OBS_HOME:/=\%"
set "PIDFILE=%OBS_HOME%\ebx-data-observability.pid"
if not exist "%PIDFILE%" (echo Not running ^(no PID file^) & exit /b 0)
set /p PID=<"%PIDFILE%"
echo Stopping PID %PID%
taskkill /PID %PID% >nul 2>&1
timeout /t 5 /nobreak >nul
tasklist /FI "PID eq %PID%" 2>nul | find "%PID%" >nul && taskkill /F /PID %PID% >nul 2>&1
echo Stopped.
exit /b 0
