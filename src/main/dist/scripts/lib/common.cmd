@echo off
rem Shared by start.bat, stop.bat, restart.bat, status.bat and encrypt.bat.
rem Usage from those scripts: call "%SCRIPTS%\lib\common.cmd" :label
rem APP_HOME: the package folder (the jar and jre\ in the release package); the scripts are in its scripts\ folder.
rem BASE:     the folder of the installation: settings file, start-options.properties (launch\ in the
rem           project folder), data folder (a relative home= is inside BASE).
rem           The same folder in the release package. OBS_BASE sets another one: the project's
rem           developer scripts (scripts\) use the project folder, with the jar built in target\.
if defined OBS_BASE (set "BASE=%OBS_BASE%") else set "BASE=%APP_HOME%"
rem start-options.properties: next to the scripts in the release package; in launch\ of the project folder
set "START_OPTIONS=%BASE%\start-options.properties"
if not exist "%START_OPTIONS%" set "START_OPTIONS=%BASE%\launch\start-options.properties"
if not exist "%START_OPTIONS%" set "START_OPTIONS="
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
set "OBS_JAVA_OPTS=-Xms256m -Xmx1g"
if defined START_OPTIONS for /f "usebackq tokens=1,* delims==" %%a in (`findstr /r /b /c:"java-options *=" "%START_OPTIONS%"`) do if not "%%b"=="" set "OBS_JAVA_OPTS=%%b"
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

rem ---- settings the scripts need: data folder and the dashboard address ----------
:read_settings
rem port and data folder: --port / --home (or OBS_PORT / OBS_HOME) for one run (ARG_*), else
rem start-options.properties of the installation (OPT_*), else the settings file
set "OPT_PORT="
set "OPT_HOME="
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
call :context_path
set "URL=http://localhost:%OBS_PORT%%OBS_CTX%/"
if /i "%HTTPS_ON: =%"=="true" if /i "%HTTP_ON: =%"=="false" set "URL=https://localhost:%OBS_HTTPS_PORT: =%%OBS_CTX%/"
exit /b 0

rem ---- the path of the dashboard (obs.server.context-path) as the service takes it: /ebx-observability when the
rem settings file does not set it; /a or /a/b; empty for the root of the port (blank, /, or a value that is not a
rem valid path: the service then stays at the root too)
:context_path
rem not set in the settings file: /ebx-observability
set "OBS_CTX=/ebx-observability"
if not exist "%OBS_CONFIG%" exit /b 0
findstr /r /b /c:"obs.server.context-path *=" "%OBS_CONFIG%" >nul 2>&1 || exit /b 0
set "OBS_CTX="
for /f "usebackq tokens=1,* delims==" %%a in (`findstr /r /b /c:"obs.server.context-path *=" "%OBS_CONFIG%"`) do set "OBS_CTX=%%b"
if not defined OBS_CTX exit /b 0
for /f "tokens=* delims= " %%x in ("%OBS_CTX%") do set "OBS_CTX=%%x"
if "%OBS_CTX:~0,1%"=="/" set "OBS_CTX=%OBS_CTX:~1%"
:context_path_trim
if not defined OBS_CTX exit /b 0
if "%OBS_CTX:~-1%"=="/" (set "OBS_CTX=%OBS_CTX:~0,-1%" & goto context_path_trim)
if "%OBS_CTX:~-1%"==" " (set "OBS_CTX=%OBS_CTX:~0,-1%" & goto context_path_trim)
set "OBS_CTX=/%OBS_CTX%"
echo %OBS_CTX%| findstr /r /x "[A-Za-z0-9._~/-]*" >nul || set "OBS_CTX="
if defined OBS_CTX echo %OBS_CTX%| findstr /c:"//" /c:"/." >nul && set "OBS_CTX="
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
rem a Java process: a pid file left by a crash may name a pid Windows has since given to another program
set "PID="
if not exist "%PIDFILE%" exit /b 1
set /p PID=<"%PIDFILE%"
for /f "tokens=* delims= " %%x in ("%PID%") do set "PID=%%x"
if not defined PID exit /b 1
tasklist /FI "PID eq %PID%" /FO CSV /NH 2>nul | findstr /i /c:"java.exe" /c:"javaw.exe" >nul
exit /b %errorlevel%

