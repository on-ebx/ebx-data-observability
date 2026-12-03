@echo off
rem Shared by start.bat, stop.bat, restart.bat, status.bat and encrypt.bat.
rem Usage from those scripts: call "%~dp0bin\common.cmd" :label
rem APP_HOME: the folder of the scripts (and of jre\ and the jar in the release package).
rem BASE:     the folder of the installation: settings file, start-options.properties, data folder.
rem           The same folder in the release package. OBS_BASE sets another one: the project's
rem           developer scripts (scripts\) use the project folder, with the jar built in target\.
if defined OBS_BASE (set "BASE=%OBS_BASE%") else set "BASE=%APP_HOME%"
set "RUNFILE=%BASE%\ebx-data-observability.run.cmd"
goto %1

rem ---- Java 17+: .\jre, then JAVA_HOME, then the PATH ------------------------
:find_java
set "JAVA="
if exist "%APP_HOME%\jre\bin\java.exe" set "JAVA=%APP_HOME%\jre\bin\java.exe"
if not defined JAVA if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA=%JAVA_HOME%\bin\java.exe"
if not defined JAVA for /f "delims=" %%j in ('where java 2^>nul') do if not defined JAVA set "JAVA=%%j"
if not defined JAVA (
  echo Java was not found. Install Java 17 or later ^(Java 21 recommended, for example Eclipse Temurin 21^),
  echo set JAVA_HOME, or copy a Java runtime into "%APP_HOME%\jre".
  exit /b 1
)
set "JAVA_VERSION="
for /f "tokens=3" %%v in ('call "%JAVA%" -version 2^>^&1 ^| findstr /i version') do if not defined JAVA_VERSION set "JAVA_VERSION=%%~v"
set "JAVA_MAJOR=0"
for /f "delims=." %%m in ("%JAVA_VERSION%") do set "JAVA_MAJOR=%%m"
set /a JAVA_MAJOR=%JAVA_MAJOR% 2>nul
if %JAVA_MAJOR% lss 17 (
  echo Java %JAVA_VERSION% found at "%JAVA%", but Java 17 or later is needed.
  echo Install Java 17 or later ^(21 recommended^), set JAVA_HOME, or copy a Java runtime into "%APP_HOME%\jre".
  exit /b 1
)
rem Java options: OBS_JAVA_OPTS, else java-options= of start-options.properties, else the default
if defined OBS_JAVA_OPTS exit /b 0
set "OBS_JAVA_OPTS=-Xms256m -Xmx2g"
if exist "%BASE%\start-options.properties" for /f "usebackq tokens=1,* delims==" %%a in (`findstr /r /b /c:"java-options *=" "%BASE%\start-options.properties"`) do if not "%%b"=="" set "OBS_JAVA_OPTS=%%b"
exit /b 0

rem ---- the application: next to the scripts (package), or a build in target\ (source checkout)
:find_jar
set "JAR=%APP_HOME%\ebx-data-observability.jar"
if not exist "%JAR%" set "JAR=%BASE%\target\ebx-data-observability.jar"
if not exist "%JAR%" set "JAR=%APP_HOME%\..\..\..\target\ebx-data-observability.jar"
if not exist "%JAR%" (
  echo ebx-data-observability.jar is missing from "%APP_HOME%".
  echo Use the release zip ^(target\ebx-data-observability-^<version^>.zip^), or build the project with "mvn package".
  exit /b 1
)
exit /b 0

