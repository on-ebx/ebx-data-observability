@echo off
rem Installs the control panel of EBX Observability on Windows: an always-on page at http://localhost:48099/ with
rem Start, Stop, Restart and Update. A file in the Startup folder starts it at sign-in; it is started now too.
rem Run it again after a change to reinstall. uninstall.cmd removes it. set PANEL_PORT=48100 for another port.
setlocal
set "DIR=%~dp0"
set "DIR=%DIR:~0,-1%"
for %%r in ("%DIR%\..\..") do set "ROOT=%%~fr"
if "%PANEL_PORT%"=="" (set "PORT=48099") else (set "PORT=%PANEL_PORT%")
if not exist "%ROOT%\scripts\status.cmd" (echo Not inside the ebx-data-observability project: %ROOT% & exit /b 1)

set "JAVAW="
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\javaw.exe" set "JAVAW=%JAVA_HOME%\bin\javaw.exe"
if not defined JAVAW for /f "delims=" %%j in ('where javaw 2^>nul') do if not defined JAVAW set "JAVAW=%%j"
if not defined JAVAW (echo Java 17 or later was not found: install it or set JAVA_HOME, then run this again. & exit /b 1)
echo Project: %ROOT%
echo Java:    %JAVAW%
if not exist "%DIR%\out" mkdir "%DIR%\out"

set "STARTUP=%APPDATA%\Microsoft\Windows\Start Menu\Programs\Startup\EBX Observability Control Panel.cmd"
> "%STARTUP%" echo @echo off
>> "%STARTUP%" echo rem Starts the EBX Observability control panel at sign-in (installed by %DIR%\install.cmd).
>> "%STARTUP%" echo cd /d "%DIR%"
>> "%STARTUP%" echo start "" "%JAVAW%" -Xmx64m "-Dobs.root=%ROOT%" -Dpanel.port=%PORT% ControlPanel.java
call "%DIR%\uninstall.cmd" --keep-startup >nul 2>&1
call "%STARTUP%"

echo Starting the control panel...
for /l %%i in (1,1,40) do (
  powershell -NoProfile -Command "try { (Invoke-WebRequest -UseBasicParsing -TimeoutSec 2 -NoProxy http://localhost:%PORT%/api/status).StatusCode } catch { 0 }" 2>nul | findstr /x 200 >nul && goto up
  powershell -NoProfile -Command "try { (Invoke-WebRequest -UseBasicParsing -TimeoutSec 2 http://localhost:%PORT%/api/status).StatusCode } catch { 0 }" 2>nul | findstr /x 200 >nul && goto up
  timeout /t 1 >nul
)
echo The control panel did not answer on port %PORT%. Start it by hand to see why: cd /d "%DIR%" ^&^& java ControlPanel.java
exit /b 1
:up
echo Control panel running: http://localhost:%PORT%/  (starts at sign-in)
start "" "http://localhost:%PORT%/"
exit /b 0
