@echo off
rem Starts ebx-data-observability in the background (Windows).
rem Usage: scripts\start.cmd   (run from any folder)
setlocal
set "ROOT=%~dp0.."
if "%OBS_CONFIG%"=="" set "OBS_CONFIG=%ROOT%\ebx-data-observability.properties"
set "JAR=%ROOT%\target\ebx-data-observability.jar"
if not exist "%JAR%" (
  echo Jar not found: %JAR%
  echo Build it first with: mvn -f "%ROOT%\pom.xml" package
  exit /b 1
)
call :home
if not exist "%OBS_HOME%\ebx-data-observability.pid" goto launch
set /p PID=<"%OBS_HOME%\ebx-data-observability.pid"
tasklist /FI "PID eq %PID%" 2>nul | find "%PID%" >nul
if not errorlevel 1 (echo Already running, PID %PID% & exit /b 0)

:launch
if not exist "%OBS_HOME%\logs" mkdir "%OBS_HOME%\logs"
echo Starting ebx-data-observability with %OBS_CONFIG%
start "ebx-data-observability" /MIN cmd /c java %OBS_JAVA_OPTS% -jar "%JAR%" ^> "%OBS_HOME%\logs\console.log" 2^>^&1
echo Started. Report: http://localhost:%OBS_PORT%/   Log: %OBS_HOME%\logs\ebx-data-observability.log
exit /b 0

:home
set "OBS_HOME=%ROOT%\observability-data"
set "OBS_PORT=8090"
for /f "usebackq tokens=1,* delims==" %%a in (`findstr /b /c:"obs.home=" "%OBS_CONFIG%"`) do set "OBS_HOME=%%b"
for /f "usebackq tokens=1,* delims==" %%a in (`findstr /b /c:"obs.server.port=" "%OBS_CONFIG%"`) do set "OBS_PORT=%%b"
set "OBS_HOME=%OBS_HOME:/=\%"
exit /b 0
