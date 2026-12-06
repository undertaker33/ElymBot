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
