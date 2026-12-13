# RTSP for Windows

A native Windows version of the RTSP camera viewer, written in Rust with [iced](https://iced.rs).
It follows the Android app's look: dark theme, amber accent, Inter Tight and JetBrains Mono.

## Status

This is the first step towards feature parity with the Android app.

Working now:

- Cameras list with search, All / Offline / Favourites filters and favourites
- Add, edit and delete cameras, with Home and Remote URLs, sub streams, transport and latency
- Credentials typed into a URL move into the username and password fields
- Passwords are encrypted with Windows DPAPI for the signed-in user
- Cameras are saved to `%APPDATA%\aaronburt\RTSP\config\cameras.json`
- Layouts for Live view, Multiview (1, 2×2, 2×3, 3×3, 4×4 with pages) and Settings

Not built yet: video playback (GStreamer), recording and snapshots, PTZ, ONVIF and XMEye
discovery, DVR playback and downloads, casting, picture in picture, Windows Hello app lock,
backup and QR transfer, tray alerts and auto-update.

## Build

Install Rust from <https://rustup.rs>, then:

```powershell
cd windows
cargo run            # debug build
cargo test
cargo build --release   # target\release\rtsp-windows.exe
```

GitHub Actions builds and tests it on every pull request that changes `windows/`
(see `.github/workflows/windows.yml`) and uploads the `.exe` as an artifact.
Windows-only pull requests don't trigger an Android release.
