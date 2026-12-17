@echo off
rem Builds target\ebx-data-observability.jar with Maven for the scripts in this folder.
rem   scripts\build.cmd   when the sources or pom.xml changed since the jar was built (a git pull, a new branch, an
rem                       edit), runs "mvn clean install" with the tests (OBS_SKIP_TESTS=1 skips them). restart.cmd
rem                       runs it between stopping and starting, while nothing holds the jar.
rem   call build.cmd --if-missing   (start.cmd, restart.cmd, encrypt.cmd) sets ROOT, the project folder, and builds
rem                       the jar only when it is missing. When it is older than the sources it says so, without
rem                       rebuilding: a running service holds the jar, so Windows would refuse to replace it.
set "ROOT=%~dp0.."
for %%r in ("%ROOT%") do set "ROOT=%%~fr"
if /i "%~1"=="--if-missing" goto if_missing

setlocal
set "JAR=%ROOT%\target\ebx-data-observability.jar"
set "OBS_CHANGED="
if not exist "%JAR%" set "OBS_CHANGED=the jar is missing"
if not exist "%JAR%" goto decided
rem the first file of src\ or pom.xml written after the jar, if any
for /f "delims=" %%f in ('powershell -NoProfile -Command "$j=(Get-Item -LiteralPath '%JAR%').LastWriteTime; $n=Get-ChildItem -LiteralPath '%ROOT%\src','%ROOT%\pom.xml' -Recurse -File -ErrorAction SilentlyContinue | Where-Object { $_.LastWriteTime -gt $j } | Select-Object -First 1; if ($n) { $n.FullName.Substring('%ROOT%'.Length + 1) }" 2^>nul') do set "OBS_CHANGED=%%f changed"
:decided
if not defined OBS_CHANGED (echo No change since the last build: starting the same jar. & exit /b 0)
where mvn >nul 2>&1 || (echo Maven ^(mvn^) is not on the PATH: the service stays stopped. Install Maven, or build in your IDE, then start it again. & exit /b 1)
set "OBS_SKIP="
if "%OBS_SKIP_TESTS%"=="1" set "OBS_SKIP=-DskipTests"
set "OBS_HOW=tests included (a few minutes)"
if defined OBS_SKIP set "OBS_HOW=tests skipped (OBS_SKIP_TESTS=1)"
echo Changes found (%OBS_CHANGED%): building with "mvn clean install", %OBS_HOW%...
call mvn -B -q -f "%ROOT%\pom.xml" clean install %OBS_SKIP%
if errorlevel 1 (
  echo.
  echo The build or its tests failed: the service stays stopped, so the old code does not run by mistake.
  echo Run "mvn -f "%ROOT%\pom.xml" clean install" to see why, fix it, then start again ^(scripts\start.cmd^).
  exit /b 1
)
echo Built: target\ebx-data-observability.jar is up to date.
exit /b 0

:if_missing
if exist "%ROOT%\target\ebx-data-observability.jar" goto built
echo The application is not built yet; building it now (a few minutes the first time)...
where mvn >nul 2>&1 || (echo Maven ^(mvn^) is not on the PATH. Install it or build in your IDE, then try again. & exit /b 1)
call mvn -q -f "%ROOT%\pom.xml" -DskipTests package || (echo Build failed; run "mvn -f "%ROOT%\pom.xml" package" to see why. & exit /b 1)
exit /b 0

:built
rem the sources changed since the jar was built: say so, rather than run old code silently
set "OBS_STALE="
if defined OBS_REBUILD exit /b 0
for /f "delims=" %%f in ('powershell -NoProfile -Command "$j=(Get-Item -LiteralPath '%ROOT%\target\ebx-data-observability.jar').LastWriteTime; $n=Get-ChildItem -LiteralPath '%ROOT%\src','%ROOT%\pom.xml' -Recurse -File -ErrorAction SilentlyContinue | Where-Object { $_.LastWriteTime -gt $j } | Select-Object -First 1; if ($n) { $j.ToString('yyyy-MM-dd HH:mm') }" 2^>nul') do set "OBS_STALE=%%f"
if defined OBS_STALE (
  echo Note: target\ebx-data-observability.jar was built on %OBS_STALE%, before the latest changes to the sources.
  echo       It runs the older code. To use the changes: run scripts\restart.cmd ^(it stops, rebuilds and starts again^).
)
exit /b 0