rem ---- settings the scripts need: data folder and the report address ----------
:read_settings
rem port and data folder: --port / --home (or OBS_PORT / OBS_HOME) for one run (ARG_*), else
rem start-options.properties of the installation (OPT_*), else the settings file
set "OPT_PORT="
set "OPT_HOME="
set "START_OPTIONS=%BASE%\start-options.properties"
if not exist "%START_OPTIONS%" set "START_OPTIONS="
if defined START_OPTIONS (
  for /f "usebackq tokens=1,* delims==" %%a in (`findstr /r /b /c:"port *=" "%START_OPTIONS%"`) do set "OPT_PORT=%%b"
  for /f "usebackq tokens=1,* delims==" %%a in (`findstr /r /b /c:"home *=" "%START_OPTIONS%"`) do set "OPT_HOME=%%b"
)
if defined OPT_PORT set "OPT_PORT=%OPT_PORT: =%"
if defined OPT_HOME for /f "tokens=* delims= " %%x in ("%OPT_HOME%") do set "OPT_HOME=%%x"
if not defined OBS_CONFIG set "OBS_CONFIG=%BASE%\ebx-data-observability.properties"
set "OBS_HOME=observability-data"
set "OBS_PORT=48090"
set "OBS_HTTPS_PORT=8443"
set "HTTPS_ON=false"
set "HTTP_ON=true"
if exist "%OBS_CONFIG%" (
  for /f "usebackq tokens=1,* delims==" %%a in (`findstr /r /b /c:"obs.home *=" "%OBS_CONFIG%"`) do set "OBS_HOME=%%b"
  for /f "usebackq tokens=1,* delims==" %%a in (`findstr /r /b /c:"obs.server.port *=" "%OBS_CONFIG%"`) do set "OBS_PORT=%%b"
  for /f "usebackq tokens=1,* delims==" %%a in (`findstr /r /b /c:"obs.server.https.port *=" "%OBS_CONFIG%"`) do set "OBS_HTTPS_PORT=%%b"
  for /f "usebackq tokens=1,* delims==" %%a in (`findstr /r /b /c:"obs.server.https.enabled *=" "%OBS_CONFIG%"`) do set "HTTPS_ON=%%b"
  for /f "usebackq tokens=1,* delims==" %%a in (`findstr /r /b /c:"obs.server.http.enabled *=" "%OBS_CONFIG%"`) do set "HTTP_ON=%%b"
)
if defined OPT_HOME set "OBS_HOME=%OPT_HOME%"
if defined OPT_PORT set "OBS_PORT=%OPT_PORT%"
if defined ARG_HOME set "OBS_HOME=%ARG_HOME%"
if defined ARG_PORT set "OBS_PORT=%ARG_PORT%"
for /f "tokens=* delims= " %%x in ("%OBS_HOME%") do set "OBS_HOME=%%x"
set "OBS_HOME=%OBS_HOME:/=\%"
if "%OBS_HOME:~1,1%"==":" goto abs
if "%OBS_HOME:~0,2%"=="\\" goto abs
set "OBS_HOME=%BASE%\%OBS_HOME%"
:abs
if "%OBS_HOME:~-1%"=="\" set "OBS_HOME=%OBS_HOME:~0,-1%"
set "PIDFILE=%OBS_HOME%\ebx-data-observability.pid"
for /f "tokens=* delims= " %%x in ("%OBS_PORT%") do set "OBS_PORT=%%x"
set "URL=http://localhost:%OBS_PORT%/"
if /i "%HTTPS_ON: =%"=="true" if /i "%HTTP_ON: =%"=="false" set "URL=https://localhost:%OBS_HTTPS_PORT: =%/"
exit /b 0

rem ---- --port / --home: checks a port; reads what the last start was given -------------
:check_port
echo %OBS_PORT%| findstr /r /x "[1-9][0-9]*" >nul && exit /b 0
echo The port must be a number, for example 9090 ^(got "%OBS_PORT%" from --port, OBS_PORT, start-options.properties or the settings file^)
exit /b 2

rem stop, status and restart without --home / --port find the service where start put it
:read_runfile
if defined ARG_HOME exit /b 0
if defined ARG_PORT exit /b 0
if exist "%RUNFILE%" call "%RUNFILE%"
exit /b 0

rem start notes the --home / --port it was given (removed when it was given none)
:write_runfile
del "%RUNFILE%" >nul 2>&1
if not defined ARG_HOME if not defined ARG_PORT exit /b 0
> "%RUNFILE%" echo @rem written by start.bat: where the service runs, for stop, status and restart
if defined ARG_HOME >> "%RUNFILE%" echo @set "ARG_HOME=%OBS_HOME%"
if defined ARG_PORT >> "%RUNFILE%" echo @set "ARG_PORT=%OBS_PORT%"
exit /b 0

