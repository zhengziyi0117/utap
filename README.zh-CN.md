# uTap

<p>
  <a href="https://github.com/zhengziyi0117/utap/actions/workflows/ci.yml"><img alt="CI" src="https://github.com/zhengziyi0117/utap/actions/workflows/ci.yml/badge.svg"></a>
  <a href="https://github.com/zhengziyi0117/utap/releases"><img alt="Release" src="https://img.shields.io/github/v/release/zhengziyi0117/utap?label=release"></a>
  <img alt="Android 9+ arm64 Root" src="https://img.shields.io/badge/Android-9%2B%20%C2%B7%20arm64%20%C2%B7%20Root-2463D4">
  <img alt="Languages" src="https://img.shields.io/badge/i18n-EN%20%7C%20%E7%AE%80%E4%B8%AD%20%7C%20%E7%B9%81%E4%B8%AD%20%7C%20%E6%97%A5%E6%9C%AC%E8%AA%9E-1E7F5C">
</p>

<p><a href="README.md">English</a> | <strong>简体中文</strong></p>

**uTap**（*uprobe + Tap*）是一款面向 Android 设备的原生 Root eBPF 免证书 TLS / HTTP / WebSocket 抓包与分析工具。

无需安装系统 CA 证书、不占用 Android VPN 槽位（不与代理软件冲突）、不向目标进程注入 Frida，在设备本地直接捕获应用 TLS 明文流量，提供 Material 3 移动端查包体验与本地电脑浏览器大屏协同。

