# W06 · Android 界面与交互 Feedback

## 轮次 1 · 基线 `00bec63`（接口前置映射、A11 入口核对、A12 资源审计与 A13 独立转场）

### 实际结果

- **W01–W05 接口前置映射（等待契约放行，本期未写生产占位或假数据）**：对照 [任务书](../T03-会话运行可靠性与诊断.md)、[Spec](../T03-会话运行可靠性与诊断-spec.md) 与 [高保真原型](../ElymBot_T03_高保真原型.html)，梳理了 T03.14 / T03.15 全部受影响 UI 页面在现有源码中的锚点与所需宿主状态/操作端口（见下方映射表）。
- **A11 聊天时间分组前置核对（暂缓实施）**：核查 `app/src/main/kotlin/com/elymbot/android/ui/ElymBotUiService.kt`（L164–190）与 `app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`（L4900–4913），`ChatMessage` 当前不含消息发送时间戳字段，`Conversation` 亦无向上分页加载历史入口。遵循不引入无真实调用方/占位实现的约束，A11 视觉组件与时间分组接入待 W02 补齐 `ChatMessage` 真实发送时刻与尾分页端口后实施。
- **A12 英文资源覆盖率审计（按条件延后英文入口）**：全量核对 `app/src/main/res/values/*.xml`（5 份文件）与 `app/src/main/res/values-en/*.xml`（2 份文件）：
  - 默认资源共 609 条 `<string>`、7 条 `<plurals>`；英文资源共 408 条 `<string>`、2 条 `<plurals>`（无孤立英文键，英文文件内无中文残留）。
  - 缺失英文译文共 201 条 `<string>`（含中文 186 条、无中文品牌/技术项 15 条，其中 `elym_http_issue` 使用全角中文括号）及 5 条含中文 `<plurals>`，**含中文缺口合计 191 条**，与 [Spec](../T03-会话运行可靠性与诊断-spec.md) 一致。
  - 按文件分布：`elymbot_ui_strings.xml` 缺 157 条 CJK 字符串 + 4 条 CJK plurals、`strings.xml` 缺 13 条、`elymbot_persona_tag_strings.xml` 缺 11 条 + 1 条 plurals、`elymbot_persona_form_strings.xml` 缺 3 条、`elymbot_chat_composer_strings.xml` 缺 2 条，覆盖人格页、人格表单与标签、聊天与输入栏、会话列表、检查点、模型配置、配置分类、设置核心项、关于页及通用按钮等全部主要页面，且 T03 新增表面将进一步增加词条。
  - 结论：未达到 A12「已有大部分页面译文且只需少量收尾」的交付条件，保留现有 `values-en/` 资源，本期不暴露设置页「语言」入口，记入后续补译回补。
- **A13 无外部依赖的现有转场缺口修复**：
  - 将定时任务详情提升为顶层路由 `Page.ScheduledTaskDetail`（`ElymBotApp.kt`、`ElymBotScheduledTasks.kt`），替代原先 `ScheduledTasksPage` 内 `selectedId` 局部无动画硬切换与局部 `BackHandler`；列表页与详情页进出统一复用 `ElymBotApp` 的 `AnimatedContent`（`NavTransitionKind.Forward` / `NavTransitionKind.Back`）和 `PredictiveBackHandler`，并用 `SaveableStateProvider` 保留列表筛选与滚动位置；同时移除 `scheduledTaskUiState` 流对 `current` 的重置依赖，避免退场过渡期间闪烁加载条。
  - 修复 `Destination.depth` 与 `resolveNavTransitionKind`：`Page.Models` / `Page.Plugins` 从 `Page.Faq` 打开时 `depth` 为 `1 + backPages.size`（进入走 `Forward`、隐藏底栏），`Page.PluginDetail` / `Page.ScheduledTasks` / `Page.ScheduledTaskDetail` 深度严格递增，`AppSetup`（经 FAQ 进入）点击「开始聊天」走 `Forward` 而非 `Back`；`Destination.Saver` 支持 `ScheduledTaskDetail.taskId` 往返持久化。
  - 在 `ElymBotApp.kt` 中通过 `LifecycleStartEffect` 刷新 `ValueAnimator.areAnimatorsEnabled()`，避免用户切到系统设置开关动画后返回 App 时 `reducedMotion` 状态滞后。
  - 补齐 `QqDirectoryGroupMemberPickerSheet` 群列表与群成员钻取的 `AnimatedContent` 水平进出转场及 `BackHandler`（系统返回回到群列表而非直接关闭弹层），并以分组缓存结果避免退场时闪烁加载条；为 `ProbeDialog`（`ElymBotModels.kt`）、`CropDialog`（`PersonaForm.kt`）、`PersonaTagPicker`（`PersonaTagField.kt`）统一接入尊重 `LocalReducedMotion` 的 `elymDialogEnterMotion()`；为 `PluginDetailPage` 补齐 `LocalPageBodyMotion.current`。

### 改动文件

- `app/src/main/kotlin/com/elymbot/android/ui/ElymBotApp.kt`
- `app/src/main/kotlin/com/elymbot/android/ui/ElymBotScheduledTasks.kt`
- `app/src/main/kotlin/com/elymbot/android/ui/ElymBotMotion.kt`
- `app/src/main/kotlin/com/elymbot/android/ui/QqDirectoryPicker.kt`
- `app/src/main/kotlin/com/elymbot/android/ui/ElymBotModels.kt`
- `app/src/main/kotlin/com/elymbot/android/ui/PersonaForm.kt`
- `app/src/main/kotlin/com/elymbot/android/ui/PersonaTagField.kt`
- `app/src/main/kotlin/com/elymbot/android/ui/ElymBotPlugins.kt`
- `app/src/test/kotlin/com/elymbot/android/ui/NavigationTransitionTest.kt`
- `app/src/androidTest/kotlin/com/elymbot/android/TaskAndUpdateLifecycleTest.kt`
- `docs/work/T03-会话运行可靠性与诊断/feedback/W06-Android界面与交互-feedback.md`

### W01–W05 所需 UI 状态与操作契约映射（锚定当前源码）

