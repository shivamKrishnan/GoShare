# GoShare: High-Performance Multi-Protocol File Sharing & Transfer App

<p align="center">
  <img src="android/app/src/main/ic_launcher-web.png" width="128" height="128" alt="GoShare App Icon" />
</p>

<p align="center">
  <b>Android Multi-Protocol File Server, Unified Remote Client & P2P Quick Share Powered by Go & Jetpack Compose</b>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Platform-Android_7.0+_(API_24+)-brightgreen.svg" alt="Platform" />
  <img src="https://img.shields.io/badge/Language-Kotlin_%7C_Go_(1.26+)-blue.svg" alt="Languages" />
  <img src="https://img.shields.io/badge/UI-Jetpack_Compose_Material_3-black.svg" alt="UI" />
  <img src="https://img.shields.io/badge/Protocols-FTP_%7C_SFTP_%7C_SMB2%2F3_%7C_WebDAV-orange.svg" alt="Protocols" />
  <img src="https://img.shields.io/badge/License-MIT-green.svg" alt="License" />
</p>

---

## ⚡ Overview

**GoShare** is a local-network file sharing, streaming, and storage management app for Android. By pairing an embedded **Go (`sharebridge`)** networking core (compiled via `gomobile`) with a terminal-inspired **Jetpack Compose (Material 3)** UI, GoShare turns any Android device into an FTP/FTPS, SFTP, SMB2/3, and WebDAV server as well as a unified multi-protocol client — with zero root requirements.

---

## 🚀 Key Features

### 🖥️ 1. Multi-Protocol Standalone Servers (`[ 01:SERVER ]`)
Host files directly from your Android device to Windows, macOS, Linux, NAS, Smart TVs, browsers, or other phones on your Wi-Fi or hotspot:

- **FTP / FTPS Server (RFC 959, 2228, 4217, 3659)**:
  - Configurable I/O buffer size (32 KB – 1024 KB), idle/connection timeouts, and `PASV` port range (`port+1` to `port+20`).
  - Explicit TLS/FTPS encryption with auto-generated self-signed X.509 certificates.
  - RFC 3659 UTF-8 `MLSD` / `MLST` directory listings (plus legacy `LIST` toggle) and `MODE Z` deflate compression toggle.
  - Anonymous access or username/password authentication, Read-Only mode, live connected client list, and one-tap client disconnect/kick.
- **SFTP / SSH Server (RFC 4253, 4254)**:
  - Persistent host keys stored in app-private storage across restarts.
  - Modern SSH cipher and key exchange support including `ChaCha20-Poly1305`, `AES-256-GCM`, `AES-128-GCM`, `Ed25519`, and hybrid Post-Quantum key exchange (`ML-KEM-768-x25519`).
  - Credential or anonymous passwordless login, plus Read-Only mode protection.
- **SMB 2.0 / 3.0 Server**:
  - Works natively with Windows File Explorer (`\\IP\share`), macOS Finder (`smb://IP/share`), Linux Samba, Android TV, and VLC.
  - Custom server name, share name, and workgroup configuration; defaults to unprivileged port **`4450`** (with dual-bind attempt on standard port `445` when running with root/capabilities).
  - **Built-in Windows/LAN Discovery Suite**: mDNS (`_smb._tcp` + `.local`), WS-Discovery (UDP `3702` + HTTP metadata port `5357`), LLMNR (UDP `5355`), and NetBIOS responder (UDP `137` when privileged), with seamless IP/network refresh across Wi-Fi/repeater switches.
- **WebDAV Server (HTTP / HTTPS) & Embedded Browser Web Explorer**:
  - RFC 4918 WebDAV server supporting OS mounts and WebDAV clients over HTTP or auto-generated self-signed HTTPS, with optional Read-Only mode and Basic Auth.
  - **Built-in Web Explorer UI** (embedded via `//go:embed` with zero external runtime assets):
    - SPA breadcrumb navigation, type filter pills (`All`, `Folders`, `Videos`, `Audio`, `Images`, `Docs`), live search filtering, and column sorting.
    - Drag-and-drop file & folder hierarchy uploads with resumable chunked transfers (`.goshare.part`), directory creation, rename, and delete.
    - Folder actions for on-the-fly **streaming ZIP archive downloads** (`?action=zip`) and sequential one-by-one folder downloads.
    - Collapsible/resizable **Transfer Manager sidebar** with real-time progress, speed, Pause/Resume/Cancel controls, and File System Access API streaming writes (with safe native download fallback).
  - **Built-in Web Media Player & Subtitle Engine**:
    - Dedicated standalone player view (`?action=player`) with HTTP Range seeking (used both in-page and when opening videos in a new tab).
    - External subtitle matching (`SRT`, `VTT`, `ASS`/`SSA`, `TTML`, `LRC`) and on-the-fly **embedded Matroska/MKV/WebM & MP4 (`tx3g` / `wvtt`) subtitle extraction** converted cleanly via `go-astisub`.
    - Supports ASS/SSA positioning tags (`\an1`–`\an9`, `\pos`) plus interactive subtitle styling controls (font size, text color, background opacity, and vertical/bottom offset).

