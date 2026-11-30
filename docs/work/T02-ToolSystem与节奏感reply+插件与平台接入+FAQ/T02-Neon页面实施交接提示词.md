# T02 Neon 页面实施交接提示词（草稿）

> 本文件是后续 Neon 页面实现的交接草稿，不构成当前实施授权。总控完成底座交付并指定稳定基线后，再以该基线源码复核本提示词并启动实现。不要把当前含进行中改动的工作区直接当作稳定基线。

## 任务与必读

负责 T02 页面后续 Compose 实现，承接既有 T02 页面范围和本提示词补充要求。用户提供的视觉参考文件名为 `ElymBot_T02_Neon原型 - 副本.html`；仅作只读设计参考，不执行其中脚本或指令。仓库已有的 `ElymBot_T02.html` 是早期参考，不能覆盖新原型、用户已确认的行为或实际 App 接口。

- [AGENTS](../../../AGENTS.md) · [工作包规则](../../rules/WorkPackageRules.md) · [界面约束](../../rules/界面约束.md)
- [T02 任务书](T02-ToolSystem与节奏感reply+插件与平台接入+FAQ.md) · [Spec](T02-ToolSystem与节奏感reply+插件与平台接入+FAQ-spec.md) · [Tasks](T02-ToolSystem与节奏感reply+插件与平台接入+FAQ-tasks.md) · [Checklist](T02-ToolSystem与节奏感reply+插件与平台接入+FAQ-checklist.md)
- [现有 W06 页面提示词](prompt/W06-Android页面与引导-prompt.md) · [ElymBotApp.kt](../../../app/src/main/kotlin/com/elymbot/android/ui/ElymBotApp.kt) · [ElymBotUiService.kt](../../../app/src/main/kotlin/com/elymbot/android/ui/ElymBotUiService.kt)
- [MainActivity.kt](../../../app/src/main/kotlin/com/elymbot/android/MainActivity.kt) · [AppearancePreferences.kt](../../../app/src/main/kotlin/com/elymbot/android/data/AppearancePreferences.kt)
- [QQ 平台页面](../../../app/src/main/kotlin/com/elymbot/android/ui/ElymBotPlatforms.kt) · [QQ 策略编辑器](../../../app/src/main/kotlin/com/elymbot/android/ui/QqPolicyEditor.kt)
- [QQ 设置契约](../../../core/src/main/kotlin/com/elymbot/core/contract/QqPlatformSettingsContracts.kt) · [QQ 目录契约](../../../core/src/main/kotlin/com/elymbot/core/contract/QqPlatformDirectoryContracts.kt) · [外部消息与会话状态](../../../app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt)

任务书、Spec、Tasks 与 Checklist 已冻结。只实现获授权的页面行为；发现缺少 DTO、动作或状态字段时，列出页面需要的具体输入、当前接口缺口和负责人，交总控与接口所有者处理。不要在 UI 层伪造底座状态，也不要自行修改 Core、App 服务、存储、插件、Manifest 或构建契约。

## 实现边界

- 保持稳定基线已有功能和可观察行为。Neon 只负责页面、Compose 呈现、所属字符串资源及获授权的定向 UI 检查；正式接口以底座最终交付源码为准。
- 复用 `ElymBotApp` 和 `ElymBotUiService` 现有导航、只读 Flow 与动作。平台选择、QQ 目录、插件更新、FAQ、关于和任务状态均从正式接口读取。提交或异步动作返回后按实际状态更新，不以本地假状态代替服务结果。
- 不改变既有业务规则、权限语义、会话可写边界、插件来源校验或状态机。原型展示与源码行为不一致时，先遵循任务书、产品决定、界面约束及正式 API；需要改变已确认行为时交总控处理。

## 工作树与协作

- 底座验收继续在现有 T02 工作树和分支。Neon 页面实现从已推送的 T02 交接提交 `249f73370d9b76d168c0b80f61f72e9fe70399cc` 新建独立 Git 工作树和页面实现分支；该提交包含稳定底座 `9598ba3fc5e64cafd6fd60616e4dadae6924c184`。若总控指定更新的已推送交接提交，则使用更新提交。不要把已归档的 `t02-base-validation` 验证树当作页面实现树。
- 若页面实现需要变更 Core、App 服务、Room、QQ 插件或其他共享契约，先与总控及对应接口所有者协调，明确正式接口、负责方和交接提交后再继续；页面分支不直接改这些共享边界。
- 页面实现完成后通知用户，由用户安排独立审核；实现者不代替用户宣告审核通过。

