# W05 A09 · 诊断宿主装配 Feedback

## Application 端口与 W06 调用

- `ElymBotApplication.diagnosticService` 提供唯一诊断入口；W06 从「常见问题」右上角取得该 service。`state` 是 `StateFlow<AndroidDiagnosticServiceState>`，含最近本地 `snapshot` 与智能诊断状态。
- 本地调用为 `refreshLocalSnapshot()`、`hasConfiguredTextModel()`、`createExport(symptom)`、`createShareIntent(handle)`、`saveZipTo(handle, destination)`、`createIssueUri(issuePage, title, handle)` 和 `releaseExport(handle)`。预检、模型可用性读取及导出均不调用模型。
- 只有显式用户操作调用 `runSmartDiagnostics(symptom)`。它从当前文本模型配置选择已配置且有凭据的模型，使用与 Agent 相同的 `ModelGateway` 发起一次无工具文本请求；请求只含新采集的脱敏状态、用户自愿填写并脱敏的现象和静态精简知识提示。未知问题要求回答「目前无法判断」。
- `ElymBotApplication.backgroundSettingsHost` 是修复目标对应的系统设置入口。`DiagnosticCheckResult.repairTarget` 可为 `BackgroundSettings(action)`、`OpenPlatforms` 或 `OpenSession(sessionId)`；W06 应直接消费该 target，不另建第二套映射。打开会话前按现有导航规则确认目标仍存在。
- 分享 URI 的接收方可能异步读取 ZIP。SAF 保存完成后可以释放 `DiagnosticExportHandle`；分享场景须等接收方完成读取后再调用 `releaseExport(handle)`，不能在发送 Intent 后立即释放。

## 真实快照与未知值

- 构建信息来自当前 `BuildConfig` 和 Android API。Alpha 摘要带 `versionCode`；Stable 只保留主版本；未知 release channel 不伪装成任一频道。
- 本地检查读取系统通知权限、应用通知开关、静默前台服务渠道、电池优化、应用后台限制、厂商自启动、guest 子进程限制，以及主会话实际平台投影和 Agent 当前 `executionSnapshots`。权限、后台限制、电池与平台失败映射至现有可解析设置动作或对应平台页。
- 会话汇总只计当前实时状态流中的运行/停止中、暂停与等待回答；空闲总数、历史失败总数及积压输入数没有安全聚合 API，保留 `null`。平台状态未授权、未完成恢复或某个插件不可观察时不报零；核心契约没有“重试中”阶段，因此 `retryingCount` 为未知。
- 日志只读取固定码、有界轮转记录。只有日志实际记录了崩溃或缓存清理事件时才统计其数量/时间。没有各缓存持有者的非破坏性可回收量/保护量汇总 API，两个字节指标保持未知，不通过调用清理来探测。
- 快照与报告不读取聊天消息、历史、工具参数/结果、模型提示或凭据。`OpenSession` 的本地路由 ID 不进入 Markdown、Issue 正文或模型请求。

## 图装配与缓存

- Application 仍只创建一个 `JsonlSessionHistoryStore`、Repository、`ElymBotSessionService` 和 `OpenAiCompatibleModelGateway`。智能诊断复用同一个 Gateway，但独立于 Agent 历史及工具循环。
- Application 创建一个 `ToolResultFileStore`，以既有 `filesDir` 根目录和 Repository 会话存在性检查构造；同一个实例通过 `toolResultFileStore` 参数给 SessionService 与诊断导出服务。首次本地诊断/导出前，导出服务将此实例及诊断日志、ZIP、容器日志、PRoot 临时目录 owner 注册到同一个 `CacheCleanupCoordinator`。注册串行且幂等。
- 诊断本地快照与 ZIP 读取轮转日志均持有资源租约。该图只注册实际 owner，不执行清理。缓存数量缺少持有者的非破坏性测量端口，因此保留未知状态。

## 修改范围

- `app/src/main/kotlin/com/elymbot/android/ElymBotApplication.kt`
- `app/src/main/kotlin/com/elymbot/android/diagnostics/AndroidDiagnosticService.kt`
- `app/src/main/kotlin/com/elymbot/android/diagnostics/AndroidDiagnosticExportService.kt`
- `app/src/main/kotlin/com/elymbot/android/diagnostics/AndroidDiagnosticSnapshotProvider.kt`
- `app/src/main/kotlin/com/elymbot/android/diagnostics/DiagnosticReport.kt`
- `app/src/test/kotlin/com/elymbot/android/diagnostics/DiagnosticPipelineTest.kt`
- `app/src/test/kotlin/com/elymbot/android/diagnostics/DiagnosticSnapshotProjectionTest.kt`
- `docs/work/T03-会话运行可靠性与诊断/feedback/W05-A09-诊断宿主装配-feedback.md`

没有修改 W02/W03 归属文件、MainActivity 或 Compose 页面；W03 的工具结果 store/owner 实现作为既有 API 使用。

## 定向验证

| 检查 | 命令或方法 | 级别 | 实际结果 |
| --- | --- | --- | --- |
| A09 diagnostics pipeline 与快照投影 | `$env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; .\gradlew.bat :app:testDebugUnitTest --offline --no-daemon --console=plain --tests com.elymbot.android.diagnostics.DiagnosticPipelineTest --tests com.elymbot.android.diagnostics.DiagnosticSnapshotProjectionTest` | Windows PowerShell、仓库 Gradle Wrapper、Android SDK；JVM 合成测试 | `BUILD SUCCESSFUL`；Pipeline 30/30、Snapshot projection 4/4，共 34/34。App Kotlin 与单测 Kotlin 均编译通过。 |

测试覆盖无模型与空白模型不请求 Gateway、预检和导出不请求 Gateway、显式智能诊断只发一个无工具文本请求、脱敏与报告输出边界、当前快照/未知值投影、稳定修复 target、Alpha/Stable 版本摘要、固定日志统计与缓存租约/导出事务。没有执行 Android instrumentation、ADB 或设备验收；SAF/FileProvider 的真实系统交互仍待 W06 接线后按整包验收。