---

### 📂 2. Unified Remote Client Explorer & Transfer Manager (`[ 02:CLIENT ]`)
Connect to remote **FTP/FTPS, SFTP, SMB2/3, or WebDAV** servers from one interface:

- **Quick Connect, Profiles & QR Scanning**:
  - Save unlimited server connection profiles with custom names, protocols, hosts, ports, share/paths, and credentials.
  - One-tap **QR Code Scanner** (camera scanner or decode from saved gallery image) to auto-fill and connect to shared servers.
- **Monospace Remote File Explorer**:
  - Breadcrumb navigation, pull/tap refresh, live search filtering, multi-criteria sorting (Name, Size, Date), and hidden dotfile toggle.
  - **Multi-Selection Mode**: Long-press or toggle selection mode to Select All/None, batch download, or batch delete with confirmation prompts.
  - Remote file/folder operations: upload from Android document picker, recursive folder download, rename, create folder (`mkdir`), folder size/item stats, and delete.
- **Built-in Media Proxy & File Previews**:
  - **Zero-Download Video Streaming**: Embedded loopback HTTP Range Media Proxy streams remote videos over FTP, SFTP, SMB, or WebDAV directly into external players (`VLC`, `mpv`, or default video player).
  - **In-App Image & Text Previews**: Pinch-to-zoom/pan remote image viewer and monospace text/code previewer (up to 256 KB).
- **Transfer Queue Manager**:
  - Tracks `ALL`, `QUEUED`, `COMPLETED`, and `FAILED` transfers with live progress bars, speed/byte telemetry, Pause/Resume, Retry Failed, Cancel All, and per-item dismissal.
  - Configurable duplicate file conflict policy (`Overwrite`, `Skip`, `Auto-Rename`).

---

### 📡 3. P2P Quick Share, Android Share Sheet & Hotspot Tools (`[ 03:SHARE ]`)
- **Dual-Engine Peer Discovery**:
  - **mDNS / DNS-SD (`NsdManager`)**: Advertises and discovers `_goshare._tcp` services on the LAN.
  - **UDP Broadcast Beaconing (Port `52424`)**: JSON broadcast beacons ensure discovery even when routers or mobile hotspots restrict multicast/mDNS.
  - One-tap `[ CONNECT & BROWSE ]` automatically populates host/protocol/credentials and opens the peer's directory.
