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
adb -s "$SERIAL" logcat -b main,system,crash,events -v threadtime > "$LOGS/logcat.txt" 2>&1 &
LOGCAT=$!
trap 'kill $PROXY $LOGCAT 2>/dev/null || true' EXIT

# Keep the screen on and animations off so Compose tests are not slowed or flaky.
adb -s "$SERIAL" shell settings put global window_animation_scale 0
adb -s "$SERIAL" shell settings put global transition_animation_scale 0
adb -s "$SERIAL" shell settings put global animator_duration_scale 0
adb -s "$SERIAL" shell svc power stayon true
adb -s "$SERIAL" shell input keyevent 82

# The host is 10.0.2.2 from inside the emulator.
status=0
"$ROOT/gradlew" -p "$ROOT" connectedGithubDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.rtspTestHost=10.0.2.2 \
    -Pandroid.testInstrumentationRunnerArguments.rtspTestUdpPort=48554 \
<<<<<<< HEAD
    -Pandroid.testInstrumentationRunnerArguments.fakeDevices=true \
    "$@"
=======
    "$@" || status=$?

if [ "$status" != 0 ]; then
    # CI artifacts are not always easy to reach, so put the activity lifecycle and crash lines in the log.
    echo "::group::Emulator logcat (activity lifecycle, test runner and crashes)"
    grep -E "TestRunner|ActivityTaskManager|wm_(on|finish|destroy|pause|stop|resume|set_resumed|task)|LifecycleMonitor|AndroidRuntime|FATAL|uk\.co\.aaronburt" "$LOGS/logcat.txt" | tail -n 1500 || true
    echo "::endgroup::"
fi
exit "$status"
>>>>>>> test/device-tests
