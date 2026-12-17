#!/usr/bin/env sh
# Used by restart.sh, between stopping and starting the service: when the sources or pom.xml changed since
# target/ebx-data-observability.jar was built (a git pull, a new branch, an edit), runs "mvn clean install" so the
# restart runs the new code, tests included. OBS_SKIP_TESTS=1 skips them. Needs ROOT (exported by restart.sh).
JAR="$ROOT/target/ebx-data-observability.jar"
if [ ! -f "$JAR" ]; then
  changed="the jar is missing"
else
  changed="$(find "$ROOT/src" "$ROOT/pom.xml" -type f -newer "$JAR" 2>/dev/null | head -1)"
  [ -n "$changed" ] && changed="${changed#"$ROOT"/} changed"
fi
if [ -z "$changed" ]; then
  echo "No change since the last build: starting the same jar."
  exit 0
fi
command -v mvn >/dev/null 2>&1 || { echo "Maven (mvn) is not on the PATH: the service stays stopped. Install Maven, or build in your IDE, then start it again."; exit 1; }
skip=""
[ "${OBS_SKIP_TESTS:-}" = "1" ] && skip="-DskipTests"
if [ -z "$skip" ]; then how="tests included (a few minutes)"; else how="tests skipped (OBS_SKIP_TESTS=1)"; fi
echo "Changes found ($changed): building with 'mvn clean install', $how..."
if ! mvn -B -q -f "$ROOT/pom.xml" clean install $skip; then
  echo
  echo "The build or its tests failed: the service stays stopped, so the old code does not run by mistake."
  echo "Run 'mvn -f $ROOT/pom.xml clean install' to see why, fix it, then start again (scripts/start.sh)."
  exit 1
fi
echo "Built: target/ebx-data-observability.jar is up to date."
