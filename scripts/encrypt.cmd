@echo off
rem Encrypts a password for ebx-data-observability.properties (obs.secrets.mode=encrypted).
rem   scripts\encrypt.cmd              asks for the password (hidden) and prints ENC(...)
rem   scripts\encrypt.cmd genkey FILE  creates a new master key file
rem   scripts\encrypt.cmd verify "ENC(...)"   checks a value decrypts with this machine's key
rem The master key comes from obs.secrets.master-key (default: the OBS_MASTER_KEY variable).
setlocal
set "ROOT=%~dp0.."
if "%OBS_CONFIG%"=="" set "OBS_CONFIG=%ROOT%\ebx-data-observability.properties"
set "JAR=%ROOT%\target\ebx-data-observability.jar"
if not exist "%JAR%" (
  echo Jar not found: %JAR%
  echo Build it first with: mvn -f "%ROOT%\pom.xml" package
  exit /b 1
)
if "%~1"=="" (
  java -jar "%JAR%" encrypt
) else if /i "%~1"=="genkey" (
  java -jar "%JAR%" %*
) else if /i "%~1"=="verify" (
  java -jar "%JAR%" %*
) else (
  java -jar "%JAR%" encrypt %*
)
