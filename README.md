<p align="center">
  <img src="docs/logo.png" width="112" height="112" alt="GoShare App Icon" />
</p>

<h1 align="center">GoShare</h1>

<p align="center">
  <b>Multi-Protocol Android File Server, Unified Remote Client &amp; P2P Quick Share</b><br />
  Powered by an embedded <b>Go (<code>sharebridge</code>)</b> networking core &amp; <b>Jetpack Compose (Material 3)</b>
</p>

<p align="center">
  <a href="https://github.com/shivamKrishnan/GoShare/actions/workflows/build.yml">
    <img src="https://github.com/shivamKrishnan/GoShare/actions/workflows/build.yml/badge.svg" alt="Build &amp; Test" />
  </a>
  <img src="https://img.shields.io/badge/Platform-Android_7.0+_(API_24+)-brightgreen.svg" alt="Platform" />
  <img src="https://img.shields.io/badge/Stack-Kotlin_%7C_Go_1.26+-blue.svg" alt="Tech Stack" />
  <img src="https://img.shields.io/badge/UI-Jetpack_Compose_M3-black.svg" alt="UI" />
  <img src="https://img.shields.io/badge/Protocols-FTP_%7C_SFTP_%7C_SMB2%2F3_%7C_WebDAV-orange.svg" alt="Protocols" />
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-MIT-green.svg" alt="MIT License" />
  </a>
</p>

<p align="center">
  <a href="#-protocol-matrix">Protocols</a> •
  <a href="#-key-features">Features</a> •
  <a href="#-screenshots--interface-showcase">Screenshots</a> •
  <a href="#-architecture">Architecture</a> •
  <a href="#-building--developing">Build &amp; Test</a> •
  <a href="#-acknowledgements--open-source-credits">Credits</a>
</p>

---

## ⚡ Overview

**GoShare** turns any unrooted Android device into a multi-protocol LAN file server, remote file explorer, and peer-to-peer transfer hub. Heavy networking, protocol framing, media proxying, subtitle conversion, and SMB discovery execute natively in Go (`sharebridge`, bound to Android via `gomobile`), while the Android app provides a terminal-inspired Jetpack Compose UI backed by Foreground Services.

---

## 📊 Protocol Matrix

| Protocol | Default Port | Encryption / Auth | UI Read-Only Toggle | Discovery & Client Integration |
|:---|:---:|:---|:---:|:---|
| **FTP / FTPS** | `2121` | Explicit TLS 1.2+ (self-signed cert), credentials or anonymous | Yes | Works with FileZilla, Kodi, VLC, Dolphin, Windows/macOS, QR share |
| **SFTP / SSH** | `2222` | SSH 2.0 (`ChaCha20-Poly1305`, `AES-GCM`, `ML-KEM-768-x25519`), persistent host keys | Yes | OpenSSH, WinSCP, Cyberduck, Kodi, QR share |
| **SMB 2 / 3** | `4450` *(or `445` if privileged)* | NTLM / SMB2–3 session auth or guest login | — *(server engine supported)* | Windows Explorer (`\\IP\share`), macOS Finder, mDNS, WS-Discovery, LLMNR, NetBIOS |
| **WebDAV** | `8080` | HTTP or HTTPS (self-signed TLS), Basic Auth or open access | Yes | Any web browser (built-in Web Explorer + Media Player), OS WebDAV mounts, QR share |

---

## 🚀 Key Features

### 🖥️ 1. Multi-Protocol Standalone Servers (`[ SERVER ]`)

Host local storage over Wi-Fi or mobile hotspot to Windows, macOS, Linux, Smart TVs, browsers, and other phones:

- **FTP / FTPS Server (`RFC 959 / 2228 / 4217 / 3659`)**
  - Configurable I/O buffer size (`32 KB – 1024 KB`), idle/connection timeouts, and `PASV` port range (`port+1` to `port+20`).
  - Explicit FTPS (TLS 1.2+) with auto-generated self-signed X.509 certificates, UTF-8 `MLSD`/`MLST` listings (with legacy `LIST` toggle for older clients), and `MODE Z` deflate compression toggle.
  - Anonymous or credential login, Read-Only mode, live connected clients list, and one-tap client disconnect/kick.
