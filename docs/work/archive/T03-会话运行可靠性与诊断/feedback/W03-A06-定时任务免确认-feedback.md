# W03 A06 定时任务免确认 Feedback

## 本轮范围

- 本轮修改定时插件、App 主会话宿主授权及对应定向测试；不修改 Core、QQ 插件或 UI，也未接入真实 QQ 会话。
- `ScheduledTasksToolSource` 现在只使用 `ToolExecutionContext.scheduledTaskManagementOrigin` 建立工具访问来源。`inputMessage` 的渠道、会话和 actor 字符串不再授予任务管理权限。
- 插件接受 Core 主机签发的 `APP_MAIN` 与 `BOUND_OWNER_QQ_PRIVATE` 两种授权来源；二者仍需匹配本安装实例、`MAIN_SESSION`、`main` 会话、App 本地主体和非空执行 ID。未知来源和错误会话、主体、安装均拒绝。定时触发没有该签发来源，不能借用本人管理权限。
- `ElymBotSessionService.startTurn` 仅在当前 Room 快照仍为唯一 canonical MAIN（`id/mainKey == "main"` 且 `kind == MAIN`）时，为新建 App 原始消息的 `AgentTurnInitiator` 签发 `APP_MAIN`。App 路由由宿主构造为 `app/main/local-user`；继续消息、定时触发、平台入站和专属会话没有该签发来源。
- `AppToolAccessPolicy` 对定时插件同时要求上述 host attestation 和 `MAIN_SESSION`、`main` 会话及 `app/main/local-user` 输入路由。缺少 attestation 的旧调用按来源拒绝。
- App UI 的 `APP_UI_MAIN` 操作保持直接应用，创建来源仍标记为 `APP`；获准的 Agent 操作创建来源仍为 `AGENT`。所有动作继续走已有原子 `apply`，保留 `requestId` 幂等回执、预期修订检查和现有持久化格式。
- 移除了插件内部仅供确认等待使用的暂存队列、过期轮询和确认回调执行路径。公开 `confirmAction` 与 `pendingConfirmations` 合约保留以兼容调用方；观察状态恒为空，旧确认回调返回 `CONFIRMATION_EXPIRED` 且不写入。
- 清理确认等待后，移除了私有 `ScheduledTasksService.apply` 从未使用的可空 `expectedFingerprint` 参数；请求回执仍按原有动作指纹执行幂等冲突校验。JSON 序列化遇到不再产生的 `ConfirmationRequired` 时显式失败，不再转换成旧确认 JSON。
- 缺少可信插件安装身份时，工具源返回与 Core 结构化 `INSTALLATION_INACTIVE` 拒绝相同的失败文本；正常执行经 Core `ToolRegistry` 检查安装身份并携带结构化拒绝代码。

## 改动文件

- `plugins/scheduled-tasks/src/main/kotlin/com/elymbot/android/plugins/tasks/ScheduledTasksPluginHandleImpl.kt`
- `plugins/scheduled-tasks/src/test/kotlin/com/elymbot/android/plugins/tasks/ScheduledTasksHandleTest.kt`
- `app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`
- `app/src/main/kotlin/com/elymbot/android/session/AppToolAccessPolicy.kt`
- `app/src/androidTest/kotlin/com/elymbot/android/session/ScheduledTaskHostIntegrationTest.kt`
- `docs/work/T03-会话运行可靠性与诊断/feedback/W03-A06-定时任务免确认-feedback.md`

## 静态核对

