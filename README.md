# uTap

<p>
  <a href="https://github.com/zhengziyi0117/utap/actions/workflows/ci.yml"><img alt="CI" src="https://github.com/zhengziyi0117/utap/actions/workflows/ci.yml/badge.svg"></a>
  <a href="https://github.com/zhengziyi0117/utap/releases"><img alt="Release" src="https://img.shields.io/github/v/release/zhengziyi0117/utap?label=release"></a>
  <img alt="Android 9+ arm64 Root" src="https://img.shields.io/badge/Android-9%2B%20%C2%B7%20arm64%20%C2%B7%20Root-2463D4">
  <img alt="Languages" src="https://img.shields.io/badge/i18n-EN%20%7C%20%E7%AE%80%E4%B8%AD%20%7C%20%E7%B9%81%E4%B8%AD%20%7C%20%E6%97%A5%E6%9C%AC%E8%AA%9E-1E7F5C">
</p>

<p><strong>English</strong> | <a href="README.zh-CN.md">简体中文</a></p>

**uTap** (*uprobe + Tap*) is a native Android root eBPF TLS/HTTP/WebSocket packet inspector.

It captures plaintext application traffic directly at TLS library boundaries—without installing system CA certificates, occupying the Android VPN slot, or injecting instrumentation libraries into target processes—while providing a Material 3 mobile inspection interface and a local desktop Web Inspector.

