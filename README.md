# GoShare: High-Performance Multi-Protocol File Sharing & Transfer App

<p align="center">
  <img src="android/app/src/main/ic_launcher-web.png" width="128" height="128" alt="GoShare App Icon" />
</p>

<p align="center">
  <b>Production-Grade Android File Server, Client & P2P Sharing Powered by Go (Golang) & Jetpack Compose</b>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Platform-Android_7.0+_(API_24+)-brightgreen.svg" alt="Platform" />
  <img src="https://img.shields.io/badge/Language-Kotlin_%7C_Go_(1.22+)-blue.svg" alt="Languages" />
  <img src="https://img.shields.io/badge/UI-Jetpack_Compose_Material_3-black.svg" alt="UI" />
  <img src="https://img.shields.io/badge/Protocols-FTP_%7C_SFTP_%7C_SMB2%2F3_%7C_WebDAV-orange.svg" alt="Protocols" />
  <img src="https://img.shields.io/badge/License-MIT-green.svg" alt="License" />
</p>

---

## ⚡ Overview

**GoShare** is a next-generation local network file-sharing and storage management suite for Android. By pairing the ultra-low overhead and multi-threaded throughput of a pure **Go (Golang)** networking core with a modern, cyberpunk CLI-inspired **Jetpack Compose (Material 3)** interface, GoShare turns any Android device into an enterprise-grade file server and multi-protocol explorer with zero root requirements.

---

## 🚀 Key Features

### 🖥️ 1. Multi-Protocol Standalone Servers (`[ 01:SERVER ]`)
Host files directly from your Android phone or tablet to any PC, Mac, Linux, NAS, Smart TV, or mobile device on your local Wi-Fi or portable hotspot:

- **FTP / FTPS Server (RFC 959, 2228, 4217, 3659)**:
  - High-performance streaming with configurable I/O buffer sizes (32 KB - 1024 KB).
  - Explicit TLS/FTPS encryption with auto-generated self-signed certificates.
  - Active & Passive transfer modes (`PASV` port range `port+1` to `port+20`).
  - RFC 3659 standard UTF-8 `MLSD` / `MLST` directory listings.
  - Anonymous access toggle or custom username/password security.
  - Read-Only mode protection.
- **SFTP / SSH Server (RFC 4253, 4254)**:
  - Cryptographically secure file transfers using OpenSSH 8.9+ specifications.
  - Persistent host keys generated in app-private storage across reboots (RSA 2048/4096, ECDSA P-256/P-384/P-521, and Ed25519).
  - Modern cipher suites: `ChaCha20-Poly1305`, `AES-256-GCM`, `AES-128-GCM`, and Post-Quantum hybrid Key Exchanges (`ML-KEM-768-x25519`).
  - Supports anonymous passwordless transfers as well as authenticated credentials.
- **SMB 2.0 / 3.0 Server (CIFS)**:
  - Native integration with Windows File Explorer (`\\IP\share`), macOS Finder (`smb://IP/share`), Linux Samba, Android TV, and VLC.
  - Custom share naming, custom workgroups, and unprivileged port **`4450`** default (with dual-bind to `445` if rooted or redirected).
  - Integrated mDNS (`_smb._tcp`) and WS-Discovery for zero-configuration Windows Network Neighborhood discovery (configurable toggle, disabled by default).
- **WebDAV Server (HTTP / HTTPS)**:
  - RFC 4918 standards compliance supporting WebDAV mounts, macOS Finder, Windows Network Locations, and Nextcloud/OwnCloud clients.
  - Beautiful built-in Web Explorer UI for any browser on the local network (no specialized client needed).
  - In-browser file uploads, directory creation, streaming audio/video, and search.

---

### 📂 2. Remote Client Explorer & Transfer Manager (`[ 02:CLIENT ]`)
A unified client allowing you to connect to remote servers (FTP, SFTP, SMB, or WebDAV) and browse, upload, download, and manage remote storage:

- **Quick Connect & Profiles**:
  - Save unlimited server profiles with custom labels, hostnames, ports, and credentials.
  - One-tap quick connect with smart protocol port defaulting (`2121`, `2222`, `4450`, `8080`).
- **Full-Screen Remote File Explorer**:
  - Monospace breadcrumb navigation bar and instant directory jumping.
  - Real-time client-side search filtering.
  - Multi-criteria file sorting (Name A-Z/Z-A, Size Small-Large/Large-Small, Date Newest-Oldest/Oldest-Newest).
  - Batch Multi-Selection mode to queue dozens of files for simultaneous download.
  - Recursive folder downloading (scans and queues entire directory trees).
  - In-app file uploads from Android document pickers.
  - Directory creation and remote file/folder deletion.
