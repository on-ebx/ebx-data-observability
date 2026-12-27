@echo off
rem EBX Data Observability - restart (Windows). Options are passed to start.bat.
rem It stops the service where it runs now, then starts it with the options given;
rem without --port / --home it starts again with what it ran with.
setlocal
rem the scripts are in the scripts\ folder of the package; APP_HOME is the package (the jar, jre\)
set "SCRIPTS=%~dp0"
set "SCRIPTS=%SCRIPTS:~0,-1%"
for %%I in ("%SCRIPTS%\..") do set "APP_HOME=%%~fI"
call "%SCRIPTS%\stop.bat"
rem from the project folder (scripts\restart.cmd): rebuild when the sources changed, while nothing holds the jar
if defined OBS_REBUILD (call "%OBS_REBUILD%" || exit /b 1)
set "HASOVR="
echo.%*| findstr /i /c:"--home" /c:"--port" >nul && set "HASOVR=1"
if defined HASOVR goto start
set "BASE=%APP_HOME%"
if defined OBS_BASE set "BASE=%OBS_BASE%"
if not exist "%BASE%\ebx-data-observability.run.cmd" goto start
call "%BASE%\ebx-data-observability.run.cmd"
if defined ARG_HOME set "OBS_HOME=%ARG_HOME%"
if defined ARG_PORT set "OBS_PORT=%ARG_PORT%"
:start
call "%SCRIPTS%\start.bat" %*