> Project page: [https://zhengziyi0117.github.io/utap/](https://zhengziyi0117.github.io/utap/)

---

## Overview

Debugging modern Android network traffic typically runs into friction across existing approaches:

| Approach | CA Certificate Required | Uses VPN Slot | Process Injection | Mobile & Desktop UX |
| --- | :---: | :---: | :---: | --- |
| Proxy / VPN tools (Charles, Reqable, PCAPdroid) | Yes (blocked by SSL Pinning / mTLS) | Yes (conflicts with VPN apps) | No | Rich UI |
| Dynamic instrumentation (Frida) | No | No | Yes (prone to anti-tamper detection) | CLI-centric |
| Standalone eBPF CLI (eCapture CLI) | No | No | No | CLI only |
| **uTap** | **No** | **No** | **No** | **Native Android UI + Desktop Web Inspector** |

**uTap** pairs kernel-space eBPF uprobe capture with a native Kotlin / Jetpack Compose workflow: pick a target app, tap **Start**, and inspect reconstructed HTTP/2, HTTP/1.1, gRPC, and WebSocket traffic locally on your device or on a desktop browser.

---

## Key Features

### Certificate-Free eBPF Capture Engine
- **Broad TLS Library Discovery**: Combines eCapture system TLS probes with a custom static `arm64` APK uprobe adapter (`native/apk-uprobes`) that attaches in-place to uncompressed `.so` binaries inside APKs, versioned shared libraries (`.so.<ver>`), dynamic/symbol tables (`.dynsym` + `.symtab`), and dynamically mapped libraries in `/proc/<pid>/maps`.
- **ARM64 & Non-CO-RE Kernel Compatibility**: Runs on Android devices without `/sys/kernel/btf/vmlinux` (verified on Linux 5.10+ with KernelSU / Magisk / APatch). Automatically handles ARM64 tagged user pointers (Scudo TBI `0xb4...` and PAC high bits) with fallback untagging in eBPF so `SSL_write` / `SSL_read` / SNI reads remain reliable across modern Android releases.
- **UID-Scoped Target Isolation & Cold Relaunch**: Resolves real application identities (icon, label, package name, UID) via `PackageManager` with a root package-list fallback on restricted ROMs. Supports automatic or one-tap cold relaunch of the target app once probes attach so HTTP/2 connections start with complete HPACK state.
- **Peer & Hostname Resolution**: Resolves hostnames through an explicit fallback chain (`:authority`/`Host` → TLS SNI → socket FD / peer `IP:port` via `uprobe/fd` → unknown target) without fabricating hostnames or paths.

### Protocol Reconstruction & Payload Inspection
- **HTTP/2 & HTTP/1.1 Reassembly**: Isolates connections by `(PID, SSL*, generation)` and maintains per-connection, per-direction HPACK dynamic tables, stream correlation, cross-direction HTTP/2 recovery, preface/frame resynchronization, chunked decoding, and real latency (`durationMs`) tracking.
- **WebSocket (`WS` / `WSS`) Inspection**: Parses WebSocket frames alongside HTTP sessions for interactive inspection.
- **Rich Body Viewers & Auto-Decompression**: Retains up to **512 KB** per direction and auto-decompresses **gzip / deflate / Brotli** (up to **1 MB**). Includes collapsible JSON trees, XML formatting, image preview, URL-encoded forms, Multipart, JSON Lines, SSE, gRPC / schemaless Protobuf field previews, and sandboxed offline HTML/SVG rendering (JavaScript and network access disabled).
- **AES Auto-Decrypt & Encoding Toolbox**: Configure local AES decryption rules for encrypted payloads, or use the built-in offline toolbox (JSON, Base64, URL, Hex, Gzip, Brotli, Protobuf, QR code, and chained transforms).

### Filtering, Replay, Diff & Collaboration
- **Multi-Dimensional Filtering & Analytics**: Filter by domain (with subdomain boundary matching and exclusion), content type, HTTP status group, method, protocol (`H2` / `H1` / `WSS` / `TLS`), anomalies/truncation, and one-tap **Hide Raw TLS** noise filtering; inspect traffic breakdowns by host and app.
- **Request Replay, Scheduling & Code Generation**: Edit Method, URL, Headers, and Body to replay live requests (preserving 301/302 responses), import/export cURL commands, schedule repeated replays, and generate client code snippets.
- **History, Favorites, Highlights, Diff & HAR 1.2**: Save and reopen capture sessions, import/export standard **HAR 1.2** (compatible with Chrome DevTools, Charles, Proxyman, and Reqable) and JSON, star packets, define highlight and domain block rules, and run side-by-side packet diffs.
- **Desktop Web Inspector**: Built-in zero-dependency local HTTP server protected by a random 6-digit PIN, accessible over LAN Wi-Fi or `adb forward` for real-time desktop browsing, search, cURL copy, and HAR download.
- **Adaptive Android Experience & i18n**: Material 3 with Monet dynamic color, Picture-in-Picture (PiP) floating monitor, Live Island / foreground notification controls, **in-app updates** with SHA-256 verification (Stable & Preview channels), and full localization in **English, Simplified Chinese, Traditional Chinese, and Japanese** (including the Web Inspector).

---

## Architecture

```text
Target App (Conscrypt / Bundled APK BoringSSL / OpenSSL .so / .so.<ver>)
        │  SSL_new · SSL_set_fd · SSL_set_tlsext_host_name
        │  SSL_read(_ex) · SSL_write(_ex) · SSL_write_early_data · SSL_free
        ▼
[ Kernel eBPF Uprobes ]
  ├── eCapture v2.11.0 ── System TLS probes & session readiness
  └── Custom arm64 APK Uprobe Adapter (native/apk-uprobes)
        • Scans APK uncompressed arm64 ELFs, libdirs, and /proc/<pid>/maps
        • Attaches via ZIP data offset + ELF PT_LOAD offset in-place (no repackaging)
        • ARM64 user-pointer untagging fallback (TBI / PAC) + non-payload READ_FAIL diagnostics
        • Emits (PID, TID, UID, SSL*, generation, seq) events reordered across CPUs
        ▼
[ Android App Layer (Kotlin + Jetpack Compose + Material 3) ]
  ├── TlsStreamParser     ── Per-connection HTTP/2 (HPACK + streams), HTTP/1.1, WebSocket
  ├── CaptureController   ── Incremental caching, domain rules, PiP & notification updates
  ├── BodyPreview / Crypto / Replay / Diff / HarExporter & HarImporter
  └── WebInspectorServer  ── Local PIN-protected HTTP server for desktop browser inspection
```

- **Local-First & Privacy-Preserving**: All capture, decoding, decryption rules, transforms, and exports stay strictly on-device. No captured traffic is uploaded to external servers.

---

## Quick Start

### Requirements
- Rooted `arm64-v8a` Android 9+ (API 28+) device (KernelSU, Magisk, or APatch).

### Installation & Usage
1. Download the latest signed `uTap-*-arm64-release.apk` from [GitHub Releases](https://github.com/zhengziyi0117/utap/releases) (and optionally verify it against `SHA256SUMS.txt`).
2. Open **uTap** and grant root and notification permissions.
3. Select a target application from the top app selector and tap **Start**.
4. Once probes attach, launch or cold-relaunch the target app to inspect plaintext requests and responses in real time.
5. *(Optional)* Tap the desktop icon in the top bar to launch **Web Inspector**, then open the displayed LAN URL or run the shown `adb forward` command from your computer.

---

## Building from Source

### Prerequisites
- Android SDK 36 & JDK 17 / 21
- *(Optional, only when modifying `native/apk-uprobes`)* Go 1.25+ and `clang` with the `bpfel` target

```sh
# 1. Optional: rebuild the embedded BPF bytecode and arm64 uprobe adapter
./native/apk-uprobes/build.sh
(cd native/apk-uprobes && go test -v ./... && go vet ./...)

# 2. Run Android unit tests, lint, and assemble APKs
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease --console=plain

# 3. Install and launch the debug build on a connected device
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.utap/.MainActivity
```

> **Signed CI Releases**: Tagged releases (`vX.Y.Z` or `vX.Y.Z-preview.N`) built via [`.github/workflows/release.yml`](.github/workflows/release.yml) require repository secrets `UTAP_KEYSTORE_BASE64`, `UTAP_KEYSTORE_PASSWORD`, `UTAP_KEY_ALIAS`, and `UTAP_KEY_PASSWORD`.

---

## Known Limitations

- **Supported TLS Paths**: Captures traffic passing through exposed public SSL APIs (`SSL_read`, `SSL_write`, `SSL_read_ex`, `SSL_write_ex`, `SSL_write_early_data`, etc.). Does **not** currently cover **QUIC / HTTP/3**, statically linked libraries with completely stripped symbols (e.g., some Flutter `libflutter.so` or WebView `libwebviewchromium.so` builds), or Go native `crypto/tls`.
- **Buffer & Retention Bounds**: Captures up to **192 KB** per SSL call (8 × 24 KB chunks), retains up to **512 KB** per body direction, **64 KB** raw frames, **1 MB** decompressed preview, and **2,000** packets / **48 MB** in memory. Any truncation, decode error, or dropped event is surfaced explicitly rather than hidden.
- **System Policies**: uTap does not alter global SELinux modes or system battery-optimization policies; aggressive ROM lock-screen freezing may pause background event collection while the screen is off.

---

## Documentation

- [简体中文文档 (README.zh-CN.md)](README.zh-CN.md)
- [Validation & Device Test Log (docs/VALIDATION.md)](docs/VALIDATION.md)
- [Interaction Design Notes (docs/INTERACTION.md)](docs/INTERACTION.md)
- [Manual Test Checklist (docs/MANUAL_TEST.md)](docs/MANUAL_TEST.md)
