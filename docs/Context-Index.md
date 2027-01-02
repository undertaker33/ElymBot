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
| 平台与插件 | [平台契约](../core/src/main/kotlin/com/elymbot/core/contract/PlatformPluginContracts.kt) · [配对与引用契约](../core/src/main/kotlin/com/elymbot/core/contract/PlatformPeerContracts.kt) · [平台宿主](../app/src/main/kotlin/com/elymbot/android/session/AppPlatformRuntimeHost.kt) · [插件运行时](../app/src/main/kotlin/com/elymbot/android/runtime/pluginpackage/PluginRuntimeManager.kt) · [napcatqq](../plugins/qq/) · [定时任务](../plugins/scheduled-tasks/) · [联网搜索](../plugins/web-search/) · [微信](../plugins/wechat/) · [Telegram](../plugins/telegram/) |
| 权限与平台配置 | [权限中心](../app/src/main/kotlin/com/elymbot/android/ui/ToolPermissionsPage.kt) · [权限矩阵](../app/src/main/kotlin/com/elymbot/android/data/AppToolPermissionMatrix.kt) · [微信平台页](../app/src/main/kotlin/com/elymbot/android/ui/WechatPlatformPage.kt) · [Telegram 配置](../plugins/telegram/src/main/kotlin/com/elymbot/android/plugins/telegram/ui/TelegramSettingsPresenter.kt) · [联网额度交互](../app/src/main/kotlin/com/elymbot/android/ui/PluginUsageActions.kt) |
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
| T04 | [多平台接入与联网能力](work/T04-多平台接入与联网能力/T04-多平台接入与联网能力-spec.md) | `not_implemented` | 2027-01-02 [Stable 0.4.0 双源发布](work/T04-多平台接入与联网能力/feedback/W10-集成与交付-feedback.md#stable-040-双源发布)。T04 暂缓，待 T05 完成后接续。[Tasks](work/T04-多平台接入与联网能力/T04-多平台接入与联网能力-tasks.md) · [Checklist](work/T04-多平台接入与联网能力/T04-多平台接入与联网能力-checklist.md) · [T05 衔接](work/T04-多平台接入与联网能力/T04-多平台接入与联网能力.md#stable-范围与-t05-衔接) |

### T03 实施进度

T03 [原始 Checklist](work/archive/T03-会话运行可靠性与诊断/T03-会话运行可靠性与诊断-checklist.md) 已完成 36/36 并归档。Stable `0.3.0` 的同轮控制、上下文压缩、工具权限、QQ 恢复、定时管理、通知与诊断见[功能简表](product/ElymBot-功能简表.md#t03-交付范围)。首次配置两步引导见 [W07](work/archive/T03-会话运行可靠性与诊断/feedback/W07-Stable-文档与候选验收-feedback.md#首次配置两步引导)。正式发行信息见下方发布表。

[W07 集成与分批验收记录](work/archive/T03-会话运行可靠性与诊断/feedback/W07-集成与验收-feedback.md) · [Alpha.3 候选验收](work/archive/T03-会话运行可靠性与诊断/feedback/W07-A3-候选验收-feedback.md) · [Alpha.3 同轮控制界面复验](work/archive/T03-会话运行可靠性与诊断/feedback/W06-A3-同轮控制-feedback.md)

## 当前发布

| 频道 | 版本与范围 |
| --- | --- |
| Stable | [v0.4.0](../updates/stable/v0.4.0/CHANGELOG.md)（`versionCode=14`）。Release 与 Debug 各自独立安装，共用 Stable 插件目录。六款插件均为 `0.4.0`，最低宿主版本码 14。[GitHub 发行](https://github.com/undertaker33/ElymBot/releases/tag/v0.4.0-stable) · [Gitee 发行](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.4.0-stable) |
| 上一版 Stable | [v0.3.0](../updates/stable/v0.3.0/CHANGELOG.md)（`versionCode=9`），QQ 与定时任务插件均为 0.2.0。[GitHub 发行](https://github.com/undertaker33/ElymBot/releases/tag/v0.3.0-stable) · [Gitee 发行](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.3.0-stable) |
| Alpha | [v0.4.0-alpha.5](../updates/alpha/v0.4.0-alpha.5/CHANGELOG.md)（`versionCode=13`）发布 QQ 官方机器人插件 `0.4.0-alpha.5`，最低宿主版本码 13。Alpha 插件目录保留原 18 条并新增 1 条，Stable 未变。[GitHub 预发布](https://github.com/undertaker33/ElymBot/releases/tag/v0.4.0-alpha.5) · [Gitee 镜像](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.4.0-alpha.5) · [W10 发布与索引记录](work/T04-多平台接入与联网能力/feedback/W10-集成与交付-feedback.md#2026-12-28-alpha5-双源发布与索引同步) |
| 上一版 Alpha | [v0.4.0-alpha.4](../updates/alpha/v0.4.0-alpha.4/CHANGELOG.md)（`versionCode=12`）引入统一资料空间。[GitHub 预发布](https://github.com/undertaker33/ElymBot/releases/tag/v0.4.0-alpha.4) · [Gitee 镜像](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.4.0-alpha.4) |

**Alpha.3 及更早版本升级**　先另存重要资料，再卸载旧 Alpha 并重新安装。卸载会清除应用私有数据，无需删除用户选择的资料目录。外部 JSONL 副本不能恢复完整会话。详见[升级须知](product/ElymBot-功能简表.md#升级须知)。

**Alpha 插件**　QQ 官方机器人 `qq-official` 插件版本为 `0.4.0-alpha.5`，最低宿主版本码为 13，可从「插件 → 发现」单独安装。Telegram、微信 ClawBot、定时任务和联网搜索沿用 `0.4.0-alpha.3`，napcatqq（`qq`）沿用 `0.3.0-alpha.1`。安装入口见[平台与插件上手](../README.md#平台与插件上手)。

**Stable 0.4.0 索引**　GitHub `release-index`（`f8a1cf0`）与 Gitee `main`（`e66ecd8`）内容一致。两个固定 Raw 地址与两个提交地址均已匿名读取并验签。Alpha.5 频道保持不变。详见 [W10 双源核验](work/T04-多平台接入与联网能力/feedback/W10-集成与交付-feedback.md#stable-040-双源发布)。

**Stable 升级**　0.4.0 首次引入统一资料空间。请先另存重要资料及需要重建的任务，按[升级须知](../updates/stable/v0.4.0/CHANGELOG.md)卸载受影响的旧插件和旧 Stable，再安装新版并重新配置。卸载会清除应用私有数据，无需删除自行选择的资料目录。旧版包名和验证场景见[发布与签名规则](rules/发布与签名规则.md#app-内更新验收配对)。

### T04 验证记录

- 平台接入见 [napcatqq](work/T04-多平台接入与联网能力/feedback/W11-NapCat%20QQ接入-feedback.md)、[微信](work/T04-多平台接入与联网能力/feedback/W12-微信接入-feedback.md)和 [Telegram](work/T04-多平台接入与联网能力/feedback/W13-Telegram接入-feedback.md)。napcatqq 真实联验暂停，跨端识别与同步未验证。
- T04 Checklist 当前 70 项有效、54 项已勾选、16 项未完成。另有 1 项 T04.42 双 QQ 联验由用户撤销，原判据保留且未计为通过。T04.43 用户验收和此前其他未完成项保持原状态。QQ 官方机器人已交付单平台能力与证据，见 [W14 反馈](work/T04-多平台接入与联网能力/feedback/W14-QQ%20官方机器人接入-feedback.md)。
- 资料空间见[目录与会话归档](work/T04-多平台接入与联网能力/feedback/W20-资料目录与会话归档-feedback.md)、[检索与操作授权](work/T04-多平台接入与联网能力/feedback/W21-资料检索与操作授权-feedback.md)和[界面](work/T04-多平台接入与联网能力/feedback/W22-资料空间界面-feedback.md)。Telegram 和资料空间的用户验收按[集中验收决定](work/T04-多平台接入与联网能力/feedback/W10-集成与交付-feedback.md#2026-12-26-用户决定--接续与集中验收)另行记录。
