<div align="center">

# uTap

**面向 Android 的免证书、免 VPN 原生 Root eBPF 抓包分析工具（TLS / HTTP/2 / HTTP/1.1 / gRPC / WebSocket）。**

<p>
  <a href="https://github.com/zhengziyi0117/utap/actions/workflows/ci.yml"><img alt="CI" src="https://github.com/zhengziyi0117/utap/actions/workflows/ci.yml/badge.svg"></a>
  <a href="https://github.com/zhengziyi0117/utap/releases"><img alt="Release" src="https://img.shields.io/github/v/release/zhengziyi0117/utap?label=release"></a>
  <img alt="Platform" src="https://img.shields.io/badge/Android-9%2B%20%C2%B7%20arm64%20%C2%B7%20Root-2463D4">
  <img alt="APK Size" src="https://img.shields.io/badge/APK-~14.6%20MB-4E6B8A">
  <img alt="Languages" src="https://img.shields.io/badge/i18n-EN%20%7C%20%E7%AE%80%E4%B8%AD%20%7C%20%E7%B9%81%E4%B8%AD%20%7C%20%E6%97%A5%E6%9C%AC%E8%AA%9E-1E7F5C">
</p>

<p>
  <a href="README.md">English</a> · <strong>简体中文</strong> ·
  <a href="https://zhengziyi0117.github.io/utap/">项目主页</a> ·
  <a href="https://github.com/zhengziyi0117/utap/releases/latest">最新正式版</a>
</p>

</div>

---

## 为什么选择 uTap？

| 方案类型 | CA 证书 | VPN 槽位 | 进程注入 | SSL Pinning / 双向认证 | 交互体验 |
| --- | :---: | :---: | :---: | :---: | --- |
| 代理 / VPN *(Charles、Reqable、PCAPdroid)* | 需要 | 占用 | 无 | 容易被拦截 | 图形界面完善 |
| 动态注入 *(Frida)* | 不需要 | 不占用 | 需要 | 可绕过 | 偏命令行，易触发风控 |
| 纯命令行 eBPF *(eCapture)* | 不需要 | 不占用 | 无 | 可绕过 | 仅命令行 |
| **uTap** | **不需要** | **不占用** | **无** | **可绕过** | **原生 Material 3 界面 + 桌面 Web Inspector** |

---

## 核心能力速览

| 模块 | 核心特性 |
| --- | --- |
| **采集引擎** | 内核 eBPF uprobe（`eCapture v2.11.0` + 自研 `native/apk-uprobes`）；原地挂载 APK 内 `.so`、`.so.<ver>`、`.dynsym` + `.symtab` 与 `/proc/<pid>/maps`；兼容无 BTF 的 **non-CO-RE** 内核；内置 **ARM64 TBI（`0xb4...`）与 PAC** 指针去标签回退。 |
| **目标控制** | 按 UID 精准隔离主进程与子进程；`PackageManager` + Root 兜底解析真实图标与包名；探针就绪后自动/一键**冷重启目标应用**建立完整 HPACK 上下文；主机名严格按 `:authority`/`Host` → SNI → `uprobe/fd` 对端 IP → 未知回退，绝不伪造。 |
| **协议重组** | 按 `(PID, SSL*, generation)` 隔离连接；**HTTP/2**（按方向 HPACK、流关联、跨方向纠偏、preface/帧头重同步、缺路径可读标签）、**HTTP/1.1**（分片头、chunked、真实耗时）、**gRPC / Protobuf**、**WebSocket（`WS`/`WSS`）**。 |
| **正文与加解密** | 自动解压 **gzip / deflate / Brotli**；可折叠 JSON 树、XML、图片、Form、Multipart、JSONL、SSE、无 schema Protobuf、离线沙盒 HTML/SVG；支持 **AES 自动解密**规则；内置离线编解码工具箱（JSON / Base64 / URL / Hex / Gzip / Brotli / Protobuf / 二维码）。 |
| **工作流工具** | 多维筛选 + 一键**隐藏原始 TLS**；原生**编辑重发**（支持定时重放、cURL 导入导出与多语言代码生成）；**历史会话**、**收藏**、**高亮**、**域名拦截**、并排 **Diff** 及标准 **HAR 1.2** 导入导出。 |
| **跨端与体验** | 内置 6 位口令保护的**电脑大屏协同（Web Inspector）**（局域网 Wi-Fi / `adb forward`）；Material 3 Monet 动态取色、画中画（PiP）、实况通知快捷控制、SHA-256 校验**应用内更新**（正式版/预览版）及 **EN / 简体中文 / 繁體中文 / 日本語** 全栈本地化。 |

---

## 性能与资源控制

uTap 在架构上针对高并发 HTTP/2 与真机长期运行做了多层开销控制：

- **零代理旁路（Zero-MITM）**：eBPF uprobe 仅旁路只读拷贝明文，不经过 VPN TUN 封包、不做二次 TLS 加解密、不增加本地 TCP 代理转发跳数，几乎不改变目标应用真实网络延迟。
- **内核态前置过滤**：UID / PID 过滤在 eBPF 程序入口即完成，非目标应用不会触发 scratch 缓冲区拷贝或 perf 事件上报。
- **低栈深与零热路径分配**：使用每 CPU 静态 BPF scratch map（`112 B` BPF 栈深、`0` 条 CO-RE 重定位）与 `2 MB` perf 环形缓冲，配合 `30 ms` 跨 CPU 序号归并。
- **UI 批刷解耦**：采集层每 `100 ms` 批量合并刷新到 Jetpack Compose，避免高频抓包触发频繁重组卡顿。
- **轻量包体**：R8 混淆签名后的 `arm64` 正式 APK 仅 **约 14.6 MB**（已内置 eCapture 与 `3.6 MB` 静态 `libapkprobes.so`）。

