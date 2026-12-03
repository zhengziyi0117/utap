# 0.2.0 真机验证

日期：2026-11-15。设备：Xiaomi 23046RP50C / liuqin，arm64-v8a，Android 17，Linux 5.10.237-Fuutao，KernelSU。没有 `/sys/kernel/btf/vmlinux`，使用 non-CO-RE。

最终构建 `assembleDebug / testDebugUnitTest / lintDebug` 成功，8 项测试通过，Lint 0 错误、10 个依赖版本更新提示。停止后状态回到 IDLE，并确认 eCapture 和 APK 探针进程全部退出；重启后继续捕获。

[最终真机界面：Bilibili 请求](screenshots/bilibili-real-device.png)。

## 已定位并修复

- 0.1.0 未携带 eCapture 二进制；0.2.0 随 APK 安装 v2.11.0 arm64，引擎在 nativeLibraryDir 中执行。
- 旧版 JSON 事件假设不适用于当前 eCapture；改为 eCaptureQ 官方 Protobuf WebSocket。
- 原来只匹配旧版 module ready 日志；现在同时等待探针 ready 和 WebSocket ready。
- 新版 WebSocket 要求 Origin；已补正确 Origin，修复 HTTP 403。
- 新版默认 Android 探针曾回退到旧版；按实际 Android 版本明确选择 boringssl_a_17。
- 当前设备无 BTF，自动使用 non-CO-RE。
- 原 Activity.onStop 会停止抓包；改为应用级控制器和前台服务。
- Bilibili 从 split_config.arm64_v8a.apk 直接映射自带 TLS 库，系统 Conscrypt 探针不覆盖；新增 ZIP/ELF 文件偏移适配器复用 eCapture 现有 BPF 程序。
- eBPF comm 是线程名；新增 Root procfs PID / UID 清单及 PackageManager 应用归属，不再将线程名作为应用名。

## 真实网络验证

`发送测试请求`仅通过 HttpsURLConnection 发出网络请求，没有直接创建记录。唯一标记在 eBPF 明文事件中重新被捕获，证明请求到事件的链路实际可用。

可复现验证（已安装 debug APK）：

```sh
python3 scripts/verify-device.py --serial <设备序列号> --background \
  --evidence docs/evidence/real-capture-background.json
```

此脚本通过受系统 DUMP 权限保护的 debug 入口操作会话，等待原生 ready，发送真实请求，检查模式为 ECAPTURE、唯一 GET 路径、HTTP 200 和 Example Domain 响应正文。证据仅保留测试进程的公共 example.com 流量。

## Bilibili

已安装应用：`com.bilibili.app.in` 6.8.0，UID 10311。

实际库：`split_config.arm64_v8a.apk!/lib/arm64-v8a/libssl.so`。

真机探针日志确认 4 个程序均在 8 个 CPU 上挂载：SSL_read 入口与返回偏移 `0x75341d8`，SSL_write 入口与返回偏移 `0x7534504`。

启动应用并下拉刷新后，快照包含 130 条 Bilibili 事件，其中 128 条识别为 HTTP/2；解析到 7 条 HTTP 200 和 1 条 HTTP 206 响应。可读请求包含：

- `POST api.bilibili.com/x/push/token`
- `POST cm.bilibili.com/cm/api/conversion/mobile/v2`

记录归属显示真实名称 `bilibili`、包名 `com.bilibili.app.in`、UID 10311 和系统应用图标。原始线程名独立保留。

最终安装版再次刷新，收到 70 条 Bilibili 事件（68 条 HTTP/2、6 条 HTTP 200）。本轮可读接口包括 `POST grpc.biliapi.net/bilibili.app.interface.v1.Search/DefaultWords`。汇总见 [最终 Bilibili 元数据证据](evidence/bilibili-final-summary.json)。

不保存 Bilibili 请求头、Cookie、用户标识或正文作为仓库证据；只保留汇总与不含 query 的接口路径。

## 限制

Bilibili 的后续 HPACK 动态表依赖、gRPC Protobuf 正文、跨事件分片未完整重组；对应记录显示协议帧和原始字节，不猜测域名。

当前小米系统在锁屏后会禁用唤醒锁并冻结事件接收，锁屏连续抓包测试未通过。切到桌面和 Bilibili 后的前台服务抓包已通过。


## 2026-11-15 · 0.3.0 连接重组与交互

