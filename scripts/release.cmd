@echo off
rem Releases EBX Observability: tags main on the remote with v<version>, pushes the tag and creates the GitHub release.
rem Usage: scripts\release.cmd [--yes] [--no-github]
rem Runs scripts/release.sh with the bash of Git for Windows; see that script for the checks it makes.
setlocal
set "GITEXE="
for /f "delims=" %%g in ('where git 2^>nul') do if not defined GITEXE set "GITEXE=%%g"
if not defined GITEXE (
  echo Git is not installed or not on the PATH: install Git for Windows.
  exit /b 1
)
rem git.exe is in <Git>\cmd or <Git>\bin; bash.exe is in <Git>\bin
for %%d in ("%GITEXE%\..\..") do set "GITROOT=%%~fd"
set "BASH=%GITROOT%\bin\bash.exe"
if not exist "%BASH%" set "BASH=%GITROOT%\usr\bin\bash.exe"
if not exist "%BASH%" (
  echo The bash of Git for Windows was not found under %GITROOT%.
  exit /b 1
)
"%BASH%" "%~dp0release.sh" %*
exit /b %errorlevel%
