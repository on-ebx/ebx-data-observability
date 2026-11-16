@echo off
rem Reads start-options.properties in the given folder: sets OPT_PORT and OPT_HOME (empty when not set).
rem Used by start.cmd and stop.cmd: call "%~dp0start-options.cmd" "<folder>"
set "OPT_PORT="
set "OPT_HOME="
set "START_OPTIONS=%~1\start-options.properties"
if not exist "%START_OPTIONS%" (set "START_OPTIONS=" & exit /b 0)
for /f "usebackq tokens=1,* delims==" %%a in (`findstr /r /b /c:"port *=" "%START_OPTIONS%"`) do set "OPT_PORT=%%b"
for /f "usebackq tokens=1,* delims==" %%a in (`findstr /r /b /c:"home *=" "%START_OPTIONS%"`) do set "OPT_HOME=%%b"
if defined OPT_PORT set "OPT_PORT=%OPT_PORT: =%"
if defined OPT_HOME for /f "tokens=* delims= " %%x in ("%OPT_HOME%") do set "OPT_HOME=%%x"
exit /b 0