rem the -D options for Java from --port / --home or start-options.properties
:overrides
set "OVERRIDES="
if defined START_OPTIONS set "OVERRIDES="-Dobs.start-options=%START_OPTIONS%""
set "SETP=%ARG_PORT%%OPT_PORT%"
set "SETH=%ARG_HOME%%OPT_HOME%"
if defined SETP set "OVERRIDES=%OVERRIDES% -Dobs.server.port=%OBS_PORT%"
if defined SETH set "OVERRIDES=%OVERRIDES% "-Dobs.home=%OBS_HOME%""
exit /b 0

rem ---- running? sets PID and errorlevel 0 when it is ------------------------------
:is_running
set "PID="
if not exist "%PIDFILE%" exit /b 1
set /p PID=<"%PIDFILE%"
tasklist /FI "PID eq %PID%" 2>nul | find "%PID%" >nul
exit /b %errorlevel%

rem ---- health of the report: sets CODE ---------------------------------------------
:health
set "CODE="
where curl >nul 2>&1 || (set "CODE=unknown" & exit /b 0)
for /f %%c in ('curl -k -s -o nul -w "%%{http_code}" "%URL%actuator/health" 2^>nul') do set "CODE=%%c"
exit /b 0

rem ---- a one-time token for a setup from another machine ---------------------------
:new_token
set "OBS_SETUP_TOKEN="
for /f %%t in ('powershell -NoProfile -Command "[guid]::NewGuid().ToString('N')" 2^>nul') do set "OBS_SETUP_TOKEN=%%t"
if not defined OBS_SETUP_TOKEN set "OBS_SETUP_TOKEN=%RANDOM%%RANDOM%%RANDOM%%RANDOM%%RANDOM%%RANDOM%"
exit /b 0

:print_setup
echo.
echo First start: open the guided setup
echo   on this machine:      %URL%setup.html
call set "RURL=%%URL:localhost=%COMPUTERNAME%%%"
echo   from another machine: %RURL%setup.html?token=%OBS_SETUP_TOKEN%
echo   ^(the token works only until the setup is saved^)
exit /b 0

rem ---- start the service in the background, hidden; sets PID -----------------------
:launch
rem out of memory: exit (the service manager restarts it) rather than run on half-broken
call :overrides
set "OBS_ARGS=%OBS_JAVA_OPTS% %OVERRIDES% -XX:+ExitOnOutOfMemoryError -jar "%JAR%" "--spring.pid.file=%PIDFILE%""
set "OBS_LOG=%OBS_HOME%\logs\console.log"
set "OBS_ERR=%OBS_HOME%\logs\console-error.log"
set "PID="
rem The PID goes through a file, not through "for /f": Java would inherit that pipe and keep it open,
rem so start.bat would wait until Java stops.
set "OBS_PIDTMP=%OBS_HOME%\launch.pid.tmp"
del "%OBS_PIDTMP%" >nul 2>&1
powershell -NoProfile -ExecutionPolicy Bypass -Command "Remove-Item Env:OBS_HOME,Env:OBS_PORT -ErrorAction SilentlyContinue; $p = Start-Process -FilePath $env:JAVA -ArgumentList $env:OBS_ARGS -WorkingDirectory $env:BASE -RedirectStandardOutput $env:OBS_LOG -RedirectStandardError $env:OBS_ERR -WindowStyle Hidden -PassThru; [IO.File]::WriteAllText($env:OBS_PIDTMP, [string]$p.Id)" <nul >nul 2>&1
if exist "%OBS_PIDTMP%" set /p PID=<"%OBS_PIDTMP%"
del "%OBS_PIDTMP%" >nul 2>&1
if not defined PID (
  echo Could not start Java. See "%OBS_ERR%".
  exit /b 1
)
> "%PIDFILE%" echo %PID%
exit /b 0
