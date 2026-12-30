<div align="center">

# uTap

**Certificate-free, VPN-free Android root eBPF inspector for TLS, HTTP/2, HTTP/1.1, gRPC & WebSocket.**

<p>
  <a href="https://github.com/zhengziyi0117/utap/actions/workflows/ci.yml"><img alt="CI" src="https://github.com/zhengziyi0117/utap/actions/workflows/ci.yml/badge.svg"></a>
  <a href="https://github.com/zhengziyi0117/utap/releases"><img alt="Release" src="https://img.shields.io/github/v/release/zhengziyi0117/utap?label=release"></a>
  <img alt="Platform" src="https://img.shields.io/badge/Android-9%2B%20%C2%B7%20arm64%20%C2%B7%20Root-2463D4">
  <img alt="APK Size" src="https://img.shields.io/badge/APK-~14.6%20MB-4E6B8A">
  <img alt="Languages" src="https://img.shields.io/badge/i18n-EN%20%7C%20%E7%AE%80%E4%B8%AD%20%7C%20%E7%B9%81%E4%B8%AD%20%7C%20%E6%97%A5%E6%9C%AC%E8%AA%9E-1E7F5C">
</p>

<p>
  <strong>English</strong> · <a href="README.zh-CN.md">简体中文</a> ·
  <a href="https://zhengziyi0117.github.io/utap/">Website</a> ·
  <a href="https://github.com/zhengziyi0117/utap/releases/latest">Latest Release</a>
</p>

</div>

---

## Why uTap?

| Approach | CA Cert | VPN Slot | Process Injection | SSL Pinning / mTLS | Experience |
| --- | :---: | :---: | :---: | :---: | --- |
| Proxy / VPN *(Charles, Reqable, PCAPdroid)* | Required | Occupied | None | Frequently blocked | Mobile / Desktop GUI |
| Dynamic Hooking *(Frida)* | None | Free | Required | Bypasses | CLI-centric, anti-tamper risk |
| eBPF CLI *(eCapture)* | None | Free | None | Bypasses | Command-line only |
| **uTap** | **None** | **Free** | **None** | **Bypasses** | **Native Material 3 UI + Web Inspector** |

---

## Capabilities at a Glance

| Area | Highlights |
| --- | --- |
| **Capture Engine** | Kernel eBPF uprobes (`eCapture v2.11.0` + custom `native/apk-uprobes`); in-place APK `.so` / `.so.<ver>` / `.dynsym` + `.symtab` / `/proc/<pid>/maps` discovery; **non-CO-RE** compatible (no kernel BTF required); **ARM64 TBI (`0xb4...`) & PAC** pointer untagging fallback. |
| **Target Control** | UID-scoped process & child-process isolation; real app icons/names via `PackageManager` + root fallback; auto / one-tap **cold relaunch** for clean HTTP/2 HPACK handshakes; honest host fallback (`:authority`/`Host` → SNI → `uprobe/fd` peer IP → unknown). |
| **Protocols** | Per-connection `(PID, SSL*, generation)` isolation; **HTTP/2** (per-direction HPACK, stream pairing, cross-direction recovery, preface/frame resync, readable missing-path labels), **HTTP/1.1** (chunked, split headers, latency), **gRPC / Protobuf**, **WebSocket (`WS`/`WSS`)**. |
| **Body & Crypto** | Auto-decompression (**gzip / deflate / Brotli**); collapsible JSON tree, XML, image, Form, Multipart, JSONL, SSE, schemaless Protobuf, sandboxed offline HTML/SVG; **AES auto-decrypt** rules; offline codec toolbox (JSON, Base64, URL, Hex, Gzip, Brotli, Protobuf, QR). |
| **Workflow** | Multi-dimensional filters + one-tap **Hide Raw TLS**; live **Request Replay** (with scheduler, cURL import/export & code generation); **History**, **Favorites**, **Highlights**, **Domain Block**, side-by-side **Diff**, and **HAR 1.2** import/export. |
| **Cross-Device & UX** | Built-in PIN-protected **Desktop Web Inspector** (LAN Wi-Fi or `adb forward`); Material 3 Monet theme, PiP floating monitor, Live Island controls, SHA-256 verified **in-app updates** (Stable/Preview), and **EN / 简体中文 / 繁體中文 / 日本語** i18n. |

---

## Performance & Resource Design

uTap is built to stay lightweight on real phones even under bursty HTTP/2 and media traffic:

- **Zero-MITM Data Path**: Passive eBPF uprobes read plaintext out-of-band—no VPN TUN encapsulation, no TLS re-encryption, and no local TCP proxy hops added to target app latency.
- **Kernel-Side Early Filtering**: Target UID/PID matching runs inside the eBPF program before touching scratch memory or emitting perf events, keeping overhead minimal for unrelated apps.
- **Zero-Allocation Hot Path & Compact Probes**: Uses per-CPU BPF scratch maps (`112 B` BPF stack, `0` CO-RE relocations) and a `2 MB` perf ring buffer with `30 ms` cross-CPU sequence reordering.
- **Decoupled Batched UI**: `CaptureViewModel` batches parsed updates every `100 ms` with hard memory caps so Compose lists stay smooth under high packet rates.
- **Small Release Footprint**: Signed R8-minified `arm64` APK is **~14.6 MB** (including bundled eCapture and static `3.6 MB` `libapkprobes.so`).