### 自动检查
- `native/apk-uprobes/build.sh`：clang BPF 编译与 Go arm64 适配器构建通过。
- `:app:assembleDebug :app:testDebugUnitTest :app:lintDebug` 通过；23 项测试，0 失败 / 0 错误，lint 无错误。
- 新增覆盖：跨事件帧头、HEADERS + CONTINUATION、HPACK 跨 stream 动态表、连接隔离、中途开始、序号缺失、独立分片 preface、PUSH_PROMISE 目标流、HTTP/1 逐字节读取、chunked 分片、gzip / Brotli / gRPC / Protobuf / 解压上限、转换与 cURL 引号。

### 原生通道
- 自有 arm64 BPF 程序采集 PID、TID、UID、SSL 指针、生命周期、方向与顺序，避免依赖上游线程 UUID 作为连接身份。
- 本机内核拒绝大于上限的 per-CPU scratch map，并要求明确的长度掩码。调整为每段 24 KB、每调用最多 8 段，经过真机 verifier 校验并接收到真实字节。
- 挂载 SSL_new / SSL_free，扫描 APK 全部未压缩 arm64 ELF 及独立映射 `.so`，包含 `_ex` API；指定应用时预挂载其安装 APK，eCapture 与连接探针同时使用目标 UID。

### 真实流量
- 系统 HTTPS：后台访问 example.com 的随机标记请求、HTTP 200 和 Example Domain 正文均由 eBPF 捕获，按 HTTP/1 连接关联，证据 `docs/evidence/v3-self-background.json`，仅包含公开自检流量。
- Bilibili 第一次连接重组验证：130 条记录，其中 124 条 HTTP/2 关联请求与响应，响应原始正文 637,739 bytes。
- 指定 Bilibili 后，捕获的 2,000 条旧式事件 UID 全部为 10311，NetGuard 同时产生的自检请求未进入列表。该轮暴露出 HTTP/1 逐字节读取造成碎片刷屏的问题，随后增加 HTTP/1 重组。
- HTTP/1 修复后的新一轮：117 条报文，113 条 HTTP/2、4 条 HTTP/1.1；HTTP/2 全部关联请求与响应，全部属于目标 UID 10311，响应原始正文 1,468,395 bytes，未出现上下文警告。37 条响应展示 gRPC / Protobuf 字段预览。
- 对本轮真实响应发现的 Brotli 压缩增加支持；超出正文保留上限、解压失败仍明确标注，不伪造可读结果。
- 真机测试中还发现软键盘遮挡转换操作，已将工具操作固定在底部并在转换后收起键盘。

### 测试范围
- 自动操作为启动 / 重开 Bilibili、刷新和本地自检；没有发送聊天、评论或进行购买。
- 当前小米锁屏冻结问题未解决；本轮不宣称锁屏连续捕获。
- 不承诺 QUIC / HTTP/3、隐藏符号或静态 TLS 库、另一隔离 UID、无限正文、完整业务 Protobuf schema。
- 手动验收步骤在 `docs/MANUAL_TEST.md`；提醒方式和后续工作要求在根目录 `AGENTS.md`。

- 应用选择额外兼容检查：QUERY_ALL_PACKAGES 已授予，但当前系统/应用环境的 `getInstalledPackages` 与 `getInstalledApplications` 均仅返回自身（各 1 条）；按已知包名检查 Bilibili 的 INTERNET 权限返回 GRANTED。增加 Root `cmd package list packages -U` 后备，再使用 PackageManager 获取真实图标、名称、UID；没有修改全局应用可见性设置。

- 最终跨 CPU 顺序处理：按连接 / 方向的序号暂存并等待最多 250 ms，按各连接顺序归并输出；未知 TLS 片段合并到该连接与方向的一条记录，减少碎片刷屏。最终运行统计保存在 `docs/evidence/v3-bilibili-summary.json`，不包含 Cookie、token、完整查询参数或私人正文。
- 真机 UI 点击通过：工具页 JSON 格式化、Base64 编码（键盘展开时可点转换）；Root 后备应用选择；报文响应 JSON、Hex、Base64、连接及 stream 信息。

