# Used by the scripts in this folder (sourced): sets ROOT (the project folder) and builds
# target/ebx-data-observability.jar with Maven when it is missing.
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ ! -f "$ROOT/target/ebx-data-observability.jar" ]; then
  echo "The application is not built yet; building it now (a few minutes the first time)..."
  command -v mvn >/dev/null 2>&1 || { echo "Maven (mvn) is not on the PATH. Install it or build in your IDE, then try again."; return 1; }
  mvn -q -f "$ROOT/pom.xml" -DskipTests package || { echo "Build failed; run 'mvn -f $ROOT/pom.xml package' to see why."; return 1; }
fi
