# Testing

## Unit tests

`./gradlew testGithubDebugUnitTest testFdroidDebugUnitTest` runs on the JVM (with Robolectric where a
test needs Android). The Build workflow runs them on every pull request, in parallel with lint and the APK builds (one
runner each). Pull requests that only change Markdown, `docs/` or `LICENSE` skip Build and Device tests.

## Device tests

The [Device tests](../.github/workflows/device-tests.yml) workflow runs every instrumented test in
`app/src/androidTest` on an Android emulator (API 34, x86_64) on every pull request and push to `main`.
It runs apart from Build and does not take part in releases. The emulator's system image and a boot
snapshot are cached (saved by runs on `main`), so most runs skip the download and the cold boot.

Before the emulator starts, the workflow starts local test servers on the runner. The emulator reaches
them at `10.0.2.2`:

| Port | Server | Used for |
| --- | --- | --- |
| 18554 | MediaMTX, UDP and TCP | Live playback, authentication, 400/404 path errors |
| 28554 | MediaMTX, TCP only | UDP-to-TCP fallback |
| 38554 | `freeze_proxy.py` in front of 18554 | Stall detection: stops sending after 7 seconds |
| 48554 | `emulator_udp_proxy.py` in front of 18554 | Native UDP through the emulator's NAT |
| 8080, UDP 3702 | `fake_onvif.py`: a fake ONVIF camera | WS-Discovery, stream lookup, PTZ |
| 34567 | `fake_xmeye.py`: a fake XMEye recorder | Recorder detection, recording search, DVR-IP playback |

Every RTSP stream is a 1280x720 H.264 test pattern at 15 fps. Reads need `viewer` / `streamtest`; these
are disposable fixture credentials. MediaMTX also answers the Hikvision (`/Streaming/tracks/101`) and
Dahua (`/cam/playback`) playback paths with the same pattern.

### Fake ONVIF camera

Answers WS-Discovery probes as "Fixture Camera" (manufacturer Fixture, model FX-100) with its device
service at `http://<FIXTURE_DEVICE_HOST>:8080/onvif/device_service`. Every call except
GetSystemDateAndTime needs a WS-Security password digest for `viewer` / `streamtest`; anything else gets
a `ter:NotAuthorized` fault. It reports its services and stream URIs on 127.0.0.1, as cameras behind NAT
do, so the app has to swap in the address it reached the camera on.

It has two profiles, `main` (1280x720, the stream on port 18554) and `sub` (640x360, the stream on port
28554), both with PTZ. The PTZ service accepts ContinuousMove, RelativeMove, AbsoluteMove, Stop,
GetStatus, GetNodes, GetConfigurations, GetPresets, SetPreset, GotoPreset, RemovePreset and
GotoHomePosition. `GET http://<host>:8080/fixture/state` returns the position, presets and the last 50
PTZ commands as JSON, so a test can check what the app sent; `POST /fixture/reset` clears them.

The emulator can't reach the host's multicast group, so tests send the WS-Discovery probe straight to
`10.0.2.2:3702`. On a phone on the same network as the fixtures, the app's own scan finds the camera
once you set `FIXTURE_DEVICE_HOST` to the computer's LAN address.

### Fake XMEye recorder

Logs in `admin` / `streamtest` over DVR-IP on port 34567. For any day, channels 1 and 2 have two
20-second recordings, at 09:00:00 and 12:30:00. Playback streams a 640x360 H.264 test clip in Xiongmai
frames from the requested start time, at real-time speed, split across 8 KB media messages (id 1422, as
on Aaron's recorder) and closed with the empty end message. The messages are cut just before a `{`
byte where possible, so nearly all of them start with the byte that opens a JSON reply; this is what
caught the app discarding such media chunks. It ignores the requested end time (the app's downloader
trims the footage itself). `tools/dvr-probe/probe_dvr.py --host
127.0.0.1 --try-playback` works against it (start it with `--password ""` for the probe's blank
password).

### Which tests use them

Tests that need the RTSP servers read the `rtspTestHost` instrumentation argument and skip without it.
Tests that need the fake camera and recorder also need `fakeDevices=true`. Without the arguments, the
same tests still pass on a device with no servers around.

### Running them yourself

With an emulator running and `mediamtx`, `ffmpeg` (with libx264) and Python 3 on the PATH (Linux or macOS):

```sh
tools/rtsp-fixtures/start-fixtures.sh
tools/rtsp-fixtures/run-device-tests.sh
tools/rtsp-fixtures/stop-fixtures.sh
```

`run-device-tests.sh` passes any extra arguments to Gradle, for example
`-Pandroid.testInstrumentationRunnerArguments.class=uk.co.aaronburt.rtsp.player.Media3PlaybackInstrumentedTest`
to run one class. Logs from every server go to `build/fixture-logs`.

When a run fails in CI, the `device-test-reports` artifact has the test report and the server logs.