> 项目主页：[https://zhengziyi0117.github.io/utap/](https://zhengziyi0117.github.io/utap/)

---

## 概述

在现代 Android 环境下调试与分析应用网络流量，传统方案往往面临以下限制：

| 方案类型 | 需要安装 CA 证书 | 占用 VPN 槽位 | 进程注入 | 交互体验 |
| --- | :---: | :---: | :---: | --- |
| 代理 / VPN 模式（Charles、Reqable、PCAPdroid） | 是（易受 SSL Pinning / 双向认证阻断） | 是（与代理工具冲突） | 否 | 图形界面完善 |
| 动态注入模式（Frida） | 否 | 否 | 是（易触发反调试与风控） | 偏命令行 |
| 纯命令行 eBPF（eCapture CLI） | 否 | 否 | 否 | 仅命令行 |
| **uTap** | **否** | **否** | **否** | **原生 Android 界面 + 电脑大屏协同** |

**uTap** 将内核态 eBPF uprobe 旁路采集与 Kotlin / Jetpack Compose 原生交互结合：选定目标应用、点击**开始**，即可在手机端或电脑浏览器实时查看重组后的 HTTP/2、HTTP/1.1、gRPC 与 WebSocket 明文流量。

---

## 核心功能

### 免证书 eBPF 采集引擎
- **多形态 TLS 库自动发现**：结合 eCapture 系统 TLS 探针与自研静态 `arm64` APK uprobe 适配器（`native/apk-uprobes`），原地挂载 APK 内未压缩 `.so`、带版本号动态库（`.so.<ver>`）、`.dynsym` + `.symtab` 符号表以及 `/proc/<pid>/maps` 动态映射库，无需解包或修改目标 APK。
- **ARM64 指针去标签与 non-CO-RE 兼容**：兼容缺少 `/sys/kernel/btf/vmlinux` 的 Android 内核（已在 Linux 5.10+ / KernelSU、Magisk、APatch 环境验证）。eBPF 侧内置 ARM64 用户态指针去标签回退（兼容 Scudo TBI `0xb4...` 与 PAC 高位标签，同时保留 MTE 兼容），保障各版本 Android 上的 `SSL_write` / `SSL_read` / SNI 读取稳定性。
- **按应用 UID 隔离与冷重启**：通过 `PackageManager`（并在受限 ROM 上自动启用 Root 包清单兜底）解析应用真实图标、名称、包名与 UID；支持探针就绪后自动或手动一键冷重启目标应用，让 HTTP/2 连接从初始握手开始建立完整 HPACK 上下文。
- **诚实的主机名与对端回退链**：按 `:authority`/`Host` → TLS SNI → `uprobe/fd` 套接字对端 `IP:port` → 未知目标逐级回退并标注来源，绝不伪造域名或路径。

### 协议重组与正文预览
- **HTTP/2 & HTTP/1.1 完整重组**：按 `(PID, SSL*, generation)` 严格隔离连接，按方向维护 HPACK 动态表与 `stream` 关联，支持跨方向 HTTP/2 自动纠偏、preface 与帧头重同步、chunked 解码与真实耗时 `durationMs` 统计；缺路径流以可读内容类型标签（如「未捕获路径 · gRPC」）呈现并保留 `流 #N`。
- **WebSocket（`WS` / `WSS`）帧解析**：支持解析并查看 WebSocket 实时通信帧。
- **多类型正文预览与自动解压**：单方向正文保留上限 **512 KB**，自动解压 **gzip / deflate / Brotli**（上限 **1 MB**）；支持可折叠 JSON 树、XML 缩进、图片预览、表单、Multipart、JSON Lines、SSE、gRPC 与无 schema Protobuf 字段预览，以及禁用 JS 与外网访问的 HTML / SVG 离线沙盒渲染。
- **AES 自动解密与本地工具箱**：支持配置本地 AES 自动解密规则；内置离线编解码工具箱（JSON / Base64 / URL / Hex / Gzip / Brotli / Protobuf / 二维码及链式转换）。

### 筛选、重发、对比与跨端协同
- **多维组合筛选与流量统计**：支持域名多选与排除（含子域名边界匹配）、内容类型、状态码分组、请求方法、协议（`H2` / `H1` / `WSS` / `TLS`）、异常/截断筛选及一键「隐藏原始 TLS」噪音过滤，支持按域名和应用维度汇总统计。
- **原生请求编辑重发、定时重放与代码生成**：在详情页编辑 Method / URL / Headers / Body 发起真实请求（保留 301/302 原始响应），支持 cURL 导入导出、定时重放与多语言请求代码生成。
- **历史会话、收藏、高亮、对比与 HAR 1.2**：支持会话历史持久化、标准 **HAR 1.2**（兼容 Chrome DevTools / Charles / Proxyman / Reqable）与 JSON 导入导出、报文收藏、高亮与域名拦截规则，以及双报文并排 Diff 对比。
- **电脑大屏协同（Web Inspector）**：内置零依赖本地 HTTP 服务，采用 6 位随机口令保护，支持同局域网 Wi-Fi 直连或 `adb forward` 在电脑浏览器实时三栏查包、搜索、复制 cURL 和导出 HAR。
- **现代 Android 体验与多语言**：支持 Material 3 Monet 动态取色、画中画（PiP）悬浮窗、实况通知/灵动岛与通知栏快捷控制、经 SHA-256 校验的**应用内更新**（正式版 / 预览版通道），以及 **English / 简体中文 / 繁體中文 / 日本語** 全栈本地化（含 Web Inspector）。

---

## 工作原理

```text
目标 App（Conscrypt / APK 内置 BoringSSL / OpenSSL .so / .so.<ver>）
        │  SSL_new · SSL_set_fd · SSL_set_tlsext_host_name
        │  SSL_read(_ex) · SSL_write(_ex) · SSL_write_early_data · SSL_free
        ▼
[ 内核态 eBPF Uprobes ]
  ├── eCapture v2.11.0 ── 系统 TLS 探针与运行状态
  └── 自研 arm64 APK Uprobe 适配器（native/apk-uprobes）
        • 扫描目标 APK 未压缩 arm64 ELF、libdir 及 /proc/<pid>/maps
        • 按 ZIP 数据偏移 + ELF PT_LOAD 偏移原地挂载，无需解包/重签 APK
        • ARM64 用户指针去标签回退（TBI / PAC）与非载荷 READ_FAIL 诊断日志
        • perf buffer 输出带 (PID, TID, UID, SSL*, generation, seq) 的事件并跨 CPU 排序
        ▼
[ Android 应用层（Kotlin + Jetpack Compose + Material 3）]
  ├── TlsStreamParser     ── 按连接与方向重组 HTTP/2（HPACK + stream）、HTTP/1.1、WebSocket
  ├── CaptureController   ── 增量缓存、域名规则、PiP 与通知栏实时刷新
  ├── BodyPreview / Crypto / Replay / Diff / HarExporter & HarImporter
  └── WebInspectorServer  ── 本地口令保护 HTTP 服务，提供电脑浏览器大屏面板
```

- **本地优先、隐私不离机**：所有抓包、解码、解密规则、工具转换与导出均在设备本地完成，不向任何外部服务器上传流量数据。

---

## 快速开始

### 运行环境
- 已获取 Root 权限（KernelSU / Magisk / APatch）的 `arm64-v8a` Android 9+（API 28+）设备。

### 安装与使用
1. 前往 [GitHub Releases](https://github.com/zhengziyi0117/utap/releases) 下载最新已签名的 `uTap-*-arm64-release.apk`（可对照 `SHA256SUMS.txt` 校验哈希）。
2. 打开 **uTap**，授予 Root 与通知权限。
3. 在顶部应用选择器中选定目标应用，点击 **开始**。
4. 探针就绪后启动或冷重启目标应用，即可实时查看明文请求与响应。
5. *（可选）* 点击顶栏电脑图标开启 **电脑大屏协同**，在电脑浏览器访问页面显示的局域网地址或按提示执行 `adb forward`。

---

## 本地构建与测试

### 环境要求
- Android SDK 36、JDK 17 / 21
- *（可选，仅修改 `native/apk-uprobes` 时需要）* Go 1.25+ 与支持 `bpfel` 后端的 `clang`

```sh
# 1. 可选：重新编译嵌入式 BPF 字节码与 arm64 uprobe 适配器
./native/apk-uprobes/build.sh
(cd native/apk-uprobes && go test -v ./... && go vet ./...)

# 2. 运行 Android 单元测试、Lint 并打包 APK
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease --console=plain

# 3. 安装并启动调试包
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.utap/.MainActivity
```

> **GitHub Actions 签名发版**：通过 [`.github/workflows/release.yml`](.github/workflows/release.yml) 触发 `vX.Y.Z` 或 `vX.Y.Z-preview.N` 发版时，需在仓库 **Settings → Secrets and variables → Actions** 中配置 `UTAP_KEYSTORE_BASE64`、`UTAP_KEYSTORE_PASSWORD`、`UTAP_KEY_ALIAS`、`UTAP_KEY_PASSWORD`。

---

## 已知边界

- **TLS 覆盖范围**：覆盖通过公开 SSL API（`SSL_read`、`SSL_write`、`SSL_read_ex`、`SSL_write_ex`、`SSL_write_early_data` 等）传输的流量；暂不覆盖 **QUIC / HTTP/3**、静态链接且完全剥离符号的库（如部分 Flutter `libflutter.so`、WebView `libwebviewchromium.so` 构建）以及 Go 原生 `crypto/tls`。
- **缓存与截断上限**：单次 SSL 调用最多捕获 **192 KB**（8 × 24 KB），单方向正文保留上限 **512 KB**、原始帧 **64 KB**、解压上限 **1 MB**，内存上限 **2,000 条 / 48 MB**；任何截断、解码异常或丢事件均会明确标注。
- **系统策略**：uTap 不会修改全局 SELinux 或系统省电策略；部分 ROM 锁屏后台冻结策略可能导致熄屏期间接收暂停。

---

## 相关文档

- [English Documentation (README.md)](README.md)
- [验证与真机测试记录 (docs/VALIDATION.md)](docs/VALIDATION.md)
- [交互设计说明 (docs/INTERACTION.md)](docs/INTERACTION.md)
- [手动验收清单 (docs/MANUAL_TEST.md)](docs/MANUAL_TEST.md)
