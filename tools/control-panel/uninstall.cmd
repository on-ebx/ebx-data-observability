@echo off
rem Removes the control panel of EBX Observability on Windows: stops it and deletes its Startup file.
rem EBX Observability itself keeps running, or stays stopped. install.cmd puts the panel back.
setlocal
if "%PANEL_PORT%"=="" (set "PORT=48099") else (set "PORT=%PANEL_PORT%")
for /f "tokens=5" %%p in ('netstat -ano ^| findstr /r /c:"127.0.0.1:%PORT% .*LISTENING"') do taskkill /pid %%p /f >nul 2>&1
if /i "%~1"=="--keep-startup" exit /b 0
del "%APPDATA%\Microsoft\Windows\Start Menu\Programs\Startup\EBX Observability Control Panel.cmd" 2>nul
echo Control panel removed. tools\control-panel\install.cmd puts it back.
