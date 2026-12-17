# LAN Media Suite

> **Alpha pre-release (`v0.2.0-alpha` branch)** — A Windows desktop downloader with a built-in LAN streaming server paired with a lightweight offline-first Android player (**LAN Media**).

---

## Features

### Windows Desktop App (`vidsbro-downloader/`)
- **Supported sources:** Downloads single videos and folders from `vidsbro.com`, `vidrible.com`, `tribunvideo.com`, and `gofile.io` with multi-threaded transfers.
- **Persistent Queue Drawer:** Multi-line paste, `.txt`/`.url` file drag-and-drop, **+ Q** & **Auto-queue** clipboard capture, **Pause / Resume**, item reordering, per-item cancel, **Retry failed**, duplicate single-link skipping, optional **Subfolder**, optional **Limit** bandwidth cap, and persistent `queue.json`.
- **Built-in Wi-Fi Media Server:** Serves your download folder on your LAN (`0.0.0.0`, default port `8080`) with HTTP `Range` seeking, FFmpeg JPEG thumbnails, QR pairing code (including `#pin=`), optional 4-digit pairing PIN, and a Windows Firewall check with an **Allow Wi-Fi** elevated rule helper.
- **Built-in Auto-Update:** Checks GitHub Releases (`dripdropfromablock/lan-media-suite`), verifies download SHA-256 and PE header, swaps `VidsbroDownloader.exe`, and restarts automatically (click the `v0.2.0-alpha` footer link anytime to check manually).
- **CLI & Node utilities:** Includes `downloader.py`, `main.py` (`URLs.txt`), `vidsbro_app.py`, and an optional standalone Node.js server ([serve-media.mjs](serve-media.mjs)).

### Android App (`android-player/` — **LAN Media**)
- **Zero cloud / LAN-first:** Discovers PC servers on `8080`–`8082`, connects manually, or scans the PC QR code using Camera2 + ZXing (with auto `#pin=` capture).
- **Rich Browsing:** Grid/list layout toggle, search, **Sort** (`Newest` / `Name` / `Size`), hold-to-preview + horizontal drag scrubbing, and **Watch Progress** resume indicators.
- **Media3 ExoPlayer & Gestures:** Fullscreen playback with automatic hardware → software decoder fallback, `±10s` double-tap seek, brightness swipe gesture (volume swipe gesture is **disabled by default** in Settings to prevent accidental volume spikes), default playback speed, auto-play next, loop, mute, and orientation lock.
- **Settings, Themes & In-App Updater:** Grouped Settings page (`Midnight`, `OLED Dark`, and crisp `Light` themes + 4 accessible accent colors, player & gesture controls, **About** info, and built-in GitHub Releases APK auto-updater via Android `PackageInstaller`).
- **Phone-to-PC Control:** Android share-sheet (`ACTION_SEND`) & in-app **Send Links to PC** (`POST /queue`), remote **Delete on PC** (Windows Recycle Bin), and **Save offline** playback with local thumbnails when away from Wi-Fi.

---

## Quick Start (Alpha Binaries)

1. Download **`VidsbroDownloader-v0.1.0-alpha.exe`** (Windows) and **`LAN-Media-v0.1.0-alpha.apk`** (Android) from the [Releases](../../releases) page.
2. Launch `VidsbroDownloader-v0.1.0-alpha.exe` on Windows and enable **Share on Wi-Fi** (click **Allow Wi-Fi** if the Windows Firewall banner appears).
3. Sideload `LAN-Media-v0.1.0-alpha.apk` onto your Android device (`Android 7.0+` / SDK `24+`).
4. On the same Wi-Fi network, open **LAN Media** and scan the PC QR code (or tap **Find PC**).

---

## Build from Source

### PC Downloader (Python 3.10+ on Windows)
```powershell
cd vidsbro-downloader
python -m pip install -r requirements.txt
python vidsbro_gui.py
```

To package a standalone Windows executable:
```powershell
cd vidsbro-downloader
powershell -NoProfile -ExecutionPolicy Bypass -File rebuild.ps1
```

> Optional: Place `ffmpeg` on `PATH` to generate video preview thumbnails (`?thumb=1`).

### Optional Node.js Static Server
```powershell
# Serves $HOME\Downloads\MediaDownloader (or existing GoFileDownloads folder) on port 8080
node serve-media.mjs
```
Environment variables: `MEDIA_DIR` (root folder) and `PORT` (default `8080`).

### Android App (`LAN Media`)
Requires Android SDK (`compileSdk 37`, `minSdk 24`) and JDK 11+:
```powershell
cd android-player
.\gradlew.bat testDebugUnitTest assembleRelease --no-daemon --console=plain
```
The compiled APK is written to `android-player/app/build/outputs/apk/release/app-release.apk`.

---

## Local HTTP API

The Python server (`vidsbro-downloader/media_server.py`) exposes:

| Endpoint | Method | Purpose |
| --- | --- | --- |
| `/?json=1` | `GET` | Directory listing (`title`, `path`, `dirs`, `files` with `name`, `size`, `mtime`, `video`) |
| `/<video>?thumb=1` | `GET` | Cached FFmpeg JPEG frame thumbnail |
| `/info` | `GET` | Server metadata (`queue_enabled`, `pin_required`, `version`) |
| `/queue` | `POST` | Enqueue `{ links, subfolder }` (PIN via `X-Pin` header or JSON `pin`) |
| `/delete` | `POST` | Move `{ path }` inside the shared folder to Recycle Bin (PIN-protected) |

---

## Project Layout

```text
.
├── vidsbro-downloader/     # Windows GUI, multi-threaded downloaders, queue & HTTP server
│   ├── plugins/            # Custom yt-dlp extractor plugin
│   ├── common.py           # Shared URL validation, queue persistence & folder downloaders
│   ├── gofile.py           # GoFile API & rate-limited multi-worker downloader
│   ├── media_server.py     # Built-in HTTP Range, thumbnail, queue & delete server
│   └── vidsbro_gui.py      # Tkinter + tkinterdnd2 desktop application
├── android-player/         # Kotlin + Jetpack Compose + Media3 ExoPlayer Android app
├── serve-media.mjs         # Optional standalone Node.js LAN Range server
└── create-shortcut.ps1     # Windows desktop shortcut helper for serve-media.mjs
```

---

## Alpha Notes
- Release APKs are currently signed with the Android debug key for easy local sideloading; subsequent updates built by other toolchains may require uninstalling first.
- Camera2 live QR barcode scanning was verified for URI/PIN parsing in tests; test on your device hardware if camera permissions or orientation behave differently across OEMs.
