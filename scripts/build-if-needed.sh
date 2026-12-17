# Used by the scripts in this folder (sourced): sets ROOT (the project folder) and builds
# target/ebx-data-observability.jar with Maven when it is missing, and says when it is older than the sources.
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ ! -f "$ROOT/target/ebx-data-observability.jar" ]; then
  echo "The application is not built yet; building it now (a few minutes the first time)..."
  command -v mvn >/dev/null 2>&1 || { echo "Maven (mvn) is not on the PATH. Install it or build in your IDE, then try again."; return 1; }
  mvn -q -f "$ROOT/pom.xml" -DskipTests package || { echo "Build failed; run 'mvn -f $ROOT/pom.xml package' to see why."; return 1; }
fi
# the sources changed since the jar was built (a git pull, a new branch): say so, rather than run old code silently.
# Not rebuilt here: the service may be running from that jar (restart.sh rebuilds once it is stopped).
if [ -z "${OBS_REBUILD:-}" ] && [ -n "$(find "$ROOT/src" "$ROOT/pom.xml" -type f -newer "$ROOT/target/ebx-data-observability.jar" 2>/dev/null | head -1)" ]; then
  echo "Note: target/ebx-data-observability.jar is older than the latest changes to the sources: it runs the older code."
  echo "      To use the changes: stop the service, run 'mvn -f $ROOT/pom.xml -DskipTests package', then start again."
fi
