#!/usr/bin/env bash
# Prepares a fresh Ubuntu container (cloud session) to build the app: JDK 17 and the Android SDK.
# CI builds with JDK 17, so this matches it. Safe to run again.
set -euo pipefail

SDK="${ANDROID_HOME:-/opt/android-sdk}"
JDK=/usr/lib/jvm/java-17-openjdk-amd64
ROOT="$(cd "$(dirname "$0")/.." && pwd)"

if [ ! -x "$JDK/bin/javac" ]; then
  apt-get install -y openjdk-17-jdk-headless >/dev/null || { apt-get update >/dev/null && apt-get install -y openjdk-17-jdk-headless >/dev/null; }
fi

SDKMANAGER="$SDK/cmdline-tools/latest/bin/sdkmanager"
if [ ! -x "$SDKMANAGER" ]; then
  tmp="$(mktemp -d)"
  curl -fsSL -o "$tmp/tools.zip" https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
  unzip -q "$tmp/tools.zip" -d "$tmp"
  mkdir -p "$SDK/cmdline-tools"
  mv "$tmp/cmdline-tools" "$SDK/cmdline-tools/latest"
  rm -rf "$tmp"
fi
export JAVA_HOME="$JDK"
yes | "$SDKMANAGER" --licenses >/dev/null 2>&1 || true
"$SDKMANAGER" "platform-tools" "platforms;android-37.1" "build-tools;36.0.0" >/dev/null

echo "sdk.dir=$SDK" > "$ROOT/local.properties"

# Maven Central answers 429 to busy shared IPs (cloud containers). MAVEN_MIRROR=1 tries Google's
# mirror of it first, for this machine only. scripts/check.sh then points Robolectric there too.
if [ "${MAVEN_MIRROR:-0}" = 1 ]; then
  mkdir -p "$HOME/.gradle/init.d"
  cat > "$HOME/.gradle/init.d/central-mirror.gradle" <<'GRADLE'
def mirror = 'https://maven-central.storage-download.googleapis.com/maven2/'
beforeProject { p ->
    p.buildscript.repositories.maven { url = mirror }
}
beforeSettings { s ->
    s.pluginManagement.repositories { google(); maven { url = mirror }; mavenCentral(); gradlePluginPortal() }
}
settingsEvaluated { s ->
    def repos = s.dependencyResolutionManagement.repositories
    def m = repos.maven { url = mirror; name = 'centralMirror' }
    repos.remove(m); repos.add(0, m)
}
GRADLE
fi
echo "Ready. Run scripts/check.sh"
