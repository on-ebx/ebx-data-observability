@echo off
rem Starts ebx-data-observability in the background (Windows) and opens the report.
rem Usage: scripts\start.cmd [--port 9090] [--home D:\obs-data] [--no-browser] [--logs]
rem   (from any folder, or double-click "Start EBX Observability.cmd" in the project folder)
rem The port and the folder for the history and the logs come from start-options.properties in
rem the project folder (port=, home=), over obs.server.port and obs.home of the settings file.
rem For one run, --port / --home (or the environment variables OBS_PORT / OBS_HOME) win over it.
rem Builds the application first when target\ebx-data-observability.jar is missing.
setlocal
rem optional overrides: environment variables first, then the options below
set "ARG_PORT=%OBS_PORT%"
set "ARG_HOME=%OBS_HOME%"
set "ROOT=%~dp0.."
for %%r in ("%ROOT%") do set "ROOT=%%~fr"
if "%OBS_CONFIG%"=="" set "OBS_CONFIG=%ROOT%\ebx-data-observability.properties"
set "JAR=%ROOT%\target\ebx-data-observability.jar"
set "BROWSER=yes"
set "LOGS=no"
set "RECENT="
rem --logs: show the service log live (Ctrl+C stops showing it; the service keeps running)
:args
if "%~1"=="" goto argsdone
if /i "%~1"=="--no-browser" (set "BROWSER=no" & shift & goto args)
if /i "%~1"=="--logs" (set "LOGS=yes" & shift & goto args)
if /i "%~1"=="--port" (set "ARG_PORT=%~2" & shift & shift & goto args)
if /i "%~1"=="--home" (set "ARG_HOME=%~2" & shift & shift & goto args)
echo Unknown option: %~1   (use --port N, --home folder, --no-browser, --logs)
exit /b 2
:argsdone
rem given for this run (noted for stop and restart), else start-options.properties
set "GIVEN_PORT=%ARG_PORT%"
set "GIVEN_HOME=%ARG_HOME%"
call "%~dp0start-options.cmd" "%ROOT%"
if not defined ARG_PORT set "ARG_PORT=%OPT_PORT%"
if not defined ARG_HOME set "ARG_HOME=%OPT_HOME%"
if defined ARG_PORT (
  echo %ARG_PORT%| findstr /r "^[1-9][0-9]*$" >nul || (echo The port must be a number, for example 9090 ^(got "%ARG_PORT%" from --port, OBS_PORT or start-options.properties^) & exit /b 2)
)
if not exist "%OBS_CONFIG%" echo No settings yet: the browser opens a short setup that creates them.
call :settings

if exist "%JAR%" goto built
echo The application is not built yet; building it now (a few minutes the first time)...
where mvn >nul 2>&1 || (echo Maven ^(mvn^) is not on the PATH. Install it or build in your IDE, then try again. & exit /b 1)
call mvn -q -f "%ROOT%\pom.xml" -DskipTests package || (echo Build failed; run "mvn -f "%ROOT%\pom.xml" package" to see why. & exit /b 1)
:built

if not exist "%OBS_HOME%\ebx-data-observability.pid" goto launch
set /p PID=<"%OBS_HOME%\ebx-data-observability.pid"
tasklist /FI "PID eq %PID%" 2>nul | find "%PID%" >nul
if errorlevel 1 (del "%OBS_HOME%\ebx-data-observability.pid" >nul 2>&1 & goto launch)
echo Already running ^(PID %PID%^): %URL%
if "%LOGS%"=="yes" (set "RECENT=-Recent" & goto follow)
goto open

:launch
if not exist "%OBS_HOME%\logs" mkdir "%OBS_HOME%\logs"
del "%OBS_HOME%\ebx-data-observability.stop" >nul 2>&1
echo Starting ebx-data-observability
echo   settings: %OBS_CONFIG%
if defined START_OPTIONS echo   start options: %START_OPTIONS%
rem Java runs hidden, without a console window of its own: closing a window or pressing Ctrl+C
rem somewhere cannot stop it while it starts. Its PID is kept for stop.cmd.
rem port and data folder from the start options win over the settings file
set "OVERRIDES="
if defined START_OPTIONS set "OVERRIDES="-Dobs.start-options=%START_OPTIONS%""
if defined ARG_PORT set "OVERRIDES=%OVERRIDES% -Dobs.server.port=%OBS_PORT%"
if defined ARG_HOME set "OVERRIDES=%OVERRIDES% "-Dobs.home=%OBS_HOME%""
if defined ARG_PORT echo   port:     %OBS_PORT%
if defined ARG_HOME echo   data:     %OBS_HOME%
set "OBS_ARGS=%OBS_JAVA_OPTS% %OVERRIDES% -XX:+ExitOnOutOfMemoryError -jar "%JAR%""
set "OBS_LOG=%OBS_HOME%\logs\console.log"
set "OBS_ERR=%OBS_HOME%\logs\console-error.log"
set "PID="
rem The PID goes through a file, not through "for /f": Java would inherit that pipe and keep it open,
rem so the script would wait until Java stops.
set "OBS_PIDTMP=%OBS_HOME%\launch.pid.tmp"
del "%OBS_PIDTMP%" >nul 2>&1
powershell -NoProfile -ExecutionPolicy Bypass -Command "Remove-Item Env:OBS_HOME,Env:OBS_PORT -ErrorAction SilentlyContinue; $p = Start-Process -FilePath java -ArgumentList $env:OBS_ARGS -WorkingDirectory $env:ROOT -RedirectStandardOutput $env:OBS_LOG -RedirectStandardError $env:OBS_ERR -WindowStyle Hidden -PassThru; [IO.File]::WriteAllText($env:OBS_PIDTMP, [string]$p.Id)" <nul >nul 2>&1
if exist "%OBS_PIDTMP%" set /p PID=<"%OBS_PIDTMP%"
del "%OBS_PIDTMP%" >nul 2>&1
if not defined PID (
  echo Could not start Java. Is java 21 or later on the PATH? See "%OBS_ERR%".
  exit /b 1
)
rem given for this run (--port / --home): noted, so stop.cmd and restart.cmd find it without them again
set "RUNFILE=%ROOT%\ebx-data-observability.run.cmd"
del "%RUNFILE%" >nul 2>&1
if defined GIVEN_HOME >>"%RUNFILE%" echo @set "OBS_HOME=%OBS_HOME%"
if defined GIVEN_PORT >>"%RUNFILE%" echo @set "OBS_PORT=%OBS_PORT%"
if "%LOGS%"=="yes" goto follow