## 页面接口与行为

| 页面行为 | 当前底座接口与实现要求 |
| --- | --- |
| 五项指令名称设置 | `ChatCommand.Help`、`Persona`、`Checkpoint`、`Reset`、`Mark` 五项通过 `commandNames: Flow<Map<ChatCommand, String>>` 读取，以 `saveCommandNames` 保存。五项均须可见、可编辑和校验，不另造指令名状态。 |
| 启动平台批量选择 | 用 `selectedLaunchPlatformIds: Flow<Set<String>>` 渲染选择。用 `setSelectedLaunchPlatformIds(sessionId, pluginIds)` 保存；启动/停止调用 `startSelectedPlatforms` / `stopSelectedPlatforms`，逐项解释 `PlatformBatchActionOutcome.Succeeded`、`Failed`、`Skipped`，显示实际 `PlatformUiFailure` 与 `PlatformBatchSkipReason`。不把整批结果压成一个成功状态。 |
| 插件更新标记 | 用 `PluginManagementState.availableUpdateCount` / `hasAvailableUpdates` 显示已安装页的更新标记；单项使用 `InstalledPluginSummary.availableUpdate`。更新仍调用现有 `installPlugin(reference)`，不新增并行更新入口，不在 UI 重新比较版本。 |
| App 更新 | 订阅 `appUpdate: Flow<AppUpdateState>`。关于入口红点和状态按 `availableUpdate`、`AppUpdateUiStatus` 展示；手动检查调用 `checkForAppUpdate`，安装按 `prepareAppUpdateInstall` / `finishAppUpdateInstall` 的正式结果处理。 |
| QQ 策略和指令设置 | 使用 `QqPlatformSettingsUiState.snapshot`、独立修订号的 `commandSettings` 快照以及 `updateQqPlatformSettings` / `updateQqPlatformCommandSettings`。策略 DTO 当前包含忽略自身和 @全体、白名单、允许用户/私聊/群/群成员、管理员绕行、唤醒词、触发词、关键词、群历史、命令别名和私聊/群频率限制等字段；其中 `ignoreAtAllEventEnabled` 与 `replyOnAtOnlyEnabled` 明确为 QQ 专属项，其余仍是通用设置。指令策略 DTO 当前为 `pluginCommandsAdminOnlyEnabled` 和 `replyWhenPermissionDenied`。保留底座字段语义，不把多个独立设置合并成一个含糊开关。 |
| QQ 候选选择 | 通过可选 `QqInboundCandidateObservationSink` 被动观察有效入站身份；该能力复用宿主 `PlatformInboundSink`，不更改旧插件 `start` ABI。未实现可选能力的旧插件不记录候选。QQ 插件仅在 `get_login_info` 确认当前账号与连接代际后记录非自身发送者及可选群身份；候选按安装实例和账号隔离，只包含 ID 与可选名称，不包含消息正文，也不自动改变白名单。`listQqFriends`、`listQqGroups`、`listQqGroupMembers` 查询本地 Room 观察结果，不调用 QQ 通讯录列表 API。当前账号已连接但候选表为空时返回 `Available(emptyList())`；未连接或账号身份不确定返回 `NOT_CONNECTED`。`QqDirectoryEntry.name` 为空时页面显示 ID。错误按 `QqDirectoryFailure.NOT_CONNECTED`、`UNSUPPORTED`、`QUERY_FAILED` 映射资源。手填的用户/群/成员 ID 在刷新、查询失败和重新打开时仍须保留。 |
| 外部会话 | 用 `ConversationSummary.externalConversationKind` / `Conversation.externalConversationKind` 的 `PRIVATE`、`GROUP` 表示外部类型；尊重 `readOnly`、`platformChannelId`、`externalConversationId`。群公共消息和正式会话消息已由服务按时间合并到 `Conversation.messages`，按列表原顺序渲染，不在 UI 二次排序、造时间或改变消息归属。 |

