#!/usr/bin/env bash
# From the SDK root, build the local plugin and AARs with the repository wrapper first.
# ./gradlew :ft-plugin:jar :ft-diagnostics-api:assembleRelease :ft-session-replay:assembleRelease :ft-session-replay-compose:assembleRelease
# Use JDK 17 and Gradle 9.4.1 (AGP 9.2.1) for the isolated consumer. Adjust the jar version as needed.
# plugin=../../ft-plugin/build/libs/ft-plugin-1.3.10.jar
# for images in false true; do
#   for semantics in false true; do
#     gradle -p ft-session-replay-compose/r8-test -PftPluginJar="$plugin" -PinstrumentComposeImages="$images" -PinstrumentComposeSemantics="$semantics" assembleRelease || exit 1
#     ANDROID_SERIAL=emulator-5554 bash ft-session-replay-compose/r8-test/verify.sh || exit 1
#   done
# done
# Omit -PftPluginJar to run the standalone Replay checks without applying the plugin.
set -euo pipefail
cd "$(dirname "$0")"
apk=build/outputs/apk/release/replay-r8-test-release.apk
package=com.ft.replay.r8test
test -f "$apk" || { echo "Missing $apk" >&2; exit 1; }
adb get-state >/dev/null
if adb shell pm path "$package" | grep -q '^package:'; then
    echo "Skipping device with an existing $package installation" >&2
    exit 1
fi
adb install "$apk"
trap 'adb uninstall "$package" >/dev/null' EXIT
result=$(adb shell am instrument -w "$package/.ReplayR8Test" | tr -d '\r')
printf '%s\n' "$result"
grep -Fxq 'INSTRUMENTATION_RESULT: replay=PASS' <<<"$result"