### 最终交付样本
- 最后一次受控抓取：146 条 Bilibili 报文，142 条 HTTP/2 + 4 条 HTTP/1.1；142 条 HTTP/2 全部关联请求与响应，HTTP 200 共 145 条，另 1 条 HTTP 301。
- 全部记录为目标 UID 10311；保留响应原始正文 1,643,742 bytes。36 条 gRPC 消息预览，21 条 Brotli 响应，Brotli 预览解压失败 0 条；该轮记录无解码上下文告警。正文保留上限仍按截断字段标记，不宣称无限正文。
- 停止后 `ps` 检查 eCapture 与连接适配器均退出。23 项单元测试通过，lint 0 错误、10 条依赖/工具链更新提示。
- 最终独立排除验证：Bilibili 目标 UID 模式下，NetGuard 实际 HTTPS 返回 200；检查 146 条保留记录（未触及 2,000 条上限），全部 UID 10311，无 NetGuard 或随机标记自检请求。证据 `docs/evidence/v3-uid-filter.json`。
- 最新 APK 已覆盖安装为 0.3.0。交付时停止采集并保留已抓取报文，真机详情显示 HTTP/2 + Brotli JSON 响应。截图 `docs/screenshots/v3-http2-brotli-response.png` 仅为公开报时接口，未包含请求 Cookie / token。


## 2026-11-16 · 0.4.0 当前状态

- `:app:assembleDebug :app:testDebugUnitTest :app:lintDebug` 通过，35 项测试，0 失败。新增覆盖域名边界 / IDN / 端口规范化、组合筛选、正文类型识别、charset/BOM、表单重复值、Multipart、XML 外部实体拒绝、JSON Lines 和 SSE。
- 0.4.0 初次安装的真实 Bilibili 抓取：118 条记录，15 个域名，115 条 HTTP/2、3 条 HTTP/1.1，响应包含 JSON、gRPC、HTML、文本、AVIF 图片；仅汇总统计，不上传原始报文。
- 本地 HTTPS 回归服务器及 debug 请求入口已实现，但十种响应的真机端到端回归尚未完成；应用私有证书写入步骤未成功，随后设备断开。服务器已停止；未修改系统 CA、全局信任或省电设置。
- 最新预览 / 域名组合交互、图片解码、HTML/SVG 离线渲染及筛选结果导出仍待真机验收。不得将单元测试视为这些交互已通过。


## 2026-11-28 · 0.5.0 交互减负、性能与协同升级

### 自动检查
- `:app:assembleDebug :app:testDebugUnitTest :app:lintDebug` 通过，0 编译警告，0 lint 错误。
- 新增单元测试覆盖：
  - `TlsStreamParserTest.recordsDurationAndRetainsLargeBodiesUpTo512KB`：HTTP/2 真实耗时 `durationMs` 计算及 120 KB 大正文无截断完整保留（上限由 64 KB 升至 512 KB，解压上限由 256 KB 升至 1 MB）。
  - `HarExporterTest`：标准 HAR 1.2 输出、HTTP/2 伪头过滤、查询参数、文本与图片 Base64 编码。
  - `WebInspectorServerTest`：6 位随机口令鉴权（未授权 401）、`/health`、`/api/packets`、`/api/packet`（含 cURL）、`/api/har` 下载与 `POST /api/clear`。
  - `PacketReplayTest`：从捕获报文提取可重放请求、过滤伪头/逐跳头，以及向本地回环服务真实发送 POST 并校验响应与非法协议拦截。

### 未通过 / 待真机验收项
- 当前 `adb devices` 未检测到已连接真机，以下真机交互与 Root 行为尚未在真机上完成端到端验收：
  - 一键冷重启目标应用（`am force-stop` + 拉起）与「就绪后自动冷重启」链路；
  - 手机端开启「电脑大屏协同（Web Inspector）」后经局域网 Wi-Fi 与 `adb forward` 在电脑浏览器实时查包与下载 HAR；
  - 通知栏实时条数更新与「清空」快捷操作、高流量下的批刷流畅度与详情页编辑重发真实外网接口。


## 2026-11-29 · Material 3（莫奈取色 / 图标 / 分析合并）、HTTP/2 采集修复与 OkHttp 重发升级

