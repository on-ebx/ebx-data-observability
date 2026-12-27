@echo off
rem EBX Data Observability - password tools, without starting the service.
rem   scripts\encrypt.bat encrypt          asks for a password, prints ENC(...)
rem   scripts\encrypt.bat genkey FILE      creates a master key file
rem   scripts\encrypt.bat verify           checks every ENC(...) in the settings file
setlocal
rem the scripts are in the scripts\ folder of the package; APP_HOME is the package (the jar, jre\)
set "SCRIPTS=%~dp0"
set "SCRIPTS=%SCRIPTS:~0,-1%"
for %%I in ("%SCRIPTS%\..") do set "APP_HOME=%%~fI"
call "%SCRIPTS%\lib\common.cmd" :find_java || exit /b 1
call "%SCRIPTS%\lib\common.cmd" :find_jar || exit /b 1
call "%SCRIPTS%\lib\common.cmd" :read_settings
pushd "%BASE%"
"%JAVA%" -jar "%JAR%" %*
set "RC=%errorlevel%"
popd
exit /b %RC%
