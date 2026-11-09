@echo off
rem EBX Data Observability - password tools, without starting the service.
rem   encrypt.bat encrypt          asks for a password, prints ENC(...)
rem   encrypt.bat genkey FILE      creates a master key file
rem   encrypt.bat verify           checks every ENC(...) in the settings file
setlocal
set "APP_HOME=%~dp0"
set "APP_HOME=%APP_HOME:~0,-1%"
call "%APP_HOME%\bin\common.cmd" :find_java || exit /b 1
call "%APP_HOME%\bin\common.cmd" :find_jar || exit /b 1
call "%APP_HOME%\bin\common.cmd" :read_settings
pushd "%APP_HOME%"
"%JAVA%" -jar "%JAR%" %*
set "RC=%errorlevel%"
popd
exit /b %RC%
