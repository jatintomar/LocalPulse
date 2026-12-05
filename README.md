# LocalPulse

Native Android file transfer, incremental folder sync, and phone-to-phone migration utility built with Kotlin and Jetpack Compose. Works completely offline over local Wi-Fi, mobile hotspot, Wi-Fi Direct, USB-C OTG/AOA 2.0, and rooted USB 3.2 NCM links, while staying wire-compatible with the LocalSend v2 protocol.

---

## Why I Built This

Most local transfer apps either break when a multi-gigabyte folder transfer drops halfway through, stall on Android's Scoped Storage / FUSE overhead, or refuse to move app data cleanly when switching phones. LocalPulse started as a native LocalSend v2 client with byte-level resume and grew into a full local transfer toolkit covering normal non-root sharing, external USB-C drive copies, duplicate cleanup, and rooted high-speed phone/app migration.

---

## Screenshots

<table>
  <tr>
    <td align="center"><b>Receive</b></td>
    <td align="center"><b>Send</b></td>
    <td align="center"><b>Transfers &amp; Checkpoints</b></td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/01-receive.jpg" alt="LocalPulse Receive Screen" width="240" /></td>
    <td><img src="docs/screenshots/02-send.jpg" alt="LocalPulse Send Screen" width="240" /></td>
    <td><img src="docs/screenshots/03-transfers.jpg" alt="LocalPulse Transfers Screen" width="240" /></td>
  </tr>
  <tr>
    <td align="center"><b>Settings (Speed &amp; Security)</b></td>
    <td align="center"><b>Settings (Storage &amp; Theme)</b></td>
    <td align="center"></td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/04-settings-speed.jpg" alt="LocalPulse Speed &amp; Security Settings" width="240" /></td>
    <td><img src="docs/screenshots/05-settings-storage.jpg" alt="LocalPulse Storage &amp; Appearance Settings" width="240" /></td>
    <td></td>
  </tr>
</table>

---

## Core Capabilities

### 1. LocalSend v2 Transfer Engine (Non-Root)
- **Interoperable protocol (Port 53317):** Discovers peers via UDP multicast (`224.0.0.167:53317`), subnet broadcast, and hotspot gateway probing. Also supports QR pairing (`localpulse://`), manual IP:Port entry, and optional self-signed HTTPS/TLS.
- **Byte-level and folder resume:** Incoming payloads write to `.part` staging files with `.meta.json` sidecars. Interrupted uploads resume from the exact byte offset using `?offset=` with HTTP `409 Conflict` reconciliation and head/tail quick-hash staleness checks.
- **Delta Sync modes:** Choose between sending everything, skipping identical files (`Skip Same`), or copying only newer/updated files (`Newer Only`).
- **Parallel transfer workers:** Runs configurable concurrent streams over HTTP/1.1 Keep-Alive with asynchronous SHA-256 verification and background finalization into `Downloads/`, `Downloads/LocalPulse/`, or a custom SAF folder.
- **Wi-Fi Direct & USB-C AOA 2.0:** Transfer without a router using Wi-Fi P2P group negotiation or direct USB-C Android Open Accessory 2.0 bulk endpoints bridged through a local socket on port `53321`.
- **Remote File Browser & Link Benchmark:** Browse and pull files from a paired device's shared folders, or run a live TCP throughput test before moving large archives.

### 2. Saved Sync Profiles, USB-C Drive Copy & Storage X-Ray (Non-Root)
- **One-Tap Folder Sync Profiles:** Save reusable folder backup presets (for example `DCIM/Camera -> Tablet`), preview pending file counts and byte deltas, and schedule automatic background sync via WorkManager when charging on Wi-Fi.
- **Direct USB-C SSD / Flash Drive / SD Card Copy:** Copies large folders directly between internal storage and mounted USB-C OTG drives or microSD cards with Delta Sync rules, resume checkpoints, SHA-256 verification, and a live speed graph.
- **Storage X-Ray & Exact Duplicate Cleaner:** Breaks down folder sizes and runs a 3-stage duplicate scan (file size -> head/tail hash -> full SHA-256) to identify byte-identical files across storage before backing up.

