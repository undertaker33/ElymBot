# W05 A09 · 缓存统计与安全清理 Feedback

## 改动

- `CacheCleanupCoordinator` 增加只读 `inspectAll()` 与 owner usage 结果。检查、清理和资源租约使用同一把 coordinator mutex；检查异常返回 `usage = null, failed = true`，owner 未提供安全测量时返回 `usage = null, failed = false`，取消继续向上传播。
- owner 的 `Items` 计数由 owner 定义；日志和导出 owner 按各自管理的文件计数，分享 marker 与 ZIP 分别计数，PRoot 按临时目录计数。字节数只汇总真实可测量的受管文件；不能安全归类时保持未知。
- 新增 `AndroidCacheSettingsHost`，以注入的 owner 注册回调初始化既有 owner，再将检查或清理交给 coordinator；注册回调在进入 coordinator 锁前执行，入口切换到 IO 调度器。检查不调用清理。
- 诊断 ZIP owner 对有效分享标记、活动 writer 与 coordinator 租约所保护的归档做统计并复用同一分类执行清理。不能安全读取的符号链接或非普通文件保持未知；符号链接导出目录不进入枚举或清理。
- 运行日志 owner 始终保护当前接收日志；读租约保护当前和轮转文件，轮转日志中存在近期崩溃记录时也保留。容器日志 owner 在生产者活动时保护当前文件，读租约期间保护两份日志；其他可回收轮转按相同分类计数与清理。
- PRoot inspect 只检查现有候选与 marker，不创建文件、不打开或获取 OS 文件锁、不改动磁盘。只有无有效 owner 临时目录时返回零；存在候选时返回未知，因为不能通过非侵入检查区分活动锁与可清理目录。实际删除仍由原清理器核验路径、符号链接和 OS 文件锁。

## Owner 范围与未接能力

- 现有诊断注册路径包含 `ToolResultFileStore`、运行日志、诊断导出、容器日志和 PRoot 临时目录。此改动没有新增 owner 或假造统计值。
- `ToolResultFileStore` 由 W03 持有且当前没有 inspect 实现，沿用默认未知结果。当前诊断注册没有媒体、可重建下载或目录索引统计 owner；这些项目没有写成零，也没有在本 slice 扩大到其他 owner。
- `PROCESS_CRASH_RECORDED` 已有事件类型和快照投影，但静态搜索未找到生产记录调用点。本实现只在轮转日志里确实读到该事件时保护它，没有新增 crash hook。
- `AndroidCacheSettingsHost` 目前只有实现和 JVM 测试引用；本 slice 没有修改 `ElymBotApplication`、AppGraph、Settings 页面或 W06 UI，故还没有生产用户入口。后续 Settings 接线应复用同一个 coordinator 与实际 owner 注册回调。

## 定向验证

以下 JVM selectors 已在 Windows、仓库 Gradle Wrapper 与本地 Android SDK 环境运行：

```powershell
$env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
.\gradlew.bat :app:testDebugUnitTest --offline --no-daemon --console=plain `
  --tests com.elymbot.android.diagnostics.AndroidCacheSettingsHostTest `
  --tests com.elymbot.android.diagnostics.DiagnosticPipelineTest `
  --tests com.elymbot.android.diagnostics.DiagnosticExportLifecycleTest `
  --tests com.elymbot.android.runtime.container.ProotGuestProcessTest
```

| 测试类 | 结果 |
| --- | --- |
| `AndroidCacheSettingsHostTest` | 2/2 通过 |
| `DiagnosticPipelineTest` | 31/31 通过 |
| `DiagnosticExportLifecycleTest` | 4/4 通过 |
| `ProotGuestProcessTest` | 3/3 通过 |
| 合计 | 40/40 通过；`BUILD SUCCESSFUL`。App 与单测 Kotlin 编译通过。 |

覆盖 host 注册先于 coordinator 锁且 inspect 不清理、未知与检查失败区分、当前及崩溃日志保护、容器生产者与读取租约保护、分享 ZIP 与 pinned 导出只读测量且不改文件、PRoot inspect 不改变目录并保留 OS 锁清理语义。首次运行因未设置 SDK 环境变量未进入构建；按上面的命令设置 SDK 后通过。修复导出目录 `List<File>` 推断问题和文件计数断言后，完整 selector 集复跑通过。

## 本轮静态核对

| 检查 | 结果 |
| --- | --- |
| Source allowlist 与现有改动 | 仅修改缓存 coordinator、host、诊断导出 owner、两类日志 owner、PRoot owner，以及上述四个定向测试；新增本 Feedback。未改 AppGraph、Settings UI、W03/W06 或其他 owner 文件。 |
| 只读检查与保护 | 静态检查确认 owner inspect 不写盘；PRoot 不探测 OS 锁；活动 writer/share/read lease、正在接收的当前日志、活动容器与崩溃记录保留。 |
| Android instrumentation、ADB、Git 写入及网络 | 未执行。 |
