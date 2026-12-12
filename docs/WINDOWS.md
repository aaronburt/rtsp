# RTSP for Windows

The first preview targets Windows 11 x64. Open **Cameras**, add a Home RTSP URL and an optional Remote URL, then choose **Watch**. Use **Multiview** to choose cameras and open **Wall display**. Escape or **Exit wall display** restores the controls. Turn on recording in **Settings** to record a live stream or save up to 30 seconds of recent video. Recordings contain video and can be played back from **Recordings**.

The unsigned test installer is an artifact of the **Windows preview** workflow. It bundles Java and GStreamer and installs per user. Camera data and settings live under `%LOCALAPPDATA%\RTSP`. Windows DPAPI protects camera settings and credentials for the current Windows user. Use **Settings → Encrypted camera backup** to move camera configuration between Android and Windows. A backup includes camera configuration and leaves recording files and per-device settings on the device where they were created.

## Development and testing

Use JDK 17 and the repository Gradle wrapper. The desktop module uses the official x64 GStreamer 1.28 MSVC runtime on Windows. Set `RTSP_GSTREAMER_ROOT` to the runtime installation directory when launching from Gradle. On Linux, install GStreamer with the RTSP, video parser, codec timestamp, MP4, and H.264/H.265 decoder plugins. Linux development launches keep camera configuration in memory.

```powershell
.\gradlew.bat :desktop:run
.\gradlew.bat :desktop:test
```

Set `RTSP_FIXTURE_URL` and `RTSP_HEVC_FIXTURE_URL` to the two authenticated publishers described by `tools/rtsp-fixtures/desktop.yml` to run the media integration tests. The Windows workflow starts those publishers, tests nine concurrent streams and MP4 replay, packages the installer, and checks the packaged playback runtime.

Before a signed prerelease, verify the installer and hardware decoding on a Windows 11 x64 machine. Run the nine-camera 640×360 Wall display for 30 minutes, verify frame progress before and after switching pages, and verify that exiting or minimising Wall display clears the keep-awake request. Distribution uses a separate desktop prerelease tag. ONVIF, PTZ, and recorder playback are planned for the next stage, followed by desktop integrations and casting.
