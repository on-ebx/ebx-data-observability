@echo off
rem =====================================================================
rem EBX Data Observability (ON EBX accelerator) - start (Windows)
rem =====================================================================
rem   start.bat                 start in the background and open the report
rem   start.bat --no-browser    start in the background, do not open a browser
rem   start.bat --foreground    run in this window (for a Windows service)
rem   start.bat --logs          start in the background and show the log live
rem                             (Ctrl+C stops showing it; the service keeps running)
rem
rem Needs Java 21 or later. Looked for in this order: .\jre (a runtime copied
rem next to this script), %JAVA_HOME%, then java on the PATH.
rem Optional environment variables:
rem   OBS_CONFIG      settings file   (default: .\ebx-data-observability.properties)
rem   OBS_JAVA_OPTS   JVM options     (default: -Xms256m -Xmx1g)
rem   OBS_MASTER_KEY  master key for ENC(...) passwords, when used
rem =====================================================================
setlocal
set "APP_HOME=%~dp0"
set "APP_HOME=%APP_HOME:~0,-1%"
set "MODE=background"
set "BROWSER=yes"
set "LOGS=no"
set "RECENT="
:args
if "%~1"=="" goto argsdone
if /i "%~1"=="--foreground" (set "MODE=foreground" & shift & goto args)
if /i "%~1"=="--no-browser" (set "BROWSER=no" & shift & goto args)
if /i "%~1"=="--logs" (set "LOGS=yes" & shift & goto args)
if /i "%~1"=="--help" (findstr /b "rem" "%~f0" & exit /b 0)
echo Unknown option: %~1 (try --help)
exit /b 2
:argsdone

call "%APP_HOME%\bin\common.cmd" :find_java || exit /b 1
call "%APP_HOME%\bin\common.cmd" :find_jar || exit /b 1
call "%APP_HOME%\bin\common.cmd" :read_settings

call "%APP_HOME%\bin\common.cmd" :is_running
if not errorlevel 1 (
  echo Already running ^(PID %PID%^): %URL%
  if "%MODE%"=="background" if "%BROWSER%"=="yes" start "" "%URL%"
  if "%LOGS%"=="yes" (set "RECENT=-Recent" & goto follow)
  exit /b 0
)

if not exist "%OBS_HOME%\logs" mkdir "%OBS_HOME%\logs"
del "%OBS_HOME%\ebx-data-observability.stop" >nul 2>&1
set "FIRST=no"
if not exist "%OBS_CONFIG%" (
  set "FIRST=yes"
  if not defined OBS_SETUP_TOKEN call "%APP_HOME%\bin\common.cmd" :new_token
)
if "%MODE%"=="foreground" goto foreground

echo Starting EBX Data Observability
echo   settings: %OBS_CONFIG%
echo   java:     %JAVA% (%JAVA_VERSION%)
call "%APP_HOME%\bin\common.cmd" :launch || exit /b 1
if "%LOGS%"=="yes" (
  if "%FIRST%"=="yes" call "%APP_HOME%\bin\common.cmd" :print_setup
  goto follow
)

rem wait until the report answers (at most 2 minutes)
set /a TRIES=0
:wait
timeout /t 2 /nobreak >nul
call "%APP_HOME%\bin\common.cmd" :health
if "%CODE%"=="unknown" (timeout /t 15 /nobreak >nul & goto started)
if "%CODE%"=="200" goto started
call "%APP_HOME%\bin\common.cmd" :is_running
if errorlevel 1 (
  echo.
  echo The service stopped while starting. See %OBS_HOME%\logs\console.log and console-error.log
  exit /b 1
)
set /a TRIES+=1
if %TRIES% geq 60 (
  echo.
  echo The service did not answer within 2 minutes. See %OBS_HOME%\logs\console.log
  exit /b 1
)
<nul set /p "=."
goto wait

:started
echo.
echo Running: %URL%
echo   history: %OBS_HOME%\data      logs: %OBS_HOME%\logs
if "%FIRST%"=="yes" call "%APP_HOME%\bin\common.cmd" :print_setup
if "%BROWSER%"=="yes" start "" "%URL%"
exit /b 0

:follow
rem the log from its first line, then live; says when the report answers
set "OPEN="
rem (already running: the browser was opened above)
if "%BROWSER%"=="yes" if not defined RECENT set "OPEN=-OpenBrowser"
powershell -NoProfile -ExecutionPolicy Bypass -File "%APP_HOME%\bin\follow-log.ps1" -Log "%OBS_HOME%\logs\console.log" -ErrLog "%OBS_HOME%\logs\console-error.log" -ProcessId %PID% -Url "%URL%" %OPEN% %RECENT%
exit /b %errorlevel%

:foreground
echo Starting EBX Data Observability in the foreground: %URL%
if "%FIRST%"=="yes" call "%APP_HOME%\bin\common.cmd" :print_setup
pushd "%APP_HOME%"
"%JAVA%" %OBS_JAVA_OPTS% -XX:+ExitOnOutOfMemoryError -jar "%JAR%" "--spring.pid.file=%PIDFILE%"
set "RC=%errorlevel%"
popd
exit /b %RC%