| 目标页面 / 验收 | 当前源码锚点 | 所需只读状态 / 投影 | 所需操作端口 | 归属工作包 |
| --- | --- | --- | --- | --- |
| 聊天输入胶囊五态矩阵、顶栏运行态、同轮转向与压缩取消（A04/A05/A07） | `ElymBotUiService.kt:48-51, 164-176`；`ElymBotChat.kt:115, 216-229, 418-460`；`ChatComposer.kt:60-217` | 会话运行态枚举 `Idle / Running / Paused / WaitingAsk / Compacting`（替代仅 `generating: Boolean`），以及能否建点/回退/切换人格门禁标记 | `pause(sessionId)`、`resume(sessionId)`、`cancelCompaction(sessionId)`；运行/暂停态带草稿调用 `send` 触发同轮转向/恢复并转向；`stop(sessionId)` 在运行/暂停/等待问答态均可用 | W01（状态枚举与控制契约）、W02（`ElymBotUiService` 暴露与会话桥接） |
| 聊天连发失败共享错误块、重试积压与跳转模型配置（A01） | `ElymBotUiService.kt:50, 167-168`；`ElymBotChat.kt:370-381, 465-470` | `Conversation.issue` + 末尾积压未响应条数 `pendingRetryCount: Int`（或由 `Conversation` 投影）+ 是否缺少文本模型标识；用户消息先落盘后照常在列表中显示，不再用阻塞弹窗拦截发送 | `retry(sessionId)` 聚合积压一轮重发；缺模型时错误块提供返回主界面进入配置→模型的路由动作（`ElymBotApp.kt` 路由跳转） | W01/W02 |
| 聊天工具轨迹四态可折叠卡片、历史回看与产物回读（A07） | `ElymBotUiService.kt:169, 180-190`（仅 `toolProgressActive: Boolean`，无步骤模型）；`ElymBotChat.kt:332-346` | 脱敏工具轨迹项投影（归属轮次/位置、标题摘要、四态 `Running / Paused / Succeeded / Failed`、步骤列表：工具名、状态、精简入参/结果、可选大产物引用 `refId`） | 历史与实时轨迹同源投影；点击大产物引用调用只读受控回读接口 `readToolArtifactPreview(sessionId, refId)`（有界脱敏文本） | W01（事件/轨迹结构）、W02（JSONL 轨迹投影）、W03（受控大产物回读） |
| `/status` 卡片与纯文字双形态、`/compact` 补全与自定义指令名（A07） | `ElymBotUiService.kt:29, 134, 180-190, 246-248`；`ChatComposer.kt:80-87, 121-135`；`ElymBotSettings.kt:139-159`；`ChatMessages.kt:40-62` | `ChatCommand` 补齐 `Status("status")`、`Compact("compact")`；`ChatMessage` 支持结构化状态快照投影（运行态、已用/有效窗口、触发线/回落目标、计数来源 `Exact / Estimated / Unavailable`、压缩态、检查点摘要）及纯文字等价文本 | App 可写会话本地切换卡片/纯文字视图（纯 UI 局部态，只读会话固定纯文字）；`saveCommandNames` 覆盖新指令 | W01（指令枚举与状态快照模型）、W02（`ElymBotUiService` 投影与保存） |
| 定时任务状态卡（免确认直生效）与任务详情（A06） | `ElymBotUiService.kt:69-74, 189`；`ElymBotChat.kt:85-101, 333-335, 359-369, 472-503`；`ElymBotScheduledTasks.kt:222-263, 316-337` | 任务状态卡投影（标题、副标题/下次执行或变更摘要、`taskId`）；移除 `pendingConfirmations` 等待确认条与确认弹层 | 点击「查看」直接查看对应任务详情（沿用 `ScheduledTaskDetailPage` 或只读详情） | W03（移除确认门禁、产出状态卡结果）、W02（主会话历史投影） |
| 离线图片消息与聊天时间分组及历史分页（A03/A11） | `ElymBotUiService.kt:164-190`；`ElymBotChat.kt:306-346`；`ChatMessages.kt:65-182`；`ElymBotSessionService.kt:4900-4913` | `ChatMessage` 增加真实发送时刻 `sentAtEpochMillis: Long`（离线图仅以普通图片 `image: Uri?` 展示，严禁投影图片转述或原图路径）；`Conversation` 增加 `hasOlderMessages: Boolean` / `loadingOlderMessages: Boolean` | `loadOlderMessages(sessionId)` 向上加载历史页，保持锚点与时间组去重 | W02（JSONL 权威发送时刻与尾部分页）、W04（离线图附件规范化） |
| `配置 → 上下文` 真实有效窗口与自动压缩阈值（A07） | `ElymBotUiService.kt:26, 28, 53`；`ElymBotConfiguration.kt:57-86` | 只读 `ContextBudgetState`（当前文本模型有效输入窗口、工作预留、自动触发线、回落目标、是否为默认/按模型收紧来源） | 仅展示宿主真实计算结果（无原型「切换示例」占位按钮），保留时间感知开关 | W01（预算计算）、W02（按当前配置投影到 `ElymBotUiService`） |
| `配置 → 工具` 分组列表、逐场景收紧与插件实时停用态（A06） | `ElymBotConfiguration.kt:87-89`（当前为空态占位） | `ToolPoliciesState`：分为基础内建工具与插件工具，每项含工具 ID/名称/摘要、插件可用性（启用/停用/卸载）、四场景（App 主会话、绑定本人 QQ 私聊、其他私聊/群聊、定时触发）上限与当前用户收紧级别 | `updateToolScopePolicy(toolId, scope, level)` 仅允许收紧或禁用，插件停用时实时禁用编辑入口并显示停用态 | W03（统一工具权限与插件状态源）、W02（经 `ElymBotUiService` 暴露） |
| QQ 自动登录开关与运行/退避/熔断态（A08/A10） | `ElymBotUiService.kt:93-128, 377-403`；`ElymBotPlatforms.kt:568-730` | `QqPlatformSettingsUiState` 或平台配置增加 `autoLoginEnabled: Boolean` 及已保存登录态标识；`PlatformRuntimeState` 扩展退避恢复中（当前重试次数/上限）、熔断停机态、手动重试可用标记、心跳/连接摘要 | `setQqAutoLoginEnabled(sessionId, enabled)`（位于 QQ 一级页「接入规则」组内）；熔断态「手动重试」复用或调用 `startPlatform` / `reconnectPlatform` | W01（`PlatformRuntimeState` 扩展）、W04（QQ 登录态与退避熔断）、W02（`ElymBotUiService` 桥接） |
| 首次配置权限步、通知设置、后台运行与权限、存储与缓存（A08/A09） | `ElymBotHelp.kt:152-299`；`ElymBotSettings.kt:52-100`；`ElymBotPlatforms.kt:69-168`；`ElymBotApp.kt:74-89` | ① `AppGuideState` 增加权限步骤状态与跳过标记；② `NotificationSettingsState`（总开关、系统通知权限状态）；③ `BackgroundRuntimeState`（静默前台服务运行态、唤醒锁开关、通知/忽略电池优化/厂商后台/子进程限制真实状态）；④ `StorageCacheState`（总可清理字节、明细分类字节、受保护活跃资源列表、清理中状态） | ① `skipPermissionGuide()`、请求通知权限/电池优化系统 Intent；② `setMessageNotificationsEnabled(enabled)`、跳转系统通知渠道 Intent；③ `refreshBackgroundPermissions()`、`setWakeLockEnabled(enabled)`、各系统权限设置 Intent；④ `refreshStorageCache()`、`clearCleanableCache()` | W05（后台服务、权限探测、通知渠道、缓存统计与清理服务及宿主端口）、W02（如经 `ElymBotUiService` 汇聚） |
| 问题诊断三块与导出反馈（A09） | `ElymBotHelp.kt:78-139`（右上角尚无「问题诊断」入口）；`ElymBotApp.kt:74-89` | `DiagnosticsState`：① 本地状态检查项列表（标题、摘要、严重度、可选修复跳转目标 `FixTarget`）+ 最近采集时间；② 智能诊断输入草稿、是否配置可用模型、加载态、内联结论（摘要与步骤）；③ 导出包文件清单（脱敏文件名、字节大小）与总字节大小、导出中态 | `recollectDiagnostics()`、`runSmartDiagnostics(symptom)`（仅点击触发，隔离用户会话）、`previewDiagnosticFile(name)`、`saveDiagnosticZip(targetUri)`（SAF `CreateDocument`）、`shareDiagnosticZipIntent()`（FileProvider）、`buildDiagnosticMarkdownReport()`（剪贴板）、`buildPrefilledGitHubIssueIntent()`（浏览器） | W05（日志轮转、脱敏采集、隔离模型诊断与 ZIP/Markdown/Issue 导出编排） |
| 版本标识规则收敛（Alpha vs Stable）与通知直达路由（A08/T03.15） | `ElymBotAbout.kt:103-115, 164-182`；`AppUpdatePrompt.kt:113-120`；`MainActivity.kt:25-86` | `BuildConfig.RELEASE_CHANNEL` / `BuildConfig.DEBUG`（已存在，待与诊断摘要一致化：Stable 正式版 `formatFullVersionLabel` 仅显主版本不带 `versionCode`，Alpha 与 Debug 带对应后缀及 `versionCode`）；`MainActivity` 传入的冷/热启动目标 `sessionId` 路由事件 | `ElymBotApp` 消费 W05/MainActivity 传入的 `openSessionId` 事件直接导航至目标会话（冷/热启动） | W05（`MainActivity` 通知 Intent 解析与诊断版本摘要）、W06（`ElymBotAbout.kt` / `AppUpdatePrompt.kt` / `ElymBotApp.kt` 收口，并同步更新 `PlatformUiLogicTest.kt:194`） |

### 现有转场缺口源码位置清单

| 编号 | 位置 | 现状缺口 | 本期处理 |
| --- | --- | --- | --- |
| G1 | `ElymBotScheduledTasks.kt:48, 65-66, 97-177`；`ElymBotApp.kt:86, 598-600` | 定时任务列表与详情通过局部 `selectedId` + `key(selectedId)` 硬切，无进出转场且局部 `BackHandler` 绕过预测性返回 | **已修复**（提升为 `Page.ScheduledTaskDetail`，接入 `ElymBotApp` 统一转场与预测性返回） |
| G2 | `ElymBotApp.kt:110-124, 249-258` | 从 `Faq` 打开 `Models` / `Plugins` 时 `depth == 0` 导致前向跳转误播 `Back` 转场且误显底栏；`AppSetup`（经 FAQ）点「开始聊天」误播 `Back` | **已修复**（修正 `Destination.depth` 与 `resolveNavTransitionKind`，补充单测） |
| G3 | `ElymBotApp.kt:244` | `ValueAnimator.areAnimatorsEnabled()` 仅在重组时读取，切系统关闭动画后回到 App 未主动刷新 | **已修复**（`LifecycleStartEffect` 刷新系统动画开关） |
| G4 | `QqDirectoryPicker.kt:171-380` | `QqDirectoryGroupMemberPickerSheet` 群列表↔群成员切换无转场，且缺少返回群列表的 `BackHandler` | **已修复**（接入尊重 `LocalReducedMotion` 的 `AnimatedContent` 与 `BackHandler`） |
| G5 | `ElymBotModels.kt:226-237`、`PersonaForm.kt:161-185`、`PersonaTagField.kt:65-129` | 三个自定义 `Dialog` 无统一进场动效（`ElymDialog` 与 `ConfigHelpDialog` 已有） | **已修复**（提取 `elymDialogEnterMotion()` 统一接入并尊重 `LocalReducedMotion`） |
| G6 | `ElymBotPlugins.kt:687-695` | `PluginDetailPage` 滚动体未挂载 `LocalPageBodyMotion.current` | **已修复** |
| G7 | `ElymBotConfiguration.kt:52-90`、`ElymBotPlugins.kt:381-478`、`QqPolicyEditor.kt:318-552` | 页内分类/分段标签切换为直接 `when` 切换（涉及后续 T03.14 改造页或含 `LaunchedEffect` 校验回调） | 记录待后续结合 T03.14 改造与真机手感一并评估，本期不做风险重构 |
| G8 | 待新增的 T03 二级页（通知、后台运行与权限、存储与缓存、问题诊断） | 页面与宿主端口尚未交付 | 待 W05 契约交付后接入 `ElymBotApp` 的 `Page` 与统一转场 |

### 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.15`（A12 资源覆盖率审计） | PowerShell XML 遍历统计 `app/src/main/res/values/*.xml` 与 `values-en/*.xml` 键集与 CJK 分布（静态核对） | Windows 11 / PowerShell 5.1 | 默认 609 strings + 7 plurals；英文 408 strings + 2 plurals；缺失含中文 186 strings + 5 plurals（合计 191 条）及 15 条无中文键；确认本期延后英文入口 | `app/src/main/res/values/`、`app/src/main/res/values-en/` |
| `T03.14`（A11 入口核对） | 源码静态核对 `ElymBotUiService.ChatMessage` 与 `ElymBotSessionService.toChatMessage()` | 源码核对（基线 `00bec63`） | 确认当前无消息时间戳字段与历史尾分页接口，按约定暂缓 A11 生产接入 | `app/src/main/kotlin/com/elymbot/android/ui/ElymBotUiService.kt` |
| `T03.15`（A13 转场逻辑与路由往返） | `.\gradlew.bat :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin --console=plain`（JVM 自动化单测 + 仪器测试编译） | Gradle 9.9.1 / Kotlin 2.4.21 / JVM 17.0.17 / Windows 11 | `BUILD SUCCESSFUL`；`:app:testDebugUnitTest` 14 组 52 项全部通过（含新增 `NavigationTransitionTest` 4 项、现有 `PlatformUiLogicTest` 12 项），0 失败 0 跳过；`:app:compileDebugAndroidTestKotlin` 编译通过（含新增 `scheduledTasksListAndDetailNavigateInStandardAndReducedMotion`），改动文件 0 警告 | `app/src/test/kotlin/com/elymbot/android/ui/NavigationTransitionTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/TaskAndUpdateLifecycleTest.kt` |