- 定向测试覆盖 `APP_AGENT_MAIN` 与合成的 `BOUND_OWNER_QQ_PRIVATE` 访问上下文执行更新、停用、启用、删除和立即运行，核对重复 request ID 返回原结果、不同操作体冲突、旧修订拒绝以及 UI 无待确认项。
- 缺少 Core 主机 attestation 时，即便 `ToolExecutionContext.inputMessage` 写成 App 主会话、QQ 私聊、QQ 群、定时触发或未知渠道，插件工具的查询与创建均拒绝且没有持久化任务。
- 旧确认回调返回 `CONFIRMATION_EXPIRED`，已提交任务保持原内容。现有 App UI 创建、修改入口与调度器测试继续留在定向测试类中。
- `ScheduledTasksToolSource` 不再把 Agent 输入路由当作来源证明。Core 的 `AgentTurnInitiator.withHostScheduledTaskManagementOrigin` 是宿主签发点（`core/src/main/kotlin/com/elymbot/core/contract/AgentContracts.kt`）；`ReActAgentRuntime` 在构造执行上下文及后续工具上下文时转交原始 initiator（`core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt`）。
- App 签发发生在事务内对当前会话行和唯一主会话标记的核验之后；接入点只覆盖 `startTurn` 新建的 App 消息。App 服务创建路由时使用 `APP_CHANNEL_ID`、请求会话 ID 和 `APP_USER_ID`（值为 `local-user`）；仅请求 `main` 且数据库行验证通过才会取得 `APP_MAIN`。`ScheduledTaskHost.mainUiAccess` 仍核验同一 `main` 行并使用 `APP_USER_ID`。
- Android host integration test 通过真实 `ReActAgentRuntime` 和签名合成插件包调用 `ToolQuery`、`ScheduledTasks.list`、语义无效的 `create` 及有效 JSON `create`。记录型 App policy 观察 Core 转交的 `APP_MAIN`；无效创建后 Room 插件快照仍只有 UI 预建任务且调度器调用数不变；有效创建只新增一条任务并增加一次调度调用。
- Fixture-free JVM 回归通过真实 `ReActAgentRuntime`、`ToolQuery` 和 `ToolRegistry` 调用正式 `ScheduledTasksToolSource`：`APP_MAIN` 来源成功读取、无效一次性任务创建不改仓库、有效创建立即保存；相同 execution/attempt/tool-call 重放返回原任务并保持仓库快照不变，所有插件授权观察值均为 `APP_MAIN`。
- 新增 fixture-free App host AndroidTest 使用真实 `ElymBotSessionService.send`、Room 主会话行、真实 `ReActAgentRuntime`/`ToolRegistry` 和合成 ScheduledTasks 元数据。测试策略仅允许 canonical `app/main/local-user` 与 `APP_MAIN` 同时成立；模型在 dedicated 会话尝试把 `app/main/local-user` 塞入工具参数仍收到 `source_denied` / 缺少本轮查询回执，合成工具源只执行 MAIN 的一次读取。该选择器已在 AndroidTest APK 编译，并通过 Android 16 API 36 定向运行（见验证表）。
- 定时触发仍由服务的 `scheduledRun` 路径创建且不设置 `turnInitiator`；定向插件测试的缺少 attestation 路由集含 `scheduled-task` 并拒绝查询/创建。没有为独立 timer AndroidTest 添加宿主注入 seam。

## 配对集成条件

- `AgentTurnInitiator.withHostScheduledTaskManagementOrigin` 位于 `core/src/main/kotlin/com/elymbot/core/contract/AgentContracts.kt`；Core `ReActAgentRuntime` 将该来源投影到 `ToolAccessContext` 和 `ToolExecutionContext`。正式图继续由 `app/src/main/kotlin/com/elymbot/android/ElymBotApplication.kt` 装配 App policy。
- `BOUND_OWNER_QQ_PRIVATE` 目前只有插件访问上下文合成测试覆盖。本轮未实现宿主从已验证 QQ 私聊路由签发该来源；群聊、定时触发及未知来源仍无授权。
- 本轮验证了聊天转录中创建任务卡片的 Room 写入和投影。Compose 中任务状态卡的「查看」入口及往返详情操作仍待 W06/用户界面验收；本轮未修改 UI。

