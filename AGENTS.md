# NetGuard 开发与真机测试约定

## 产品与数据
- 原生 Android / Kotlin / Compose / Material 3，真实 Root eBPF 捕获优先。
- 禁止用生成记录、演示模式、伪造成功状态替代真实抓包验证。
- 应用名称用 UID / PackageManager 解析，线程名仅作诊断字段。
- HTTP/2 按真实 TLS 连接、方向维护 HPACK 状态，按 stream 重组。不得把不同连接的动态表混用。
- 原始数据、解码失败、截断、丢事件均应明确保留或提示，不承诺全协议覆盖。

## 工作方式
- 先完成可自动验证的修改、构建、单元测试和真机检查，再请用户手测。
- 用户已授权通过 ADB 自动安装、操作当前手机、产生测试流量；无需重复询问。
- 每次改变采集或解析逻辑，运行相关测试及 assembleDebug / lintDebug；操作真机前用 adb devices 确认设备。
- 不修改全局 SELinux / Root / 省电策略，不发送消息、不购买、不更改其他应用账户设置。
- 记录测试结论与未通过项到 docs/VALIDATION.md；截图和证据不得包含 Cookie、token、账号等敏感正文。

## 请用户测试
- 用户要求：需要手动测试时，直接操控手机发出声音，然后在对话中明确说明“需要你测试”，列出简短的操作步骤和预期结果。
- 优先用 debug 专用、受 android.permission.DUMP 保护的测试提醒广播播放短提示音并振动；保持用户当前音量，不强行解除静音或调整系统音量。
- 提醒前先覆盖安装最新 APK，启动到待测界面，确认引擎无启动错误。不要把用户测试当作自动检查的替代品。
- 如设备断开或静音导致声音不可确认，直接说明事实，并在对话中通知；不宣称已听到声音。
- debug 验证和发声入口不能进入 release 构建。

## 构建
```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug --console=plain
adb -s 816aef4e install -r app/build/outputs/apk/debug/app-debug.apk
```
原生适配器：见 native/apk-uprobes/build.sh；编译后须重新构建 APK。
