@echo off
rem Password tools for ebx-data-observability.properties (passwords are always encrypted).
rem   scripts\encrypt.cmd              asks for the password (hidden) and prints ENC(...)
rem   scripts\encrypt.cmd genkey FILE  creates a new master key file
rem   scripts\encrypt.cmd verify "ENC(...)"   checks a value decrypts with this machine's key
rem The master key comes from obs.secrets.master-key (default: the OBS_MASTER_KEY variable).
setlocal
call "%~dp0build.cmd" --if-missing || exit /b 1
set "OBS_BASE=%ROOT%"
if "%~1"=="" (call "%ROOT%\src\main\dist\scripts\encrypt.bat" encrypt & exit /b)
if /i "%~1"=="genkey" (call "%ROOT%\src\main\dist\scripts\encrypt.bat" %* & exit /b)
if /i "%~1"=="verify" (call "%ROOT%\src\main\dist\scripts\encrypt.bat" %* & exit /b)
if /i "%~1"=="encrypt" (call "%ROOT%\src\main\dist\scripts\encrypt.bat" %* & exit /b)
call "%ROOT%\src\main\dist\scripts\encrypt.bat" encrypt %*
