@echo off
rem =====================================================================
rem EBX Data Observability (ON EBX accelerator) - start (Windows)
rem =====================================================================
rem   scripts\start.bat                 start in the background and open the dashboard
rem   scripts\start.bat --no-browser    start in the background, do not open a browser
rem   scripts\start.bat --foreground    run in this window (for a Windows service)
rem   scripts\start.bat --logs          start in the background and show the log live
rem                             (Ctrl+C stops showing it; the service keeps running)
rem   scripts\start.bat --port 9090     for this run, the dashboard on this port
rem   scripts\start.bat --home D:\obs   for this run, data and logs in this folder
rem   (options can be combined; stop, status and restart then find the service by themselves)
rem
rem Port and data folder: start-options.properties in the package folder (port=, home=),
rem over obs.server.port and obs.home of the settings file. --port / --home win over both.
rem
rem Needs Java 17 or later (21 recommended). Looked for in this order: jre\ (a runtime copied
rem into the package folder), %JAVA_HOME%, then java on the PATH.
rem Optional environment variables:
rem   OBS_CONFIG      settings file   (default: ebx-data-observability.properties of the package folder)
rem   OBS_JAVA_OPTS   JVM options     (default: java-options= of start-options.properties, else -Xms256m -Xmx1g)
rem   OBS_MASTER_KEY  master key for ENC(...) passwords, when used
rem   OBS_PORT, OBS_HOME  the same as --port and --home
rem =====================================================================
setlocal
rem the scripts are in the scripts\ folder of the package; APP_HOME is the package (the jar, jre\)
set "SCRIPTS=%~dp0"
set "SCRIPTS=%SCRIPTS:~0,-1%"
for %%I in ("%SCRIPTS%\..") do set "APP_HOME=%%~fI"
set "MODE=background"
set "BROWSER=yes"
set "LOGS=no"
set "RECENT="
set "ARG_PORT=%OBS_PORT%"
set "ARG_HOME=%OBS_HOME%"
:args
if "%~1"=="" goto argsdone
if /i "%~1"=="--foreground" (set "MODE=foreground" & shift & goto args)
if /i "%~1"=="--no-browser" (set "BROWSER=no" & shift & goto args)
if /i "%~1"=="--logs" (set "LOGS=yes" & shift & goto args)
if /i "%~1"=="--port" (set "ARG_PORT=%~2" & shift & shift & goto args)
if /i "%~1"=="--home" (set "ARG_HOME=%~2" & shift & shift & goto args)
if /i "%~1"=="--help" (findstr /b "rem" "%~f0" & exit /b 0)
echo Unknown option: %~1 (try --help)
exit /b 2
:argsdone

call "%SCRIPTS%\lib\common.cmd" :find_java || exit /b 1
call "%SCRIPTS%\lib\common.cmd" :find_jar || exit /b 1
call "%SCRIPTS%\lib\common.cmd" :read_settings
call "%SCRIPTS%\lib\common.cmd" :check_port || exit /b 2

call "%SCRIPTS%\lib\common.cmd" :is_running
if not errorlevel 1 (
  echo Already running ^(PID %PID%^): %URL%
  if "%MODE%"=="background" if "%BROWSER%"=="yes" start "" "%URL%"
  if "%LOGS%"=="yes" (set "RECENT=-Recent" & goto follow)
  exit /b 0
)

if not exist "%OBS_HOME%\logs" mkdir "%OBS_HOME%\logs" 2>nul
copy /y nul "%OBS_HOME%\logs\.write-test" >nul 2>&1 || (
  echo Cannot write to the data folder %OBS_HOME% ^(logs^): check that %USERNAME% may write there, or choose another one with --home.
  exit /b 1
)
del "%OBS_HOME%\logs\.write-test" >nul 2>&1
del "%OBS_HOME%\ebx-data-observability.stop" >nul 2>&1
set "FIRST=no"
if not exist "%OBS_CONFIG%" (
  set "FIRST=yes"
  if not defined OBS_SETUP_TOKEN call "%SCRIPTS%\lib\common.cmd" :new_token
)
call "%SCRIPTS%\lib\common.cmd" :write_runfile
if "%MODE%"=="foreground" goto foreground

echo Starting EBX Data Observability
echo   settings: %OBS_CONFIG%
if defined START_OPTIONS echo   start options: %START_OPTIONS%
echo   port:     %OBS_PORT%
echo   data:     %OBS_HOME%
echo   java:     %JAVA% (%JAVA_VERSION%)
call "%SCRIPTS%\lib\common.cmd" :launch || exit /b 1
if "%LOGS%"=="yes" (
  if "%FIRST%"=="yes" call "%SCRIPTS%\lib\common.cmd" :print_setup
  goto follow
)

rem wait until the dashboard answers (at most 2 minutes)
set /a TRIES=0
set "DOWN_NOTE="
:wait
timeout /t 2 /nobreak >nul
rem this service must still run: another program answering on the port does not count
call "%SCRIPTS%\lib\common.cmd" :is_running
if errorlevel 1 (
  echo.
  echo The service stopped while starting.
  call "%SCRIPTS%\lib\common.cmd" :show_last_lines
  del "%PIDFILE%" >nul 2>&1
  exit /b 1
)
call "%SCRIPTS%\lib\common.cmd" :health
if "%CODE%"=="200" goto started
if "%CODE%"=="503" (set "DOWN_NOTE=It answers, but reports a part down: see %URL%actuator/health" & goto started)
set /a TRIES+=1
if %TRIES% geq 60 (
  echo.
  echo The service runs but did not answer on %URL% within 2 minutes ^(is the port right, or used by another program?^).
  call "%SCRIPTS%\lib\common.cmd" :show_last_lines
  exit /b 1
)
<nul set /p "=."
goto wait

:started
echo.
echo Running: %URL%
echo   history: %OBS_HOME%\data      logs: %OBS_HOME%\logs
if defined DOWN_NOTE echo   %DOWN_NOTE%
if "%FIRST%"=="yes" call "%SCRIPTS%\lib\common.cmd" :print_setup
if "%BROWSER%"=="yes" start "" "%URL%"
rem the browser is not kept waiting for it
if "%FIRST%"=="yes" call "%SCRIPTS%\lib\common.cmd" :show_ebx_search
exit /b 0

:follow
rem the log from its first line, then live; says when the dashboard answers
set "OPEN="
rem (already running: the browser was opened above)
if "%BROWSER%"=="yes" if not defined RECENT set "OPEN=-OpenBrowser"
powershell -NoProfile -ExecutionPolicy Bypass -File "%SCRIPTS%\lib\follow-log.ps1" -Log "%OBS_HOME%\logs\console.log" -ErrLog "%OBS_HOME%\logs\console-error.log" -ProcessId %PID% -Url "%URL%" %OPEN% %RECENT%
exit /b %errorlevel%

:foreground
echo Starting EBX Data Observability in the foreground: %URL%
if "%FIRST%"=="yes" call "%SCRIPTS%\lib\common.cmd" :print_setup
call "%SCRIPTS%\lib\common.cmd" :overrides
rem OBS_HOME / OBS_PORT hold the file's values here: not for Java, they would pin them over later changes
set "OBS_HOME=" & set "OBS_PORT="
pushd "%BASE%"
"%JAVA%" %OBS_JAVA_OPTS% %OVERRIDES% -XX:+ExitOnOutOfMemoryError -jar "%JAR%" "--spring.pid.file=%PIDFILE%"
set "RC=%errorlevel%"
popd
exit /b %RC%
