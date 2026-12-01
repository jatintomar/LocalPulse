# LocalPulse

**Fast, offline, resumable LAN & mobile hotspot file transfer for Android — interoperable with the LocalSend v2 protocol.**

LocalPulse lets you share photos, videos, documents, text snippets, and entire folders (including your full `Download` directory) directly over local Wi-Fi or a phone's mobile hotspot — with no cloud servers, no internet required, no file-size limits, and zero lost progress if a connection drops mid-transfer.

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
    <td align="center"><b>Settings — Speed &amp; Security</b></td>
    <td align="center"><b>Settings — Storage &amp; Theme</b></td>
    <td align="center"></td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/04-settings-speed.jpg" alt="LocalPulse Speed & Security Settings" width="240" /></td>
    <td><img src="docs/screenshots/05-settings-storage.jpg" alt="LocalPulse Storage & Appearance Settings" width="240" /></td>
    <td></td>
  </tr>
</table>

---

## Highlights & Features

### High-Speed Transfer Engine
- **Parallel File Streams (1× / 2× / 3×)**: Send up to 3 files concurrently over HTTP/1.1 Keep-Alive connections with 1 MB TCP buffers and 512 KB streaming chunks for multi-folder speedups.
- **Fast-Start Zero-Wait Transfers**: Multi-GB files begin transferring immediately using fast head/tail fingerprinting (`quickHash`), paired with single-pass verify-while-copy SHA-256 integrity checks.
- **Background Finalization Queue**: Completed `.part` files are verified and committed to `Downloads` or a chosen folder asynchronously so the next file starts without pauses.

### True Byte-Level & Folder Resume
- **Exact Byte-Offset Checkpoints**: Incoming files are staged safely as `.part` files with `.meta.json` sidecars and support `?offset=` streaming with HTTP `409 Conflict` reconciliation.
- **Smart Folder Resume**: Already-completed files in a multi-file or folder transfer are skipped automatically while partially transferred files pick up from the exact byte where they stopped.
- **Stale Partial Protection**: Automatically detects modified source files and discards outdated partials before resuming.
- **Complete `Download` Folder Support**: Built-in folder browser with optional **All Files Access** so you can select and send the entire `Download` directory (or any internal storage folder) with full nested subfolder hierarchy intact.

### Seamless LAN & Mobile Hotspot Discovery
- **Zero-Config Discovery**: Combines UDP multicast (`224.0.0.167:53317`), subnet broadcast, and hotspot gateway probing so peers discover each other automatically over both Wi-Fi routers and Android mobile hotspots.
- **QR Code Quick Pair & Manual IP**: Share a scannable `localpulse://` QR pair link (with optional PIN) or connect directly by IP:Port on restricted networks.
- **Instant Reconnect Auto-Resume**: Uses Android's `ConnectivityManager.NetworkCallback` to resume dropped transfers the moment Wi-Fi or hotspot connectivity returns.

### Reliability, Security & Polish
- **Live Per-File & Whole-Folder Progress**: Pinned overall folder progress bar (speed, ETA, completed/resumed/skipped counters), individual progress bars for active files, and a **View All Files** inspector with status filters.
- **Foreground Service & Keep Screen On**: Ongoing progress notification with Pause/Cancel controls, `PARTIAL_WAKE_LOCK` + `WifiLock` for screen-off transfers, and automatic screen wake during active foreground transfers.
- **Optional HTTPS / TLS Mode**: Toggle self-signed TLS encryption (compatible with LocalSend v2 HTTPS peers) or keep HTTP for peak local hotspot throughput.
- **Flexible Save Destinations**: Save directly to `Downloads/`, `Downloads/LocalPulse/`, or a custom SAF subfolder, plus upfront free-space pre-checks via `StatFs`.
- **Android Share Sheet Integration**: Share photos, videos, files, or text directly into LocalPulse from any app.

---

## Tech Stack

- **Language & UI**: Kotlin, Jetpack Compose, Material Design 3 (Dynamic & custom Dark/Light themes)
- **Concurrency & Networking**: Kotlin Coroutines & Flow, OkHttp, custom HTTP/1.1 Keep-Alive & TLS server (`LocalSendServer`), UDP multicast + hotspot discovery
- **Data & Storage**: Jetpack DataStore Preferences, Moshi JSON serialization, MediaStore & Storage Access Framework (SAF), ZXing QR generation

---

## Building an APK

### Build Locally
```bash
gradle :app:assembleDebug
```
The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.

### Build Automatically with GitHub Actions
1. Push this repository to GitHub.
2. Open the **Actions** tab and run **Build LocalPulse Android APK** (also runs automatically on pushes to `main` / `master`).
3. Download the **`LocalPulse-debug-apk`** artifact and install the `.apk` on your Android device.

---

## Credits & Acknowledgments

LocalPulse is deeply inspired by **[LocalSend](https://localsend.org/)** and built to interoperate with the **LocalSend v2** local discovery and transfer protocol.

Huge credit and thanks to **[Tien Do Nam (@Tienisto)](https://github.com/Tienisto)** and all the **[LocalSend open-source contributors](https://github.com/localsend/localsend)** for designing the open LocalSend protocol and pioneering fast, private, cross-platform local file sharing for everyone.

> LocalPulse is an independent native Android implementation and is not officially affiliated with or endorsed by the LocalSend project.