### Engineering Budgets

| Layer | Budget / Limit | Behavior When Reached |
| --- | --- | --- |
| **Per-Call eBPF Copy** | `192 KB` (`8 × 24 KB` chunks) | Emits omitted byte count explicitly; never leaks stale bytes |
| **Perf Ring / Reorder** | `2 MB` buffer · `30 ms` flush · `250 ms` gap cap | Drops reported via `gap` events; idle streams retired (`> 2,048` / `60 s`) |
| **Parser State** | `512` active connections · `4 MB` max H2 frame | Oldest connection evicted; oversized frames rejected safely |
| **Body / Decompression** | `512 KB` body/dir · `64 KB` raw · `1 MB` inflate | Truncation and decode errors flagged visibly in detail view |
| **WebSocket Window** | `200` messages / `1 MB` per session | Rolling window keeps newest frames bounded |
| **In-Memory Store** | `2,000` packets / `48 MB` · `100 ms` UI batch | FIFO eviction preserves UI responsiveness |

---

## Architecture

```mermaid
flowchart TB
    A["Target App<br/>(Conscrypt · Bundled APK BoringSSL · OpenSSL .so / .so.ver)"]
    B["Kernel eBPF Uprobes<br/>eCapture v2.11.0 + native/apk-uprobes (arm64, non-CO-RE)<br/>In-place ZIP/ELF attach · UID/PID filter · ARM64 TBI/PAC untagging"]
    C["Userspace Reorder & Identity<br/>Cross-CPU seq reorder · /proc FD peer lookup · PackageManager"]
    D["Protocol Engine (Kotlin)<br/>TlsStreamParser: HTTP/2 (HPACK) · HTTP/1.1 · gRPC · WebSocket"]
    E["Mobile UI (Jetpack Compose M3)<br/>Capture · Filters · Diff · Replay · Crypto · Toolbox · PiP"]
    F["Desktop Web Inspector<br/>Local HTTP + 6-digit PIN (LAN / adb forward) · HAR 1.2"]

    A -- "SSL_new · SSL_set_fd · SNI · SSL_read/write(_ex) · early_data" --> B
    B -- "2 MB perf buffer" --> C
    C -- "Ordered JSON stream" --> D
    D -- "100 ms batched updates" --> E
    D --> F
```

> **Local-first privacy**: All capture, parsing, decryption, and export stay strictly on-device. No traffic is ever uploaded.

---

## Quick Start

**Requirements**: Rooted `arm64-v8a` Android 9+ (API 28+) device (`KernelSU`, `Magisk`, or `APatch`).

1. **Install**: Download the signed `uTap-*-arm64-release.apk` from [GitHub Releases](https://github.com/zhengziyi0117/utap/releases/latest) (verify via `SHA256SUMS.txt`).
2. **Capture**: Grant root + notification permissions, pick a target app, and tap **Start** (cold-relaunch the target app for complete HTTP/2 headers).
3. **Desktop *(optional)***: Tap the desktop icon in the top bar to open **Web Inspector** over LAN Wi-Fi or `adb forward`.

---

## Build & Verification

**Prerequisites**: Android SDK 36, JDK 17 / 21 *(plus Go 1.25+ and `clang` with `bpfel` target if modifying `native/apk-uprobes`)*.

```sh
# Optional: rebuild BPF bytecode + static arm64 uprobe binary
./native/apk-uprobes/build.sh
(cd native/apk-uprobes && go test -v ./... && go vet ./...)

# Run unit tests (200 JUnit tests), lint, and build APKs
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease --console=plain

# Install and launch debug build
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.utap/.MainActivity
```

<details>
<summary><strong>CI Signing Secrets & Known Limitations</strong></summary>

### CI Release Signing
Tagged releases (`vX.Y.Z` / `vX.Y.Z-preview.N`) built by [`.github/workflows/release.yml`](.github/workflows/release.yml) require Actions secrets: `UTAP_KEYSTORE_BASE64`, `UTAP_KEYSTORE_PASSWORD`, `UTAP_KEY_ALIAS`, and `UTAP_KEY_PASSWORD`.

### Known Limitations
- **TLS Coverage**: Hooks public SSL symbols (`SSL_read`, `SSL_write`, `SSL_read_ex`, `SSL_write_ex`, `SSL_write_early_data`, etc.). Does **not** cover **QUIC / HTTP/3**, fully stripped statically linked stacks (e.g., some Flutter `libflutter.so` or WebView `libwebviewchromium.so` builds), or Go native `crypto/tls`.
- **System Policies**: uTap never modifies global SELinux or battery-optimization settings; aggressive ROM lock-screen freezing may pause capture while the screen is off.

</details>

---

## Documentation

[简体中文 (README.zh-CN.md)](README.zh-CN.md) · [Validation Log](docs/VALIDATION.md) · [Interaction Notes](docs/INTERACTION.md) · [Manual Test Checklist](docs/MANUAL_TEST.md)
