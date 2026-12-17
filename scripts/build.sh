#!/usr/bin/env sh
# Builds target/ebx-data-observability.jar with Maven for the scripts in this folder.
#   sh scripts/build.sh   when the sources or pom.xml changed since the jar was built (a git pull, a new branch, an
#                         edit), runs "mvn clean install" with the tests (OBS_SKIP_TESTS=1 skips them). restart.sh
#                         runs it between stopping and starting, once nothing runs from the jar.
#   . build.sh            (sourced by start.sh, restart.sh and encrypt.sh) sets ROOT, the project folder, and builds
#                         the jar only when it is missing. When it is older than the sources it says so, without
#                         rebuilding: the service may be running from that jar.
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
JAR="$ROOT/target/ebx-data-observability.jar"
newer_source() { find "$ROOT/src" "$ROOT/pom.xml" -type f -newer "$JAR" 2>/dev/null | head -1; }

build_if_missing() {
  if [ ! -f "$JAR" ]; then
    echo "The application is not built yet; building it now (a few minutes the first time)..."
    command -v mvn >/dev/null 2>&1 || { echo "Maven (mvn) is not on the PATH. Install it or build in your IDE, then try again."; return 1; }
    mvn -q -f "$ROOT/pom.xml" -DskipTests package || { echo "Build failed; run 'mvn -f $ROOT/pom.xml package' to see why."; return 1; }
    return 0
  fi
  # the sources changed since the jar was built: say so, rather than run old code silently
  if [ -z "${OBS_REBUILD:-}" ] && [ -n "$(newer_source)" ]; then
    echo "Note: target/ebx-data-observability.jar is older than the latest changes to the sources: it runs the older code."
    echo "      To use the changes: run scripts/restart.sh (it stops, rebuilds and starts again)."
  fi
  return 0
}

build_if_changed() {
  if [ ! -f "$JAR" ]; then
    changed="the jar is missing"
  else
    changed="$(newer_source)"
    [ -n "$changed" ] && changed="${changed#"$ROOT"/} changed"
  fi
  if [ -z "$changed" ]; then
    echo "No change since the last build: starting the same jar."
    return 0
  fi
  command -v mvn >/dev/null 2>&1 || { echo "Maven (mvn) is not on the PATH: the service stays stopped. Install Maven, or build in your IDE, then start it again."; return 1; }
  skip=""
  [ "${OBS_SKIP_TESTS:-}" = "1" ] && skip="-DskipTests"
  if [ -z "$skip" ]; then how="tests included (a few minutes)"; else how="tests skipped (OBS_SKIP_TESTS=1)"; fi
  echo "Changes found ($changed): building with 'mvn clean install', $how..."
  if ! mvn -B -q -f "$ROOT/pom.xml" clean install $skip; then
    echo
    echo "The build or its tests failed: the service stays stopped, so the old code does not run by mistake."
    echo "Run 'mvn -f $ROOT/pom.xml clean install' to see why, fix it, then start again (scripts/start.sh)."
    return 1
  fi
  echo "Built: target/ebx-data-observability.jar is up to date."
}

case "$(basename -- "$0")" in
  build.sh) build_if_changed; exit $? ;;
  *) build_if_missing ;;
esac