### 限制与待验

- 本轮严格遵循不执行 ADB / 真机操作与不写入占位实现的约束：`TaskAndUpdateLifecycleTest.scheduledTasksListAndDetailNavigateInStandardAndReducedMotion` 已完成编译验证，真机动画观感、减少动效与系统关闭动画实测待 W07 集成后在设备复验。
- T03.14 聊天按钮矩阵、错误块、工具轨迹四态、`/status` 卡片/纯文字互转、`/compact`、任务状态卡、配置工具与上下文窗口、A11 聊天时间分组，以及 T03.15 QQ 自动登录开关、权限引导、通知、后台运行与权限、存储与缓存、问题诊断三块与导出、Alpha/Stable 版本标识收口，均等待 W01–W05 实际契约落地后分批接入并补齐仪器测试。

## 轮次 2 · 审阅修复与 A13 构建交付（基线 `00bec63` 隔离工作树）

### 审阅原因与实际修复

1. **异步建任务回调防错跳**：原 `ElymBotApp.kt` 中 `Page.ScheduledTasks` 的 `onOpenTask` 捕获了重组期静态布尔值 `current`，在 `model.perform`（`viewModelScope`）中延迟返回的 `ScheduledTaskActionResult.Saved` 若晚于用户离开列表页，可能直接覆盖当前新路由。已改为在回调执行时实时比对 `destination.key == screen.key`（与 `backFromScreen` 及 `Page.Sessions` 一致），并在 `ScheduledTasksPage` / `ScheduledTaskDetailPage` 中用 `rememberUpdatedState` 持有回调；在 `TaskAndUpdateLifecycleTest` 补充 `lateScheduledTaskCreateAfterLeavingListDoesNotOverrideCurrentDestination`（使用 `CompletableDeferred` 挂起创建请求，离开列表返回聊天后再完成返回，断言留在聊天页且未打开任务详情）。
2. **A13 收窄至页面级转场**：撤回轮次 1 对非页面级组件的改动（`QqDirectoryPicker.kt` 群/成员钻取与 `BackHandler`、`ElymBotModels.kt` 的 `ProbeDialog`、`PersonaForm.kt` 的 `CropDialog`、`PersonaTagField.kt` 的 `PersonaTagPicker` 及 `ElymBotMotion.kt` 新增的 `elymDialogEnterMotion`），上述 5 文件完全恢复至基线 `00bec63`。保留页面级转场与动效修复：`ElymBotApp.kt`（`Page.ScheduledTaskDetail`、FAQ 前向深度与转场方向、`LifecycleStartEffect` 刷新系统动画开关）、`ElymBotScheduledTasks.kt`、`ElymBotPlugins.kt`（`PluginDetailPage` 补齐 `LocalPageBodyMotion.current`）及 A13 相关测试。

### 收窄后改动文件

- `app/src/main/kotlin/com/elymbot/android/ui/ElymBotApp.kt`
- `app/src/main/kotlin/com/elymbot/android/ui/ElymBotScheduledTasks.kt`
- `app/src/main/kotlin/com/elymbot/android/ui/ElymBotPlugins.kt`
- `app/src/test/kotlin/com/elymbot/android/ui/NavigationTransitionTest.kt`
- `app/src/androidTest/kotlin/com/elymbot/android/TaskAndUpdateLifecycleTest.kt`
- `docs/work/T03-会话运行可靠性与诊断/feedback/W06-Android界面与交互-feedback.md`

