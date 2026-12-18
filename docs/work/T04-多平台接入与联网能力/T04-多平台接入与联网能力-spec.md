# T04-多平台接入与联网能力 Spec

[原任务书](T04-多平台接入与联网能力.md) · [实施顺序](T04-多平台接入与联网能力-tasks.md) · [验收清单](T04-多平台接入与联网能力-checklist.md) · [交互原型](ElymBot-T04.html)

## 决定与验收边界

2026-12-17 拆包。以原任务书第 1–9 节、D01–D18、A01–A21 和下列用户增补为准。原型供对照交互路径，示例账号、按钮和模拟结果不证明接口可用。当前只完成基线核验与分工，未启动实施。

**同日用户增补 P01**　「每个插件的打包脚本都拆成独立的」。覆盖 NapCat QQ、微信、Telegram、QQ 官方机器人、小黑盒、B 站、联网和定时任务八个插件。每个插件在自己的模块下维护可直接执行的 `package-plugin.ps1`，自行确定构建目标、插件标识、入口类、专用资源及校验要求，只生成自己的签名包。调用者无需挑插件或补填其他插件的入参。允许复用与插件无关的签名、校验和归档函数，禁止八个脚本仅向统一选择器转发 ID。最终移除原统一打包命令与插件枚举分发，保留公共目录、发行索引和宿主验签职责。每个插件随其交付轮独立验包，末轮核齐八份记录。

**最终场景**　在 App 委托「这个 UP 主下次发视频时，在新视频评论区 @ 我」。先绑定可信账号、作者、目标与被提及者。无变化时模型调用数为零。新视频出现后有且仅有一次原位有效提及，主会话有回执，单次任务完成。并行的好友、群聊和其他已登录平台没有收到该动作或任务回执。

## 基线核验

2026-12-17 在建分支前核对 `git status --short --branch --untracked-files=all`、`git rev-parse main origin/main` 和 `git ls-remote origin refs/heads/main refs/heads/release-index refs/tags/v0.3.0-stable`。本地 main、远端跟踪和远端 main 一致，以 `86ccb05591ef133f824049aa1801c67130b4ecee` 为任务分支起点。无已跟踪改动或暂存项，未跟踪文件仅为本目录原任务书和 HTML。原文中的「未核验开发机」为成稿时情况。

