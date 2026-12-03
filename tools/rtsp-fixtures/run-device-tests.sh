#!/usr/bin/env bash
# Runs the instrumented tests on the connected emulator against the fixtures from start-fixtures.sh.
# The Device tests workflow calls this once the emulator has booted.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
LOGS=${FIXTURE_LOGS:-"$ROOT/build/fixture-logs"}
SERIAL=${ANDROID_SERIAL:-$(adb devices | awk '/^emulator-[0-9]+\tdevice$/ { print $1; exit }')}
mkdir -p "$LOGS"

# The emulator's NAT drops RTP the host sends unprompted, so this proxy on port 48554 forwards the UDP
# ports each SETUP asks for. See docs/verification-0.4.0.md.
python3 "$ROOT/tools/rtsp-fixtures/emulator_udp_proxy.py" "$SERIAL" > "$LOGS/udp-proxy.log" 2>&1 &
PROXY=$!
adb -s "$SERIAL" logcat -c || true
adb -s "$SERIAL" logcat -v threadtime > "$LOGS/logcat.txt" 2>&1 &
LOGCAT=$!
trap 'kill $PROXY $LOGCAT 2>/dev/null || true' EXIT

# Keep the screen on and animations off so Compose tests are not slowed or flaky.
adb -s "$SERIAL" shell settings put global window_animation_scale 0
adb -s "$SERIAL" shell settings put global transition_animation_scale 0
adb -s "$SERIAL" shell settings put global animator_duration_scale 0
adb -s "$SERIAL" shell svc power stayon true
adb -s "$SERIAL" shell input keyevent 82

# The host is 10.0.2.2 from inside the emulator.
"$ROOT/gradlew" -p "$ROOT" connectedGithubDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.rtspTestHost=10.0.2.2 \
    -Pandroid.testInstrumentationRunnerArguments.rtspTestUdpPort=48554 \
    -Pandroid.testInstrumentationRunnerArguments.fakeDevices=true \
    "$@"
