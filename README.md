# uTap

<p>
  <a href="https://github.com/zhengziyi0117/utap/actions/workflows/ci.yml"><img alt="CI" src="https://github.com/zhengziyi0117/utap/actions/workflows/ci.yml/badge.svg"></a>
  <a href="https://github.com/zhengziyi0117/utap/releases"><img alt="Release" src="https://img.shields.io/github/v/release/zhengziyi0117/utap?label=release"></a>
  <img alt="Android 9+ arm64 Root" src="https://img.shields.io/badge/Android-9%2B%20%C2%B7%20arm64%20%C2%B7%20Root-2463D4">
</p>

**Android 原生 Root eBPF 免证书 TLS 抓包工具**（uprobe + Tap）。

无需安装系统 CA 证书、不占用 VPN 槽位（不与代理软件冲突）、不向目标进程注入 Frida，在手机端直接捕获应用 TLS 明文流量，完成筛选、解码、编辑重发，并支持一键联动电脑浏览器大屏分析。

---

## 解决什么问题

在现代 Android 环境下调试或分析应用网络请求，传统抓包方式通常会遇到三个痛点：

* **代理 / VPN 模式（Charles / Reqable / PCAPdroid）**：需要安装系统 CA 证书，遇到 SSL Pinning / 双向认证容易失败，且占用 Android VPN 槽位，与代理工具冲突。
* **进程注入模式（Frida）**：需要向目标 App 注入动态库，容易触发反调试或风控闪退，且以命令行为主。
* **纯命令行 eBPF 工具（eCapture CLI）**：免证书能力很强，但在手机端需要手敲命令、找 `.so` 路径、做 `adb forward`，缺少顺手的移动端交互。

**uTap** 将 **eBPF 旁路采集** 与 **移动端原生抓包体验 + 电脑大屏协同** 结合在一起：选定 App、点击开始即可抓包，既保留无侵入免证书的优势，又有接近 Reqable / DevTools 的日常使用体验。

---

## 核心功能

### 采集与目标控制
* **按应用 UID 精准过滤**：展示本机已安装应用（真实图标、名称、包名），按 UID 同时覆盖目标应用的主进程和子进程；在应用列表受限的 ROM 上自动通过 Root 包清单兜底。
* **一键冷重启目标应用**：开始抓包就绪后自动（或在运行中手动一键）冷重启目标应用，重新建立 TLS 连接，避免中途开始导致 HTTP/2 HPACK 动态表不完整。
* **实时挂载状态可见**：展示当前已成功挂载的 TLS 动态库清单、抓包时长、实时吞吐率；通知栏同步展示捕获条数并支持快捷清空与停止。

### 协议重组与正文预览
* **HTTP/2 & HTTP/1.1 重组**：按 `PID + SSL* + 生命周期` 隔离连接、按方向维护 HPACK 动态表并按 `stream` 关联请求与响应；支持 HTTP/1 分片头、chunked 编码与真实耗时 `durationMs` 统计。
* **多类型解码与预览**：单方向正文保留上限 **512 KB**，支持 **gzip / deflate / Brotli** 自动解压（上限 **1 MB**）；支持 JSON 可折叠树（一键展开 2 层、点击叶子复制值）、XML 缩进、图片、表单、Multipart、JSON Lines、SSE、gRPC 与无 schema Protobuf 字段预览，以及禁用 JS 与外网访问的 HTML / SVG 离线渲染。
* **本地编解码工具箱**：内置 JSON / Base64 / URL / Hex / Gzip / Brotli / Protobuf 链式转换，所有数据仅在本地处理。

### 筛选、重发与跨端协同
* **多维组合筛选**：支持域名多选/排除（含子域名边界匹配）、内容类型、状态码分组、请求方法、协议、仅看异常/截断、搜索范围（URL/Header/Body/全部）与排序；流量排行和应用列表支持点击直跳筛选。
* **原生请求编辑重发（Replay）**：详情页顶栏一键复制 cURL / URL，或直接打开编辑重发面板修改 Method / URL / Headers / Body 发起真实请求（不隐藏 301/302 重定向），直观对比响应状态码与正文。
* **标准 HAR 1.2 导出 & 电脑大屏协同（Web Inspector）**：支持导出标准 `.har`（兼容 Chrome DevTools / Charles / Proxyman / Reqable）与 JSON；内置零依赖本地 HTTP 服务（带 6 位随机访问口令），支持同 Wi-Fi 浏览器直连或 `adb forward` 在电脑浏览器实时三栏查包、搜索、复制 cURL 和下载 HAR。

