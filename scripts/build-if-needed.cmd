@echo off
rem Used by the scripts in this folder: sets ROOT (the project folder) and builds
rem target\ebx-data-observability.jar with Maven when it is missing.
set "ROOT=%~dp0.."
for %%r in ("%ROOT%") do set "ROOT=%%~fr"
if exist "%ROOT%\target\ebx-data-observability.jar" exit /b 0
echo The application is not built yet; building it now (a few minutes the first time)...
where mvn >nul 2>&1 || (echo Maven ^(mvn^) is not on the PATH. Install it or build in your IDE, then try again. & exit /b 1)
call mvn -q -f "%ROOT%\pom.xml" -DskipTests package || (echo Build failed; run "mvn -f "%ROOT%\pom.xml" package" to see why. & exit /b 1)
exit /b 0
