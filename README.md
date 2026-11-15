# NetGuard 0.4.0

Android 原生 Root eBPF TLS 抓包工具，Kotlin + Compose + Material 3。真实数据捕获，无演示记录。

## 0.4.0 观察与预览

- 域名多选、排除和包含子域名，详情页一键只看 / 排除该域名。
- 按内容类型、状态码、方法、协议组合筛选，选择搜索范围和排序；筛选条件跨导航和旋转保留，导出当前匹配结果。
- JSON 树、XML 格式化、图片、表单 / Multipart、JSON Lines、SSE，以及 HTML / SVG 离线渲染；可手动覆盖识别类型。渲染禁用 JavaScript、外部网络和文件访问，GIF 只预览首帧。
- 请求头默认折叠，正文支持 Content-Type charset / BOM，保留原始 Hex 与 Base64。

当前构建、35 项单元测试和 lint 已通过。新增预览与筛选的完整真机交互验收尚未完成；下面的详细真机数据为 0.3.0 采集通道验证记录，不代表新增视图均已验收。[设计与参考](docs/INTERACTION.md) · [待验收步骤](docs/MANUAL_TEST.md)。

## 已验证的采集能力（0.3.0）

- **指定应用**：开始前选择已安装应用，在 eCapture 和自有探针中按 UID 过滤，包含同 UID 的主进程和子进程。按真实名称、包名和图标识别应用。普通安装列表受限制时，使用已授权 Root 的系统包清单作后备。
- **HTTP/2 解码**：按 PID + SSL 指针 + SSL 生命周期区分连接，按方向维护 HPACK 动态表，跨 TLS 事件重组帧、HEADERS / CONTINUATION，按 stream 关联请求和响应，汇集 DATA 正文。
- **HTTP/1 重组**：支持碎片头、Content-Length、chunked 和顺序关联，避免逐字节读取变成几千条记录。
- **报文预览**：请求 / 响应 / 原始 / 信息页签；正文自动 JSON 格式化、gzip / deflate / Brotli 解压、表单解码；gRPC 消息及无 schema Protobuf 字段预览；文本、Hex、Base64、查找、复制 URL / cURL。
- **本地解析工具**：JSON、Base64、URL、Hex、gzip、Brotli 和 Protobuf，结果可作为下一步输入。所有转换留在设备上。
- **操作**：压缩顶部区域、固定搜索和筛选、暂停显示、列表正文摘要开关，宽屏检查器与窄屏详情抽屉。
- **捕获范围**：不再按 ssl / crypto / net 文件名猜测；扫描 APK 内和进程映射的独立 arm64 ELF，支持导出的 SSL_read / SSL_write / SSL_read_ex / SSL_write_ex，并挂载 SSL_new / SSL_free 区分生命周期。

## 真机验证与手测

当前设备：小米 23046RP50C，Android 17、Linux 5.10.237、KernelSU、无内核 BTF。已验证系统 HTTPS 与 Bilibili 国际版 `com.bilibili.app.in` 6.8.0。

最终受控抓取保留 146 条 Bilibili 报文，其中 142 条 HTTP/2 全部关联请求和响应，取得约 1.64 MB 响应正文；21 条 Brotli 响应均成功预览。应用过滤验证所有记录均为目标 UID，NetGuard 同时发出的请求被排除。详细结果与本轮最终数据见 [验证记录](docs/VALIDATION.md)。

[HTTP/2 + Brotli 真机截图](docs/screenshots/v3-http2-brotli-response.png) · [手动验收步骤](docs/MANUAL_TEST.md) · [开发与测试约定](AGENTS.md)。需要用户手测时，先完成自动检查和安装，再通过 debug 入口让手机发出提示音、振动，在对话中通知测试。

## 使用

1. 打开 NetGuard，授予 Root 与通知权限。
2. 抓包页选择应用，点击开始，等探针和通道就绪。
3. 开始捕获后再打开目标应用、刷新或操作。连接中途开始可能缺少 HPACK 历史，需重新打开应用建立新连接。
4. 点记录查看请求和响应，切换正文视图或打开工具。眼睛按钮开启列表摘要；暂停按钮只暂停显示，采集继续。
5. 停止后可以换应用。导出 JSON 包含保留记录和原始 Base64；请妥善保存明文。

选择全部应用时可点击链路自检：实际请求 `https://example.com/?<随机标记>` 并检查 eBPF 返回，不向列表插入假数据。

## 构建

需要 Android SDK 36、JDK 17 / 21；原生适配器还需 clang（BPF 后端）与 Go 1.25+：

```sh
native/apk-uprobes/build.sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug --console=plain
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.netguard/.MainActivity
```

最低 Android 9 / API 28，打包 arm64 引擎；当前只在上述设备验证。内置 eCapture v2.11.0，获取和 SHA-256 校验脚本：`python3 scripts/fetch-ecapture.py`。

## 数据链路

eCapture 负责启动系统 TLS 探针并提供运行状态。连接适配器内嵌自有 arm64 BPF 程序，挂载公开 SSL API，通过 perf 缓冲输出有连接身份、顺序、UID 的真实字节。APK 中的库使用 ZIP 数据偏移 + ELF PT_LOAD 偏移挂载，无需解包到目标应用或修改应用。上游 WebSocket 明文仅排空、不重复进列表；正式记录来自连接通道。

Kotlin 按连接 / 方向解码协议，再按 stream 或 HTTP/1 顺序关联；缺片、未知压缩表和截断明确标记，不借用其他连接上下文。应用身份由采集的真实 UID 与 PackageManager 决定。

## 边界

- 仅捕获已挂载 SSL API 的 TLS 明文，无法保证设备的全部网络流量。QUIC / HTTP/3、静态或隐藏符号、自定义 TLS ABI、Go TLS 等尚未支持；隔离进程若使用另一 UID，不包含在当前应用 UID 筛选内。
- 自动扫描新增映射约每秒一次；指定应用的安装 APK 在启动时预挂载。无法挂载的库及启动失败在日志中显示。
- 中途捕获、perf 丢事件、超长调用截断会破坏 HTTP/2 上下文；显示提示，保留可取得的原始数据。PUSH_PROMISE 已有重组单测，当前真实目标流量未覆盖该分支；复杂协议升级仍需继续验证。
- 每条 SSL 调用最多捕获 192 KB，分为最多 8 段；每方向正文保留 64 KB、原始帧最多 32 KB。最多 2,000 条记录，同时按文本和 Base64 长度限制约 24 MB 留存。解压上限 256 KB；超出或不完整会提示。
- Protobuf 无 schema 只能显示字段编号和 wire 类型，不能还原业务字段名称。
- HTTP/1 close-delimited 响应可能没有“完成”标记；不支持 WebSocket 会话解码、HTTP/1 CONNECT/101 后的协议升级。
- 前台服务可在切换应用后持续工作；本机小米系统锁屏会冻结接收，锁屏连续捕获仍未通过验证。不修改全局 SELinux 或省电策略。
- 使用本机接收时间显示，内核时间戳单独导出。包可见性只用于应用选择和识别，不上传应用清单。明文只在内存或用户导出文件；debug 有 DUMP 权限保护的 ADB 检查和提醒入口，release 不包含这些入口。

源码：`native/apk-uprobes` 为原生采集；`data/TlsStreamParser.kt` 为流重组；`BodyInspection.kt` 为预览 / 工具；`ui` 为 Compose 界面。许可证随 APK 存放在 assets/licenses。
