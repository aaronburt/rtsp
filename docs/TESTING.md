# Testing

## Unit tests

`./gradlew testGithubDebugUnitTest testFdroidDebugUnitTest` runs on the JVM (with Robolectric where a
test needs Android). The Build workflow runs them, with lint, on every pull request.

## Device tests

The [Device tests](../.github/workflows/device-tests.yml) workflow runs every instrumented test in
`app/src/androidTest` on an Android emulator (API 34, x86_64) on every pull request and push to `main`.
It runs apart from Build and does not take part in releases.

Before the emulator starts, the workflow starts local test servers on the runner. The emulator reaches
them at `10.0.2.2`:

| Port | Server | Used for |
| --- | --- | --- |
| 18554 | MediaMTX, UDP and TCP | Live playback, authentication, 400/404 path errors |
| 28554 | MediaMTX, TCP only | UDP-to-TCP fallback |
| 38554 | `freeze_proxy.py` in front of 18554 | Stall detection: stops sending after 7 seconds |
| 48554 | `emulator_udp_proxy.py` in front of 18554 | Native UDP through the emulator's NAT |

Every stream is a 1280x720 H.264 test pattern at 15 fps. Reads need `viewer` / `streamtest`; these are
disposable fixture credentials.

Tests that need the servers read the `rtspTestHost` instrumentation argument and skip without it, so the
same tests still pass on a device with no servers around.

### Running them yourself

With an emulator running and `mediamtx`, `ffmpeg` and Python 3 on the PATH (Linux or macOS):

```sh
tools/rtsp-fixtures/start-fixtures.sh
tools/rtsp-fixtures/run-device-tests.sh
tools/rtsp-fixtures/stop-fixtures.sh
```

`run-device-tests.sh` passes any extra arguments to Gradle, for example
`-Pandroid.testInstrumentationRunnerArguments.class=uk.co.aaronburt.rtsp.player.Media3PlaybackInstrumentedTest`
to run one class. Logs from every server go to `build/fixture-logs`.

When a run fails in CI, the `device-test-reports` artifact has the test report and the server logs.