### 验证与构建产物

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.15`（A13 页面转场逻辑与路由守卫） | `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest --console=plain`（JVM 单测 + Debug/AndroidTest 构建） | Gradle 9.9.1 / Kotlin 2.4.21 / JVM 17.0.17 / Windows 11 | `BUILD SUCCESSFUL`；`:app:testDebugUnitTest` 14 组 52 项全通过（`NavigationTransitionTest` 4 项、`PlatformUiLogicTest` 12 项，0 失败 0 跳过）；成功构建 `app-debug.apk`（`com.elymbot.android.debug`，`0.2.0-debug` / `versionCode=2`）与 `app-debug-androidTest.apk`（`com.elymbot.android.debug.test`），改动文件 0 警告 | `app/build/outputs/apk/debug/app-debug.apk`、`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`、`app/src/test/kotlin/com/elymbot/android/ui/NavigationTransitionTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/TaskAndUpdateLifecycleTest.kt` |

### 最短设备复验步骤（由总控在独立 Android 临时用户中执行）

- **自动化仪器测试（无需安装定时任务插件，均使用内存合成 `ElymBotUiService` 代理）**：
  - 安装 `app/build/outputs/apk/debug/app-debug.apk` 与 `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`，Runner 为 `androidx.test.runner.AndroidJUnitRunner`，执行类 `com.elymbot.android.TaskAndUpdateLifecycleTest` 下以下两项（可按需分别在系统默认动画开启与系统关闭动画 `animator_duration_scale=0` 下复跑）：
    1. `scheduledTasksListAndDetailNavigateInStandardAndReducedMotion`（同时覆盖 `MotionMode.STANDARD` 与 `MotionMode.REDUCED` 下的列表↔详情往返）
    2. `lateScheduledTaskCreateAfterLeavingListDoesNotOverrideCurrentDestination`（覆盖异步创建期间退出列表后不覆盖当前路由）
- **真机人工观感复验（Standard / Reduced / System-off）**：
  1. **标准动效（Standard）**：设置 → 动画效果选择「标准」，进入常见问题 → 打开模型配置/插件列表及返回确认前向进入与后向退出、底栏不误显；在安装/启用定时任务插件的会话中从「定时任务」进入任一「任务详情」并返回（含点击返回键与边缘预测性返回手势），确认进出转场与列表筛选/滚动状态保持正常。
  2. **减少动效（Reduced）**：设置 → 动画效果切换为「减少动效」，重复上述定时任务列表↔详情与 FAQ 子路由往返，确认无动画闪切且全部操作可用。
  3. **系统关闭动画（System-off）**：切回「标准」动效后，切到系统设置关闭动画（或将 `animator_duration_scale` 设为 `0`），直接切回已打开的 App（不杀进程），确认回到前台即生效无动画转场且操作完整；恢复系统动画后退出并清理临时用户。

## 轮次 3 · Android 16 真机仪器实测回执与测试隔离修复

### 真机实测记录与根因分析

- **实测环境与结果**：Android 16 ARM64 真机、独立临时用户（测后已清理并恢复），安装轮次 2 产出的 `0.2.0-debug`（`versionCode=2`）与测试包执行 `TaskAndUpdateLifecycleTest`（无生产数据）：
  - `lateScheduledTaskCreateAfterLeavingListDoesNotOverrideCurrentDestination`：**通过**（验证异步创建在离开列表后不会覆盖当前路由）。
  - `scheduledTasksListAndDetailNavigateInStandardAndReducedMotion`：**失败**（`TaskAndUpdateLifecycleTest.kt:483`，点击 `Test Persona` 后未找到内容描述为「聊天菜单」的节点）。
- **根因定位（测试夹具复用缺陷，非生产导航缺陷）**：
  - 原测试在单个 `MainActivity` 实例内通过 `for` 循环连续两次调用 `activity.setContent { ElymBotApp(..., motionMode = mode) }`。`ComponentActivity.setContent` 复用已有 `ComposeView`，第二轮（`REDUCED`）在同一组合槽位就地重组 `ElymBotApp`，导致 `rememberSaveable` 的 `destination` 沿用第一轮（`STANDARD`）结束时的 `Page.ScheduledTasks` 而未重置回 `Page.Gallery`。
  - `Page.ScheduledTasks` 顶部展示非可点击的 `owner` 文本（`Test Persona`），原断言 `onNodeWithText(persona.name).performClick()` 命中了该纯文本而非人格卡，停留在任务列表页，因而找不到聊天页的「聊天菜单」。
  - 此外，原合成 `ElymBotUiService` 未覆写 `conversation(sessionId)` 与 `appGuide`，易受 Room 异步首帧延迟影响。

### 实际修复（仅测试代码，生产代码与构建版本不变）

- 在 `app/src/androidTest/kotlin/com/elymbot/android/TaskAndUpdateLifecycleTest.kt` 中将双模式循环拆分为两个独立 `@Test`（各自获得全新 `MainActivity` 与干净 `SavedStateRegistry` / `ViewModelStore`），并由共享辅助函数执行带阶段标识的语义等待与断言：
  - `scheduledTasksListAndDetailNavigateInStandardMotion`
  - `scheduledTasksListAndDetailNavigateInReducedMotion`
- 三个 A13 仪器测试均补充 `key(service, ...)`、覆写 `conversation(sessionId) = flowOf(Conversation())` 与 `appGuide = flowOf(AppGuideState(AppGuideStatus.Skipped, ProbeStatus.Unknown))`，并用 `hasText(...) and hasClickAction()` 精确匹配人格卡与任务条目。
- 生产代码未改动；Debug 夹具版本保持基线 `0.2.0-debug`（`versionCode = 2`），下一基准版本 `0.3.0` 留待整包验收与 PR 前统一更新。

### 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.15`（A13 真机首测） | Android 16 ARM64 独立临时用户运行 `TaskAndUpdateLifecycleTest`（真机仪器测试，合成 `ElymBotUiService`） | Android 16 ARM64 / `0.2.0-debug` (`2`) | `lateScheduledTaskCreateAfterLeavingListDoesNotOverrideCurrentDestination` 通过；原合并用例在第二轮因复用同 Activity 状态失败 | `app/src/androidTest/kotlin/com/elymbot/android/TaskAndUpdateLifecycleTest.kt` |
| `T03.15`（A13 修复后重编与单测） | `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest --console=plain`（JVM 单测 + Debug/AndroidTest APK 重建） | Gradle 9.9.1 / Kotlin 2.4.21 / JVM 17.0.17 / Windows 11 | `BUILD SUCCESSFUL`；`:app:testDebugUnitTest` 52/52 通过（0 失败 0 跳过）；重建 `app-debug.apk` 与 `app-debug-androidTest.apk` 完成，0 警告 | `app/build/outputs/apk/debug/app-debug.apk`、`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |

### 限制与待验

- 拆分后的 `scheduledTasksListAndDetailNavigateInStandardMotion` 与 `scheduledTasksListAndDetailNavigateInReducedMotion` 已重新打包至 `app-debug-androidTest.apk`，待总控在 Android 16 真机独立临时用户中复跑确认通过，并结合系统关闭动画（`animator_duration_scale=0`）完成 A13 闭环。

## 轮次 4 · Android 16 真机复验通过记录（仅文档追加）

### 复验结果

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.15`（A13 真机仪器复验） | Android 16 ARM64 真机独立临时用户安装两份 Debug 产物并通过 `androidx.test.runner.AndroidJUnitRunner` 定向执行 `com.elymbot.android.TaskAndUpdateLifecycleTest` 下 3 项方法：`scheduledTasksListAndDetailNavigateInStandardMotion`、`scheduledTasksListAndDetailNavigateInReducedMotion`、`lateScheduledTaskCreateAfterLeavingListDoesNotOverrideCurrentDestination`（真机仪器测试，合成任务与 `ElymBotUiService` 夹具） | Android 16 ARM64 / `0.2.0-debug` (`versionCode = 2`) | `OK (3 tests)`，耗时 `16.555s`；测后已确认切回原用户并删除临时用户。产物 SHA-256：`app-debug.apk` `27532C0F52A6F76023BB95A2887459BE95A62339D42D3D04256331A2F3632386`；`app-debug-androidTest.apk` `A2667D4F230FB380833B90652BF5E8C2F7AD1D8C0D0D08E6A9E60B6F03DE0653` | `app/src/androidTest/kotlin/com/elymbot/android/TaskAndUpdateLifecycleTest.kt`、`app/build/outputs/apk/debug/app-debug.apk`、`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |

### 限制与待验

- 本轮真机通过基于合成任务与 `ElymBotUiService` 夹具，验证了标准动效、减少动效下的列表↔详情往返及离开列表后异步创建不覆盖当前路由（此前轮次 3 因共享组合夹具导致的失败已修正并保留原记录）。
- 完整定时任务插件真实入口流程、预测性返回手势观感及系统全局关闭动画（`animator_duration_scale=0`）真机复验仍待后续集成与实机验收闭合。

## 轮次 5 · 版本展示收口、接口可用性复核与 A11 接入规格（基线 `442d3e0`）

### 实际结果

- **已确认版本展示表面缺口修复（仅使用现有 `About` / `AppUpdatePrompt` 运行时构建数据，未改动构建版本号与 `ElymBotUiService.kt`，无假数据）**：
  - 按 `BuildConfig.RELEASE_CHANNEL` 频道规则修复 `ElymBotAbout.kt` 中的 `formatFullVersionLabel` 与 `formatUpdateCandidateVersionLabel`：Stable 频道（仓库同时随 Stable 交付 Release 与 Debug APK）在关于页「版本号」行、更新弹窗当前版本与新版本候选中均仅展示主版本（如 `0.2.0` / `0.3.0`，不附带 `-debug` 或 `($versionCode)`）；Alpha 频道保留实际完整 `versionName` 与 `($versionCode)`（如 `0.3.0-alpha.1 (4)`、`0.3.0-alpha.1-debug (4)`、`0.3.0-alpha.2 (5)`）。同时 `shortDisplayVersion` 与相关格式化函数兼容规范化可选前导 `v`/`V`，确保关于页主版本胶囊严格展示 `v<base>`（如 `v0.2.0` / `v0.3.0`）。
  - 抽取共享运行时包信息读取入口 `InstalledVersionInfo` / `rememberInstalledVersionInfo()` / `Context.installedVersionInfo()` 及纯函数 `resolveCurrentVersionLabel(...)`：修复 `AppUpdatePrompt` 在 `AppUpdateUiStatus.Checking` 阶段两个问题——① 原先直接传原始 `update.installedVersionName` 导致格式与关于页不一致；② `AppHostManagementUiService.checkForAppUpdate()` 进入 `Checking` 时重置 `AppUpdateState()`（`installedVersionName = null`），导致检查期间版本消失。现在 `AppUpdatePrompt` 在 `Checking`、`UpdateAvailable`、`UpToDate` 及异常提示四态均优先使用 `update` 携带的已安装版本并在缺失时回退到同一运行时 `PackageManager` 包信息，与关于页「版本号」行完全一致。
- **当前签出（`442d3e0`）可用接口核对与范围收敛**：
  - 逐项核查 `ElymBotUiService.kt` 与 `442d3e0` 新增提交（W01 `9f04dd1`/`a3529ae`/`5df9634`/`6d6c1d8`、W02 `b832c12`、W04 `da47806`/`16eee19`、W05 `711571f`）：上述后端/底座模块均尚未桥接到 `ElymBotUiService.kt`（仅 `executionSnapshots` 暴露了只读运行/终态快照，无暂停/恢复/转向/压缩控制端口）。遵循不在缺失真实接口时编写占位 UI 或修改 `ElymBotUiService.kt` 的约束，本批仅落地上述已无阻塞的版本展示修复与测试。
  - **A12 状态复核**：`git diff --stat 00bec63..HEAD -- app/src/main/res` 显示 `values/` 与 `values-en/` 无任何变动，含中文英文缺口仍为 191 条（186 `<string>` + 5 `<plurals>`），未满足交付条件，维持本期不新增语言入口。
  - **A13 回归验证**：`NavigationTransitionTest`（4 项）随本批 `:app:testDebugUnitTest` 回归全通过，`TaskAndUpdateLifecycleTest` 3 项 A13 用例随 `:app:assembleDebugAndroidTest` 正常编译打包。

### 改动文件

- `app/src/main/kotlin/com/elymbot/android/ui/ElymBotAbout.kt`
- `app/src/main/kotlin/com/elymbot/android/ui/AppUpdatePrompt.kt`
- `app/src/test/kotlin/com/elymbot/android/ui/PlatformUiLogicTest.kt`
- `app/src/androidTest/kotlin/com/elymbot/android/AboutSettingsTest.kt`
- `app/src/androidTest/kotlin/com/elymbot/android/TaskAndUpdateLifecycleTest.kt`
- `docs/work/T03-会话运行可靠性与诊断/feedback/W06-Android界面与交互-feedback.md`

### A11 聊天时间分组就绪接入规格（待 `ChatMessage.timestampEpochMillis: Long?` 合入本工作树即编码）

- **依赖契约**：`ChatMessage.timestampEpochMillis: Long?`（W02 在主共享仓已有未提交实现，本工作树 `442d3e0` 尚未带入；本批不改动 `ElymBotUiService.kt` 也不伪造时间戳）及后续尾部分页端口（`Conversation.hasOlderMessages: Boolean`、`Conversation.loadingOlderMessages: Boolean`、`ElymBotUiService.loadOlderMessages(sessionId: String)`）。
- **分组阈值与边界规则**：
  - 按 `conversation.messages` 顺序扫描；首条带非空 `timestampEpochMillis` 且非 `localReceipt` 的消息开启首组并在其上方显示时间标签。
  - 相邻可分组消息满足以下任一条件即开启新组并显示标签：① 时间间隔严格大于 5 分钟（`|currentTs - prevTs| > 300_000L` ms，精确 `5m 00s` 不拆分、`5m 01s` 拆分）；② 按设备本地时区 `ZoneId.systemDefault()` 跨越日历日（`currentDate != prevDate`，即使间隔不足 5 分钟如 `23:58` → `00:01` 也新起一组）。
- **可空与特殊条目行为**：
  - `timestampEpochMillis == null`（含无权威时间戳的本地回执、占位消息或历史缺省条目）及 `localReceipt == true` 不显示时间标签，**禁止**以当前系统时间兜底，且**不重置** `lastTimestampEpochMillis`，保证跨越本地回执的相邻真实消息仍按真实间隔判定。
- **日历格式（设备本地时区，24 小时 `HH:mm`，精确到分钟，全部经 `res/values/` 资源化）**：
  - 当天（`msgDate == nowDate`）：`HH:mm`（如 `14:05`）。
  - 昨天（`daysBetween == 1`）：`昨天 HH:mm`。
  - 近期 2–6 天（`daysBetween in 2..6`）：`星期X HH:mm`（如 `星期三 09:42`）。
  - 同年更早（`msgDate.year == nowDate.year` 且 `daysBetween > 6`，或同年未来日期）：`M月d日 HH:mm`（如 `11月28日 20:15`）。
  - 跨年（`msgDate.year != nowDate.year`）：`yyyy年M月d日 HH:mm`（如 `2025年12月31日 23:59`）。
- **分组渲染与分页合并防重**：
  - 不使用独立可变分隔项；由纯函数对当前完整 `conversation.messages` 计算每条消息的 `timeHeader: String?`，直接在对应 `LazyColumn` 消息项（`key = { it.id }`）内部顶部居中渲染（`11.sp`、`Muted`）。
  - 向上加载上一页（`loadOlderMessages`）在列表头部合并后自动重算新旧页衔接边界：衔接间隔 `≤ 5` 分钟且同日时原页首标签自动消除，超过阈值或跨日时保留，杜绝重复标签；加载前记录首可见项 `message.id` 与像素偏移并在头部插入后锚定恢复滚动位置。
- **就绪测试清单**：JVM 单测覆盖 `300_000L` vs `300_001L` 阈值、跨午夜 `< 5` 分钟、5 档日历格式边界、可空/`localReceipt` 穿插、页首合并去重；Compose 仪器测试验证标签仅出现在每组首条上方且分页无重复。

### 仍需宿主补齐的精确 UI 契约清单（未在本签出 `ElymBotUiService.kt` 中出现）

| 能力域 | 现有状态（`442d3e0`） | 仍需在 `ElymBotUiService.kt` / 宿主补齐的精确 API | 归属 |
| --- | --- | --- | --- |
| 聊天控制与五态输入胶囊（A01/A04/A05/A07） | `Conversation` 仅含 `generating: Boolean`、`toolProgressActive: Boolean`；`executionSnapshots` 仅发运行/终态快照；缺模型仍在 `send()` 抛异常 | `Conversation`（或独立流）增加运行态枚举 `Idle / Running / Paused / WaitingAsk / Compacting`、`pendingRetryCount: Int`、`canMutateSessionState: Boolean`；新增 `pause(sessionId)`、`resume(sessionId)`、`cancelCompaction(sessionId)`；支持运行/暂停/等待问答态 `send` 转向或作答，以及缺模型先落盘再投影 `Conversation.issue = MainModelMissing` | W01 / W02 |
| 工具轨迹、`/status`、`/compact`、上下文窗口与工具权限（A06/A07） | `ChatCommand` 仅 5 项（缺 `Status`/`Compact`）；`Configuration → Context` 仅 `timeAwarenessEnabled`；`Tools` 为空 | 脱敏工具轨迹项列表（四态 `Running / Paused / Succeeded / Failed`、步骤摘要、`artifactRefId`）与 `readToolArtifactPreview(sessionId, refId)`；`ChatCommand.Status` / `Compact` 与 `ChatMessage` 结构化状态快照（支持卡片↔纯文字互转）；只读 `ContextBudgetUiState`（有效窗口/预留/触发线/回落目标）；`ToolPoliciesUiState`（内建/插件分组、停用态、四场景上限与当前级别）及 `updateToolScopePolicy(toolId, scope, level)`；定时任务移除 `pendingConfirmations` 确认门禁 | W01 / W02 / W03 |
| 聊天时间与历史分页（A11） | `ChatMessage` 无时间戳字段；`Conversation` 无尾部分页 | `ChatMessage.timestampEpochMillis: Long?`；`Conversation.hasOlderMessages: Boolean`、`loadingOlderMessages: Boolean` 与 `loadOlderMessages(sessionId)` | W02 |
| QQ 自动登录开关与退避/熔断态（A08/A10） | `core/`（`QqAutoLoginSettingsHandle`）与 `plugins/qq`（`16eee19`）已落地，但未桥接到 `ElymBotUiService.kt` | `QqPlatformSettingsUiState` 增加 `autoLogin: QqAutoLoginSettingsSnapshot?`（或独立流）与 `updateQqAutoLogin(sessionId, expectedRevision, enabled): QqAutoLoginUiResult`；`PlatformRuntimeState` 后续补齐退避重试计数与熔断停机态 | W02 / W04 |
| 首次权限引导、通知、后台运行与权限（A08） | `AppGuideState` 仅模型/工具探测；无通知/后台状态或动作端口 | `AppGuideState` 增加权限步骤状态与 `skipPermissionGuide()`；`NotificationSettingsState`（总开关、系统权限）+ `setMessageNotificationsEnabled(enabled)` + 系统渠道设置 Intent；`BackgroundRuntimeState`（前台服务态、唤醒锁、通知/电池优化/厂商后台/子进程限制状态）+ `refreshBackgroundPermissions()`、`setWakeLockEnabled(enabled)` 与对应系统设置 Intent；`MainActivity` → `ElymBotApp` 通知点击目标 `openSessionId` 路由事件 | W05 / W02 |
| 存储缓存与问题诊断（A09） | `app/.../diagnostics/*` 底层类已提交（`711571f`），未接入 `ElymBotApplication` / `ElymBotUiService` | `storageCache: Flow<StorageCacheUiState>` + `refreshStorageCache()` + `clearCleanableCache()`；`diagnostics: Flow<DiagnosticsUiState>`（状态检查项含 `FixTarget`、模型可用性、智能诊断结果与加载态、导出清单及总字节）+ `recollectDiagnostics()`、`runSmartDiagnostics(symptom)`、`previewDiagnosticFile(name)`、`saveDiagnosticZip(targetUri)`、`createShareDiagnosticZipIntent()`、`buildDiagnosticMarkdownReport()`、`buildPrefilledGitHubIssueIntent(symptom)` | W05 / W02 |

### 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.15`（版本展示收口 + A13 回归 + 仪器测试编译打包） | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; $env:ANDROID_SDK_ROOT = $sdkPath; .\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest --offline --console=plain`（JVM 自动化单测 + Debug/AndroidTest APK 构建） | Gradle 9.9.1 / Kotlin 2.4.21 / JVM 17.0.17 / Windows 11（仅当前 Shell 注入 SDK 路径） | `BUILD SUCCESSFUL`（38s）；`:app:testDebugUnitTest` 16 组 71 项全部通过（含更新扩展后的 `PlatformUiLogicTest` 12 项与 `NavigationTransitionTest` 4 项，0 失败 0 错误 0 跳过）；成功构建 `app-debug.apk` 与 `app-debug-androidTest.apk`（含更新后的 `AboutSettingsTest` 与新增 `TaskAndUpdateLifecycleTest.updatePromptShowsFormattedCurrentVersionAcrossCheckingUpToDateAndAvailableStates`），本批改动文件 0 警告；`git diff --check` 通过 | `app/src/main/kotlin/com/elymbot/android/ui/ElymBotAbout.kt`、`app/src/main/kotlin/com/elymbot/android/ui/AppUpdatePrompt.kt`、`app/src/test/kotlin/com/elymbot/android/ui/PlatformUiLogicTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/AboutSettingsTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/TaskAndUpdateLifecycleTest.kt` |
| `T03.15`（A12 资源复核） | `git diff --stat 00bec63..HEAD -- app/src/main/res`（静态核对） | Git / Windows 11 | `values/` 与 `values-en/` 无改动，含中文英文缺口维持 191 条，未满足交付条件 | `app/src/main/res/values/`、`app/src/main/res/values-en/` |

### 限制与待验

- 本轮不执行 ADB / 真机操作、Git 变更、版本发布或 `ElymBotUiService.kt` 修改。`AboutSettingsTest` 更新断言与 `TaskAndUpdateLifecycleTest.updatePromptShowsFormattedCurrentVersionAcrossCheckingUpToDateAndAvailableStates` 已完成编译与测试 APK 打包，待总控在独立 Android 临时用户中运行仪器复验（并在 Alpha 与 Stable 候选构建上各核对一次关于页胶囊、版本号行与检查更新弹窗）。
- 其余 T03.14 / T03.15 表面严格等待上表所列 W01–W05 宿主契约合入本工作树后分批实施，优先批次为：① W02 携 `ChatMessage.timestampEpochMillis` 与 QQ `autoLogin` 桥接落地后立即接入 A11 与 A10；② W05 诊断/通知/后台/缓存宿主服务接线后落地 A08/A09 页面；③ W01/W02/W03 轮次控制、工具权限、上下文预算与轨迹接口就绪后落地剩余聊天与配置页。

## 轮次 6 · 真机首轮实测记录与 A11 前插滚动锚点复审返工（基线 `442d3e0`）

### 首轮真机仪器实测记录（版本展示 + A11 首批未改动产物）

- **测试制品**：`app-debug.apk`（SHA-256 `7976B3242374EDDCE35C1626898F89AE17BD054CA7E4268BA786BFE6A3A414A9`）与 `app-debug-androidTest.apk`（SHA-256 `0E2B8030999ED994A73B9834A577F3646EF1361535F578265F6498AE6C88189C`），`com.elymbot.android.debug`（`0.2.0-debug`，`versionCode = 2`）。
- **首次运行（环境阻塞失败，保留过程证据）**：在锁屏/休眠状态的设备上执行上述 5 项测试时，5 项均在进入 Compose UI 渲染前因设备息屏/锁屏失败。
- **同包亮屏解锁复跑（通过）**：在 Android 16 ARM64 真机新建唤醒解锁的独立临时用户中复跑同一对未修改 APK，**5/5 全部通过**（`AboutSettingsTest` 1 项 + `TaskAndUpdateLifecycleTest` 版本更新弹窗 1 项 + `ChatTimestampGroupingTest` 3 项，耗时 `17.304s`）；测后已确认切回原用户并清除临时用户与测试数据。本轮实测不含真实宿主历史分页与真实 QQ 数据。

### 复审问题与 A11 定向返工

- **复审发现**：Terra 核验版本展示与五分钟/日历/可空时间标签规则均通过，但指出 `ElymBotChat.kt` 中依赖 `itemCount` 的 `LaunchedEffect` 在 `follow == true`（例如原可见列表较短或位于底部）遇到更早历史消息前插时，会因 `itemCount` 增长触发 `list.requestScrollToItem(itemCount)` 强行跳到底部，而非保留当前可见锚点。
- **实际修复（未改五分钟/日历/可空规则、未新增宿主分页 API、未改 `ElymBotUiService.kt` 与版本展示文件）**：
  - 在 `app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt` 新增 `ChatTimelineUpdate` 与 `classifyChatTimelineUpdate(previousIds, currentIds)`，严格区分初始加载（`Initial`）、真实头部前插（`Prepended(prependedCount, tailAppendedCount)`）与尾部追加/流式更新/回退（`Other`）。
  - 列表项继续保持 `items(conversation.messages, key = { it.id })` 稳定键；在 `currentMessageIds` 发生真实前插时，于布局前通过 `Snapshot.withoutReadObservation` 捕获当前 `firstVisibleItemIndex` / `firstVisibleItemScrollOffset`，在 `LaunchedEffect` 中以递增 `messageRevision` 消费 `PendingScrollAnchor` 并执行 `list.scrollToItem(anchor.index, anchor.scrollOffset)`（若恢复后 `list.canScrollForward == true` 则同步 `follow = false`），不再把纯前插误送入 `requestScrollToItem(itemCount)`；同时保留尾项增删（`tailItemCount`）、流式文本更新（`last?.text`）、发送回显（`revealedSend`）与底部 `follow` 行为。
  - 同步收口 `popInIds`：前插的旧历史消息仅计入 `seenMessageIds`，不触发新消息气泡弹出动效，仅尾部新追加消息参与 `popInIds`。
- **新增定向测试**：
  - `app/src/test/kotlin/com/elymbot/android/ui/ChatScrollAnchorTest.kt`（4 项 JVM 单测）：验证初始态、纯前插、前插并发尾部追加，以及普通追加/流式更新/回退/空前序分类。
  - `app/src/androidTest/kotlin/com/elymbot/android/ChatTimestampGroupingTest.kt`（新增 2 项、共 5 项 Compose 仪器测试）：
    - `prependingLargeOlderBatchFromShortBottomSetRetainsAnchorAndPreservesAppendFollow`：从短列表/底部起点前插 20 条更早多行历史，断言原锚点、尾消息与紧邻旧消息均保持可见、顶部远端旧消息未跳入视野、边界重复时间标签归零且合并组头标签唯一，随后追加新回复并流式改写正文仍正常跟随到底部。
    - `prependingOlderBatchWhileAnchoredAtTopDoesNotJumpToBottomEvenWhenFollowWasTrue`：构建 24 条多行消息（首尾不可同屏）并定位到首条锚点（保持 `follow == true`），前插 18 条更早历史后断言首条锚点仍可见、底部 `m-24` 与最顶 `p-1` 均未跳入视野，且原首条重复时间标签消除。

### 本次返工改动文件

- `app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt`
- `app/src/test/kotlin/com/elymbot/android/ui/ChatScrollAnchorTest.kt`
- `app/src/androidTest/kotlin/com/elymbot/android/ChatTimestampGroupingTest.kt`
- `docs/work/T03-会话运行可靠性与诊断/feedback/W06-Android界面与交互-feedback.md`

### 验证与最新产物

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.15` + `T03.14`（首轮真机仪器复验：版本展示 2 项 + A11 时间标签 3 项） | Android 16 ARM64 真机独立临时用户安装首轮 Debug 产物执行 5 项测试（先因息屏锁屏全败；同包唤醒解锁新建临时用户复跑通过，测后已清理） | Android 16 ARM64 / `0.2.0-debug` (`2`) | 唤醒解锁后 `OK (5 tests)`，耗时 `17.304s`；无真实分页与真实 QQ 数据。首轮产物 SHA-256：`7976B3242374EDDCE35C1626898F89AE17BD054CA7E4268BA786BFE6A3A414A9` / `0E2B8030999ED994A73B9834A577F3646EF1361535F578265F6498AE6C88189C` | `AboutSettingsTest.kt`、`TaskAndUpdateLifecycleTest.kt`、`ChatTimestampGroupingTest.kt` |
| `T03.14`（A11 前插锚点返工单测与 APK 重建） | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; $env:ANDROID_SDK_ROOT = $sdkPath; .\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest --offline --console=plain` | Gradle 9.9.1 / Kotlin 2.4.21 / JVM 17.0.17 / Windows 11 | `BUILD SUCCESSFUL`（8s），0 警告；`:app:testDebugUnitTest` 18 组 88 项全通过（含 `ChatScrollAnchorTest` 4 项、`ChatTimeGroupingTest` 13 项、`PlatformUiLogicTest` 12 项、`NavigationTransitionTest` 4 项，0 失败 0 错误 0 跳过）。新产物：`app-debug.apk`（`20578656` bytes，SHA-256 `B81F204F7F479C10A124C30AB6EAEA4C2689B2878701B806D0FD9004EA42947B`）、`app-debug-androidTest.apk`（`2439240` bytes，SHA-256 `536C7825781FF3E67B8BD90A06416BFAC505DD1868656FD1246399BB610AF254`） | `app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt`、`app/src/test/kotlin/com/elymbot/android/ui/ChatScrollAnchorTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/ChatTimestampGroupingTest.kt` |

### 限制与待验

- 上述最新 `app-debug.apk` / `app-debug-androidTest.apk` 打包的 `ChatTimestampGroupingTest` 整类 5 项用例已完成 Android 16 ARM64 真机独立临时用户复验（详见下方轮次 7）；真实 JSONL 数据、QQ 入口与持续分页加载链路另由 W02 与后续集成验证承担。

## 轮次 7 · Android 16 真机 A11 整类复验回填（仅文档追加）

### 复验结果

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.14`（A11 聊天时间分组、长列表前插锚点与尾追加/流式跟随真机复验） | 总控在 Android 16 ARM64 真机新建独立临时用户，唤醒屏幕并排除 keyguard 后，安装轮次 6 重建的两份 Debug 产物并通过 `androidx.test.runner.AndroidJUnitRunner` 执行 `com.elymbot.android.ChatTimestampGroupingTest` 整类 5 项用例（真机仪器测试，合成 Compose 业务视图与内存 `MutableStateFlow<Conversation>` 代理 `ElymBotUiService`）；测后已恢复原用户并删除临时用户 | Android 16 ARM64 / `0.2.0-debug` (`versionCode = 2`) | `AndroidJUnitRunner` 明确返回 `OK (5 tests)`，耗时 `14.452s`，覆盖既有 3 项时间分组用例及新增 2 项长列表前插/尾追加与流式更新用例（`prependingLargeOlderBatchFromShortBottomSetRetainsAnchorAndPreservesAppendFollow`、`prependingOlderBatchWhileAnchoredAtTopDoesNotJumpToBottomEvenWhenFollowWasTrue`）。说明：本次调用的总控 ADB 包装脚本按选择器数量核对通过计数，因以整类作为单条选择器输入导致包装脚本退出码为 `1`（后续 wrapper 已修正统计逻辑），实测通过结论以 `AndroidJUnitRunner` 原始输出 `OK (5 tests)` 为准（非整轮包装命令退出码 `0`）。实测产物 SHA-256：`app-debug.apk` `B81F204F7F479C10A124C30AB6EAEA4C2689B2878701B806D0FD9004EA42947B`；`app-debug-androidTest.apk` `536C7825781FF3E67B8BD90A06416BFAC505DD1868656FD1246399BB610AF254` | `app/src/androidTest/kotlin/com/elymbot/android/ChatTimestampGroupingTest.kt`、`app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt`、`app/build/outputs/apk/debug/app-debug.apk`、`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |

### 范围边界与待验

- 本轮仅追加真机复验文档证据，未改动生产代码、资源、测试或版本展示文件。
- `ChatTimestampGroupingTest` 使用合成 Compose 业务视图（无真实持久层与网络输入），仅证明 `ChatPage` 的时间分组显示、边界去重、长前插锚点保持及尾追加/流式跟随 UI 行为。
- 真实 JSONL 会话数据读写、QQ 入口消息流及持续尾部分页加载链路不在本轮合成视图覆盖范围内，另由 W02 与后续集成验证承担。
- 其余 T03.14 / T03.15 表面（含 A10 QQ 自动登录开关、A08/A09 后台权限与诊断等）仍等待真实宿主契约合入后再行接入。

## 轮次 8 · Terra 复审 BLOCK 返工（前插锚点稳定 ID、多批次竞态与取消/拖动生命周期收口）

### 复审问题与根因

- **Terra 复审 BLOCK（`ElymBotChat.kt:340-355`、`363-374`）**：
  1. **多批次未消费前插索引覆盖竞态**：旧实现在 `remember(currentMessageIds)` 重组期每次前插均重新读取 `list.firstVisibleItemIndex + update.prependedCount` 并直接覆盖 `pendingAnchor`。若两次连续前插在首轮 `LaunchedEffect` 尚未消费或尚未滚动前各自重组，两次可能读取同一旧列表 `firstVisibleItemIndex`，第二次前插覆盖锚点后仅偏移第二批条数，最终误跳至第一批新插入消息而非原始锚点消息；此外若未消费前插后紧跟尾追加，旧实现将其归为 `Other` 并直接清空 `pendingAnchor`。
  2. **取消与清空生命周期缺陷**：旧 `LaunchedEffect` 在挂起函数 `list.scrollToItem(...)` 调用之前即将 `pendingAnchor` 置空，若因后续前插、流式文本变化、输入栏高度变化或页面失活导致 effect 取消，锚点将永久丢失并在 `follow == true` 时误跳到底部；同时未显式区分用户主动拖动接管（`DragInteraction` / `MutatePriority.UserInput` 中断）与程序化锚定。
  3. **既有真机证明边界**：轮次 7 真机 5/5 用例在两次状态更新间均调用了 `waitForIdle()`，无法证明未消费多批次前插与 effect 取消竞态。

### 实际修复（仅限 W06 授权范围）

- **`app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt`**：
  - 将前插锚点模型重构为稳定身份与像素偏移 `PendingChatScrollAnchor(messageId, scrollOffset, purePrepend)`，并以单一写入状态机 `ChatScrollAnchorState` 集中管理 `previousMessageIds`、`timelineVersion`、`pendingAnchor` 与 `isUserDragging`，配合 `ChatTimelineUpdate.Appended` 精确区分纯前插、前插并发尾追加、纯尾追加与回退/替换。
  - 将时间线提交移出重组计算体，在 `SideEffect` 中调用 `scrollState.onMessagesCommitted(...)`：仅在当前无未消费锚点且用户未拖动时，通过 `Snapshot.withoutReadObservation` 读取 `LazyListState` 当前可见项稳定 key（匹配 `firstVisibleItemIndex` 并按 `previousIds` 兜底）与 `firstVisibleItemScrollOffset`；后续连续前插若原 `messageId` 仍在最新列表内，严格保留原 `messageId` 与 `scrollOffset`（仅按尾追加更新 `purePrepend`），不再重读 `ListState` 覆盖；纯尾追加仅在存在未消费锚点时将 `purePrepend` 降级为 `false`（不丢失 `!follow` 锚点）；回退/替换则清理失效锚点。
  - 抽取确定性可测协程入口 `executeChatScrollAction(...)`，`LaunchedEffect` 键改用不可变 `currentMessageIds`：按最新 `currentMessageIds.indexOf(anchor.messageId)` 实时定位目标索引，仅在 `list.scrollToItem(...)` 正常返回后凭 `(anchor, timelineVersion)` 消费锚点；若 effect 因 Compose 重启/失活被取消，`currentCoroutineContext().ensureActive()` 传播取消并保留 `pendingAnchor` 供下轮按最新列表恢复；若 `scrollToItem` 在协程仍活跃时被 `UserInput` 中断或监听到 `list.interactionSource` 的 `DragInteraction.Start`，立即清除 `pendingAnchor` 并在拖动期间抑制捕获与程序化滚动，防止用户拖动后被陈旧锚点回弹。
  - 完整保留 A11 既有行为（>5 分钟/近期星期/同年与跨年格式、空时间与本地回执不兜底、旧历史前插不触发气泡入场动画、正常尾部追加与流式回复底部跟随），未修改 `ElymBotUiService.kt`、`ChatMessages.kt`、版本展示文件、字符串资源与 W02 后端。
- **`app/src/test/kotlin/com/elymbot/android/ui/ChatScrollAnchorTest.kt`**：扩展至 **15 项** 确定性 JVM 单测，使用 `ChatScrollAnchorState` 与 `executeChatScrollAction` 确定性 seam 复现并验证：连续多批次未消费前插保持原 `messageId`+`scrollOffset` 并按最新列表定位、`CompletableDeferred` 挂起 `scrollToItem` 期间取消 effect 保留锚点并在下轮完成后清除、`current == false` 期间多批前插与流式滞留恢复、短列表前插保持 `follow == true`、前插紧跟尾追加在 `!follow`/`follow` 下分支、同 ID 流式文本保锚、用户拖动清除与抑制捕获、`UserInput` 中断清锚防回弹、回退清锚、`revealedSend` 优先及陈旧 `timelineVersion` 消费保护。
- **`app/src/androidTest/kotlin/com/elymbot/android/ChatTimestampGroupingTest.kt`**：在保留既有 5 项基础上新增 **2 项**（全类共 **7 项**）真实 Compose 集成测试：
  - `consecutivePrependsWithConcurrentTailAppendAndStreamingRetainOriginalAnchor`（多批次连续前插叠加并发尾部新回复及后续流式更新，验证原锚点保持可见、边界重复时间标签消除且未误跳头部或底部）
  - `userDragIntoPrependedHistoryOwnsViewportAcrossSubsequentStreamingUpdates`（前插锚定后用户触摸下拉进入旧历史区域，随后叠加尾追加与流式更新，验证用户拖动持续接管视口且无回弹或误跳）

### 本次返工改动文件

- `app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt`
- `app/src/test/kotlin/com/elymbot/android/ui/ChatScrollAnchorTest.kt`
- `app/src/androidTest/kotlin/com/elymbot/android/ChatTimestampGroupingTest.kt`
- `docs/work/T03-会话运行可靠性与诊断/feedback/W06-Android界面与交互-feedback.md`

### 验证与最新产物

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.14`（A11 前插锚点多批次竞态/取消/拖动 JVM 单测 + 时间分组回归 + Debug/AndroidTest APK 离线构建） | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; $env:ANDROID_SDK_ROOT = $sdkPath; .\gradlew.bat :app:testDebugUnitTest --tests "com.elymbot.android.ui.ChatScrollAnchorTest" --tests "com.elymbot.android.ui.ChatTimeGroupingTest" :app:assembleDebug :app:assembleDebugAndroidTest --offline --console=plain` | Gradle 9.9.1 / Kotlin 2.4.21 / JVM 17.0.17 / Windows 11（离线） | `BUILD SUCCESSFUL`，改动文件 0 警告；`ChatScrollAnchorTest` **15/15 通过**（0 失败 0 错误 0 跳过），`ChatTimeGroupingTest` **13/13 通过**（0 失败 0 错误 0 跳过）；成功构建 `app-debug.apk`（`20583145` bytes，SHA-256 `31B515E0795534076860CC03D51E4A759D832E912BD7ADE28C8E39B8E25F146D`）与 `app-debug-androidTest.apk`（`2442624` bytes，SHA-256 `DEE5F40593E7CA44C5F53D91C8B8CB9517D210D7361F49C85249C667ADFEC7F3`）；`git diff --check` 与 UTF-8 检查通过 | `app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt`、`app/src/test/kotlin/com/elymbot/android/ui/ChatScrollAnchorTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/ChatTimestampGroupingTest.kt`、`app/build/outputs/apk/debug/app-debug.apk`、`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |

### 供总控执行的定向真机仪器测试方法（`com.elymbot.android.ChatTimestampGroupingTest`）

- 安装上述 `app-debug.apk`（`20583145` bytes，SHA-256 `31B515E0795534076860CC03D51E4A759D832E912BD7ADE28C8E39B8E25F146D`）与 `app-debug-androidTest.apk`（`2442624` bytes，SHA-256 `DEE5F40593E7CA44C5F53D91C8B8CB9517D210D7361F49C85249C667ADFEC7F3`），在独立 Android 临时用户中运行 `com.elymbot.android.ChatTimestampGroupingTest`（全类 7 项；其中后 2 项为本次新增）：
  1. `chatPageRendersSingleHeaderPerTimeGroupAcrossFiveMinuteBoundaryNullAndReceipts`
  2. `chatPageFormatsRecentEarlierSameYearAndCrossYearHeaders`
  3. `prependingOlderBatchRecomputesHeadersAndRemovesDuplicateBoundaryLabel`
  4. `prependingLargeOlderBatchFromShortBottomSetRetainsAnchorAndPreservesAppendFollow`
  5. `prependingOlderBatchWhileAnchoredAtTopDoesNotJumpToBottomEvenWhenFollowWasTrue`
  6. `consecutivePrependsWithConcurrentTailAppendAndStreamingRetainOriginalAnchor`（新增）
  7. `userDragIntoPrependedHistoryOwnsViewportAcrossSubsequentStreamingUpdates`（新增）

### 限制与待验

- **证据边界说明**：多批次未消费连续前插与 `scrollToItem` 挂起取消竞态由 JVM 确定性 seam 单测（`ChatScrollAnchorTest` 15 项）严格复现并验证；`ChatTimestampGroupingTest` 中新增的 2 项 Compose 集成用例验证真实 `ChatPage` 在多批次前插叠加并发尾追加/流式更新与用户触摸拖动接管下的端到端渲染与视口稳定性，不声称由 Android UI 帧调度在仪器测试中复现了静态竞态窗口。
- **真机验证状态（已于轮次 9 完成）**：轮次 8 本身未执行 ADB / 设备操作；上述最新两份 Debug APK 及 `ChatTimestampGroupingTest` 整类 7 项已由总控在 Android 16 ARM64 真机独立临时用户中复跑验收通过（详见下方轮次 9；已通过的版本展示与 A13 项未改动，无需重复）。
- **待宿主集成**：W02 真实 `loadOlder` 历史分页加载入口、真实 JSONL 数据流与 QQ 渠道数据流不在本轮合成视图覆盖范围内，待宿主契约与后端合入后在完整链路复验。

## 轮次 9 · Android 16 真机 A11 整类 7 项复验回填（仅文档追加与同步）

### 哈希预检与修正说明

- 总控首次执行哈希预检时，因轮次 8 文档两处将 `app-debug-androidTest.apk` 的完整 SHA-256 末尾截断漏抄了最后的 `3`，预检拒绝安装。
- 经二次核对完整 SHA-256 散列、文件大小与构建输出确认一致后执行实际安装，并同步修正轮次 8 两处摘录为完整散列：
  - `app-debug.apk`：`20583145` bytes，完整 SHA-256 `31B515E0795534076860CC03D51E4A759D832E912BD7ADE28C8E39B8E25F146D`
  - `app-debug-androidTest.apk`：`2442624` bytes，完整 SHA-256 `DEE5F40593E7CA44C5F53D91C8B8CB9517D210D7361F49C85249C667ADFEC7F3`

### 复验结果

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.14`（A11 聊天时间分组、前插锚点、并发尾追加/流式与用户拖动接管真机整类复验） | 总控在 Android 16 ARM64 真机新建唤醒屏幕且无 keyguard 的独立临时用户，经二次确认完整散列、文件大小与构建输出一致后安装两份 Debug 产物，实际以 `androidx.test.runner.AndroidJUnitRunner` 运行 `com.elymbot.android.ChatTimestampGroupingTest` 整类 7 项用例（真机仪器测试，合成 Compose 业务视图与内存状态流）；测后已恢复原用户并删除临时用户、确认清理完成 | Android 16 ARM64 / `0.2.0-debug` (`versionCode = 2`) | `AndroidJUnitRunner` 返回 `OK (7 tests)`，耗时 `16.327s`，包装退出码 `0`；完整覆盖轮次 8 新增 2 项（连续前插与并发尾追加/流式 `consecutivePrependsWithConcurrentTailAppendAndStreamingRetainOriginalAnchor`、用户拖动接管 `userDragIntoPrependedHistoryOwnsViewportAcrossSubsequentStreamingUpdates`）及既有 5 项。实测产物：`app-debug.apk`（`20583145` bytes，SHA-256 `31B515E0795534076860CC03D51E4A759D832E912BD7ADE28C8E39B8E25F146D`）；`app-debug-androidTest.apk`（`2442624` bytes，SHA-256 `DEE5F40593E7CA44C5F53D91C8B8CB9517D210D7361F49C85249C667ADFEC7F3`） | `app/src/androidTest/kotlin/com/elymbot/android/ChatTimestampGroupingTest.kt`、`app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt`、`app/build/outputs/apk/debug/app-debug.apk`、`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |

### 范围边界与待验

- 本轮仅完成反馈文档回填（追加轮次 9 实测、修正轮次 8 两处截断 SHA-256 并同步轮次 8 待真机验证标记），未改动代码、资源、测试与构建配置；本批返工反馈至此冻结。
- 静态竞争（未消费多批次前插与 `scrollToItem` 挂起取消竞态）的确定性复现由 JVM 回归（`ChatScrollAnchorTest` 15 项）证明；本轮真机合成 Compose 仪器测试属于正常时序路径下的端到端渲染与交互验证。
- 真实后台 JSONL 读入与真实历史分页加载链路尚待 W02 落地及后续集成验证；其余 T03.14 / T03.15 表面仍待对应宿主契约合入后分批接入。

## 轮次 10 · A10 QQ 自动登录开关接入（隔离工作树，基于冻结 W02 契约）

### 实际结果

- **A10 一级 QQ 配置页「接入规则」开关接入（`ElymBotPlatforms.kt`）**：
  - 在 `QqPlatformPage` 读取 `availablePolicy?.autoLoginSettings`（`QqPlatformAutoLoginSettingsUiState?`，仅当 `policyState.available && connection?.enabled == true && sessionId != null` 时生效），仅在 `autoLoginSettings != null` 时于「接入规则」卡片底部、现有两条命令策略开关之后渲染 `PolicySwitch(label = R.string.elym_qq_auto_login, checked = autoLoginPolicy.snapshot.enabled, enabled = current && active && !working)`，沿用现有 `HorizontalDivider(color = Line)` 与 `Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp))` 间距，不添加说明小字、帮助气泡或二级导航。
  - 无 `autoLoginSettings` 能力（如旧版 QQ 插件或授权失效/停用）时隐藏开关；无 `commandSettings` 但具备 `autoLoginSettings` 时仍可在「接入规则」卡片内正常呈现且无多余分隔线。
  - 开关选中态完全由宿主持久快照 `autoLoginPolicy.snapshot.enabled` 驱动，不做本地乐观翻转；交互通过 `updateAutoLoginPolicy` 走 `QqPlatformPage` 既有 `act { ... }` 串行防重（`working`）、`current && active && sessionId != null` 守卫与 `ElymDialog` 拒绝原因反馈，提交 `updateQqAutoLoginSettings(sessionId, policy.installationIdentity, policy.snapshot.revision, enabled)`；会话切换、安装实例变更或修订冲突后随宿主状态流实时刷新。
- **最小双语资源（`values/strings.xml`、`values-en/strings.xml`）**：
  - 分别补充 `<string name="elym_qq_auto_login">自动登录</string>` 与 `<string name="elym_qq_auto_login">Auto sign-in</string>`；未改动其他资源文件或 A12 既有结论。
- **Compose 交互仪器测试（`QqPlatformUiTest.kt`）**：
  - 新增 `autoLoginSwitchRequiresCapabilityFollowsPersistentSnapshotAndTracksRevisionAndInstallation`：基于假宿主覆盖旧插件无 capability 隐藏、具备 capability 后在命令策略开关下方呈现、陈旧 revision 冲突弹窗反馈且保持宿主持久快照、按最新 revision 重试保存、安装身份切换（含无 `commandSettings` 场景）后按新安装身份与新 revision 提交，以及授权/可用性失效后隐藏，并精确断言每次调用的 `(sessionId, expectedInstallation, expectedRevision, enabled)`。
  - 新增 `autoLoginSwitchDeduplicatesInFlightSubmitAndKeepsHostSnapshotOnRejection`：使用挂起的 `CompletableDeferred` 验证提交在途时开关保持持久快照值且禁用防重、拒绝返回 `SettingsUnavailable` 时弹出既有错误反馈并恢复可用态。
- **范围遵守**：保留工作树预置的冻结 `ElymBotUiService.kt`，未修改宿主服务、插件、Gradle 配置或非授权文件，未执行 Git 写操作、ADB 或 QQ 登录。

### 改动文件

- `app/src/main/kotlin/com/elymbot/android/ui/ElymBotPlatforms.kt`
- `app/src/main/res/values/strings.xml`
- `app/src/main/res/values-en/strings.xml`
- `app/src/androidTest/kotlin/com/elymbot/android/QqPlatformUiTest.kt`
- `docs/work/T03-会话运行可靠性与诊断/feedback/W06-Android界面与交互-feedback.md`

### 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.15`（A10 QQ 自动登录开关与假宿主交互测试编译） | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; if (-not $env:ANDROID_HOME -and (Test-Path $sdkPath)) { $env:ANDROID_HOME = $sdkPath; $env:ANDROID_SDK_ROOT = $sdkPath }; .\gradlew.bat :app:compileDebugKotlin :app:compileDebugAndroidTestKotlin --offline --console=plain`（离线源集编译检查） | Gradle 9.9.1 / Windows 11 | `BUILD SUCCESSFUL`（2m 22s，35 tasks executed）；`ElymBotPlatforms.kt` 与 `QqPlatformUiTest.kt` 0 错误 0 警告；`git diff --check` 无空白格式问题 | `app/src/main/kotlin/com/elymbot/android/ui/ElymBotPlatforms.kt`、`app/src/main/res/values/strings.xml`、`app/src/main/res/values-en/strings.xml`、`app/src/androidTest/kotlin/com/elymbot/android/QqPlatformUiTest.kt` |

### 限制与待验

- 轮次 10 当次仅完成最小源集离线编译验证（未执行 ADB 仪器运行）；上述 `com.elymbot.android.QqPlatformUiTest` 新增 2 项真机 Compose + 假宿主仪器测试已于下方轮次 11 在独立 Android 临时用户中完成实测通过，仍未连接真实宿主桥接实现与真实 QQ 插件登录态持久化。
- 真实 QQ 登录、跨进程/跨重启持久化及登录态失效回退扫码仍待 W07 集成验证，当前不构成 A10 整项验收通过。

## 轮次 11 · A10 真机追加证据（仅文档追加）

### 复验结果

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.15`（A10 真机 Compose + 假宿主构建与定向仪器复验） | 基于 `c9ea270` + 当前冻结 W06 A10 五文件组合，执行 Gradle `:app:assembleDebug :app:assembleDebugAndroidTest --offline --console=plain` 构建，随后在 Android 16 ARM64 真机通过独立临时 Android 用户安装两份 Debug APK，定向执行 `com.elymbot.android.QqPlatformUiTest#autoLoginSwitchRequiresCapabilityFollowsPersistentSnapshotAndTracksRevisionAndInstallation` 与 `#autoLoginSwitchDeduplicatesInFlightSubmitAndKeepsHostSnapshotOnRejection`；测后已恢复原用户并删除临时用户 | Android 16 ARM64 / Gradle 离线构建 | 构建 `BUILD SUCCESSFUL`；两项定向仪器测试返回 `OK (2 tests)`，耗时 `6.736s`。实测产物：`app-debug.apk`（`19105977` bytes，SHA-256 `52FD97224CD684731312C6AFF304BF5244C3063659AD3D6F5C9488A61F07396E`）；`app-debug-androidTest.apk`（`2699105` bytes，SHA-256 `A4B28CACC0E0FAD2981683DDDC0167F04386D25A44910336C6842BB069542A69`） | `app/src/androidTest/kotlin/com/elymbot/android/QqPlatformUiTest.kt`、`app/src/main/kotlin/com/elymbot/android/ui/ElymBotPlatforms.kt`、`app/build/outputs/apk/debug/app-debug.apk`、`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |

### 范围边界与待验

- 本轮仅追加 A10 真机复验文档证据并同步轮次 10 限制口径，保留轮次 10 编译记录，未改动代码、资源、测试或构建配置；文档至此冻结。
- 上述实测属于真机 Compose + 假宿主交互验证，仅证明 UI 能力门禁、持久快照驱动、防重与冲突/拒绝反馈链路，不代表 A10 整项验收通过；真实 QQ 登录与跨进程持久化仍待 W07 集成验证。

## 轮次 12 · A13 Android 16 标准动效真机复验（仅文档追加）

### 复验结果

| Checklist 项 | 方法 | 平台与前置状态 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.15`（A13 任务列表与详情标准动效路由） | `com.elymbot.android.TaskAndUpdateLifecycleTest#scheduledTasksListAndDetailNavigateInStandardMotion` | Android 16 临时用户；冷启动前验证系统全局 `animator_duration_scale=0` | `OK (1 test)`，耗时 `6.415s`。A13 页面路由在本批 Settings/FAQ/Diagnostics 候选中复用。 | `app/src/androidTest/kotlin/com/elymbot/android/TaskAndUpdateLifecycleTest.kt` |

- 与 W06-A08/A09 候选共用 App APK：`19,366,957 bytes`，SHA-256 `E18B9745D8CE345C71CB6D441DB909EA7F6849A3D25E66621306D71D50718ECD`；AndroidTest APK：`2,984,783 bytes`，SHA-256 `19DF08472E710737F6BABB1336A02D304F69BBB749D2F43A568B990672721586`。
- 测后已恢复原系统动画设置、切回原用户并确认临时用户移除。该测试使用合成任务服务；本次未验证暖启动返回、预测性返回手势或真实插件。