rem ---- health of the dashboard: sets CODE ---------------------------------------------
:health
rem never through a proxy (HTTP_PROXY would send localhost to it); without curl, PowerShell asks
set "CODE=000"
where curl >nul 2>&1 || goto health_ps
for /f %%c in ('curl -k -s --noproxy "*" -m 5 -o nul -w "%%{http_code}" "%URL%actuator/health" 2^>nul') do set "CODE=%%c"
exit /b 0
:health_ps
set "OBS_HEALTH_URL=%URL%actuator/health"
for /f %%c in ('powershell -NoProfile -Command "[Net.ServicePointManager]::ServerCertificateValidationCallback={$true}; $r=[Net.HttpWebRequest]::Create($env:OBS_HEALTH_URL); $r.Proxy=$null; $r.Timeout=5000; try { [int]$r.GetResponse().StatusCode } catch [Net.WebException] { if ($_.Exception.Response) { [int]$_.Exception.Response.StatusCode } else { 0 } }" 2^>nul') do set "CODE=%%c"
exit /b 0

rem ---- the last lines of the logs, for a start that failed ----------------------------
:show_last_lines
set "SHOWN=no"
for %%f in ("%OBS_HOME%\logs\console-error.log" "%OBS_HOME%\logs\console.log") do (
  if exist "%%~f" for %%z in ("%%~f") do if %%~zz gtr 0 (
    echo ---- last lines of %%~f
    set "OBS_TAIL=%%~f"
    powershell -NoProfile -Command "Get-Content -LiteralPath $env:OBS_TAIL -Tail 25" 2>nul
    set "SHOWN=yes"
  )
)
if "%SHOWN%"=="no" echo ^(no log was written: Java may not have started; try scripts\start.bat --foreground to see why^)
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
echo   on this machine:      %URL%setup
call set "RURL=%%URL:localhost=%COMPUTERNAME%%%"
echo   from another machine: %RURL%setup?token=%OBS_SETUP_TOKEN%
echo   ^(the token works only until the setup is saved^)
exit /b 0

rem ---- first start: what the service found when it looked for EBX on this machine (setup\FirstStartCheck writes one
rem line starting with "First start: " in console.log a few seconds after the start), shown under the setup address
:show_ebx_search
set "OBS_CONSOLE_LOG=%OBS_HOME%\logs\console.log"
echo.
echo EBX on this machine ^(what the guided setup can pick^):
powershell -NoProfile -Command "$f=$env:OBS_CONSOLE_LOG; $l=$null; for($i=0;$i -lt 15;$i++){ $l=Select-String -LiteralPath $f -Pattern 'First start: ' -SimpleMatch -ErrorAction SilentlyContinue | Select-Object -Last 1; if($l){break}; Start-Sleep -Seconds 1 }; if(-not $l){ '  still looking; the result will be in ' + $f; exit 0 }; $t=$l.Line.Substring($l.Line.IndexOf('First start: ') + 13); if($l.Line -match 'WARN'){ $t='WARNING: ' + $t }; $o='  '; foreach($w in ($t -split ' ')){ if(($o + $w).Length -gt 100 -and $o.Trim()){ $o.TrimEnd(); $o='  ' }; $o += $w + ' ' }; $o.TrimEnd()"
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
set "OBS_LAUNCHERR=%OBS_HOME%\logs\launch-error.log"
del "%OBS_LAUNCHERR%" >nul 2>&1
rem PowerShell writes its error to the file itself: a file opened here would be inherited (and held) by Java
powershell -NoProfile -ExecutionPolicy Bypass -Command "Remove-Item Env:OBS_HOME,Env:OBS_PORT -ErrorAction SilentlyContinue; try { $p = Start-Process -FilePath $env:JAVA -ArgumentList $env:OBS_ARGS -WorkingDirectory $env:BASE -RedirectStandardOutput $env:OBS_LOG -RedirectStandardError $env:OBS_ERR -WindowStyle Hidden -PassThru -ErrorAction Stop; [IO.File]::WriteAllText($env:OBS_PIDTMP, [string]$p.Id) } catch { [IO.File]::WriteAllText($env:OBS_LAUNCHERR, $_.Exception.Message) }" <nul >nul 2>&1
if exist "%OBS_PIDTMP%" set /p PID=<"%OBS_PIDTMP%"
del "%OBS_PIDTMP%" >nul 2>&1
if not defined PID (
  rem what PowerShell said (blocked by a policy, Java not found, the log folder not writable...)
  echo Could not start Java:
  if exist "%OBS_LAUNCHERR%" (type "%OBS_LAUNCHERR%" & echo.) else echo PowerShell could not be run ^(missing, or blocked by a policy^).
  if exist "%OBS_ERR%" type "%OBS_ERR%"
  exit /b 1
)
> "%PIDFILE%" echo %PID%
exit /b 0