- **SFTP / SSH Server (`RFC 4253 / 4254`)**
  - Persistent SSH host keys stored in app-private storage across restarts (**RSA-2048**, **ECDSA P-256**, and **Ed25519**, ordered RSA-first for Kodi/legacy compatibility) with `SSH-2.0-OpenSSH_8.9p1` banner compatibility.
  - Supports `ChaCha20-Poly1305`, `AES-256-GCM`, `AES-128-GCM`, `Ed25519`, and post-quantum hybrid key exchange (`mlkem768x25519-sha256`).
  - Credential or passwordless anonymous login and Read-Only protection.
- **SMB 2.0 / 3.0 Server**
  - Native access from Windows File Explorer (`\\IP\share`), macOS Finder (`smb://IP/share`), Linux Samba, Android TV, and VLC.
  - Configurable server name, share name, and workgroup; binds unprivileged port `4450` by default (with dual-bind attempt on `445` when running with root/capabilities).
  - **Built-in LAN Discovery Suite**: mDNS (`_smb._tcp` + `.local`), WS-Discovery (UDP `3702` + HTTP metadata port `5357`), LLMNR (UDP `5355`), and NetBIOS responder (UDP `137` when privileged), plus seamless network/IP refresh when switching Wi-Fi/repeaters.
- **WebDAV Server (HTTP / HTTPS) & Embedded Web Explorer**
  - RFC 4918 WebDAV endpoint over HTTP or auto-generated self-signed HTTPS with optional Read-Only mode and Basic Auth.
  - **Built-in Browser Explorer** (embedded via `//go:embed`, zero external CDN dependencies):
    - SPA breadcrumb navigation, type filter pills (`All`, `Folders`, `Videos`, `Audio`, `Images`, `Docs`), live search, and sorting.
    - Drag-and-drop file & folder hierarchy uploads with resumable chunked uploads (`.goshare.part`), `mkdir`, and delete.
    - On-the-fly **streaming folder ZIP downloads** (`?action=zip`) and sequential one-by-one folder downloads.
    - Collapsible, resizable **Transfer Manager sidebar** with progress, speed telemetry, Pause/Resume/Cancel controls, and File System Access API streaming writes (with native browser download fallback).
  - **Built-in Web Video Player & Subtitle Engine**:
    - Dedicated standalone player (`?action=player`) with HTTP Range seeking, used both in-page and when opening videos in a new tab.
    - Auto-matches external subtitles (`.srt`, `.vtt`, `.ass`/`.ssa`, `.ttml`, `.lrc`), supports local subtitle file loading, and extracts **embedded MKV/WebM & MP4 (`tx3g` / `wvtt`) subtitle tracks** via `go-astisub`.
    - Parses ASS/SSA positioning tags (`\an1`–`\an9`, `\pos`) and provides live styling controls: **Bottom Position (`2%–36%`)**, **Font Size (`14px–42px`)**, **Text Color**, **Background Style** (`Pill`, `Solid`, `Outline`), and **Font Family** (`Sans`, `Mono`).

### 📂 2. Unified Remote Client & Transfer Manager (`[ CLIENT ]`)

Connect to remote **FTP/FTPS, SFTP, SMB2/3, or WebDAV** servers from one unified client:

- **Quick Connect, Saved Profiles & QR Scanning**: Save connection profiles and auto-connect by scanning QR codes via the camera scanner or decoding QR images from your gallery.
- **Monospace Remote File Explorer**: Breadcrumbs, quick folder bookmarking (`Pin` / `Pinned`), refresh, live search filter, sorting (Name, Size, Date), dotfile visibility toggle, remote rename, `mkdir`, delete with confirmation, and folder properties inspection.
- **Multi-Selection Mode**: Long-press or toggle selection mode to Select All/None, batch download, or batch delete.
- **Media Proxy & Previews**:
  - **Loopback HTTP Range Media Proxy** streams remote video/audio over FTP, SFTP, SMB, and WebDAV without full pre-downloading.
  - Launch videos directly in external players (`VLC`, `mpv`, or system chooser) or play audio inline with the built-in **`AudioMiniPlayerBar`** (play/pause, seekbar, buffering indicator).
  - In-app **pinch-to-zoom/pan Image Viewer** and **Text/Code Previewer** (up to 256 KB).