### 自动验证
- **原生 eBPF 适配器**：使用 NDK clang + Go arm64 重新构建 [tls_bpf.o](file:///Users/ziyizheng/Other/vibe/utap/native/apk-uprobes/tls_bpf.o) 与 [libapkprobes.so](file:///Users/ziyizheng/Other/vibe/utap/app/src/main/jniLibs/arm64-v8a/libapkprobes.so) 通过（`0` CO-RE 重定位，最大直接栈偏移 `104` 字节，`go vet ./...` 通过）。新增 `SSL_set_tlsext_host_name` / `SSL_ctrl` SNI 事件、`--libdir` 预挂载与启动期 250ms 快速轮询。
- **全量构建 / 单测 / Lint**：`:app:clean :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` 全部通过；71 项 JUnit 单元测试 0 失败、0 跳过；Kotlin/Compose 0 编译警告；Lint 0 错误、9 条警告（均为既有依赖版本更新提示，已消除 `mipmap-anydpi-v26` 冗余目录警告）。
- **测试覆盖新增**：
  - HTTP/2：`ALTSVC` / `ORIGIN` / `PRIORITY_UPDATE` 及未知扩展帧跳过不破坏 HPACK、24 字节独立 preface、对向 `SETTINGS_HEADER_TABLE_SIZE` / `SETTINGS_MAX_FRAME_SIZE` 同步、活跃连接访问序 LRU 保活、连接中途部分 HPACK 静态/字面量头解码（不跨连接猜测）、`host` 头与同连接 TLS SNI 回退。
  - OkHttp 重发：文本与 Base64 二进制/Protobuf 字节模式、解压后剥离 `Content-Encoding` 与 HTTP/2 逐跳头、`:scheme: http`、强制 HTTP/1.1 与自动 H2/H1 协议切换、重定向开关、本地 TLS 1.3 回环验证与 cURL 导出。
  - 外观与分析合并：包名/应用名精确筛选、合并分析页统计口径（HTTP/2 占比、耗时均值、异常去重、响应优先类型分组）与筛选状态恢复；WCAG AA 对比度校核（回退配色最低 4.99:1，动态配色语义前景色最低 5.47:1）。

### 未通过 / 待真机验收项
- 当前多次检查 `adb devices` 均无已连接设备，以下项目尚未在真机完成端到端验收：
  - Linux 5.10 真机 eBPF verifier 加载新版 `tls_bpf.o`（含 `SSL_set_tlsext_host_name` / `SSL_ctrl` SNI 探针）及真实目标应用 HTTP/2 采集效果（确认「未知目标」明显收敛）；
  - Android 12+ 壁纸变更时的莫奈动态取色与 Android 13+ 桌面主题图标（`<monochrome>`）渲染效果；
  - 合并后的「分析」页在手机/平板宽屏下的双栏布局、点击条目跳转筛选与 OkHttp 界面编辑/新建重发真实外网接口。

## 2026-11-29 · 0.6.1 抓包实况通知

- `:app:testDebugUnitTest :app:lintDebug :app:assembleRelease :app:assembleDebug` 全部通过。77 项单测全部通过，0 跳过，0 编译警告。Lint 0 错误，仅有 9 条依赖版本提示。
- 新增 6 项 JVM 测试覆盖默认关闭自动冷重启、厂商识别、胶囊计数边界、HyperOS 模板与 JSON 转义、挂载提示，以及条数不变时的字节摘要。
- 本机 API 36.0 SDK 支持 `setShortCriticalText`。抓包服务使用标准 `android.requestPromotedOngoing` extra 请求提升。HyperOS 同时发送 `param_v2.param_island` 与图标，Flyme 同时发送胶囊参数。[Android Live Updates](https://developer.android.com/develop/ui/views/notifications/live-update) · [小米超级岛开发指南](https://dev.mi.com/xiaomihyperos/documentation/detail?pId=2131)
- 两个 APK 均已核对版本 `0.6.1 (7)`、实况通知权限和启动图标的 `monochrome` 图层。`apksigner verify` 均通过，本地 Release 使用项目回退的 Android Debug 证书。测试提醒广播仅存在于 Debug 包。
- `adb devices` 设备列表为空，未安装或发声。待真机确认默认启动行为、实况授权状态刷新、各厂商实际升岛与撤岛、静音计时及统计更新，以及桌面莫奈图标效果。

## 2026-11-30 · 0.6.2 抓包页交互

- 指定的 `:app:testDebugUnitTest :app:lintDebug :app:assembleRelease :app:assembleDebug` 全部通过。79 项单测通过，0 失败、0 跳过。新增两项验证域名归并、组内顺序、最近请求排序，以及筛选后的组总字节和异常标记。
- Kotlin / Compose 编译警告为 0。Lint 为 0 错误、9 条既有版本提示，其中 8 条为依赖更新、1 条为 Gradle 更新。
- Debug 和 Release APK 均已核对为 `0.6.2 (8)`，签名校验通过。本地 Release 使用项目回退的 Android Debug 证书。测试提醒广播仅见于 Debug 清单。
- `adb devices -l` 设备列表为空，未安装或发声。顶栏选应用、悬浮按钮启停真实抓包、域名展开、长按触感与菜单操作仍待真机验收。

## 2026-12-03 · 0.7.0 对标 ProxyPin 全面能力与 UI 升级（Milestone 1–4，不含在线改包）

### 自动验证
- **全量构建 / 单测 / Lint**：`./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease :app:assembleDebug --console=plain` 全部通过；**162 项 JUnit 单元测试全部通过**（0 失败、0 跳过，较 0.6.2 的 79 项新增 83 项）；Lint 与 Release `lintVitalRelease` 均 **0 错误、9 条既有依赖版本提示**（0 新增警告）。Debug (`73 MB`) 与 Release (`55 MB`) APK 均已核对为 `0.7.0 (9)`，确认 Release 清单不含任何 debug/test 广播入口。
- **新增核心模块与单元测试覆盖**：
  - **Milestone 1（数据持久化与抓包列表体验）**：`HarImporter`（HAR 1.2 / uTap JSON / 收藏 JSON 双向导入）、`CaptureHistoryStore`（原子落盘历史会话与 7 天 / 30 天 / 永久自动归档清理）、`FavoritesStore`（收藏夹与 JSON 导入导出）、`HighlightRules`（5 色关键词/正则高亮 + 单行标色 + 已读变灰）、`RequestFilter`（正则/大小写/耗时与状态码区间）；Compose UI 新增「全部请求 / 域名列表」双击回顶分段切换、HTTP 方法彩色徽章、响应类型标签、异步缓存图片缩略图、多选批量导出/删除与 AMOLED 纯黑模式。
  - **Milestone 2（Inspector 详情、Diff 与自动解密）**：`CookieParser`（结构化 `Cookie` / `Set-Cookie` 独立 Tab）、`CodeGenerator`（cURL / Python `requests` / JS `fetch` / Kotlin `OkHttp` / Raw HTTP）、`TextDiff`（LCS 逐行对比，用于列表双包 Diff、Replay 原包响应 Diff 与工具箱文本 Diff）、`RequestCrypto`（纯查看层 AES-128/192/256 CBC/ECB/GCM、PKCS7/ZeroPadding、前缀 IV 与 JSON 字段路径自动解密，不改包）；详情页支持上下跳转/正则查找、自动换行、系统分享、单条 HAR 导出与正文附件另存。
  - **Milestone 3（分组工具箱、Composer 升级与画中画）**：`CurlParser`（剪贴板自动识别导入 cURL）、`ToolboxEngine`（分组 12 项工具：HTTP 构造器、真实 OkHttp WebSocket 收发客户端、定时重放任务、链式编解码、文本 Diff、AES、Hash/HMAC、JWT、时间戳、正则测试、Unicode、二维码生成）、`ReplayScheduler`（可暂停/恢复/取消的批量定时重放）、Composer URL↔Query Params 双向同步与表单键值编辑，以及 Android PiP 实时抓包悬浮小窗（兼容 API 31+ `setAutoEnterEnabled` 与 `setSourceRectHint`）。
  - **Milestone 4（WebSocket 旁路帧解码、Root 非 MITM 域名拦截与 Web Inspector 2.0）**：`WebSocketFrameParser` + `TlsStreamParser`（HTTP `101 Upgrade: websocket` 后 RFC 6455 双向帧解码与详情时间线 Tab）、`DomainBlockManager`（独立 `UTAP_BLOCK` iptables/ip6tables 链，按目标 UID 作用域、强制豁免回环与私有局域网段、停止抓包自动清理）、`QrCodeEncoder`（纯 Kotlin ISO/IEC 18004 V1–V10 ECC-M 二维码，12 组参考矩阵 SHA-256 校验通过）与 Web Inspector 2.0（筛选导出 HAR/JSON、浏览器端触发重发、多语言代码/Cookies/WebSocket 展示与局域网扫码直连）。

### 未通过 / 待真机验收项
- 本轮多次检查 `adb devices -l` 均无已连接设备，未安装 APK 也未触发测试提醒发声。以下交互与 Root/内核行为需连接真机后实测验收：
  - 真实目标应用 eBPF 捕获下验证 HTTP `101` 升级后的 WebSocket 双向明文帧解码与时间线展示；
  - Root 环境下开启「域名拦截屏蔽」验证 `UTAP_BLOCK` 链对目标 UID 生效及停止抓包/关闭开关后彻底清理；
  - 抓包列表双 Tab、图片缩略图、5 色高亮/多选 Diff、AMOLED 纯黑模式与 Android 画中画（PiP）自动/手动切换；
  - 历史会话保存/回看、导入外部 `.har`（含 ProxyPin / Chrome 导出）、收藏夹与 AES 自动解密规则实测；
  - 电脑大屏协同扫码直连与网页端筛选导出 HAR / 远程重发。
