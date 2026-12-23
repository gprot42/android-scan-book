#!/usr/bin/env bash
# Runs the tests, builds the debug APK and copies it to ./scan-book-<version>.apk
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"
for jdk in /opt/homebrew/opt/openjdk@{17,21}/libexec/openjdk.jdk/Contents/Home \
           "/Applications/Android Studio.app/Contents/jbr/Contents/Home"; do
  if [[ -x "$jdk/bin/java" ]]; then export JAVA_HOME="$jdk"; break; fi
done
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
./gradlew testDebugUnitTest assembleDebug
version="$(grep -Eo '[0-9]+\.[0-9]+\.[0-9]+' version.md | head -1)"
cp app/build/outputs/apk/debug/app-debug.apk "scan-book-$version.apk"
ls -lh "scan-book-$version.apk"
