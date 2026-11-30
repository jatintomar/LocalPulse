# LocalPulse

A native Android (Kotlin + Jetpack Compose) LAN file transfer app built on the **LocalSend v2** protocol with end-to-end **resumable transfers**.

## Key Features
- **LocalSend v2 LAN Compatibility**: UDP Multicast peer discovery (`224.0.0.167:53317`) + manual IP:Port probing + embedded HTTP/1.1 streaming server on port `53317` (`/api/localsend/v2/info`, `/register`, `/prepare-upload`, `/upload`, `/cancel`).
- **Feature 1 — Byte-Level Resume**: Stages incoming transfers as app-private `.part` files with `.meta.json` sidecars, supports `?offset=` streaming with HTTP `409 Conflict` (`receivedBytes`) reconciliation, verifies SHA-256 checksums, discards stale partials automatically if the source file changed, and atomically copies completed files to `Downloads/LocalPulse` (MediaStore) or a user-selected SAF folder.
- **Feature 2 — Folder & Multi-File Resume**: Pick entire folders via Storage Access Framework (`OpenDocumentTree`) preserving relative paths, automatically skip already-completed files, and resume partially transferred files from their exact byte offset.
- **Feature 3 — Session Robustness & Screen-Off Reliability**: Persists resumable sessions and transfer history to disk across app restarts and DHCP IP changes, retries network drops with cancellable exponential backoff, and runs an Android `dataSync` Foreground Service with `PARTIAL_WAKE_LOCK` and `WifiLock` during active transfers.

## Building an Installable APK on GitHub
1. Push this repository to GitHub.
2. Open the **Actions** tab and run **Build LocalPulse Android APK** (also runs automatically on pushes to `main` / `master`).
3. Download the **`LocalPulse-debug-apk`** artifact and install the `.apk` on your Android device.