- **Transfer Queue Manager**: Filter by `ALL`, `QUEUED`, `PAUSED`, `DONE`, or `FAILED` with live speed/byte metrics, recursive folder upload & download, Pause/Resume, Retry Failed, Cancel All, and duplicate file conflict policies (`Ask`, `Overwrite`, `Skip`, `Keep Both`).

### 📡 3. P2P Quick Share, Android Share Sheet & Hotspot Tools (`[ SHARE ]`)

- **Dual-Engine Peer Discovery**: Combines **mDNS/DNS-SD (`_goshare._tcp`)** via `NsdManager` and **UDP Broadcast Beaconing (Port `52424`)** so peers still discover each other when hotspots block multicast; tap `[ CONNECT & BROWSE ]` to jump straight into a peer's files.
- **QR Code Sharing**: Generate scannable connection QR codes on `[ SHARE ]` and every server dashboard (`FTP`, `SFTP`, `SMB`, `WebDAV`).
- **Android Share Sheet Receiver**: Share single/multiple files or text (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`) into GoShare to stage a quick server (`WebDAV`, `SMB`, or `FTP`) with QR code, or upload directly to an active/saved remote server.
- **Wi-Fi Hotspot Assistant**: Start/manage Android Local-Only Hotspot credentials and display **Wi-Fi Join QR** and **Server URL QR** codes side-by-side.

### ⚙️ 4. Global Settings, Quick Settings Tile & Live Terminal Logs (`[ CONFIG ]`)

- **Android Quick Settings Tile**: Start/stop your preferred default protocol (`SMB`, `FTP`, `WebDAV`, `SFTP`) right from Android Quick Settings (with one-tap tile pinning on Android 13+).
- **Background Power & Storage Controls**: WakeLock, Wi-Fi high-performance/low-latency lock, battery optimization exemption check, `MANAGE_EXTERNAL_STORAGE` / Storage Access Framework folder picking, and quick storage shortcuts (`--downloads`, `--documents`, `--movies`, `--pictures`, `--dcim`).
- **Concise vs Verbose Log Viewer**: Embedded on each server tab and `[ CLIENT ]`, offering **Concise Events** vs **Verbose Stream** toggles, auto-scroll pause/resume, collapse/expand, and one-tap copy/clear backed by a bounded log buffer.

---

## 📸 Screenshots & Interface Showcase

### 📱 Android App

| **Server Console (`[ SERVER ]`)** | **Remote Explorer (`[ CLIENT ]`)** | **Transfer Manager** |
|:---:|:---:|:---:|
| <img src="docs/screenshots/GoShare-Server-page.png" width="250" alt="GoShare Server Console" /><br><sub>*FTP/SFTP/SMB/WebDAV dashboard with URL/cURL copy, QR sharing & configuration*</sub> | <img src="docs/screenshots/GoShare-Client-page.png" width="250" alt="GoShare Client Explorer" /><br><sub>*Breadcrumbs, folder pinning, sorting, search & multi-select batch actions*</sub> | <img src="docs/screenshots/Client-transfer-manager.jpg" width="250" alt="GoShare Client Transfer Manager" /><br><sub>*Live progress, queue filters, pause/resume & duplicate conflict policies*</sub> |

<div align="center">

| **P2P Quick Share (`[ SHARE ]`)** | **Global Config (`[ CONFIG ]`)** |
|:---:|:---:|
| <img src="docs/screenshots/GoShare-Share-page.png" width="260" alt="GoShare P2P Quick Share" /><br><sub>*Real-time mDNS + UDP peer discovery with one-tap connect*</sub> | <img src="docs/screenshots/GoShare-Config-page.png" width="260" alt="GoShare Global Configuration" /><br><sub>*All-Files & Doze exemptions, WakeLock, Wi-Fi lock & Quick Tile selector*</sub> |

</div>

### 🌐 WebDAV Browser UI & Built-in Video Player

| **Web Explorer (Full View)** | **Web Explorer & Transfer Sidebar** |
|:---:|:---:|
| <img src="docs/screenshots/Screenshot%20(258).png" width="430" alt="GoShare WebDAV Explorer Full View" /><br><sub>*Clean SPA breadcrumb explorer with type filter pills, folder uploads & ZIP actions*</sub> | <img src="docs/screenshots/Web-UI-idle.png" width="430" alt="GoShare WebDAV Transfer Sidebar" /><br><sub>*Collapsible, resizable Transfer Manager sidebar alongside the file browser*</sub> |

| **Live Browser Transfers** | **Built-in Video Player & Subtitle Customizer** |
|:---:|:---:|
| <img src="docs/screenshots/Web-UI-transfer.png" width="430" alt="GoShare WebDAV Live Download" /><br><sub>*Streaming file download telemetry with live MB/s speed, Pause & Cancel controls*</sub> | <img src="docs/screenshots/Video-playback.png" width="430" alt="GoShare WebDAV Video Player and Subtitles" /><br><sub>*HTTP 206 range playback with embedded MKV track extraction & live subtitle styling*</sub> |

---

## 🏗️ Architecture

```text
GoShare/
├── sharebridge/                   # Go core module (goshare/sharebridge) compiled to AAR via gomobile
│   ├── ftp_server.go              # FTP / FTPS server controller
│   ├── sftp_server.go             # SFTP / SSH server & persistent host keys
│   ├── smb_wrapper.go             # Gomobile bindings for SMB server & discovery
│   ├── smbbridge/                 # SMB server runtime + mDNS, WS-Discovery, LLMNR, NetBIOS
│   ├── webdav_server.go           # WebDAV server & subtitle endpoints
│   ├── webdav_ui.go               # Embedded Web Explorer UI, chunked upload & ZIP handlers
│   ├── embedded_subs.go           # MKV/WebM & MP4 embedded subtitle extraction + go-astisub VTT conversion
│   ├── webui/                     # Static HTML/CSS/JS embedded into Go binary via //go:embed
│   ├── unified_client.go          # Multi-protocol Go client + client_{ftp,sftp,smb,webdav}.go
│   ├── media_proxy.go             # Loopback HTTP Range media streaming proxy
│   └── third_party/go-smb2/       # Vendored/extended SMB2/3 server library
├── android/                       # Jetpack Compose Android app (minSdk 24, targetSdk 34)
│   └── app/src/main/java/com/goshare/app/
│       ├── bridge/                # Kotlin wrappers over sharebridge.Sharebridge AAR APIs
│       ├── service/               # ForegroundServices (FTP/SFTP/SMB/WebDAV) & Quick Settings Tile
│       ├── discovery/             # P2P mDNS + UDP 52424 peer discovery manager
│       ├── ui/                    # Compose screens, preview dialogs, QR/hotspot/share components
│       ├── viewmodels/            # Server/Client/Share ViewModels & Media/Transfer controllers
│       └── utils/                 # QR generator/scanner, Hotspot, LogBuffer, ShareIntent helpers
├── scripts/build_aar.sh           # Multi-ABI gomobile bind script (all ABIs or custom target)
├── build_aar.sh                   # Fast arm64 gomobile bind script (invoked automatically by Gradle if needed)
├── tools/benchmark.py             # Cross-protocol upload/download throughput & SHA-256 integrity benchmark
└── .github/workflows/
    ├── build.yml                  # CI workflow: Go vet/test + AAR + Debug APK
    └── release.yml                # Release workflow: builds armeabi-v7a, arm64-v8a & universal APKs on v* tags
```

---

## 🔒 Android System Constraints Handled

1. **Unprivileged Ports (`> 1024`)**: Non-rooted Android apps cannot bind ports `<= 1024`; defaults are `2121` (FTP), `2222` (SFTP), `4450` (SMB, with privileged `445` fallback attempt), and `8080` (WebDAV).
2. **Background & Doze Survival**: Servers run in `ForegroundService` (`dataSync`) with optional `PARTIAL_WAKE_LOCK` and Wi-Fi high-performance/low-latency locks.
3. **Storage Access**: Supports `MANAGE_EXTERNAL_STORAGE` (Android 11+), legacy external storage (Android 7–10), and Storage Access Framework (`OpenDocumentTree`).
4. **Non-Blocking I/O**: All network calls, discovery sweeps, and transfers run off the main thread on `Dispatchers.IO` coroutines and Go goroutines.

---

## 🛠️ Building & Developing

### Prerequisites
- **Go**: `1.26+` (matching [`sharebridge/go.mod`](sharebridge/go.mod)) in `PATH`.
- **Gomobile & Gobind**:
  ```bash
  go install golang.org/x/mobile/cmd/gomobile@latest
  go install golang.org/x/mobile/cmd/gobind@latest
  gomobile init
  ```
- **Android SDK & NDK**: Android API 24+ / `compileSdk = 34` and NDK installed (`ANDROID_HOME` configured).
- **JDK**: Java `17–21` (e.g., Android Studio JBR or Temurin). If your system `java` is newer than JDK 21, set `org.gradle.java.home=/path/to/jdk-21` in `~/.gradle/gradle.properties`.

### 1. Run Go Core Vet & Tests
```bash
cd sharebridge
go vet ./...
go test -count=1 -timeout 60s ./...
```

### 2. Compile the Go Bridge (`sharebridge.aar`)
Compiled `.aar`/`.jar` files in `android/app/libs/` are gitignored to keep the repository source-only:
```bash
# Fast arm64 build for development:
./build_aar.sh

# Compile ARM ABIs (arm64-v8a + armeabi-v7a) for release APKs:
./scripts/build_aar.sh android/arm64,android/arm

# Or compile all Android ABIs (arm64-v8a, armeabi-v7a, x86_64, x86):
./scripts/build_aar.sh
```
> **Note**: Gradle's `preBuild` (`ensureSharebridgeAar`) automatically runs `./build_aar.sh` (`arm64-v8a`) if `android/app/libs/sharebridge.aar` is missing.

### 3. Build Debug APK & Run Android Unit Tests
```bash
cd android
./gradlew assembleDebug testDebugUnitTest
```
Generated APK: `android/app/build/outputs/apk/debug/app-arm64-v8a-debug.apk` (also archived under `Releases/GoShare_debug_builds/<timestamp>/`).

### 4. Build Production Release APKs (`v7a`, `v8a`, `universal`)
```bash
# 1. Build ARM multi-ABI Go bridge
./scripts/build_aar.sh android/arm64,android/arm

# 2. Build armeabi-v7a, arm64-v8a, and universal release APKs
cd android
./gradlew assembleRelease -Pgoshare.abis=armeabi-v7a,arm64-v8a -Pgoshare.universalApk=true
```
Generated APKs are archived to `Releases/GoShare/` (override destination via `-Pgoshare.archiveDir=/your/path` or `GOSHARE_ARCHIVE_DIR`):
- `GoShare-v1.0.0-armeabi-v7a-release.apk` (32-bit ARM)
- `GoShare-v1.0.0-arm64-v8a-release.apk` (64-bit ARM)
- `GoShare-v1.0.0-universal-release.apk` / `GoShare.apk` (Universal ARM)

> **GitHub Releases**: Pushing a tag like `v1.0.0` (or triggering the **Release APKs** workflow manually) automatically builds and attaches the `armeabi-v7a`, `arm64-v8a`, and `universal` release APKs plus `SHA256SUMS.txt`. Optionally configure repository secrets `SIGNING_KEY_BASE64`, `KEY_STORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` to sign releases with your production keystore.

### 5. Run Multi-Protocol Benchmark (Optional)
Test throughput (MB/s) and SHA-256 file integrity across FTP, SFTP, WebDAV, and SMB against a running GoShare device:
```bash
pip install requests paramiko smbprotocol
python3 tools/benchmark.py --host <DEVICE_IP> --user admin --pass 123456 --size 25 --protocol all
```

---

## 🤝 Acknowledgements & Open Source Credits

### 🌐 Go Networking, Protocol & Media Libraries
- **[ftpserverlib](https://github.com/fclairamb/ftpserverlib)** by Florent Clairambault — Extensible FTP/FTPS server engine powering GoShare's FTP server service.
- **[afero](https://github.com/spf13/afero)** by Steve Francia (`spf13`) — Filesystem abstraction layer used by the FTP server virtual filesystem.
- **[jlaffaye/ftp](https://github.com/jlaffaye/ftp)** by Julien Laffaye — RFC-compliant Go FTP client used in the unified client and media proxy.
- **[pkg/sftp](https://github.com/pkg/sftp)** by Dave Cheney & contributors — Pure Go SFTP server subsystem and client implementation.
- **[golang.org/x/crypto/ssh](https://pkg.go.dev/golang.org/x/crypto/ssh)** by the Go Authors — SSH 2.0 protocol engine, host keys, and modern ciphers powering the SFTP server and client.
- **[macos-fuse-t/go-smb2](https://github.com/macos-fuse-t/go-smb2)** (adapted from **[hirochachacha/go-smb2](https://github.com/hirochachacha/go-smb2)**) — Pure Go SMB2/SMB3 server engine vendored and extended in `sharebridge/third_party/go-smb2` (utilizing `fsnotify`, `geoffgarside/ber`, `go-ini/ini`, `grandcat/zeroconf`, `spf13/pflag`, and `natefinch/lumberjack` per [`Attributions.txt`](sharebridge/third_party/go-smb2/Attributions.txt)).
- **[cloudsoda/go-smb2](https://github.com/cloudsoda/go-smb2)** — Go SMB2/SMB3 client library powering remote Windows/Samba share browsing and transfers.
- **[golang.org/x/net/webdav](https://pkg.go.dev/golang.org/x/net/webdav)** by the Go Authors — RFC 4918 WebDAV handler backing the HTTP/HTTPS WebDAV server and Web Explorer UI.
- **[gowebdav](https://github.com/studio-b12/gowebdav)** by Studio B12 — Go WebDAV client package used in the unified client explorer.
- **[go-astisub](https://github.com/asticode/go-astisub)** (with `go-astikit` / `go-astits`) by Quentin Renard (`asticode`) — Subtitle parsing, ASS/SSA positioning tag handling, and WebVTT conversion for the WebDAV video player.
- **[logrus](https://github.com/sirupsen/logrus)** by Simon Eskildsen — Structured logger used across server and protocol internals.
- **[pkg/xattr](https://github.com/pkg/xattr)** — Extended filesystem attribute helpers for Go.
- **[Gomobile](https://pkg.go.dev/golang.org/x/mobile/cmd/gomobile)**, **[golang.org/x/sys](https://pkg.go.dev/golang.org/x/sys)**, **[golang.org/x/sync](https://pkg.go.dev/golang.org/x/sync)** & **[golang.org/x/text](https://pkg.go.dev/golang.org/x/text)** by the Go Authors — Cross-compilation toolchain generating `sharebridge.aar` JNI bindings and OS/text primitives.

### 📱 Android, Kotlin & QR Ecosystem
- **[Jetpack Compose & Material 3](https://developer.android.com/jetpack/compose)** (including `material-icons-extended`) by Google & AOSP — Declarative UI toolkit powering GoShare's Material 3 terminal-style interface.
- **[AndroidX Core, Lifecycle & Activity Compose](https://developer.android.com/jetpack/androidx)** — Foreground services, Quick Settings tiles, and Compose lifecycle integration.
- **[Kotlin Coroutines & StateFlow](https://github.com/Kotlin/kotlinx.coroutines)** by JetBrains — Structured concurrency for non-blocking I/O and reactive UI state.
- **[ZXing (`com.google.zxing:core`)](https://github.com/zxing/zxing)** — QR code generation and gallery image decoding for server and Wi-Fi hotspot pairing.
- **[ZXing Android Embedded](https://github.com/journeyapps/zxing-android-embedded)** by JourneyApps — Camera QR scanner activity used for one-tap client onboarding.

---

## 📄 License

This project is licensed under the [MIT License](LICENSE). Contributions, issues, and pull requests are welcome!
