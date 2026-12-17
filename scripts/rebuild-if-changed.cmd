@echo off
rem Used by restart.cmd, between stopping and starting the service (the jar is free then):
rem when the sources or pom.xml changed since target\ebx-data-observability.jar was built (a git pull, a new branch,
rem an edit), runs "mvn clean install" (with the tests) so the restart runs the new code. OBS_SKIP_TESTS=1 skips them.
rem Needs ROOT (set by build-if-needed.cmd).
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
