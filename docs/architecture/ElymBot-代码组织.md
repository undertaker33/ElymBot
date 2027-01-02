# ElymBot 代码组织

Core 与各插件保持物理隔离。Stable v0.4.0 的构建基线包含 `:app`、`:core` 和六个独立插件模块。

## 当前模块与运行接线

[Gradle 模块注册](../../settings.gradle.kts)中，App 通过 `implementation(project(":core"))` 依赖 Core。[ElymBotApplication](../../app/src/main/kotlin/com/elymbot/android/ElymBotApplication.kt) 装配会话服务、模型与上下文运行时、持久化和插件运行时管理。各插件为独立 Android Library，通过宿主契约接入。宿主在安装时校验签名插件包，运行时按安装实例加载。

[Stable v0.3.0](../../updates/stable/v0.3.0/CHANGELOG.md) 的插件目录提供 QQ 和定时任务。[Alpha v0.4.0-alpha.4](../../updates/alpha/v0.4.0-alpha.4/CHANGELOG.md) 沿用 Alpha.3 的插件目录，包含 napcatqq、定时任务、联网搜索、微信 ClawBot 和 Telegram。napcatqq 的插件 ID 与模块目录保持 `qq`。Alpha.5 增加独立 `qq-official` 模块，QQ 官方机器人和 napcatqq 使用不同插件身份。Stable v0.4.0 的六款插件均以 `0.4.0` 签名，宿主最低代码为 14。Stable v0.4.0 已在 GitHub 发布，Alpha.5 保持原有发布状态。完整模块名、入口类和打包命令见[插件身份与打包入口](../rules/发布与签名规则.md#插件身份与打包入口)。

## 先按职责定位，再看职责内部的分层

```text
app/                       Android 启动、导航、基础界面和依赖装配
core/                      Agent 执行、上下文装配、文本和视觉模型
plugins/
  qq/                      napcatqq 安装登录、OneBot、收发和设置
  scheduled-tasks/         任务配置、调度和运行记录
  web-search/              联网搜索（Web Search）
  wechat/                  微信 ClawBot 扫码、消息与媒体协议
  telegram/                Telegram Bot API、群组话题、只读频道与媒体
  qq-official/             QQ 官方机器人扫码、私聊与群 @ 消息
docs/                      产品决定、设计与工程说明
```

人格、聊天、基础设置和插件管理入口按需在 `app/` 内部分包。Core 内部按 `agent/`、`context/`、`model/` 等职责组织。每个插件拥有自己的源码、资源和测试目录，例如 `plugins/qq/src/main/kotlin/` 和 `plugins/qq/src/test/kotlin/`。较复杂的插件可在内部按实际职责划分，例如 QQ 的 `login/`、`onebot/`、`runtime/` 和 `ui/`。目录与 Kotlin 包结构保持对应。 [Android 应用架构](https://developer.android.com/topic/architecture) · [Kotlin 源码组织](https://kotlinlang.org/docs/coding-conventions.html#source-code-organization)

例如修改 QQ 登录时，从 `plugins/qq/` 就能找到登录实现、设置和对应测试。Spring MVC 的 Controller、Service、Repository 分工适合帮助理解请求入口、业务处理和数据访问。ElymBot 的输入来自界面、消息通道和定时任务，代码导航以功能归属为主，内部再根据职责选择所需的层次。 [Android 模块化模式](https://developer.android.com/topic/modularization/patterns)

## 把插件边界落实到构建

插件的 `prepare` 只构造运行句柄和读取已有配置。候选可能加载失败、被取消或被宿主拒绝，因此准备阶段不得修改安装数据、登录状态或外部资源。持久化修订号、配置写入和资源启动须放在宿主激活后的显式操作中。宿主负责创建隔离的数据目录，更新失败时保留原安装与运行身份。

- **源码边界。** 每个插件使用自己的 `plugins/<插件标识>/`。Core 不引用具体插件，插件之间不直接依赖彼此的实现。插件与宿主之间只通过实际接入需要的契约交互。
- **编译边界。** App 依赖 Core 并装配通用插件加载入口，基础 APK 不打包可选插件的实现和专用资源。插件模块通过 Core 公共契约与宿主交互。模块内部优先收窄可见性，只有真实跨模块使用的类型才成为契约。
- **拆分粒度。** `agent/`、`context/`、`model/` 可先作为 Core 内部的 Kotlin 包。需要强制依赖方向、独立构建或隔离平台依赖时，再升级成 Gradle 子模块。小功能也可先放在所属功能的包里。
- **交付边界。** 先安装基础 APK，再按需安装和删除插件。App 包含通用插件分发、校验与动态加载宿主；各插件独立签名为 `.elymbot-plugin` 包，AAR 仅用于构建验证。napcatqq 所需的 Ubuntu rootfs、Linux QQ、NapCat 和运行附件按发行配置提供。宿主按安装身份以 `DexClassLoader` 加载插件代码。

## T04 界面与运行边界

[权限中心](../../app/src/main/kotlin/com/elymbot/android/ui/ToolPermissionsPage.kt)按实际安装能力展示来源入口。QQ 的账号工具总开关与来源权限分开保存，执行时由[宿主权限策略](../../app/src/main/kotlin/com/elymbot/android/session/AppToolAccessPolicy.kt)复查授权交集。微信只提供扫码本人来源。

[微信模块](../../plugins/wechat/)持有配对数据与协议令牌，负责认证和收发。宿主通过[可选平台契约](../../core/src/main/kotlin/com/elymbot/core/contract/PlatformPeerContracts.kt)读取已认证的配对身份，并按原消息 ID 指定回复上下文。插件核对对应消息并处理协议上下文。真机调试范围见 [W12 记录](../work/T04-多平台接入与联网能力/feedback/W12-微信接入-feedback.md)。

[Telegram 模块](../../plugins/telegram/)负责 Bot Token 验证、账号存储、长轮询和消息转换。[App 平台页](../../app/src/main/kotlin/com/elymbot/android/ui/BotPlatformPage.kt)通过[插件配置接口](../../plugins/telegram/src/main/kotlin/com/elymbot/android/plugins/telegram/ui/TelegramSettingsPresenter.kt)管理主人、私聊、群组、论坛话题与只读频道。回复按原账号、会话和话题投递。接入与独立打包见 [W13 记录](../work/T04-多平台接入与联网能力/feedback/W13-Telegram接入-feedback.md)。

[QQ 官方机器人插件](../../plugins/qq-official/)通过官方扫码登录，处理私聊与群内 @ 机器人事件。绑定主人的私聊接入主会话，其他获准私聊和群聊分别使用各自会话。宿主按来源准入和权限中心的设置执行。当前不接收频道消息或群内全部消息。界面与协议交付记录见 [W14 T04.41](../work/T04-多平台接入与联网能力/feedback/W14-QQ%20官方机器人接入-feedback.md#t0441-qq-官方机器人接入与独立打包)。

App 通过 `PluginUsageProvider` 查询联网插件的服务状态和额度。插件读取密钥并传给服务请求，服务实现不保存密钥。套餐、Key 和按量额度分别报告。Key 未设独立上限时可按套餐估算基础搜索次数，套餐额度未知时不推算。无 Key 网页读取独立运行。

[人工回复界面](../../app/src/main/kotlin/com/elymbot/android/ui/ManualReplySheet.kt)显示平台与会话类型及原消息摘要。宿主在[会话服务](../../app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt)中复核原目标并记录投递结果。明确失败的人工记录可移除，未知结果需先核实。回退和重置清理活动历史中的后续平台来信与人工回复，同时保留防重和外部发送回执。

[定时任务宿主](../../app/src/main/kotlin/com/elymbot/android/session/ScheduledTaskHost.kt)通过 `ScheduledTaskPendingActionProvider` 读取待确认的原动作，执行前核对版本、目标和当前授权。投递提交与暂停等任务变更串行处理。

[T04 增补](../work/T04-多平台接入与联网能力/T04-多平台接入与联网能力-spec.md)规定 App 平台页右上角展示处理器型号、内存容量和建议同时开启的平台数三列静态表。平台启停仍使用真实运行状态。QQ 插件提供实际启动、登录与重连状态，App 在同一加载卡首帧显示「正在启动 QQ 服务」和进度条，真实百分比到达后原位更新并处理取消。相关实现与验收状态以工作包记录为准。

## T04 消息与资料空间

[Core 消息契约](../../core/src/main/kotlin/com/elymbot/core/contract/MessageContracts.kt)定义有序消息段、来源和引用。[App 输入投影](../../app/src/main/kotlin/com/elymbot/android/session/ModelInputProjection.kt)在授权与统一预算内处理媒体，Android 解码、字幕、抽帧和文件提取位于 App 的 `runtime/media/`。Core 提供模型音频转写契约，插件负责各自协议的媒体收发。宿主按来源和目标复核已有媒体。QQ 图、音、视频和文件已离线适配。本轮不接独立 STT，今后接入时须更新微信、QQ 等相关插件。此范围不提供媒体生成或语音合成。

[资料空间页面](../../app/src/main/kotlin/com/elymbot/android/ui/MaterialSpacePage.kt)通过 [资料状态](../../app/src/main/kotlin/com/elymbot/android/ui/MaterialSpaceState.kt)和[预览](../../app/src/main/kotlin/com/elymbot/android/ui/MaterialSpacePreview.kt)展示目录、会话与类型视图。系统目录选择器的授权由 App 的 [MediaSpaceStore](../../app/src/main/kotlin/com/elymbot/android/data/MediaSpaceStore.kt) 持有。[MaterialDocumentStore](../../app/src/main/kotlin/com/elymbot/android/data/MaterialDocumentStore.kt)按当前根、文档身份和内容指纹访问普通文件及工作区。根目录中的普通文件按需枚举，工作区位于所选根内，旧私有工作区不再作为文件工具根。

[SessionMaterialArchive](../../app/src/main/kotlin/com/elymbot/android/data/SessionMaterialArchive.kt)从内部会话事实提供历史、摘要、检查点、工具结果和附件。[ManagedMaterialCopies](../../app/src/main/kotlin/com/elymbot/android/data/ManagedMaterialCopies.kt)在所选根维护分类副本，外部修改不会回灌。回退和删除更新可核实的副本。切换目录仅遍历新根，旧引用按原授权及身份核对，撤权后停止访问。外部移动、删除或替换附件会使引用失效，消息保留。管理普通文件不能绕过受管分类或会话边界。

[AppMaterialFileAccess](../../app/src/main/kotlin/com/elymbot/android/session/AppMaterialFileAccess.kt)为资料工具解析当前根中的普通文件，按来源复核权限及操作目标。[AppHistoryMaterialReader](../../app/src/main/kotlin/com/elymbot/android/session/AppHistoryMaterialReader.kt)从内部有效历史提供受限跨会话查询与附件读取。Core 定义[资料工具](../../core/src/main/kotlin/com/elymbot/core/tool/MaterialFileToolSource.kt)及 `HistoryRead`；外发与文件操作分别授权。用户操作见[资料空间使用](../product/ElymBot-功能简表.md#资料空间使用)。

## 参考项目

- **Now in Android** 展示如何用 App 模块装配功能，并将页面状态及实现放在所属功能模块。ElymBot 可借鉴功能归属和依赖方向。 [官方示例](https://github.com/android/nowinandroid/blob/main/docs/ModularizationLearningJourney.md)
- **Thunderbird for Android** 展示了较大 Kotlin Android 项目如何用独立模块和明确的接口边界控制依赖。ElymBot 可借鉴它的可见性约束，等实际出现跨模块接口再考虑独立 API 模块。 [项目模块文档](https://thunderbird.github.io/thunderbird-android/docs/latest/architecture/module-structure.html)
