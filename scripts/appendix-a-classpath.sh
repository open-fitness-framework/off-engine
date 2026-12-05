# Sourced by scripts/appendix-a-demo and scripts/generate-appendix-a-fixtures (PROJ-10).
# Sets OFE_JAR and APPENDIX_A_CP (the runnable JAR, the e2e test classes and the test JARs of
# off-engine-core and off-engine-checks), or stops with a message to build first.

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OFE_JAR="$ROOT/off-engine-cli/target/ofe.jar"
E2E_CLASSES="$ROOT/off-engine-e2e/target/test-classes"
CORE_TESTS="$(ls "$ROOT"/off-engine-core/target/off-engine-core-*-tests.jar 2>/dev/null | head -n 1 || true)"
CHECKS_TESTS="$(ls "$ROOT"/off-engine-checks/target/off-engine-checks-*-tests.jar 2>/dev/null | head -n 1 || true)"

if [ ! -f "$OFE_JAR" ] || [ ! -d "$E2E_CLASSES/org" ] || [ -z "$CORE_TESTS" ] || [ -z "$CHECKS_TESTS" ]; then
  echo "The build output is missing. Build first, from the repository root:" >&2
  echo "  ./mvnw -B -DskipTests install" >&2
  exit 2
fi

if ! command -v java >/dev/null 2>&1; then
  echo "java is not on the PATH; install a JDK 21 or newer." >&2
  exit 2
fi

APPENDIX_A_CP="$OFE_JAR:$E2E_CLASSES:$CORE_TESTS:$CHECKS_TESTS"
export OFE_JAR APPENDIX_A_CP ROOT