2026-12-17 按用户指定的临时分工，由 GPT-6.1 Terra High 补做拆包文档独立复核。复核覆盖八个独立打包入口、六轮用户验收顺序、授权复查、未知投递和共享文件归属。发现总控与实施人员的构建职责重叠，分派调整见 [Tasks](T04-多平台接入与联网能力-tasks.md#分组与实施顺序)。本次只读复核不计入实施阶段的 T04.52 包级审核。

- Stable 标签在 `4aeac916af8deb1592020ffce2b032bd5335cbbc`，远端 release-index 在 `a60cec15e21bd83be462e758bb2170a5eba46e17`。`git diff --name-status 4aeac91..86ccb05` 仅有文档、工作包归档和更新说明变化。原文 20 个固定版本文件引用及行号范围均能在该提交定位。[App 默认 Stable](../../../app/build.gradle.kts#L42-L53) 仍为 0.3.0（9），不据此预定 T04 发行号。
- [T03 原清单](../archive/T03-会话运行可靠性与诊断/T03-会话运行可靠性与诊断-checklist.md) 已勾 36/36，Alpha.2 另计 23 项。[重构待办](../../重构待办清单.md) 的 F025、F028 尚有旧阶段描述。回归以源码和对应证据为准，交付时同步 F002、F018、F025–F028、F045–F047。归档记录不能证明 T04 已接通。
- **自动化基线**　现有 8 个 JVM 测试类共 38/38 通过，Core 22、App 9、定时插件 7，零跳过。首次启动未定位 SDK，在命令环境指定已安装的 Android SDK 后离线重试成功。用于核对原有消息与工具契约、来源、重启和调度行为。未构建 T04 候选，未接设备、登录账号、调用收费接口或对外发信。

```powershell
.\gradlew.bat :core:test --tests '*CoreContractsTest' --tests '*PluginContractsTest' --tests '*ToolRegistryTest' :app:testDebugUnitTest --tests '*ToolPermissionSourceTest' --tests '*ScheduledTaskRoutePolicyTest' --tests '*PlatformProcessRestartTest' :plugins:scheduled-tasks:testDebugUnitTest --tests '*ScheduleCalculatorTest' --tests '*ScheduledTaskSchedulerTest' --offline --console=plain
```

| 验证位置 | 当前事实与拆包影响 |
| --- | --- |
| [模块](../../../settings.gradle.kts) · [根构建](../../../build.gradle.kts#L25-L40) · [统一脚本](https://github.com/undertaker33/ElymBot/blob/86ccb05591ef133f824049aa1801c67130b4ecee/scripts/package-plugin.ps1#L1-L27) | 仅注册 QQ、定时两款插件。Gradle 与 PowerShell 各有一份允许列表。P01 同时拆开脚本入口和构建目标，不能只改脚本名。当前打包路径取 DEX 和模块资源，专用资源须在成品核验。 |
| [加载](../../../app/src/main/kotlin/com/elymbot/android/runtime/pluginpackage/PluginRuntimeLoader.kt#L45-L69) · [实例](../../../app/src/main/kotlin/com/elymbot/android/runtime/pluginpackage/PluginRuntimeManager.kt#L264-L282) | Loader 给工具盖安装身份。启用已停用插件会生成新实例 ID。恢复任务要核对同一次安装和当前运行身份，不能只靠相同插件名，也不能复用旧句柄。 |
| [消息](../../../core/src/main/kotlin/com/elymbot/core/contract/MessageContracts.kt) · [QQ 入口](../../../plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqPluginEntrypoint.kt#L356) | 已有五类段、路由与引用，QQ 的 `toolSources` 为空。目录查询界面和协议方法不能替代插件 Tool 的发现、执行与回执。 |
| [入站](../../../app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt#L3373-L3401) · [绑定](../../../app/src/main/kotlin/com/elymbot/android/data/PlatformStorage.kt#L17-L72) | 入站限定 QQ，绑定主键及消息去重索引未包含安装实例。新专属会话取主会话人格，已有外部会话只读。须区分安装、账号、讨论串与交互者，防止同号跨域串用。 |
| [回复快照](../../../app/src/main/kotlin/com/elymbot/android/session/AppReplyTargetSnapshotProvider.kt#L81-L119) · [装配](../../../app/src/main/kotlin/com/elymbot/android/ElymBotApplication.kt#L201-L288) · [工具策略](../../../app/src/main/kotlin/com/elymbot/android/session/AppToolAccessPolicy.kt#L144-L218) | 定时轮会枚举绑定的 QQ。主人权限、工作区和目标复核有 QQ 特判。须分别替换，验证无目标不外发与非私聊权限上限。 |
| [任务契约](../../../core/src/main/kotlin/com/elymbot/core/contract/ScheduledTaskContracts.kt#L107-L169) · [任务页](../../../app/src/main/kotlin/com/elymbot/android/ui/ElymBotScheduledTasks.kt#L455-L459) | 已有周期、限次、日期和回执。页面以 `nextRunAt == null` 推断结束，筛选仅有全部、启用、暂停。需要持久状态与独立动作结果。 |
| [Tavily Search](https://docs.tavily.com/documentation/api-reference/endpoint/search) · [Tavily Extract](https://docs.tavily.com/documentation/api-reference/endpoint/extract) | 文档核对了鉴权、关键词搜索与指定 URL 提取。提取可在同一响应内分成功和失败项。可用性、实际额度与网络效果待配置后验证。 |

## 行为与架构约束

沿用[现有代码组织](../../architecture/ElymBot-代码组织.md)与[运行边界](../../architecture/ElymBot-Minimal-Core设计.md)。下表规定跨模块的交付结果，具体操作和反例见[原任务书](T04-多平台接入与联网能力.md#用户验收)。

| 主题 | 必须保持的行为 |
| --- | --- |
| 契约与隔离（第 2 节） | Core 保持纯 JVM，一个 ReAct 循环、一套工具注册和顺序回填。平台插件负责协议、登录、媒体、事件、自有工具和专用界面。App 持有可信身份、绑定、授权、历史、投递和通用界面。基础 APK 可独立聊天，排除插件实现与专用资源。消息保序，真实提及、引用、根评、父评和媒体范围可核对。未知段保留占位，能力不足明确失败。 |
| 来源与回复（D01–D03、D07） | App 普通输入仅写当前会话。已绑定本人私聊与本人有效社区请求共享唯一主会话队列，前者回原私聊，后者回原评论。本人群聊仍隔离。其他来源按账号、会话、内容串及交互者隔离。新建专属会话才应用账号人格或跟随当时主会话人格。同会话有序，不同会话可并行。问答、转向、暂停、重试、重启沿原发起者和原目标，仅有效本人私聊接管能改变后续去向。 |
| 人工与托管（D04、D05、D06、D13–D15） | 先选支持的账号类型再登录。换类型保留自设规则、应用默认值前提示。换账号重新核验绑定与私权。共享账号默认仅记录，支持手动、始终、跨日时段、首条未回复计时。人工回复取消该会话未发段并暂停，期限可调，30 分钟沿用原文建议。Bot 默认准入私聊、群内被提及回复，人工发言后默认继续。独立授权任务照常。无法识别人工时明示限制并可手动接管。代回复须有可见目标，不调用模型，合并回传。 |
| 触发与隐私（D05、D06、D08、D16） | 群按发言者隔离，仅获准公共历史例外。历史补拉只作背景。社区首次须白名单和真实 @，仅同人同串直接回 Bot 可免再次 @。第三人另判。本人公开请求默认只用获准公开材料，构造模型请求前限制摘要、历史回读、附件、旧产物和重试。完整模式须确认原文风险提示，关闭立即收紧。上下文放宽不提升工具权限。发现、执行及外发前均按当前授权复查。 |
| 联网（D09、D18） | 一个可装卸插件，`web_search`、`web_fetch`、`web_extract` 分别授权。无 Key 仅设备读取可用。指定 URL 优先普通读取，登录、动态空壳及正文不足可区分，Agent 自选获准工具。通用读取无平台凭据，私有或含密钥地址不送云提取。保留来源与长结果定位，外部内容不能改写授权。 |
| 定时（D10、D17） | 沿用定时插件与主会话，时间感知、请求去重和修订复核保留。绑定创建时授权和终止条件，执行取当前仍有效的交集。事件与轮询共用进度和去重依据，批内逐项恢复，未知先核实。未指定目标只写 App，已由工具发送的动作不再由 reply 发送。状态为运行中、已暂停、依赖缺失、已完成。按原文六类完成规则验收，计次与动作成败分开，重新启用保留回执且不重播。 |
| 视频（D11） | B 站同轮交付三种入口、资料与评论、字幕、授权媒体下载、无字幕转写、抽帧、时间段问答和原位回复。说明实际材料，资源有界、可取消、可清理。 |
| 运行与升级（D12） | 多平台同时在线。前台、重连、通知和诊断隔离，显式退出不重登。平台页右上角打开固定三列表格，列为处理器型号、内存容量和建议同时开启的平台数。表格静态呈现，不读取、估算、调节或限制实际性能。NapCat QQ 启动与重连使用同一张加载卡，首帧显示「正在启动 QQ 服务」和进度条，收到真实百分比后原位更新；卡片可取消，不出现空白前置加载或伪造百分比。新旧实例隔离，发布说明写明「请先卸载旧版受影响插件，再安装新版插件，重新登录并配置账号、绑定和权限」。不迁移旧插件数据、协议和绑定，不清除无关 App 数据。 |

**2026-12-17 用户增补**　以[原任务书增补](T04-多平台接入与联网能力.md#2026-12-17-用户增补--性能建议与-qq-加载)替代 D12 性能建议和 A17 的对应旧条款。T04.22 验证静态表的三列及旧实现清理，T04.23 验证右上角入口、QQ 加载卡首帧及真实百分比原位更新。原有运行、通知、语言、动效、风险与诊断验收继续适用。此前估算、权重与预算编辑证据不证明增补通过。

**2026-12-18 用户增补**　[原任务书增补](T04-多平台接入与联网能力.md#2026-12-18-用户增补--napcat-qq-托管与主人绑定)仅替代 QQ 客户端人工发言识别相关规则。QQ 托管设置用「暂停托管」按钮选择预设或自定义分钟，确认后立即暂停当前账号各会话的自动回复，显示截止时间并可立即恢复。到期恢复原策略，重启保留，不补答旧消息。其他账号、授权定时、人工及单会话显式暂停不受影响。ElymBot 代回复不触发暂停，回声去重继续生效。主人绑定从当前账号已核实的新私聊实时选择。

## 分轮交付与未验条件

1. 基座完成通用宿主、联网、定时、界面和独立打包基础，自测通过直接进入 NapCat QQ。仅以通用测试实现验证未接平台的契约，不提前探索后续平台。
2. NapCat QQ → 微信 → Telegram → QQ 官方机器人 → 小黑盒 → B 站。每轮先核实真实接口，再实施、集成、自测和交付。**用户明确通过当前平台才能开始下一平台的探索**。每轮独立记录 A02 和适用场景，最后一个依赖就绪时做跨平台验证，回归随当前轮修复复验。A13、A19–A21 与 B 站同轮。
3. 拆包时尚未核验六个平台的新链路、账号资质、事件与人工消息可见性、真实提及、视频模型或后台存活。不得假定特定协议、服务器或资质已可用。限于获准测试账号和目标。在当前轮记录限制、证据、影响和替代路径，只有要改变已定边界时才请用户决定。未受影响的工作在本轮继续。
4. 交付 App、六个平台与联网、定时共八份独立插件的实际组合，各轮安装步骤、能力与工具权限表、性能建议表、可复现证据和用户结论。同步产品、架构、使用说明、FAQ 与升级说明。PR、合并及对外发布另按授权办理。

## 能力欠账

NapCat QQ 阶段的分享卡片只验解析和内容引用。待 B 站可读媒体后，在同一包内补验 QQ 分享到视频问答及原路回复，见 [T04.50](T04-多平台接入与联网能力-checklist.md#t0450-b-站联验与交付) 和[欠账表](../../OutstandingDebtList.md)。该项不另开视频工作包或验收轮次。

## 范围外

不做单插件多账号同时在线、逐联系人托管或人格、长期记忆、通用 SubAgent、独立视频助手、聊天语音与音色克隆、第三方 SDK、通用触发器管理、免 Key 搜索、旧多引擎聚合与搜索页兜底、全站爬取和研究工具。NapCat 的 Linux 环境仅用于本插件。