---

## 工作原理

```text
目标 App（Java Conscrypt / APK 内置 BoringSSL / 独立 .so）
        │  SSL_new / SSL_read(_ex) / SSL_write(_ex) / SSL_free
        ▼
[ 内核态 eBPF Uprobe ]
  ├── eCapture v2.11.0 ── 系统 TLS 探针与运行状态
  └── 自有 arm64 APK Uprobe（native/apk-uprobes）
        • 扫描目标 APK 未压缩 arm64 ELF 及 /proc/<pid>/maps
        • 通过 ZIP 数据偏移 + ELF PT_LOAD 偏移原地挂载，无需解包/修改 APK
        • perf buffer 输出带 PID / TID / UID / SSL* / generation / seq 的事件
        • 跨 CPU 序号重排后通过 stdout 流式输出
        ▼
[ Android 应用层（Kotlin + Jetpack Compose）]
  ├── TlsStreamParser ── 按连接与方向重组 HTTP/2（HPACK + stream）与 HTTP/1.1
  ├── CaptureController ── 增量缓存 + 批刷 UI，避免高流量重组卡顿
  ├── BodyPreview / Replay / HarExporter ── 解压预览、编辑重发与 HAR 1.2 导出
  └── WebInspectorServer ── 本地口令保护 HTTP 服务，提供电脑浏览器实时大屏面板
```

* 兼容无 `/sys/kernel/btf/vmlinux` 的 Android non-CO-RE 内核（已在 Linux 5.10 + KernelSU 真机验证）。
* 全部采集、解码、工具转换与导出均在本地设备完成，不上传任何明文流量。

---

## 快速开始

### 1. 下载安装
从 [GitHub Releases](https://github.com/zhengziyi0117/utap/releases) 下载最新 `uTap-*-arm64-release.apk` 安装到已 Root（KernelSU / Magisk / APatch）的 `arm64` Android 9+ 设备。

### 2. 开始抓包
1. 打开 **uTap**，授予 Root 与通知权限。
2. 点击顶部应用胶囊选择目标应用，点击 **开始**。
3. 探针就绪后（若开启自动冷重启）会自动重新打开目标应用；正常操作即可在 uTap 列表查看明文请求。
4. 如需在电脑大屏分析，点击顶部电脑图标开启 **电脑大屏协同**，在电脑浏览器打开局域网链接或执行提示中的 `adb forward` 命令即可。

---

## 本地构建与测试

环境要求：Android SDK 36、JDK 17 / 21；如需重新编译原生 Go / BPF 适配器，另需 Go 1.25+ 与带 BPF 后端的 `clang`。

```sh
# 1. 可选：重新编译原生 arm64 uprobe 适配器
native/apk-uprobes/build.sh

# 2. 运行单元测试、Lint 并打包 APK
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease --console=plain

# 3. 安装并启动
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.utap/.MainActivity
```

> 如需在 GitHub Actions 发版时使用自定义正式签名证书，在仓库 **Settings → Secrets and variables → Actions** 中配置 `UTAP_KEYSTORE_BASE64`、`UTAP_KEYSTORE_PASSWORD`、`UTAP_KEY_ALIAS`、`UTAP_KEY_PASSWORD` 即可（未配置时 Release 工作流会自动回退为默认签名以便直接安装）。

---

## 已知边界

* 仅捕获已挂载公开 SSL API（`SSL_read / SSL_write / SSL_read_ex / SSL_write_ex`）的 TLS 明文，暂不覆盖 **QUIC / HTTP/3**、静态链接/剥离符号库（如部分 Cronet / Flutter 内置栈）、Go TLS 及独立隔离 UID 进程。
* 单次 SSL 调用最多捕获 192 KB（分 8 段），每方向正文保留上限 512 KB、原始帧 64 KB、解压上限 1 MB，内存保留上限 2,000 条 / 48 MB，触发截断会在记录中明确标注。
* 暂不支持 WebSocket 帧解码与 `CONNECT/101` 协议升级；部分 ROM 锁屏后台冻结策略可能导致熄屏期间接收暂停（本工具不修改全局 SELinux 或系统省电策略）。

详细验证记录见 [docs/VALIDATION.md](docs/VALIDATION.md)，交互设计说明见 [docs/INTERACTION.md](docs/INTERACTION.md)。
