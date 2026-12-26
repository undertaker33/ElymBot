# ElymBot 当前上下文

通过 [文档索引](README.md) 查找产品决定和架构约束，沿真实调用链核对当前实现。

| 关注范围 | 当前入口 |
| --- | --- |
| Android 入口与基础界面 | [MainActivity](../app/src/main/kotlin/com/elymbot/android/MainActivity.kt) · [界面约束](rules/界面约束.md) |
| 首次配置与后台权限 | [配置引导](../app/src/main/kotlin/com/elymbot/android/ui/ElymBotHelp.kt) · [后台权限步骤](../app/src/main/kotlin/com/elymbot/android/ui/ElymBotBackgroundSettings.kt) |
| 会话、人格与上下文 | [会话服务](../app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt) · [历史存储](../app/src/main/kotlin/com/elymbot/android/data/JsonlSessionHistoryStore.kt) · [上下文编译](../core/src/main/kotlin/com/elymbot/core/context/ContextCompiler.kt) |
| 资料空间与会话资料 | [资料页面](../app/src/main/kotlin/com/elymbot/android/ui/MaterialSpacePage.kt) · [目录访问](../app/src/main/kotlin/com/elymbot/android/data/MaterialDocumentStore.kt) · [会话资料归档](../app/src/main/kotlin/com/elymbot/android/data/SessionMaterialArchive.kt) · [外部副本](../app/src/main/kotlin/com/elymbot/android/data/ManagedMaterialCopies.kt) · [使用说明](product/ElymBot-功能简表.md#资料空间使用) |
| 资料工具与历史授权 | [资料工具](../core/src/main/kotlin/com/elymbot/core/tool/MaterialFileToolSource.kt) · [文件访问](../app/src/main/kotlin/com/elymbot/android/session/AppMaterialFileAccess.kt) · [历史范围](../app/src/main/kotlin/com/elymbot/android/session/AppHistoryMaterialReader.kt) |
| 工具调用与权限 | [ReAct 循环](../core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt) · [工具注册表](../core/src/main/kotlin/com/elymbot/core/tool/ToolRegistry.kt) · [宿主准入](../app/src/main/kotlin/com/elymbot/android/session/AppToolAccessPolicy.kt) |
| 平台与插件 | [平台契约](../core/src/main/kotlin/com/elymbot/core/contract/PlatformPluginContracts.kt) · [配对与引用契约](../core/src/main/kotlin/com/elymbot/core/contract/PlatformPeerContracts.kt) · [平台宿主](../app/src/main/kotlin/com/elymbot/android/session/AppPlatformRuntimeHost.kt) · [插件运行时](../app/src/main/kotlin/com/elymbot/android/runtime/pluginpackage/PluginRuntimeManager.kt) · [napcatqq](../plugins/qq/) · [定时任务](../plugins/scheduled-tasks/) · [联网搜索](../plugins/web-search/) · [微信](../plugins/wechat/) |
| 权限与平台配置 | [权限中心](../app/src/main/kotlin/com/elymbot/android/ui/ToolPermissionsPage.kt) · [权限矩阵](../app/src/main/kotlin/com/elymbot/android/data/AppToolPermissionMatrix.kt) · [微信平台页](../app/src/main/kotlin/com/elymbot/android/ui/WechatPlatformPage.kt) · [联网额度交互](../app/src/main/kotlin/com/elymbot/android/ui/PluginUsageActions.kt) |
| QQ 历史授权与截断 | [宿主范围解析](../app/src/main/kotlin/com/elymbot/android/session/QqHistoryScopeResolver.kt) · [OneBot 历史窗口](../plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqOneBotHistory.kt) |
| 后台与诊断 | [前台运行](../app/src/main/kotlin/com/elymbot/android/runtime/background/PlatformForegroundRuntime.kt) · [诊断服务](../app/src/main/kotlin/com/elymbot/android/diagnostics/AndroidDiagnosticService.kt) |
| App、Core 和插件的实际构建边界 | [模块注册](../settings.gradle.kts) · [App 依赖](../app/build.gradle.kts) · [Core 配置](../core/build.gradle.kts) |
| 工具链、构建和检查 | [版本目录](../gradle/libs.versions.toml) · [构建入口](../README.md#构建与测试) |
| App 打包、发布与签名索引 | [发布与签名规则](rules/发布与签名规则.md) · [签名索引生成器](../scripts/create-signed-release-index.ps1) |

## current-status

按[状态维护规则](rules/WorkPackageRules.md#8-实施冻结与状态)登记。`not_implemented` 包含部分实施和验收未闭合的情况。跨包待补事项见[能力欠账](OutstandingDebtList.md)。

| 编号 | 工作包 | 状态 | 更新日期与验收证据 |
| --- | --- | --- | --- |
| T01 | [Core 和基础 App 重构](work/archive/T01-Core和基础app重构/T01-Core和基础app重构-spec.md) | `archived` | 2026-11-22 实体设备验收通过。[Checklist](work/archive/T01-Core和基础app重构/T01-Core和基础app重构-checklist.md) · [交付回顾与补验边界](work/archive/T01-Core和基础app重构/feedback/W01-总控与集成-feedback.md#2026-11-22-用户验收与包级关闭) |
| T02 | [ToolSystem 与节奏感 Reply、插件与平台接入、FAQ](work/archive/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ-spec.md) | `archived` | 2026-12-05 结项，PR #2、#3 先后合入。[验收汇总](work/archive/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/feedback/W07-集成与验收-feedback.md#2026-12-05--发布后-checklist-证据对照) · [Stable 发行](work/archive/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/feedback/W07-集成与验收-feedback.md#2026-12-05--stable-双源发布) |
| T03 | [会话运行可靠性与诊断](work/archive/T03-会话运行可靠性与诊断/T03-会话运行可靠性与诊断-spec.md) | `archived` | 2026-12-17 [实施进度与证据](#t03-实施进度) |
| T04 | [多平台接入与联网能力](work/T04-多平台接入与联网能力/T04-多平台接入与联网能力-spec.md) | `not_implemented` | 实施与验收进行中。napcatqq 真实联验因 QQ 安全中心风险设备下线提醒暂停，跨端识别与同步未验证。[Tasks](work/T04-多平台接入与联网能力/T04-多平台接入与联网能力-tasks.md) · [Checklist](work/T04-多平台接入与联网能力/T04-多平台接入与联网能力-checklist.md) · [W11](work/T04-多平台接入与联网能力/feedback/W11-NapCat%20QQ接入-feedback.md) |

### T03 实施进度

T03 [原始 Checklist](work/archive/T03-会话运行可靠性与诊断/T03-会话运行可靠性与诊断-checklist.md) 已完成 36/36 并归档。Stable `0.3.0` 的同轮控制、上下文压缩、工具权限、QQ 恢复、定时管理、通知与诊断见[功能简表](product/ElymBot-功能简表.md#t03-交付范围)。首次配置两步引导见 [W07](work/archive/T03-会话运行可靠性与诊断/feedback/W07-Stable-文档与候选验收-feedback.md#首次配置两步引导)。正式发行信息见下方发布表。

[W07 集成与分批验收记录](work/archive/T03-会话运行可靠性与诊断/feedback/W07-集成与验收-feedback.md) · [Alpha.3 候选验收](work/archive/T03-会话运行可靠性与诊断/feedback/W07-A3-候选验收-feedback.md) · [Alpha.3 同轮控制界面复验](work/archive/T03-会话运行可靠性与诊断/feedback/W06-A3-同轮控制-feedback.md)

## 当前发布

| 版本线 | 当前版本与状态 |
| --- | --- |
| Stable | [v0.3.0](../updates/stable/v0.3.0/CHANGELOG.md)（`versionCode=9`）已双源发布，QQ 与定时任务插件均为 0.2.0，最小宿主 code 9。 [GitHub 发行](https://github.com/undertaker33/ElymBot/releases/tag/v0.3.0-stable) · [Gitee 发行](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.3.0-stable) |
| Alpha | [v0.4.0-alpha.1](../updates/alpha/v0.4.0-alpha.1/CHANGELOG.md)（`versionCode=9`）提供 napcatqq、定时任务和联网三个独立插件。基础 APK 不预装插件。APK 和三个插件的双源附件名称、大小与 SHA-256 已核对。 [GitHub 发行](https://github.com/undertaker33/ElymBot/releases/tag/v0.4.0-alpha.1) · [Gitee 发行](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.4.0-alpha.1) |
| 历史 Alpha | [v0.3.0-alpha.3](../updates/alpha/v0.3.0-alpha.3/CHANGELOG.md)（`versionCode=8`），2026-12-16 已在 [GitHub](https://github.com/undertaker33/ElymBot/releases/tag/v0.3.0-alpha.3) 与 [Gitee](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.3.0-alpha.3) 发布。QQ 为 0.2.0-alpha.2，定时任务为 0.2.0-alpha.1。该版双源签名索引已核验，两端内容一致。 |

从旧聊天存储版本覆盖升级会清除历史、摘要、检查点及历史附件引用，升级前请另存重要内容。保留项见 [Stable 升级提醒](../updates/stable/v0.3.0/CHANGELOG.md)。

早期 `v0.2.0-alpha.1` 试制包沿用旧包名。安装与升级配对见[发布与签名规则](rules/发布与签名规则.md#app-内更新验收配对)。

本版 Alpha 的功能和限制见[功能简表](product/ElymBot-功能简表.md#alpha-v040-alpha1)。升级前请记录任务和插件设置，卸载旧版 QQ 与定时任务插件后再安装新版，旧插件数据与绑定不迁移。安装与跨版本限制见 [T04 工作包](work/T04-多平台接入与联网能力/T04-多平台接入与联网能力-spec.md)。napcatqq 真实联验因 QQ 安全中心风险设备下线提醒暂停，原因尚未确认，跨端识别和同步未验证。

当前源码的 T04 增补包含权限中心、三款原插件更新和微信插件，尚未作为上述版本发行。微信真机调试的范围与限制见 [W12 记录](work/T04-多平台接入与联网能力/feedback/W12-微信接入-feedback.md)。条件监控无可用来源。T04 验收状态以工作包记录为准。