- **Dedicated Transfer Manager**:
  - Separate sub-panel tracking active, queued, finished, and failed transfers.
  - Live progress bars, transfer speeds, and transfer byte metrics.
  - Background downloading decoupled from the file explorer.
  - Controls: `[ RETRY FAILED ]`, `[ CLEAR DONE ]`, `[ CANCEL ALL ]`, and per-item removal `[ X ]`.
  - Filter transfer queues by status: `ALL`, `QUEUED`, `COMPLETED`, `FAILED`.
  - One-tap storage target selector to configure the download directory.

---

### 📡 3. P2P Quick Share & Network Device Discovery (`[ 03:SHARE ]`)
Instant device-to-device sharing across your local Wi-Fi or Portable Hotspot:

- **Dual-Engine Auto Discovery**:
  - **mDNS / DNS-SD (`NsdManager`)**: Advertises and scans for `_goshare._tcp` services with protocol and device metadata.
  - **UDP Broadcast Beaconing (Port 52424)**: Emits periodic JSON beacon packets to ensure immediate device discovery even on routers or mobile hotspots with multicast/mDNS filtering.
  - Real-time radar scanner displaying device model, host IP, active protocol badge, and target port.
- **One-Tap Connect & Browse**:
  - Tap `[ CONNECT & BROWSE ]` on any discovered peer device to automatically populate credentials, connect the client, and open the remote file directory in seconds.
- **Sender / Broadcast Mode**:
  - Pick any protocol (FTP, WebDAV, SMB, SFTP), select a shared folder, and tap `[ START BROADCAST & SHARE ]`.
  - Your device immediately spins up the background service and advertises itself to nearby GoShare users.

---

### ⚙️ 4. Global Configuration (`[ 04:CONFIG ]`)
- Manage advanced FTP, SFTP, SMB, and WebDAV configuration parameters.
- Android battery optimization whitelist check (ensures zero throttling during gigabyte file transfers).
- Storage access permission management.
- Live client and server activity logs with auto-scroll and quick-copy terminal views.

---

## 📸 Screenshots & Interface Showcase

| **01. Server Console (`[ 01:SERVER ]`)** | **02. Remote Client Explorer (`[ 02:CLIENT ]`)** |
|:---:|:---:|
| <img src="docs/screenshots/01_server_console.png" width="360" alt="Server Console" /><br><sub>*Multi-protocol dashboard with connection telemetry, port bindings & live terminal logs*</sub> | <img src="docs/screenshots/02_client_explorer.png" width="360" alt="Client Explorer" /><br><sub>*Monospace file browser with breadcrumbs, multi-select batch queueing & folder actions*</sub> |

| **03. P2P Quick Share Radar (`[ 03:SHARE ]`)** | **04. Open WebUI-Inspired WebDAV Browser UI** |
|:---:|:---:|
| <img src="docs/screenshots/03_share_radar.png" width="360" alt="P2P Share Radar" /><br><sub>*Real-time mDNS & UDP broadcast scanner with one-tap device connection*</sub> | <img src="docs/screenshots/04_webdav_browser_ui.png" width="360" alt="WebDAV Web Interface" /><br><sub>*Clean web portal with 3-dot folder context menus, zip downloads & streaming playback*</sub> |

| **05. Transfer Queue & Progress Manager** | **06. Global Configuration & Logs (`[ 04:CONFIG ]`)** |
|:---:|:---:|
| <img src="docs/screenshots/05_transfer_manager.png" width="360" alt="Transfer Manager" /><br><sub>*Active download speeds, queue filters, retry controls & target directory selector*</sub> | <img src="docs/screenshots/06_config_terminal.png" width="360" alt="Configuration" /><br><sub>*Battery optimization bypass, storage permissions & real-time log inspector*</sub> |

---

## 🔒 Android System Constraints Handled

1. **Unprivileged Ports (> 1024)**:
   - Non-rooted Android devices restrict standard ports (FTP 21, SSH 22, SMB 445).
   - GoShare defaults to unprivileged ports (`2121`, `2222`, `4450`, `8080`) while retaining dual-binding support for port `445`/`21` if running on rooted environments.
2. **Background Execution & Battery Management**:
   - Background servers run inside Android `ForegroundService` with persistent status notifications showing live connection counters and one-tap shutoff.
   - Holds `PARTIAL_WAKE_LOCK` and `WIFI_MODE_FULL_HIGH_PERF` to prevent Wi-Fi power-saving mode and deep sleep from terminating active file transfers.
3. **Storage Access**:
   - Implements `MANAGE_EXTERNAL_STORAGE` ("All Files Access") on Android 11+ (API 30+) to ensure read/write access to external storage roots.
   - Integrates Storage Access Framework (`OpenDocumentTree`) for folder picking.
4. **Non-Blocking I/O**:
   - All network handshakes, discovery sweeps, and Go native calls run asynchronously on Kotlin `Dispatchers.IO` coroutines to guarantee 60fps UI fluidity.