### 3. Root Turbo Engine (Optional, Requires Magisk / KernelSU / APatch)
- **Direct USB 3.2 NCM Link (No USB Tethering UI):** Configures a dedicated `configfs` USB NCM ethernet gadget (`192.168.77.1` / `192.168.77.2`), raises MTU, and enables BBR + `fq` pacing where supported by the kernel.
- **Dual-Path Multipath Streaming (Port 53319):** Streams `/data/media/0` directly beneath FUSE over raw TCP using 8 MB socket buffers, zero-fork file streaming, and dynamic work-stealing across simultaneous USB + Wi-Fi links with per-link live speed meters.
- **Selective App + Full Android Data + SSAID Backup:** Backs up base/split APKs, `/data/data`, `/data/user_de/0`, `Android/data`, `Android/obb`, `Android/media`, and each app's exact Android `SSAID` (`settings_ssaid.xml`) into `/LocalPulse/AppBackups/<package>/`.
- **Zero-Temp Direct App-to-2nd-Phone Streaming (Port 53320):** Pipes selected apps and their full data directories straight from RAM over TCP into the target phone's `AppBackups` folder without creating temporary `.tar` archives on the source device. Pre-compressed `obb` and `Android/media` streams skip gzip automatically, and the receiver can optionally auto-install and restore apps as soon as the stream commits.

---

## Network Ports

| Port | Protocol | Purpose |
|------|----------|---------|
| `53317` | UDP / TCP (HTTP/HTTPS) | LocalSend v2 discovery, file transfer, remote browse, benchmark |
| `53319` | TCP (`LPTRB01`) | Root Turbo zero-fork raw storage stream (single or dual-path) |
| `53320` | TCP (`LPAPP01`) | Zero-Temp direct app + data + SSAID streaming |
| `53321` | TCP (localhost) | Non-root USB-C AOA 2.0 bulk loopback bridge |

---

## Project Structure

```text
app/src/main/java/com/example/
├── data/          # Storage engines (PartialStorageManager, ExternalDriveTurboEngine, StorageAnalyzerEngine, SyncProfileStore, SettingsStore)
├── model/         # Wire protocol DTOs and transfer state models
├── network/       # LocalSendServer, ResumableUploadClient, LanDiscoveryManager, WifiDirectManager, UsbAoaBulkTransport, TlsCertManager
├── root/          # RootTurboManager, RootTurboStreamEngine, RootAppSsaidBackupManager, DirectAppStreamEngine
├── service/       # TransferForegroundService (wake/Wi-Fi locks) and FolderSyncWorker (WorkManager)
├── ui/            # Jetpack Compose Material 3 screens, dialogs, and theme
└── viewmodel/     # TransferViewModel coordinating transports and UI state
```

---

## Tech Stack

- **Kotlin** & **Jetpack Compose** (Material 3, edge-to-edge layout, dynamic and custom themes)
- **Coroutines & StateFlow** for parallel I/O workers and live telemetry
- **OkHttp** + custom **ServerSocket / SSLServerSocket** HTTP/1.1 Keep-Alive & raw TCP engines
- **Moshi** (KSP codegen) for JSON metadata and wire protocols
- **Jetpack DataStore** & **WorkManager** for settings and scheduled folder sync
- **CameraX** + **ZXing** for QR code generation and scanning

---

## Building from Source

### Requirements
- JDK 21
- Android SDK (compileSdk 36, minSdk 24)
- Gradle 9.x

### Local Build
```bash
./gradlew :app:assembleDebug
```
Or if using a system Gradle installation:
```bash
gradle :app:assembleDebug
```
The resulting APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

### Unit Tests
```bash
./gradlew :app:testDebugUnitTest
```

### GitHub Actions
The repository includes `.github/workflows/build-android-apk.yml`, which builds and uploads `LocalPulse-debug-apk` on pushes and pull requests to `main`/`master` or via manual workflow dispatch.

---

## Protocol Compatibility & Credits

LocalPulse implements the open **[LocalSend v2](https://github.com/localsend/localsend)** discovery and transfer specification so it can talk directly to LocalSend on Android, iOS, Windows, macOS, and Linux. Thanks to [Tien Do Nam (@Tienisto)](https://github.com/Tienisto) and the LocalSend contributors for documenting and maintaining the open protocol.

LocalPulse is an independent Android codebase and is not affiliated with the LocalSend project.