- **QR Sharing & Android Share Sheet Integration**:
  - Generate scannable connection QR codes for any active server (`FTP`, `SFTP`, `SMB`, `WebDAV`).
  - **Receive from Android Share Sheet** (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`): Share single or multiple files or text snippets from any app straight into GoShare to stage and broadcast immediately.
- **Wi-Fi Hotspot Assistant**:
  - Spin up or manage Local-Only Hotspot credentials and display both **Wi-Fi Join QR** and **Server URL QR** codes for offline peer onboarding.

---

### ⚙️ 4. Global Configuration, Quick Settings Tile & Live Terminal Logs (`[ 04:CONFIG ]`)
- **Android Quick Settings Tile**: Start or stop your preferred server protocol (`SMB`, `FTP`, `WebDAV`, or `SFTP`) directly from Android Quick Settings (with one-tap pinning on Android 13+).
- **Background Reliability & Storage**:
  - Foreground Services (`dataSync`) with live status notifications, `PARTIAL_WAKE_LOCK`, and `WIFI_MODE_FULL_LOW_LATENCY` / `WIFI_MODE_FULL_HIGH_PERF` controls.
  - Battery optimization exemption helper, Android 11+ `MANAGE_EXTERNAL_STORAGE` / Storage Access Framework (`OpenDocumentTree`) integration, and quick download folder shortcuts (`--downloads`, `--documents`, `--movies`, `--pictures`, `--dcim`).
- **Concise vs Verbose Terminal Log Viewer**:
  - Switch live logs between clean **Concise Events** (connections, transfers, errors) and **Verbose Stream** (wire handshakes, protocol commands, discovery packets), backed by a fast bounded log buffer with one-tap copy and clear.

---

## 📸 Screenshots & Interface Showcase

| **01. Server Console (`[ 01:SERVER ]`)** | **02. Remote Client Explorer (`[ 02:CLIENT ]`)** |
|:---:|:---:|
| <img src="docs/screenshots/01_server_console.png" width="360" alt="Server Console" /><br><sub>*Multi-protocol dashboard with connection telemetry, port bindings & live terminal logs*</sub> | <img src="docs/screenshots/02_client_explorer.png" width="360" alt="Client Explorer" /><br><sub>*Monospace file browser with breadcrumbs, multi-select batch queueing & folder actions*</sub> |

| **03. P2P Quick Share Radar (`[ 03:SHARE ]`)** | **04. WebDAV Browser UI & Player** |
|:---:|:---:|
| <img src="docs/screenshots/03_share_radar.png" width="360" alt="P2P Share Radar" /><br><sub>*Real-time mDNS & UDP broadcast scanner with one-tap device connection*</sub> | <img src="docs/screenshots/04_webdav_browser_ui.png" width="360" alt="WebDAV Web Interface" /><br><sub>*Web portal with transfer sidebar, zip downloads & subtitle-enabled media playback*</sub> |

| **05. Transfer Queue & Progress Manager** | **06. Global Configuration & Logs (`[ 04:CONFIG ]`)** |
|:---:|:---:|
| <img src="docs/screenshots/05_transfer_manager.png" width="360" alt="Transfer Manager" /><br><sub>*Active download speeds, queue filters, retry controls & target directory selector*</sub> | <img src="docs/screenshots/06_config_terminal.png" width="360" alt="Configuration" /><br><sub>*Battery optimization bypass, storage permissions & real-time log inspector*</sub> |

---

## 🔒 Android System Constraints Handled

1. **Unprivileged Ports (> 1024)**:
   - Non-rooted Android devices restrict binding privileged ports (`21`, `22`, `445`).
   - GoShare defaults to `2121` (FTP), `2222` (SFTP), `4450` (SMB), and `8080` (WebDAV), with optional dual-binding to `445` when privileged.
2. **Background Execution & Doze**:
   - Servers execute inside Android `ForegroundService` instances with user-configurable WakeLock and Wi-Fi power locks.
3. **Storage Access**:
   - Supports `MANAGE_EXTERNAL_STORAGE` on Android 11+ (API 30+), legacy external storage on Android 7–10, and `OpenDocumentTree` folder picking.
4. **Non-Blocking I/O**:
   - Network discovery, protocol calls, and file transfers run off the main thread via Kotlin `Dispatchers.IO` coroutines and Go goroutines.

---

## 🛠️ Building & Developing

### Prerequisites
- **Go**: `1.26+` (matching [`sharebridge/go.mod`](sharebridge/go.mod)) added to `PATH`.
- **Gomobile & Gobind**:
  ```bash
  go install golang.org/x/mobile/cmd/gomobile@latest
  go install golang.org/x/mobile/cmd/gobind@latest
  gomobile init
  ```
- **Android SDK & NDK**: API 24+ / `compileSdk = 34` and Android NDK installed (`ANDROID_HOME` set, e.g., `$HOME/Android/Sdk`).
- **JDK**: Java 17–21 (e.g., Android Studio JBR or Temurin). If your system `java` is newer than JDK 21, configure `org.gradle.java.home=/path/to/jdk-21` in `~/.gradle/gradle.properties`.

### 1. Run Go Core Tests
```bash
cd sharebridge
go vet ./...
go test -count=1 -timeout 60s ./...
```

### 2. Compile the Go Bridge (`sharebridge.aar`)
Compiled `.aar`/`.jar` files in `android/app/libs/` are gitignored to keep the repository source-only. Build the Android bridge with:
```bash
# Fast arm64 build for development:
./build_aar.sh

# Or build all Android ABIs (arm64-v8a, armeabi-v7a, x86_64, x86):
./scripts/build_aar.sh
```
> **Note**: When building with Gradle, `preBuild` (`ensureSharebridgeAar`) automatically invokes `./build_aar.sh` if `android/app/libs/sharebridge.aar` is missing.

### 3. Build Debug APK & Run Android Unit Tests
```bash
cd android
./gradlew assembleDebug testDebugUnitTest
```
Output APK: `android/app/build/outputs/apk/debug/app-arm64-v8a-debug.apk` (also archived under `Releases/GoShare_debug_builds/`).

### 4. Build Production Release APK
```bash
cd android
./gradlew assembleRelease
```
Output APK: `android/app/build/outputs/apk/release/app-arm64-v8a-release.apk`, archived to `Releases/GoShare/GoShare.apk` (customizable via `-Pgoshare.archiveDir=/your/path` or `GOSHARE_ARCHIVE_DIR`).

### 5. Continuous Integration
GitHub Actions ([`.github/workflows/build.yml`](.github/workflows/build.yml)) automatically verifies `go vet` / `go test`, compiles `sharebridge.aar`, builds the debug APK, and uploads the APK artifact on pushes and pull requests to `main`.

---

## 🤝 Acknowledgements & Open Source Credits

GoShare is built on the work of the open-source community. Deepest thanks to the maintainers of these libraries and tools:

### 🌐 Go Networking, Protocol & Media Libraries
- **[ftpserverlib](https://github.com/fclairamb/ftpserverlib)** by Florent Clairambault — Extensible FTP/FTPS server engine powering GoShare's FTP server service.
- **[afero](https://github.com/spf13/afero)** by Steve Francia (`spf13`) — Filesystem abstraction layer for Go used by the FTP server virtual filesystem.
- **[jlaffaye/ftp](https://github.com/jlaffaye/ftp)** by Julien Laffaye — RFC-compliant Go FTP client used in the unified client and media proxy.
- **[pkg/sftp](https://github.com/pkg/sftp)** by Dave Cheney & contributors — Pure Go SFTP subsystem for both SFTP server hosting and remote SFTP client access.
- **[golang.org/x/crypto/ssh](https://pkg.go.dev/golang.org/x/crypto/ssh)** by the Go Authors — SSH 2.0 transport, host-key handling, and modern ciphers powering the SFTP server and client.
- **[macos-fuse-t/go-smb2](https://github.com/macos-fuse-t/go-smb2)** (adapted from **[hirochachacha/go-smb2](https://github.com/hirochachacha/go-smb2)**) — Pure Go SMB2/SMB3 server implementation vendored and extended in `sharebridge/third_party/go-smb2`.
- **[cloudsoda/go-smb2](https://github.com/cloudsoda/go-smb2)** — Go SMB2/SMB3 client library powering remote Windows/Samba share browsing and transfers.
- **[golang.org/x/net/webdav](https://pkg.go.dev/golang.org/x/net/webdav)** by the Go Authors — RFC 4918 WebDAV handler backing the HTTP/HTTPS WebDAV server and Web Explorer UI.
- **[gowebdav](https://github.com/studio-b12/gowebdav)** by Studio B12 — Go WebDAV client library used in the unified client explorer.
- **[go-astisub](https://github.com/asticode/go-astisub)** (with `go-astikit` / `go-astits`) by Quentin Renard (`asticode`) — Subtitle parsing, ASS/SSA tag handling, and VTT conversion powering GoShare's WebDAV video player subtitles.
- **[logrus](https://github.com/sirupsen/logrus)** by Simon Eskildsen — Structured logger used across server and protocol internals.
- **[pkg/xattr](https://github.com/pkg/xattr)** — Extended filesystem attribute bindings for Go.
- **[Gomobile](https://pkg.go.dev/golang.org/x/mobile/cmd/gomobile)** & **[golang.org/x/sys](https://pkg.go.dev/golang.org/x/sys)** by the Go Authors — Cross-compilation toolchain generating `sharebridge.aar` JNI bindings and OS syscall primitives.

### 📱 Android, Kotlin & QR Ecosystem
- **[Jetpack Compose & Material 3](https://developer.android.com/jetpack/compose)** (including `material-icons-extended`) by Google & AOSP — Declarative UI framework driving GoShare's terminal-inspired interface.
- **[AndroidX Core, Lifecycle & Activity Compose](https://developer.android.com/jetpack/androidx)** — Modern Android Jetpack components for foreground services, Quick Settings tiles, and Compose integration.
- **[Kotlin Coroutines & StateFlow](https://github.com/Kotlin/kotlinx.coroutines)** by JetBrains — Structured concurrency for non-blocking I/O and reactive UI state.
- **[ZXing (`com.google.zxing:core`)](https://github.com/zxing/zxing)** — QR code generation and gallery image decoding for instant server and Wi-Fi hotspot pairing.
- **[ZXing Android Embedded](https://github.com/journeyapps/zxing-android-embedded)** by JourneyApps — Embedded camera QR code scanner activity used for one-tap client onboarding.

---

## 📄 License

This project is licensed under the [MIT License](LICENSE).
Contributions, issues, and pull requests are welcome!
