# uTap

**Android 原生 Root eBPF 免证书 TLS 抓包工具**（uprobe + Tap）。

无需安装系统 CA 证书、不占用 VPN 槽位（不与代理软件冲突）、不向目标进程注入 Frida，通过内置 **eCapture + 自有 arm64 APK Uprobe 探针** 直接旁路捕获应用 TLS 明文，在手机上即可完成筛选、解码、编辑重发，并支持一键联动电脑浏览器大屏分析。

> 原项目名 `NetGuard`（已更名为 `uTap`，包名 `dev.utap`，避免与知名 Android 无 Root 防火墙重名）。真实 eBPF 捕获，无任何演示/伪造数据。

---

## 核心特性（0.5.0）

### 1. 免证书、免解包的 Root eBPF 采集
* **按应用 UID 精准捕获**：支持选择已安装应用（含真实名称、包名与图标，受限 ROM 下自动走 Root 包清单后备），同时覆盖同 UID 的主进程和子进程。
* **自有 APK Uprobe 引擎（`native/apk-uprobes`）**：不再靠文件名猜库，直接扫描 APK 内未压缩的 `arm64-v8a` ELF 与进程动态映射，利用 `ZIP 数据偏移 + ELF PT_LOAD` 原地挂载 `SSL_read / SSL_write / SSL_read_ex / SSL_write_ex` 以及 `SSL_new / SSL_free`，兼容无 `/sys/kernel/btf/vmlinux` 的 non-CO-RE 内核。
* **就绪后自动冷重启目标应用**：开始抓包或运行中可一键冷重启目标应用（`am force-stop` + 自动拉起），重新建立干净的 TLS 连接，避免中途捕获导致 HTTP/2 HPACK 动态表缺失。

### 2. 完整协议重组与多类型预览
* **HTTP/2 & HTTP/1.1 重组**：按 `PID + SSL 指针 + 生命周期` 隔离连接、按方向维护 HPACK 动态表并按 `stream` 关联请求/响应；支持 HTTP/1 分片头、chunked 编码与真实请求耗时 `durationMs` 统计。
* **高上限正文与解码**：单方向正文保留上限 **512 KB**，自动解压 **gzip / deflate / Brotli**（上限 **1 MB**）；支持 JSON 可折叠树（一键展开 2 层、点击叶子复制值）、XML 缩进、图片、表单、Multipart、JSON Lines、SSE、gRPC 与无 schema Protobuf 字段预览，以及禁用 JS/外网的 HTML/SVG 离线渲染。
* **本地编解码工具箱**：内置 JSON / Base64 / URL / Hex / Gzip / Brotli / Protobuf 链式转换，全部数据留在设备本地。

### 3. 手机高效交互 + 编辑重发 + 电脑大屏协同
* **高密度移动交互**：单卡紧凑控制条（应用胶囊、冷重启、启停、耗时、已挂载 TLS 库计数）、域名多选/排除（含子域名边界匹配）、内容类型/状态码/方法/协议/异常组合筛选；流量排行与应用列表支持点击直跳筛选；通知栏实时显示条数并支持快捷清空。
* **原生请求编辑重发（Replay）**：详情页顶栏一键复制 cURL / URL 或打开编辑重发弹窗，修改 Method / URL / Headers / Body 后由本机直接发出（不自动隐藏重定向）并对比状态码与响应正文。
* **标准 HAR 1.2 导出 & 电脑大屏协同（Web Inspector）**：支持导出标准 `.har`（直接拖入 Chrome DevTools / Charles / Proxyman / Reqable）与 uTap JSON；内置零依赖本地 HTTP 服务（带 6 位随机访问口令），支持同 Wi-Fi 浏览器直连或 `adb forward` 在电脑大屏实时三栏查包、搜索、复制 cURL 和下载 HAR。

---

## 快速使用

1. 安装 Debug APK 并打开 **uTap**，授予 Root（KernelSU / Magisk / APatch）与通知权限。
2. 在抓包页点击应用胶囊选择目标应用（或在「设置」中按需开关「就绪后自动冷重启目标应用」）。
3. 点击 **开始**，等待探针挂载就绪；操作目标应用即可实时看到抓包记录。
4. 点击顶部电脑图标开启 **电脑大屏协同**，按提示在电脑浏览器打开局域网地址或执行 `adb forward` 命令即可大屏分析。

选择「全部应用」运行中可使用「自检」发送真实 `https://example.com/?utap-...` 请求验证 eBPF 链路。

---

## 构建与测试

环境要求：Android SDK 36、JDK 17 / 21；如需重新编译原生 BPF/Go 适配器，还需 `clang`（BPF 后端）与 Go 1.25+。

```sh
# 可选：重新编译 arm64 原生 uprobe 适配器（若未改动 bpf/tls.c 可直接用 Go 编译）
native/apk-uprobes/build.sh

# 构建 APK、运行单元测试与 Lint
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug --console=plain

# 安装并启动
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.utap/.MainActivity
```

最低支持 Android 9（API 28），打包 `arm64-v8a` 引擎（内置 eCapture v2.11.0，校验脚本见 [scripts/fetch-ecapture.py](scripts/fetch-ecapture.py)）。

---

## 验证状态与已知边界

* **真机实测记录**：详见 [docs/VALIDATION.md](docs/VALIDATION.md)（已在小米 23046RP50C / Android 17 / Linux 5.10.237 / KernelSU 无 BTF 内核上实测验证系统 HTTPS 及 Bilibili HTTP/2 + Brotli + gRPC 抓取；0.5.0 新增的冷重启、Replay、HAR 1.2 与电脑协同面板已通过 39 项单元测试与 Lint，待接入真机做端到端交互验收）。
* **已知边界**：
  * 仅捕获已挂载公开 SSL API 的 TLS 明文，暂不覆盖 **QUIC / HTTP/3**、静态链接/剥离符号库（如部分 Cronet / Flutter 内置栈）、Go TLS 及独立隔离 UID 进程。
  * 每条 TLS 调用最多捕获 192 KB（最多 8 段），每方向正文保留上限 512 KB、原始帧 64 KB、解压上限 1 MB，内存保留上限 2,000 条 / 48 MB，超出部分明确标注截断。
  * 暂不支持 WebSocket 帧解码与 `CONNECT/101` 协议升级；部分国产 ROM 锁屏后台冻结策略可能导致熄屏期间接收暂停（本工具不修改全局 SELinux 或系统省电策略）。

---

## 目录说明

* `native/apk-uprobes`：自有 arm64 BPF 探针与 Go 连接适配器
* `app/src/main/java/dev/utap/data`：流重组（`TlsStreamParser`）、HPACK 解码、正文预览、HAR 1.2 导出、请求重发与 Web Inspector 服务
* `app/src/main/java/dev/utap/ui`：Jetpack Compose / Material 3 界面与交互
* `docs/`：交互设计、真机验证记录与手测步骤（[docs/INTERACTION.md](docs/INTERACTION.md) · [docs/MANUAL_TEST.md](docs/MANUAL_TEST.md)）
