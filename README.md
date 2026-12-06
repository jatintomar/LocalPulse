# LocalPulse

Native Android file transfer, incremental folder sync, external USB-C SSD backup, and phone-to-phone migration utility built with Kotlin and Jetpack Compose. Works completely offline over local Wi-Fi, mobile hotspot, Wi-Fi Direct, USB-C OTG/AOA 2.0, and rooted USB 3.2 NCM links—while staying wire-compatible with the **LocalSend v2** protocol.

---

## Why I Built This

Most local transfer apps break when a multi-gigabyte folder transfer drops halfway through, stall on Android's Scoped Storage / FUSE overhead, or refuse to move app data cleanly when switching phones. LocalPulse started as a native LocalSend v2 client with byte-level resume and grew into a complete local transfer & migration toolkit covering non-root LAN/USB sharing, block-level delta transfers, `.pulseignore` filtering, external USB-C drive backups, duplicate cleanup, and rooted zero-temp phone/app migration.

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
- **Interoperable protocol (Port 53317):** Discovers peers via UDP multicast (`224.0.0.167:53317`), subnet broadcast, and hotspot gateway probing. Supports interactive transport/security Path Pills, QR pairing (`localpulse://`), manual IP:Port entry, Trusted Peer auto-accept, PIN protection, and optional self-signed HTTPS/TLS.
- **Byte-level & folder resume:** Incoming payloads write to `.part` staging files with `.meta.json` sidecars. Interrupted uploads resume from the exact byte offset using `?offset=` with HTTP `409 Conflict` reconciliation and head/tail quick-hash staleness checks.
- **Sub-Chunk Delta / Block Deduplication:** For large updated files, queries `/api/localsend/v2/delta-manifest` to compare 512 KB–1 MB block hashes so only modified blocks cross the wire via `/api/localsend/v2/upload-delta`.
- **Dynamic Link Weighting & Parallel Workers:** Runs configurable concurrent HTTP/1.1 Keep-Alive streams (plus small-file turbo batching) with adaptive dual-path USB + Wi-Fi congestion control, asynchronous SHA-256 verification, and background finalization into `Downloads/`, `Downloads/LocalPulse/`, or a custom SAF folder.
- **`.pulseignore` Exclude Pattern Rules:** Automatically filters cache, thumbnail, temporary, system junk, and dev build files (`.thumbnails`, `Cache`, `*.tmp`, `*.part`, `*.log`, `node_modules`, `.git`, etc.) during folder/bulk sends using 4 one-tap presets or custom wildcard rules.
- **Transfer Receipts, Retry Failed & Diagnostic Logs:** Export completed transfer sessions or Transfer History as `.txt` summaries or structured `.json` manifests (preview, copy, save to `Downloads/LocalPulse/Receipts`, or share), retry failed items with one tap, and inspect/export diagnostic transfer logs.
- **Thermal Guard & Battery Protection:** Monitors live battery temperature and automatically pauses/throttles transfers above a configurable threshold (e.g., 42 °C), resuming cleanly once cooled.
- **Wi-Fi Direct & USB-C AOA 2.0:** Transfer without a router using Wi-Fi P2P group negotiation or direct USB-C Android Open Accessory 2.0 bulk endpoints bridged through a local socket on port `53321`.
- **Remote File Browser & Enhanced Link Benchmark:** Browse, stream, and pull files from a paired device's shared folders, or run a peer latency (RTT/jitter) + bidirectional throughput test that recommends optimal stream & HTTPS settings.

### 2. Saved Sync Profiles, USB-C Drive Copy & Storage X-Ray (Non-Root)
- **One-Tap Folder Sync Profiles:** Save reusable folder backup presets (e.g., `DCIM/Camera -> Tablet`), preview pending file counts and byte deltas (`Skip Same`, `Newer Only`, or `Keep Both`), and schedule automatic background sync via WorkManager when charging on Wi-Fi.
- **Direct USB-C SSD / Flash Drive / SD Card Copy:** Copies large folders directly between internal storage and mounted USB-C OTG drives or microSD cards with Delta Sync rules, resume checkpoints, SHA-256 verification, and live speed telemetry.
- **Storage X-Ray & Exact Duplicate Cleaner:** Visualizes folder sizes and runs a 3-stage duplicate scan (file size → head/tail hash → full SHA-256) to reclaim space from byte-identical files before backing up.

