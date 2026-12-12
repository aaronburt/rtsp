<p align="center">
  <img src="branding/play-store-512.png" alt="RTSP icon" width="96">
</p>

<h1 align="center">RTSP</h1>

<p align="center">A fast, private Android viewer for your own RTSP cameras.</p>

<p align="center">
  <img src="docs/screenshots/cameras.png" alt="Camera list with last-seen snapshots" width="23%">
  <img src="docs/screenshots/live.png" alt="Live view with main and sub stream toggle" width="23%">
  <img src="docs/screenshots/settings.png" alt="Settings" width="23%">
</p>
<p align="center">
  <img src="docs/screenshots/multiview.png" alt="Multiview showing several cameras at once" width="70%">
</p>

- **Camera list**: every camera with its last snapshot and a last-seen time.
- **Live view**: one camera with a main and sub stream toggle, mute, fullscreen, picture-in-picture and live snapshots.
- **Multiview**: several cameras on screen at once.
- **Settings**: playback options, defaults for new camera streams and update checks.

## Features

- Add any `rtsp://` endpoint with optional sub stream URL, username and password
- Enter an optional VPN stream address on a camera and choose Home or Remote in its live view. Switching keeps the same camera, favourites and shortcuts.
- With recording enabled in Settings, tap **Save last 30 seconds** while watching a camera to save recent video to Recordings. Clips contain up to 30 seconds of video, starting at a keyframe, and may be shorter just after opening or switching streams.
- Find cameras on your Wi-Fi from Add camera: ONVIF discovery reads their main and sub stream URLs with your username and password, and a scan for RTSP ports finds cameras without ONVIF. Scans only run when you tap Scan
- Pan, tilt and zoom for ONVIF PTZ cameras: a joystick, hold-to-zoom buttons and the camera's presets appear on the live view when the camera supports them
- Passwords are encrypted on the device with the Android Keystore
- Optional app lock with your fingerprint, face or screen lock, locking immediately or after 1 or 5 minutes away, and hiding camera feeds from the recent apps screen
- TCP, UDP or automatic transport and adjustable latency
- Automatic reconnect with backoff
- Frozen-video detection based on advancing rendered frames
- Test connections before saving, with authentication and stream-path errors
- Camera connection status with retry and periodic checks while the camera list is open
- Stream details with resolution, frame rate, codec, video bitrate and negotiated TCP/UDP transport
- Fullscreen live view rotates to landscape and restores the previous orientation on exit
- Save and share a snapshot from the current live frame, including in fullscreen
- Picture-in-picture for a single live camera, with the stream continuing while another app is open. It starts by itself when you go home from a live camera (turn this off under Settings → Live view)
- Pinch to zoom on live view, with up to four saved zoom presets per camera to tap back to (long-press a preset to remove it)
- Cast a live camera to a TV on your Wi-Fi: Chromecast and Google TV, plus LG webOS and other DLNA TVs. The phone repackages the camera's video without re-encoding and serves it to the TV, with no Google Play services needed
- Default transport, latency buffer and muted state for newly added cameras
- Multiview grids of 1, 2x2 or 2x3 using sub streams to save bandwidth
- Choose **Wall display** in Multiview to keep the current camera grid on screen with the display awake and layout controls hidden. Use the exit icon or Android Back to return to the controls.
- Favourites, search and last-seen snapshots
- Search saved recordings by camera name and filter them to today, the last 7 or 30 days, or a day you pick
- Encrypted camera backup as QR images or a single `.rtspbackup` file, protected with a PIN or password
- Drag cameras into your own order under Edit; multiview and the widget follow it
- Home screen widget with a resizable grid of last-seen snapshots (in your camera list order), name, status dot and snapshot time. Tap a tile to open that camera live. Refreshes in the background every 30 minutes, on Wi-Fi only by default
- Optional image preview refresh every 15 seconds for visible cameras in the camera list
- Choose Viewfinder, Tally lens, Stream lens or Quad view under Settings → App icon, with themed icons on Android 13+
- No accounts and no cloud service

## Windows preview

See [RTSP for Windows](docs/WINDOWS.md) for the Windows 11 x64 test installer, supported workflows, and development instructions.

## Install

Download the latest APK from [GitHub Releases](https://github.com/aaronburt/rtsp/releases/latest) and install it. Requires Android 8.0 or newer. The app checks GitHub Releases for new versions and can download and install updates itself.

Versions are MAJOR.MINOR, starting at 1.0, and every merged pull request ships as the next minor version. See [Versioning and releases](docs/RELEASING.md).

## Google Play Protect warning

Since 0.7.x, Google Play Protect may show "Harmful app blocked" or "This app may be harmful" when you install the APK. This is believed to be a false positive. Nothing that Play Protect typically flags has changed since 0.6.0: the permissions, the dependencies and the signing key are the same. The app is a small open-source viewer with no accounts and no cloud service, and Play Protect often flags new or rarely installed sideloaded APKs that it has not seen before.

If you are comfortable with it, tap **More details** and then **Install anyway**. If you would rather check first:

- **VirusTotal scan**: the result for each release is linked from its release notes.
- **Signing certificate**: check that the APK is signed by the same key as every other release with `apksigner verify --print-certs app-github-universal-release.apk` and compare the SHA-256 digest with the one published on the release page. The same key signs updates, and Android refuses to install an update signed with a different one.
- **Build from source**: the code is all in this repository. Run `./gradlew assembleGithubRelease` (or `assembleFdroidRelease`) and install the result yourself. See the [workflow](.github/workflows/release.yml) for how releases are built.

## Licence

Apache License 2.0. See [LICENSE](LICENSE).
