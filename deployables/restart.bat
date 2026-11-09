@echo off
rem EBX Data Observability - restart (Windows). Options are passed to start.bat.
call "%~dp0stop.bat"
call "%~dp0start.bat" %*
