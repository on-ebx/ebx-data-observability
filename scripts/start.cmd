@echo off
rem Starts ebx-data-observability in the background (Windows) and opens the report.
rem Usage: scripts\start.cmd [--no-browser]     (from any folder, or double-click
rem "Start EBX Observability.cmd" in the project folder)
rem Builds the application first when target\ebx-data-observability.jar is missing.
setlocal
set "ROOT=%~dp0.."
for %%r in ("%ROOT%") do set "ROOT=%%~fr"
if "%OBS_CONFIG%"=="" set "OBS_CONFIG=%ROOT%\ebx-data-observability.properties"
set "JAR=%ROOT%\target\ebx-data-observability.jar"
set "BROWSER=yes"
if /i "%~1"=="--no-browser" set "BROWSER=no"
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
goto open

:launch
if not exist "%OBS_HOME%\logs" mkdir "%OBS_HOME%\logs"
echo Starting ebx-data-observability
echo   settings: %OBS_CONFIG%
pushd "%ROOT%"
start "ebx-data-observability" /MIN cmd /c java %OBS_JAVA_OPTS% -jar "%JAR%" ^> "%OBS_HOME%\logs\console.log" 2^>^&1
popd

rem wait until the report answers (at most 2 minutes)
where curl >nul 2>&1 || (timeout /t 15 /nobreak >nul & goto started)
set /a TRIES=0
:wait
set /a TRIES+=1
timeout /t 2 /nobreak >nul
set "CODE="
for /f %%c in ('curl -k -s -o nul -w "%%{http_code}" "%URL%actuator/health" 2^>nul') do set "CODE=%%c"
if "%CODE%"=="200" goto started
if %TRIES% geq 60 (
  echo The service did not answer within 2 minutes. See %OBS_HOME%\logs\console.log
  exit /b 1
)
<nul set /p "=."
goto wait

:started
echo.
echo Running: %URL%
echo   history: %OBS_HOME%\data      logs: %OBS_HOME%\logs

:open
if "%BROWSER%"=="yes" start "" "%URL%"
exit /b 0

:settings
set "OBS_HOME=%ROOT%\observability-data"
set "OBS_PORT=8090"
set "OBS_HTTPS_PORT=8443"
set "HTTPS_ON=false"
set "HTTP_ON=true"
for /f "usebackq tokens=1,* delims==" %%a in (`findstr /b /c:"obs.home=" "%OBS_CONFIG%" 2^>nul`) do set "OBS_HOME=%%b"
for /f "usebackq tokens=1,* delims==" %%a in (`findstr /b /c:"obs.server.port=" "%OBS_CONFIG%" 2^>nul`) do set "OBS_PORT=%%b"
for /f "usebackq tokens=1,* delims==" %%a in (`findstr /b /c:"obs.server.https.port=" "%OBS_CONFIG%" 2^>nul`) do set "OBS_HTTPS_PORT=%%b"
for /f "usebackq tokens=1,* delims==" %%a in (`findstr /b /c:"obs.server.https.enabled=" "%OBS_CONFIG%" 2^>nul`) do set "HTTPS_ON=%%b"
for /f "usebackq tokens=1,* delims==" %%a in (`findstr /b /c:"obs.server.http.enabled=" "%OBS_CONFIG%" 2^>nul`) do set "HTTP_ON=%%b"
set "OBS_HOME=%OBS_HOME:/=\%"
rem a relative obs.home is relative to the project folder (the service starts there)
if "%OBS_HOME:~1,1%"==":" goto abs
if "%OBS_HOME:~0,2%"=="\\" goto abs
set "OBS_HOME=%ROOT%\%OBS_HOME%"
:abs
set "URL=http://localhost:%OBS_PORT%/"
if /i "%HTTPS_ON%"=="true" if /i "%HTTP_ON%"=="false" set "URL=https://localhost:%OBS_HTTPS_PORT%/"
exit /b 0