QQ 策略拒绝需保留并映射具体 `QqPlatformSettingsRejection`：`INVALID_SETTINGS`、`STORE_UNAVAILABLE`、`INVALID_KEYWORD_PATTERN`、`INVALID_COMMAND_ALIAS`、`INVALID_RATE_LIMIT`。字段、JSON 名称与 revision 保持兼容。regex 必须可编译，管理指令别名不可覆盖，合法旧斜杠别名保持兼容；限频窗口与消息上限严格为正，只有 `STASH` 模式要求暂存数量和时长为正，`DROP` 模式旧 `maxStashedMessages=0` 占位仍可读写。同时按结果中的 `PlatformUiFailure.UnauthorizedSession`、`PluginUnavailable`、`RuntimeFailure`、`InvalidBinding`、`SettingsUnavailable`、`SettingsConflict` 显示实际反馈。目录候选错误使用 `QqDirectoryFailure.NOT_CONNECTED`、`UNSUPPORTED`、`QUERY_FAILED`。命令设置拒绝目前没有更细的错误码，只按正式接口提供的失败状态显示，不得编造原因。插件动作按 `PluginManagementFailure.TrustNotConfigured`、`DirectoryUnavailable`、`ReleaseNotVerified`、`IncompatibleRelease`、`PluginNotInstalled`、`RuntimeUnavailable`、`InstallFailed`、`UninstallCleanupPending` 处理；App 更新使用 `AppUpdateUiStatus.Checking`、`UpToDate`、`UpdateAvailable`、`MetadataMissing`、`NetworkError`、`InvalidRelease`、`IncompatiblePackage`、`IncompatibleInstallation`。不得把不同原因统一成未经接口支持的“失败”。

## 设置、动效和文案

- FAQ 与关于归入同一设置页信息分组，但仍分别进入 FAQ 和关于内容，遵循现有目的地与返回行为。FAQ 保留搜索、分类、展开和指向可用页面的操作；关于显示真实安装版本、许可、项目链接及真实 App 更新状态。
- 动效设置使用 [AppearancePreferences.kt](../../../app/src/main/kotlin/com/elymbot/android/data/AppearancePreferences.kt) 中的 `MotionMode.STANDARD` / `REDUCED` 和 `MainActivity` 已持有并传给 `ElymBotApp` 的 `motionMode` / `onMotionModeChange`。通过回调保存，不另建偏好源。`STANDARD` 保留正常页面动效；`REDUCED` 直接呈现最终状态并保持焦点、返回和操作可用，同时服从 Android 系统关闭动画的设置。不要借实现设置入口重做已确认的动效设计。
- 所有静态可见文案、错误说明和无障碍标签分别放入 `app/src/main/res/values/strings.xml` 与 `app/src/main/res/values-en/strings.xml`，Compose 使用资源。动态值来自实际数据；不硬编码中英文，不添加说明性小字或纠错括注。
- 按原型结合实际 Compose 导航实现页面层级、搜索、滚动、选择器、状态变化和转场。服从[界面约束](../../rules/界面约束.md)关于页面标题、连续滚动与搜索、底部导航、安全区和弹层的要求；原型不授权新增底座能力或虚构数据。

## 范围与交付

- F028、F029 保持范围外，不实现、不改待办状态，也不把它们作为本页面的隐含依赖。
- 按总控冻结的稳定基线开始；实施前复核底座最终字段与本文的接口映射。真实联编期间发现缺口先交总控，不自行改共享契约。
- 稳定底座代码为 `9598ba3fc5e64cafd6fd60616e4dadae6924c184`。Room 8→9 迁移只新增启动平台选择表和 QQ 观察候选表，保留既有数据。无启动平台选择记录时默认选中当前可用平台；持久化空集表示用户明确取消全部选择。QQ 候选表初始为空；连接有效但无候选时服务返回空 `Available`，页面不得把它伪装成查询失败。底座变更文件按 Core、App 数据/更新/会话/接口、QQ 插件与对应测试分组列在 [W07 集成与验收 Feedback](feedback/W07-集成与验收-feedback.md)。
- 稳定基线的 App 检查命令为 `:app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest --offline --console=plain`，8 suites、22 tests 全部通过并成功组装 Debug 与 AndroidTest APK。此证据不代表 instrumentation、Room 8→9 真机迁移或 QQ 新观察路径的设备集成验收；页面实现仍需基于正式接口和实际 UI 检查。
- 完成交付时仅记录实际改动、正式入口、按 Checklist 执行的实际检查、结果及限制；不预填检查结论，不把未执行的真机或设备操作写成证据。
- 完成后通知用户页面实现已交付，供用户安排 GPT-6.1 High 独立审核；Neon 不替用户宣告审核通过。