### 资源预算与上限参数

| 层级 | 预算 / 上限 | 触及边界时的策略 |
| --- | --- | --- |
| **单次 SSL 拷贝** | `192 KB`（`8 × 24 KB` 分片） | 明确记录缺失字节数，绝不回传脏内存 |
| **Perf 缓冲 / 重排** | `2 MB` 缓冲 · `30 ms` 刷出 · `250 ms` 缺口上限 | 丢样本显式上报 `gap`；空闲流自动淘汰（`> 2,048` / `60 s`） |
| **解析器状态** | `512` 条活跃连接 · `4 MB` 最大 H2 帧 | 超限时淘汰最旧连接，安全拒绝异常超大帧 |
| **正文 / 解压上限** | 单方向正文 `512 KB` · 原始帧 `64 KB` · 解压 `1 MB` | 截断与解压失败均在详情页显式标注 |
| **WebSocket 窗口** | 单会话 `200` 条 / `1 MB` | 滚动保留最新帧，防止长连接撑爆内存 |
| **内存报文池** | `2,000` 条 / `48 MB` · `100 ms` UI 批刷 | FIFO 自动裁剪，保证列表流畅响应 |

---

## 工作架构

```mermaid
flowchart TB
    A["目标 App<br/>(Conscrypt · APK 内置 BoringSSL · OpenSSL .so / .so.ver)"]
    B["内核态 eBPF Uprobes<br/>eCapture v2.11.0 + native/apk-uprobes (arm64, non-CO-RE)<br/>ZIP/ELF 原地挂载 · UID/PID 过滤 · ARM64 TBI/PAC 去标签"]
    C["用户态重排与归属<br/>跨 CPU 序号重排 · /proc FD 对端查询 · PackageManager"]
    D["协议解析引擎 (Kotlin)<br/>TlsStreamParser: HTTP/2 (HPACK) · HTTP/1.1 · gRPC · WebSocket"]
    E["原生界面 (Jetpack Compose M3)<br/>抓包 · 筛选 · Diff · 重发 · 自动解密 · 工具箱 · PiP"]
    F["电脑大屏协同 (Web Inspector)<br/>本地 HTTP + 6 位口令 (局域网 / adb forward) · HAR 1.2"]

    A -- "SSL_new · SSL_set_fd · SNI · SSL_read/write(_ex) · early_data" --> B
    B -- "2 MB perf 缓冲" --> C
    C -- "有序 JSON 流" --> D
    D -- "100 ms 批刷更新" --> E
    D --> F
```

> **本地优先与隐私保护**：所有采集、解析、解密与导出均在设备本地完成，绝不上传任何流量数据。

---

## 快速开始

**运行要求**：已获取 Root 权限（`KernelSU` / `Magisk` / `APatch`）的 `arm64-v8a` Android 9+（API 28+）设备。

1. **安装**：从 [GitHub Releases](https://github.com/zhengziyi0117/utap/releases/latest) 下载签名版 `uTap-*-arm64-release.apk`（可核对 `SHA256SUMS.txt`）。
2. **抓包**：授予 Root 与通知权限，选定目标应用并点击 **开始**（冷重启目标应用可获得完整 HTTP/2 请求头）。
3. **大屏协同 *（可选）***：点击顶栏电脑图标开启 **Web Inspector**，经局域网 Wi-Fi 或 `adb forward` 在电脑浏览器查看。

---

## 本地构建与验证

**环境要求**：Android SDK 36、JDK 17 / 21 *（如需改动 `native/apk-uprobes`，另需 Go 1.25+ 与支持 `bpfel` 的 `clang`）*。

```sh
# 可选：重编 BPF 字节码与静态 arm64 uprobe 适配器
./native/apk-uprobes/build.sh
(cd native/apk-uprobes && go test -v ./... && go vet ./...)

# 运行 200 项单元测试、Lint 并打包 APK
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease --console=plain

# 安装并启动调试包
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.utap/.MainActivity
```

<details>
<summary><strong>CI 签名配置与已知边界</strong></summary>

### GitHub Actions 签名发版
通过 [`.github/workflows/release.yml`](.github/workflows/release.yml) 触发 `vX.Y.Z` / `vX.Y.Z-preview.N` 发版时，需配置 Actions Secrets：`UTAP_KEYSTORE_BASE64`、`UTAP_KEYSTORE_PASSWORD`、`UTAP_KEY_ALIAS`、`UTAP_KEY_PASSWORD`。

### 已知边界
- **TLS 覆盖范围**：覆盖通过公开 SSL API（`SSL_read`、`SSL_write`、`SSL_read_ex`、`SSL_write_ex`、`SSL_write_early_data` 等）传输的流量；暂不覆盖 **QUIC / HTTP/3**、完全剥离符号的静态链接库（如部分 Flutter `libflutter.so`、WebView `libwebviewchromium.so`）及 Go 原生 `crypto/tls`。
- **系统策略**：uTap 不修改全局 SELinux 或系统省电策略；部分 ROM 锁屏后台冻结策略可能导致熄屏期间采集暂停。

</details>

---

## 相关文档

[English (README.md)](README.md) · [验证与真机记录](docs/VALIDATION.md) · [交互设计说明](docs/INTERACTION.md) · [手动验收清单](docs/MANUAL_TEST.md)