---

## 🛠️ Building & Developing

### Prerequisites
- **Go**: 1.22+ installed and added to `PATH`.
- **Gomobile**:
  ```bash
  go install golang.org/x/mobile/cmd/gomobile@latest
  go install golang.org/x/mobile/cmd/gobind@latest
  gomobile init
  ```
- **Android SDK & NDK**: Installed via Android Studio (API 24+ / Android 7.0+).
- **JDK**: Java 17+ (e.g. Android Studio JBR).

### 1. Compile the Go Bridge (`sharebridge.aar`)
```bash
# From project root:
./build_aar.sh
```
This script runs `gomobile bind` with target `android/arm64` (see `scripts/build_aar.sh` for multi-ABI targets) and outputs `sharebridge.aar` to `android/app/libs/`. If `sharebridge.aar` is missing when running Gradle, `preBuild` automatically invokes `./build_aar.sh`.

### 2. Build Debug APK
```bash
cd android
./gradlew assembleDebug
```
The resulting debug APK will be generated at:
`android/app/build/outputs/apk/debug/app-arm64-v8a-debug.apk`.

### 3. Build Production Release APK
```bash
cd android
./gradlew assembleRelease
```
The minified, optimized release APK will be generated at:
`android/app/build/outputs/apk/release/app-arm64-v8a-release.apk`
and archived to `Releases/GoShare/GoShare.apk` (customizable via `-Pgoshare.archiveDir` or `GOSHARE_ARCHIVE_DIR`).

---

## 🤝 Acknowledgements & Open Source Credits

GoShare is built on the shoulders of giants. We express our deepest gratitude to the creators and maintainers of the following open-source projects, libraries, and specifications that made GoShare possible:

### 🌐 Go Networking & Protocol Implementations
- **[ftpserverlib](https://github.com/fclairamb/ftpserverlib)** by Florent Clairambault — Full-featured, extensible FTP/FTPS server engine powering GoShare's FTP server service.
- **[afero](https://github.com/spf13/afero)** by Steve Francia (spf13) — Abstract filesystem interface for Go, providing seamless storage driver abstraction for FTP virtual file systems.
- **[jlaffaye/ftp](https://github.com/jlaffaye/ftp)** by Julien Laffaye — High-performance, RFC-compliant Go FTP client package utilized in GoShare's unified client engine.
- **[pkg/sftp](https://github.com/pkg/sftp)** by Dave Cheney & the SFTP contributors — Pure Go SFTP subsystem used for both the SFTP server handler and remote SFTP client connections.
- **[golang.org/x/crypto/ssh](https://pkg.go.dev/golang.org/x/crypto/ssh)** by the Go Authors — Low-level cryptographic primitives and SSH 2.0 protocol engine underlying GoShare's secure SFTP server.
- **[macos-fuse-t/go-smb2](https://github.com/macos-fuse-t/go-smb2)** — Pure Go SMB2 / SMB3 server implementation and virtual filesystem integration powering GoShare's embedded SMB server.
- **[cloudsoda/go-smb2](https://github.com/cloudsoda/go-smb2)** & **[hirochachacha/go-smb2](https://github.com/hirochachacha/go-smb2)** — High-performance SMB2/3 client library for Go, enabling remote Windows share exploration and transfers.
- **[golang.org/x/net/webdav](https://pkg.go.dev/golang.org/x/net/webdav)** by the Go Authors — RFC 4918 WebDAV filesystem server implementation driving the WebDAV server and embedded browser web interface.
- **[gowebdav](https://github.com/studio-b12/gowebdav)** by Studio B12 — Reliable WebDAV client package used in GoShare's multi-protocol client explorer.
- **[logrus](https://github.com/sirupsen/logrus)** by Simon Eskildsen — Structured logging framework for Go, powering server event logging and real-time Android terminal feeds.
- **[Gomobile](https://pkg.go.dev/golang.org/x/mobile/cmd/gomobile)** by the Go Authors — Language bindings generator producing `.aar` archives and JNI bridge glue between Go and Kotlin.

### 📱 Android & Kotlin Ecosystem
- **[Jetpack Compose](https://developer.android.com/jetpack/compose)** by Google & Android Open Source Project — Modern declarative UI toolkit for native Android, driving GoShare's Material 3 cyberpunk aesthetic.
- **[Kotlin Coroutines & StateFlow](https://github.com/Kotlin/kotlinx.coroutines)** by JetBrains — Reactive asynchronous programming framework ensuring non-blocking background I/O and silky 60fps UI rendering.
- **[Material Design Icons](https://github.com/google/material-design-icons)** by Google — Vector iconography used across the app and remote file explorers.

---

## 📄 License

This project is licensed under the [MIT License](LICENSE).
Feel free to contribute, open issues, or submit pull requests!