rem wait until the report answers (at most 2 minutes); stop waiting as soon as Java exits
set /a TRIES=0
:wait
set /a TRIES+=1
timeout /t 2 /nobreak >nul
tasklist /FI "PID eq %PID%" 2>nul | find "%PID%" >nul
if errorlevel 1 goto died
where curl >nul 2>&1 || (if %TRIES% geq 8 goto started)
set "CODE="
for /f %%c in ('curl -k -s -o nul -w "%%{http_code}" "%URL%actuator/health" 2^>nul') do set "CODE=%%c"
if "%CODE%"=="200" goto started
if %TRIES% geq 60 (
  echo.
  echo The service did not answer within 2 minutes. See %OBS_LOG%
  exit /b 1
)
<nul set /p "=."
goto wait

:follow
rem the log from its first line, then live; says when the report answers
set "OPEN="
if "%BROWSER%"=="yes" set "OPEN=-OpenBrowser"
if not defined OBS_LOG set "OBS_LOG=%OBS_HOME%\logs\console.log"
if not defined OBS_ERR set "OBS_ERR=%OBS_HOME%\logs\console-error.log"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0follow-log.ps1" -Log "%OBS_LOG%" -ErrLog "%OBS_ERR%" -ProcessId %PID% -Url "%URL%" %OPEN% %RECENT%
exit /b %errorlevel%

:died
echo.
echo The service stopped while starting. Last lines of %OBS_LOG%:
powershell -NoProfile -Command "Get-Content -Tail 15 $env:OBS_LOG; if ((Test-Path $env:OBS_ERR) -and (Get-Item $env:OBS_ERR).Length) { Get-Content -Tail 15 $env:OBS_ERR }"
exit /b 1

:started
echo.
echo Running: %URL%
echo   history: %OBS_HOME%\data      logs: %OBS_HOME%\logs

:open
if "%BROWSER%"=="yes" start "" "%URL%"
exit /b 0

:settings
set "OBS_HOME=%ROOT%\observability-data"
set "OBS_PORT=48090"
set "OBS_HTTPS_PORT=8443"
set "HTTPS_ON=false"
set "HTTP_ON=true"
for /f "usebackq tokens=1,* delims==" %%a in (`findstr /b /c:"obs.home=" "%OBS_CONFIG%" 2^>nul`) do set "OBS_HOME=%%b"
for /f "usebackq tokens=1,* delims==" %%a in (`findstr /b /c:"obs.server.port=" "%OBS_CONFIG%" 2^>nul`) do set "OBS_PORT=%%b"
for /f "usebackq tokens=1,* delims==" %%a in (`findstr /b /c:"obs.server.https.port=" "%OBS_CONFIG%" 2^>nul`) do set "OBS_HTTPS_PORT=%%b"
for /f "usebackq tokens=1,* delims==" %%a in (`findstr /b /c:"obs.server.https.enabled=" "%OBS_CONFIG%" 2^>nul`) do set "HTTPS_ON=%%b"
for /f "usebackq tokens=1,* delims==" %%a in (`findstr /b /c:"obs.server.http.enabled=" "%OBS_CONFIG%" 2^>nul`) do set "HTTP_ON=%%b"
if defined ARG_HOME set "OBS_HOME=%ARG_HOME%"
if defined ARG_PORT set "OBS_PORT=%ARG_PORT%"
set "OBS_HOME=%OBS_HOME:/=\%"
rem a relative obs.home is relative to the project folder (the service starts there)
if "%OBS_HOME:~1,1%"==":" goto abs
if "%OBS_HOME:~0,2%"=="\\" goto abs
set "OBS_HOME=%ROOT%\%OBS_HOME%"
:abs
rem no trailing backslash: it would escape the closing quote of -Dobs.home="..."
if "%OBS_HOME:~-1%"=="\" set "OBS_HOME=%OBS_HOME:~0,-1%"
set "URL=http://localhost:%OBS_PORT%/"
if /i "%HTTPS_ON%"=="true" if /i "%HTTP_ON%"=="false" set "URL=https://localhost:%OBS_HTTPS_PORT%/"
exit /b 0
