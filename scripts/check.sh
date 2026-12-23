#!/usr/bin/env bash
# The checks CI runs, printing only what matters (a full Gradle log is thousands of lines).
#   scripts/check.sh                     static analysis, unit tests, lint, debug APK
#   scripts/check.sh testDebugUnitTest --tests '*OpdsParserTest'
# The full log is kept in build/check.log.
set -uo pipefail
cd "$(dirname "$0")/.."

JDK=/usr/lib/jvm/java-17-openjdk-amd64
if [ -x "$JDK/bin/javac" ]; then export JAVA_HOME="$JDK"; fi

tasks=("$@")
[ ${#tasks[@]} -eq 0 ] && tasks=(detekt testDebugUnitTest lintDebug assembleDebug --continue)

# Set up with MAVEN_MIRROR=1: Robolectric's own downloads need the mirror as well.
if [ -f "$HOME/.gradle/init.d/central-mirror.gradle" ]; then
  export MAVEN_REPO_URL="${MAVEN_REPO_URL:-https://maven-central.storage-download.googleapis.com/maven2}"
fi

mkdir -p build
if ./gradlew "${tasks[@]}" --console=plain > build/check.log 2>&1; then
  echo "PASS: ${tasks[*]}"
else
  echo "FAIL: ${tasks[*]} (full log: build/check.log)"
  # Compiler errors, failed tests with their first lines, analysis findings, then Gradle's summary.
  grep -E -A3 '^e: |Test.* FAILED$|\.kt:[0-9]+:[0-9]+: .*\[[A-Za-z]+\]$|\.kt:[0-9]+: Error:' build/check.log | head -60
  sed -n '/What went wrong/,/\* Try/p' build/check.log | head -30
  exit 1
fi
