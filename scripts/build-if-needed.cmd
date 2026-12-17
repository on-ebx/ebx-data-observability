@echo off
rem Used by the scripts in this folder: sets ROOT (the project folder) and builds
rem target\ebx-data-observability.jar with Maven when it is missing, and says when it is older than the sources.
set "ROOT=%~dp0.."
for %%r in ("%ROOT%") do set "ROOT=%%~fr"
if exist "%ROOT%\target\ebx-data-observability.jar" goto built
echo The application is not built yet; building it now (a few minutes the first time)...
where mvn >nul 2>&1 || (echo Maven ^(mvn^) is not on the PATH. Install it or build in your IDE, then try again. & exit /b 1)
call mvn -q -f "%ROOT%\pom.xml" -DskipTests package || (echo Build failed; run "mvn -f "%ROOT%\pom.xml" package" to see why. & exit /b 1)
exit /b 0

:built
rem the sources changed since the jar was built (a git pull, a new branch): say so, rather than run old code silently.
rem Not rebuilt here: a running service holds the jar, so Windows would refuse to replace it.
set "OBS_STALE="
if defined OBS_REBUILD exit /b 0
for /f "delims=" %%f in ('powershell -NoProfile -Command "$j=(Get-Item -LiteralPath '%ROOT%\target\ebx-data-observability.jar').LastWriteTime; $n=Get-ChildItem -LiteralPath '%ROOT%\src','%ROOT%\pom.xml' -Recurse -File -ErrorAction SilentlyContinue | Where-Object { $_.LastWriteTime -gt $j } | Select-Object -First 1; if ($n) { $j.ToString('yyyy-MM-dd HH:mm') }" 2^>nul') do set "OBS_STALE=%%f"
if defined OBS_STALE (
  echo Note: target\ebx-data-observability.jar was built on %OBS_STALE%, before the latest changes to the sources.
  echo       It runs the older code. To use the changes: stop the service, run "mvn -f "%ROOT%\pom.xml" -DskipTests package", then start again.
)
exit /b 0
