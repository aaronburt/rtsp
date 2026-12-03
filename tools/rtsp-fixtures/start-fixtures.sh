#!/usr/bin/env bash
# Starts the local test servers (see docs/TESTING.md) and waits until each one answers: the RTSP
# fixtures from docs/verification-0.4.0.md, a fake ONVIF camera and a fake XMEye recorder. Used by the Device tests workflow; also works on a Linux or macOS machine with mediamtx,
# ffmpeg (with libx264) and Python 3 on the PATH.
#
#   tools/rtsp-fixtures/start-fixtures.sh [log-dir]
#
# FIXTURE_DEVICE_HOST is the address the fake ONVIF camera advertises in WS-Discovery replies, which
# must be one the app can reach: 10.0.2.2 for the Android emulator (the default), or this machine's
# LAN address for a phone.
#
# Every process runs in the background and logs to log-dir (default: build/fixture-logs). Their PIDs
# are written to log-dir/pids so stop-fixtures.sh can end them.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
FIXTURES="$ROOT/tools/rtsp-fixtures"
LOGS=${1:-"$ROOT/build/fixture-logs"}
DEVICE_HOST=${FIXTURE_DEVICE_HOST:-10.0.2.2}
mkdir -p "$LOGS"
: > "$LOGS/pids"

start() {
    local name=$1
    shift
    "$@" > "$LOGS/$name.log" 2>&1 &
    echo $! >> "$LOGS/pids"
    echo "Started $name (pid $!)"
}

wait_for_port() {
    local port=$1
    for _ in $(seq 1 60); do
        if (exec 3<>"/dev/tcp/127.0.0.1/$port") 2>/dev/null; then
            return 0
        fi
        sleep 0.5
    done
    echo "::error::Nothing is listening on port $port; see $LOGS" >&2
    exit 1
}

publish() {
    # A 1280x720 H.264 test pattern at 15 fps with a key frame every second, looped forever.
    start "publish-$1" ffmpeg -hide_banner -loglevel warning -re -f lavfi -i testsrc2=size=1280x720:rate=15 -an \
        -c:v libx264 -preset ultrafast -tune zerolatency -profile:v main -g 15 -pix_fmt yuv420p \
        -f rtsp -rtsp_transport tcp "rtsp://127.0.0.1:$1/camera"
}

start mediamtx-udp-tcp mediamtx "$FIXTURES/udp-tcp.yml"
start mediamtx-tcp-only mediamtx "$FIXTURES/tcp-only.yml"
wait_for_port 18554
wait_for_port 28554

publish 18554
publish 28554
start freeze-proxy python3 "$FIXTURES/freeze_proxy.py"
start fake-onvif python3 "$FIXTURES/fake_onvif.py" --host "$DEVICE_HOST"
start fake-xmeye python3 "$FIXTURES/fake_xmeye.py"
wait_for_port 38554
wait_for_port 8080
wait_for_port 34567

# Wait for both publishers, so the first test does not race the first key frame.
for port in 18554 28554; do
    for attempt in $(seq 1 60); do
        if ffprobe -v error -rtsp_transport tcp -show_entries stream=codec_name -of csv=p=0 \
            "rtsp://viewer:streamtest@127.0.0.1:$port/camera" 2>/dev/null | grep -q h264; then
            echo "Stream on port $port is live"
            break
        fi
        if [ "$attempt" = 60 ]; then
            echo "::error::The test stream on port $port never started; see $LOGS" >&2
            exit 1
        fi
        sleep 1
    done
done
