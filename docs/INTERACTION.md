# 0.3.0 交互方向

视觉：保持 Material 3 的浅色工作台、蓝色主操作和紧凑列表，减少顶部统计的占用。
内容：抓包与应用选择放在主工作区顶部；固定搜索和筛选；列表承载摘要；侧栏/抽屉承载请求、响应、原始数据和连接信息；工具独立导航并可从报文打开。
交互：导航淡入淡出；列表更新保持已有条目位置并提供暂停显示；宽屏选中行与右侧检查器同步。动画服务于定位，不增加装饰动效。

# 0.4.0 域名观察与多类型预览

视觉：沿用 Material 3 的紧凑请求列表和单一蓝色操作；正文先于可折叠请求头，减少查看正文前的滚动。
内容：主列表固定域名入口和组合筛选；详情页保留请求 / 响应 / 原始 / 信息，预览自动识别并可手动选择类型；JSON 树、图片、参数结构视图在正文区域展示。
交互：列表重排沿用 animateItem；详情一键聚焦或排除域名；导航与过滤条件分离，切换导航、旋转屏幕不清除筛选；导出当前匹配结果。

参考：
- [Charles 请求与响应](https://www.charlesproxy.com/documentation/using-charles/requests-responses/)：域名结构、JSON/XML/表单等正文视图。
- [Proxyman Content Filter](https://proxyman.com/docs/basic-features/content-filter)：组合域名、状态、类型、方法及搜索范围。
- [HTTP Toolkit Body Cards](https://httptoolkit.com/docs/reference/view-page/#body-cards)：自动识别和手动选择正文视图、原始数据与解码内容的区分。

本轮取舍：实现多域名观察/排除、子域名边界匹配和正文查看；不添加断点、重放、代理证书和响应修改功能。筛选只控制显示及导出，不改变 Root 的应用采集范围。