### 3. Root Turbo Engine (Optional, Requires Magisk / KernelSU / APatch)
- **Direct USB 3.2 NCM Link (No USB Tethering UI):** Configures a dedicated `configfs` USB NCM ethernet gadget (`192.168.77.1` / `192.168.77.2`), raises MTU, and enables BBR + `fq` pacing where supported by the kernel.
- **Dual-Path Multipath Streaming (Port 53319):** Streams `/data/media/0` directly beneath FUSE over raw TCP with large socket buffers, zero-fork streaming, and dynamic work-stealing weighted by live per-link throughput & latency across simultaneous USB + Wi-Fi paths.
- **Root-Assisted Fast-Path in Normal Mode:** Optional toggle allowing standard LAN folder sends to bypass Android SAF/FUSE bottlenecks on deep folder trees while keeping SAF/FD as the non-root fallback.
- **Selective App + Full Data + Permissions + SSAID Backup:** Backs up base & split APKs (`pm install-create/write/commit`), `/data/data`, `/data/user_de/0`, `Android/data`, `Android/obb`, `Android/media`, runtime permissions (`pm grant`), AppOps states (`appops set`), and each app's exact `SSAID` (`settings_ssaid.xml`) into `/LocalPulse/AppBackups/<package>/`.
- **Zero-Temp Direct App-to-2nd-Phone Streaming (Port 53320):** Pipes selected apps and their full data straight from RAM over TCP to the target phone without writing temporary `.tar` archives on the source device, with optional auto-install and restore on arrival.
- **Whole-Device External USB-C SSD Backup & Selective Restore:** Saves named snapshots (`/LocalPulse_Backups/<snapshot>`) with Delta Sync updates for internal storage, WhatsApp/media, and full App+SSAID bundles directly to an external USB-C SSD, plus one-tap selective restore and post-clone integrity verification.

### 4. UI & Personalization
- **6 Selectable Color Palettes + Light/Dark/System Modes:** Choose between **Obsidian & Electric Cyan**, **Midnight Slate & Cobalt**, **Deep Graphite & Mint**, **Nordic Glacier & Emerald**, **Carbon & Copper Pulse**, and **Warm Paper & Slate Teal** in Settings.
- **Adaptive Material 3 Interface:** Edge-to-edge Compose layout with tabular monospace telemetry, compact Staged Payload Bar on Send, interactive Path Pills, collapsible Settings accordions with summary chips, and Navigation Rail support on tablets/foldables.

---

## Network Ports

| Port | Protocol | Purpose |
|------|----------|---------|
| `53317` | UDP / TCP (HTTP/HTTPS) | LocalSend v2 discovery, file transfer, sub-chunk delta, remote browse, benchmark |
| `53319` | TCP (`LPTRB01`) | Root Turbo zero-fork raw storage stream (single or dual-path multipath) |
| `53320` | TCP (`LPAPP01`) | Zero-Temp direct app + data + permissions + SSAID streaming |
| `53321` | TCP (localhost) | Non-root USB-C AOA 2.0 bulk loopback bridge |

---

## Project Structure

```text
app/src/main/java/com/example/
├── data/          # Storage, resume, sync, .pulseignore, receipts, diagnostics, thermal & USB drive engines
├── model/         # Wire protocol DTOs, settings, palettes, and transfer state models
├── network/       # LocalSendServer, ResumableUploadClient, LanDiscoveryManager, LinkBenchmarkEngine, WifiDirectManager, UsbAoaBulkTransport, TlsCertManager
├── root/          # RootTurboManager, RootTurboStreamEngine, RootAppSsaidBackupManager, DirectAppStreamEngine, ExternalUsbBackupManager
├── service/       # TransferForegroundService (wake/Wi-Fi locks) and FolderSyncWorker (WorkManager)
├── ui/            # Jetpack Compose Material 3 screens, dialogs, reusable components, and 6-palette theme
└── viewmodel/     # TransferViewModel coordinating transports, filters, and UI state
```

---

## Tech Stack

- **Kotlin** & **Jetpack Compose** (Material 3, edge-to-edge layout, adaptive phone/tablet navigation, 6 custom color palettes)
- **Coroutines & StateFlow** for parallel I/O workers, adaptive link weighting, and live telemetry
- **OkHttp** + custom **ServerSocket / SSLServerSocket** HTTP/1.1 Keep-Alive & raw TCP engines
- **Moshi** (KSP codegen) for JSON metadata and wire protocols
- **Jetpack DataStore** & **WorkManager** for settings and scheduled folder sync
- **CameraX** + **ZXing** for QR code generation and scanning

---

## Building from Source

### Requirements
- JDK 21
- Android SDK (`compileSdk 36`, `targetSdk 36`, `minSdk 24`)
- Gradle 9.x

### Local Build (Desktop or On-Device Termux)
```bash
./gradlew :app:assembleDebug
```
Or if using a system Gradle installation (such as in Termux):
```bash
gradle :app:assembleDebug
```
The resulting APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Version codes auto-increment monotonically per build so debug APKs upgrade cleanly in-place without uninstalling.

### Unit Tests
```bash
./gradlew :app:testDebugUnitTest
```

### GitHub Actions (Manual Only)
Automatic CI builds on `push` and `pull_request` are **disabled** in `.github/workflows/build-android-apk.yml` in favor of local builds. You can still trigger a cloud debug build manually at any time via **Actions → Build LocalPulse Android APK → Run workflow** (`workflow_dispatch`).

---

## Protocol Compatibility & Credits

LocalPulse implements the open **[LocalSend v2](https://github.com/localsend/localsend)** discovery and transfer specification so it can talk directly to LocalSend on Android, iOS, Windows, macOS, and Linux. Thanks to [Tien Do Nam (@Tienisto)](https://github.com/Tienisto) and the LocalSend contributors for documenting and maintaining the open protocol.

LocalPulse is an independent Android codebase and is not affiliated with the LocalSend project.