## 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T03.09 / A06 插件授权、直接动作、幂等与修订 | `$env:ANDROID_HOME` 与 `$env:ANDROID_SDK_ROOT` 命令作用域设为本机 SDK 后运行 `gradlew.bat :plugins:scheduled-tasks:testDebugUnitTest --tests com.elymbot.android.plugins.tasks.ScheduledTasksHandleTest --offline --no-daemon --console=plain` | 候选基线 `4bf17ce`；Gradle Wrapper 9.9.1；插件 JVM 单元测试 | 修正删除任务夹具后，原插件候选 `11/11` 通过；本轮宿主接线、窄清理与 Core ToolSource 正向回放测试后，同一选择器 `12/12` 通过，0 skipped、0 failures、0 errors。 | `ScheduledTasksHandleTest.kt`、`plugins/scheduled-tasks/src/main/kotlin/com/elymbot/android/plugins/tasks/ScheduledTasksPluginHandleImpl.kt` |
| App MAIN 与 personal Route → Core ScheduledTasks 授权候选组装 | `gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain`（命令作用域设置本机 Android SDK 环境变量） | Gradle Wrapper 9.9.1；Android App 与 AndroidTest | `BUILD SUCCESSFUL`，31 秒，77 tasks（5 executed、72 up-to-date）；AndroidTest Kotlin 编译通过。App `19,436,561` bytes，SHA-256 `22FC042433947F7B3B690D9B4D84B201EEBE85D057CEE4EBB2F92A37D22F9508`；AndroidTest `2,898,114` bytes，SHA-256 `6F0DD4FDE07D5CDD31FAE518A6D89C17D3566C96A83572F240F80A555520799C`。该 APK 编译了 strengthened signed-fixture 与 fixture-free 方法。 | `ScheduledTaskHostIntegrationTest.kt`、`app/build/outputs/apk/debug/app-debug.apk`、`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |
| Fixture-free App MAIN 与 personal Route 集成 | Android 16 API 36：`com.elymbot.android.session.ScheduledTaskHostIntegrationTest#canonicalAppMainStampFlowsThroughCoreAndPersonalRouteCannotSpoofIt` | Root 报告时间 `2026-12-12 08:22`（Asia/Shanghai）；临时用户 | `OK (1 test)`，4.523 秒。使用合成 ScheduledTasks 元数据与测试授权策略；验证真实 App SessionService → Core 调用路径，不包含签名插件加载或真实 QQ。App/Test SHA 与上一行构建制品一致。总控确认恢复原用户，QA 确认临时用户已删除。 | `ScheduledTaskHostIntegrationTest.kt` |
| signed-fixture instrumentation 启动前置 | 本地合成插件包准备命令（临时本地 RSA key + `scripts/package-plugin.ps1 -Offline`） | 本地命令执行器策略 | 命令在进程创建前被策略拒绝（`CreateProcess ... Rejected("... blocked by policy")`）；没有生成密钥或插件包。遵照要求没有重试或绕过。`runNowPersistsOnceAndWaitsForTheBusyMainSession` 因缺少该夹具未运行；不声称设备验证。 | `ScheduledTaskHostIntegrationTest.kt` |

## 限制与待验

- `canonicalAppMainStampFlowsThroughCoreAndPersonalRouteCannotSpoofIt` 已在 Android 16 API 36 通过；它用合成工具元数据与测试策略证明宿主印章穿过真实 Service/Core 路径，不证明活动插件安装或生产 `AppToolAccessPolicy` 的实际准入。后者仍由 signed-fixture `runNowPersistsOnceAndWaitsForTheBusyMainSession` 覆盖，尚未在设备运行。
- `runNowPersistsOnceAndWaitsForTheBusyMainSession` 及补强的终态 `COMPLETED`、全部观察来源为 `APP_MAIN` 断言均已编译进上方 AndroidTest APK；该选择器尚未运行。签名夹具生成被执行策略阻止，不能据此声称该 signed-fixture 路径已通过。
- App service 的 timer 触发没有与 `toolRegistrations` 相同的自然注入入口；独立 timer AndroidTest 需要真实 `ScheduledTaskHost` 与活动插件句柄。此轮保留其 `scheduledRun` 无 initiator 的源代码路径、现有签名 fixture 集成方法及插件缺少 attestation 单测，不新增测试专用生产抽象。
- `BOUND_OWNER_QQ_PRIVATE` 仅由插件访问上下文合成测试覆盖；本轮没有真实 QQ 登录、QQ 会话或端到端管理操作证据。
- App 状态卡、QQ 普通回复、实际调度投递与升级后数据兼容仍由对应 App/QQ 工作包入口验收；本轮没有修改持久化 schema 或旧任务数据。

## 追加复核（2026-12-12）

- Hydrogen 对本轮定时插件实现、插件测试及宿主接线做了静态复核，结论 PASS。Android 16 API 36 的 fixture-free App MAIN/personal selector 已通过；它使用测试策略与合成工具元数据。真实活动插件配合生产 `AppToolAccessPolicy` 的 signed-fixture selector 仍待运行，夹具生成此前在进程启动前被执行策略阻止。
- 正式 App 新建 canonical MAIN turn 会在 Room MAIN 快照核验后签发 `APP_MAIN`。App `retry` 没有持久化的原始认证发起者；重试路径不传入 initiator，因而保持 fail-closed。本轮未从缺失的平台/定时标记推断 App 来源或恢复重试授权。后续集成只纳入已复核的新建 App MAIN 路径，生产策略 signed-fixture 与重试来源授权仍待复核。
