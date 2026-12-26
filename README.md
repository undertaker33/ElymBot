# ElymBot

![Stable](https://img.shields.io/badge/stable-v0.3.0-f59e0b)
![Alpha](https://img.shields.io/badge/alpha-v0.4.0--alpha.3-0ea5e9)
![Android](https://img.shields.io/badge/Android-minSdk%2026-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4.21-7F52FF?logo=kotlin&logoColor=white)
![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)

ElymBot 是一款原生 Android 个人助手。接入你选择的 OpenAI 兼容模型服务，就能在手机上用文字或图片对话。助手处理请求时，你可以查看工具进度、暂停、补充要求，或切到另一个会话继续聊天。

基础 App 可独立使用，基础 APK 不预装插件。按需安装平台和定时任务插件后，你可以在微信或 QQ 里接着 App 主会话聊，也可以直接告诉助手何时提醒你。

[核心功能](#核心功能) · [下载与安装](#下载与安装) · [快速上手](#快速上手) · [项目架构](#项目架构) · [开发环境](#开发环境) · [构建与测试](#构建与测试) · [文档与版本记录](#文档与版本记录)

## 核心功能

**Stable v0.3.0** 的主要功能如下。**Alpha v0.4.0-alpha.3** 还提供 Telegram、微信 ClawBot、权限中心、聊天媒体与按会话归档附件的资料目录。插件用法见 [Alpha 插件上手](#alpha-插件上手)。Alpha.4 的资料空间功能见 [Alpha.4 版本说明](#alpha4-版本说明)。

| 方向 | 主要能力 |
| --- | --- |
| 人格与会话 | 自定义人格提示词、头像和封面，按标签、收藏或关键词查找。主会话切换人格时保留历史，专属会话固定人格。多个会话可同时生成回复，支持未读提示和批量删除。 |
| 对话控制 | 随时暂停、继续或停止。生成中补充要求，或暂停后发送新要求，助手会在同一轮继续处理。遇到追问可选答案或直接输入。请求失败后可重试已发送的内容。 |
| 工具与进度 | 展开查看执行步骤和结果，按需打开大段结果。助手可查询时间、插件工具和调用说明，也可用 `ReadFile` 读取文本、`Grep` 搜索内容、`Glob` 查找文件名。 |
| 历史与上下文 | 上滑分段加载早期消息并保留阅读位置。用 `/status` 查看会话阶段、模型、检查点和上下文用量。长对话自动压缩，也可在空闲时用 `/compact` 手动压缩，原始历史仍可通过 `HistoryRead` 回读。 |
| 快捷指令 | 用 `/help` 查看指令。在空闲的主会话中输入 `/persona` 查看编号，`/persona N` 按编号切换人格。用 `/mark` 创建检查点。`/checkpoint` 列出检查点。用 `/checkpoint N` 回退到指定检查点或用 `/reset` 回到当前检查点时，会删除之后的对话与检查点。**1 号检查点是空白起点，回到 1 号会清空当前会话的聊天记录并删除所有后续检查点。** |
| 模型与回复 | 分别选择文本和视觉模型，支持可用性、视觉和工具调用探测。默认开启时间感知，回复可分条发送并按内容调整间隔。 |
| QQ 与定时任务 | 绑定本人私聊共享主会话，按接入规则处理群消息。用自然语言创建或修改定时任务，从任务卡片查看详情和运行记录。 |
| 界面与通知 | 支持简体中文、英语、跟随系统语言、浅色与深色主题及减少动效。新消息通知可开关，点击可进入对应会话，锁屏预览遵循系统设置。 |
| 维护与诊断 | 从「设置」→「存储与缓存」查看并清理缓存，保留使用中的资源。从「常见问题」→「问题诊断」检查模型、通知、后台、平台和会话状态，保存或分享脱敏诊断包。配置好文本模型后还可发起智能诊断。 |

## 下载与安装

支持 **Android 8.0（API 26）** 及以上版本。

| 频道 | 当前版本 | 说明 | 获取方式 |
| --- | --- | --- | --- |
| Stable | `v0.3.0`，code 9 | 正式稳定版，适合日常使用（提供正式版与可共存调试版）。QQ 和定时任务插件均为 0.2.0。 | [GitHub 发行](https://github.com/undertaker33/ElymBot/releases/tag/v0.3.0-stable) · [Gitee 镜像](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.3.0-stable) · [Stable v0.3.0 更新日志](updates/stable/v0.3.0/CHANGELOG.md) |
| Alpha | `v0.4.0-alpha.3`，code 11 | 预览版（桌面名称「ElymBot-α」），使用独立包名，可与 Stable 并存。Telegram、微信、定时任务和联网搜索插件均为 0.4.0-alpha.3，napcatqq（`qq`）沿用 0.3.0-alpha.1。 | [GitHub 发行](https://github.com/undertaker33/ElymBot/releases/tag/v0.4.0-alpha.3) · [Gitee 镜像](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.4.0-alpha.3) · [Alpha v0.4.0-alpha.3 更新日志](updates/alpha/v0.4.0-alpha.3/CHANGELOG.md) |

> 应用内更新与插件下载支持 GitHub / Gitee 双源切换与断点续传。Stable 的两个插件和 Alpha 的五个插件均仅支持 ARM64（`arm64-v8a`）设备。请按所装 App 的频道和上表版本选择插件，勿跨频道混装。

> [!WARNING]
> **升级至 Stable v0.3.0 时**，从 Stable v0.2.0 等使用旧聊天存储的版本覆盖升级前，请另行保存重要内容。应用内暂无聊天备份与恢复入口。该次覆盖升级会清除旧聊天记录、摘要、检查点和历史附件引用，重置未读状态。待处理的旧消息和回复会停止处理，旧回复不会重新投递。模型服务与凭据、人格、平台绑定和插件业务数据会保留。
>
> **从 Alpha v0.4.0-alpha.1 升级至 Alpha.2 或 Alpha.3**，请更新联网搜索和定时任务插件以使用新版探测、额度与任务确认功能。napcatqq 沿用原版本。微信需首次扫码连接。更早版本升级至 Alpha.1 的插件卸载重装要求见 [Alpha.1 更新日志](updates/alpha/v0.4.0-alpha.1/CHANGELOG.md)。

> [!CAUTION]
> **napcatqq 接入 QQ 存在账号风险。**

## Alpha.4 版本说明

Alpha `v0.4.0-alpha.4`，code 12，扩展了资料空间，支持统一查看文件与会话资料、按来源授权检索和文件操作。使用方法见[统一资料空间](#统一资料空间)，版本变化见 [Alpha.4 更新日志](updates/alpha/v0.4.0-alpha.4/CHANGELOG.md)。Telegram、微信、定时任务和联网搜索插件沿用 `0.4.0-alpha.3`，napcatqq 沿用 `0.3.0-alpha.1`。

> [!WARNING]
> 升级须知：本版不支持旧版数据迁移。请先另存重要资料，再卸载旧版，重新下载并安装新版。卸载会清除应用私有数据。无需删除自行选择的资料目录。

## 快速上手

以下以 **Stable v0.3.0** 为例，Alpha 的插件入口见 [Alpha 插件上手](#alpha-插件上手)。日常使用可从上表下载 `ElymBot-v0.3.0-release.apk`。首次打开时请准备好模型服务地址、API Key 和支持工具调用的文本模型。

1. **配置模型和主会话**。首页出现「配置对话模型」提示时，点「开始」进入「首次配置」。添加 OpenAI 兼容服务，填写地址与 API Key，拉取模型列表或手动填写模型 ID。选择文本对话模型，点击「验证工具调用」，通过后创建或启用主会话人格，点击「下一步」。如需图片对话且文本模型不支持视觉，可在「配置」中另选视觉模型。
2. **设置通知和后台权限**。按需开启通知、检查后台限制，点击「开始聊天」。之后可从「设置」→「后台运行与权限」查看平台保活、唤醒锁、电池优化等状态。如果切回应用后才集中收到回复，在 realme 的系统「应用耗电管理」中为 ElymBot 开启「允许后台活动」。

第一步未完成时可点「稍后」进入第二页，再点「稍后」退出。需要补配时，进入「设置」→「常见问题」，展开「如何完成首次配置？」，点击「打开首次配置」。API Key 保存在设备本地配置中，请勿公开分享。

**试试中途修改要求。** 发送「帮我安排周末两天的旅行」，在生成时点「暂停」，再发送「只安排周六，全程坐地铁」。助手会按新要求继续这一轮，无需重发原问题。

### 工具权限与插件

以下为 Stable v0.3.0 的权限与插件设置。Alpha 的权限入口见 [Alpha 插件上手](#alpha-插件上手)。

在「工具权限」中分别设置 App 主会话、专属会话、已绑定的本人 QQ 私聊、其他 QQ 会话和定时任务的权限。只读文件工具可禁用或限定为本会话的工具结果。获授权的 App 主会话和已绑定且获授权的本人 QQ 私聊还可读取主会话私有工作区。其他来源最多只能读取获准的本会话工具结果。这些权限不提供对手机其他文件的访问。

从「插件」选择版本并安装，在「已安装」中打开详情可启用或停用插件。

- **QQ**。在 ARM64 设备上安装并启用 QQ 插件，进入「平台」→「QQ」→「启动 QQ」。出现二维码时，用手机 QQ 扫码。可保存单账号登录态并选择是否自动登录。通过「主会话私聊绑定」绑定本人私聊，换账号后需重新绑定。主会话主动暂停后，可在已授权的绑定私聊发送「继续」，后续回复会发到该私聊。
- **群聊**。在 QQ「接入规则」中设置允许接入的群与触发条件。同群请求按顺序处理，只有发起人能回答对应追问。按需在「记录全员上下文的群聊」中选择获准的群，可补录最近最多 50 条消息，补录本身不会触发回复。
- **定时任务**。在获授权的 App 主会话中发送「每天早上八点提醒我带钥匙」。如果没有指定时间，助手会追问。也可在已授权的本人 QQ 私聊中管理任务。安装并启用定时任务插件后，插件运行正常时，主会话菜单会显示「定时任务」，进入后可点「新建任务」。息屏时能否按时唤醒受系统后台设置影响。

### Alpha 插件上手

- **Telegram**。在「插件 → 发现」刷新列表并安装 Telegram 插件，在「平台 → Telegram」连接 Bot 并指定主人。可设置群组和话题触发规则，按授权接收频道帖子。

- **napcatqq**。安装并启用插件，在「平台」打开 napcatqq，首次选择账号类型后登录，出现二维码时用手机 QQ 扫码。共享账号直接使用当前登录账号。Bot 专属账号在线时，在「我的账号」输入个人 QQ 号码绑定或更换。群聊权限在「消息规则」中设置。
- **自动回复**。在「托管设置」中开启「自动回复」，再选择始终回复、指定时段或等待后回复。需人工接管时，可手动暂停当前账号的托管 15 分钟、30 分钟、1 小时或自定义时长，也可提前恢复。恢复后只处理符合规则的新消息。
- **ClawBot**。安装插件后，在「平台」打开「ClawBot」，用微信扫码连接。你在微信里发的消息会接续主会话，助手直接在微信中回复文字。使用支持视觉的模型时，可以发图提问，也可以引用之前的图片追问。停止连接后可手动恢复，登录状态有效时无需重扫。
- **权限中心**。从「设置」进入「权限中心」，按已安装能力分别设置 App 主会话、专属会话、QQ、微信和定时执行权限。QQ 账号工具总开关与本人、其他用户来源权限分别设置。微信仅授权扫码本人。
- **联网搜索（Web Search）**。在「插件」页搜索「联网搜索」或 `web-search` 并安装。设备端网页读取无需 Key；搜索和正文提取需要 Tavily Key。配置页可探测服务并分别查看套餐和 Key 额度，基础搜索剩余次数为估算。三个工具可分别授权。
- **定时任务**。从平台页直达任务列表，按运行中、已暂停、已完成筛选。打开任务可查看运行记录，已完成的任务可点「重新启用」。缺少依赖时阻止执行，恢复前复核目标与授权。没有监控来源时不显示新建条件监控入口。

## 统一资料空间

本节适用于 Alpha v0.4.0-alpha.4。Alpha.3 的资料目录按会话归档附件，已在会话目录的文件可经选择原位登记。见 [Alpha.3 更新日志](updates/alpha/v0.4.0-alpha.3/CHANGELOG.md)和 [Alpha.4 版本说明](#alpha4-版本说明)中的升级提示。

从「设置 → 资料空间」打开资料。通过系统目录选择器授权一个 ElymBot 专用目录后，可按目录、会话或类型查看资料，搜索、排序并打开最近使用的项目。已有和以后放入该目录的普通文件都在授权范围内。建议选择专用目录，避免把其他私人文件一并授权。

会话记录、摘要、检查点、工具结果和附件分开显示。可从附件定位原消息，按需分享、导出或将可编辑内容另存至工作区。Markdown 默认渲染，编辑保留原文。普通视频可用系统播放器临时只读打开，详情在「更多」中查看。文件失效时仍保留关联消息。资料目录与外发目标分别授权，助手修改、移动、重命名或删除普通文件默认每次询问。操作步骤、限制和[升级须知](docs/product/ElymBot-功能简表.md#升级须知)见[资料空间使用](docs/product/ElymBot-功能简表.md#资料空间使用)。

## 项目架构

ElymBot 将宿主逻辑与 Android 平台解耦，并保持基础应用与可选插件的物理隔离：

- `:app` 依赖 `:core`，负责 Android 入口、Compose 界面和依赖装配。Room 保存模型配置、人格、会话状态与索引；应用私有 JSONL 文件保存会话历史。基础 APK 不包含可选插件实现。
- `:core` 为纯 Kotlin/JVM 模块，不依赖 Android Framework、Compose 或具体插件。
- `plugins/*` 为独立 Android Library 模块，开发阶段可单独构建 AAR 验证，面向分发的插件以独立签名包提供。

```text
ElymBot/
├── app/                         # Android 入口、Compose 界面、本地数据与依赖装配
├── core/                        # 纯 Kotlin/JVM 宿主 Agent、上下文与模型适配
├── plugins/
│   ├── qq/                      # napcatqq 平台接入插件模块
│   ├── scheduled-tasks/         # 定时任务插件模块
│   ├── web-search/              # 联网搜索（Web Search）插件模块
│   └── wechat/                  # 微信接入插件模块
├── scripts/                     # 签名索引与发布辅助脚本
├── updates/                     # Stable 与 Alpha 各版本更新日志
├── docs/                        # 产品决策、架构设计、规则与开发记录
├── AGENTS.md                    # 项目边界、工程约束与协作流程
└── README.md                    # 项目说明与开发入口
```

### 技术栈

| 层次 | 技术与版本 |
| --- | --- |
| Android App | Kotlin、Jetpack Compose、Room、AndroidX Lifecycle |
| Agent 与模型 | Kotlin/JVM Core、Kotlin Coroutines、OkHttp、Kotlinx Serialization |
| 模型协议 | OpenAI 兼容 Chat Completions |
| 构建工具 | Gradle Wrapper 9.9.1 · Android Gradle Plugin 9.5.1 · JDK 17 |
| Android SDK | `minSdk 26` · `compileSdk 37` · `targetSdk 37` · Build Tools 37.0.0 |
| Kotlin 与 Compose | Kotlin 2.4.21 · Compose BOM 2026.09.00 |

具体依赖与版本以 [Gradle 版本目录](gradle/libs.versions.toml)、[Wrapper 配置](gradle/wrapper/gradle-wrapper.properties) 和 [App 构建配置](app/build.gradle.kts) 为准。

## 开发环境

本地构建需准备 **JDK 17**、**Android SDK Platform 37** 与 **Android Build Tools 37.0.0**。可在 Android Studio 中直接打开仓库，或使用仓库自带的 Gradle Wrapper 构建：

```sh
git clone https://github.com/undertaker33/ElymBot.git
cd ElymBot
./gradlew :app:assembleDebug
```

Windows PowerShell 使用 `.\gradlew.bat :app:assembleDebug`。调试 APK 输出至 `app/build/outputs/apk/debug/app-debug.apk`。

## 构建与测试

Alpha 频道使用 `-PelymbotReleaseChannel=alpha`，当前默认版本为 `0.4.0-alpha.4`、`versionCode=12`。版本参数见 [App 构建配置](app/build.gradle.kts)。

资料空间用法见[功能简表](docs/product/ElymBot-功能简表.md#资料空间使用)，聊天媒体与引用见[功能简表的相关说明](docs/product/ElymBot-功能简表.md#t04-当前源码增补)。

设备测试先按[隔离与清理规则](AGENTS.md#验证与交付)确认临时 Android 用户和安装目标。若无法确认测试在该用户下运行，请勿直接执行下方设备命令。结束后恢复原用户和原应用版本，清除临时数据。

以下示例使用 `./gradlew`，在 Windows PowerShell 中替换为 `.\gradlew.bat`。

```sh
# 构建基础 App 调试包
./gradlew :app:assembleDebug

# 运行 Core JVM 单元测试
./gradlew :core:test

# 构建 Android 仪器测试 APK
./gradlew :app:assembleDebugAndroidTest

# 仅在已确认隔离的设备或模拟器上运行仪器测试
./gradlew :app:connectedDebugAndroidTest

# 单独构建当前源码中的可选插件模块 AAR
./gradlew :plugins:qq:assembleDebug :plugins:scheduled-tasks:assembleDebug :plugins:web-search:assembleDebug :plugins:wechat:assembleDebug
```

## 文档与版本记录

- **总览与状态**：[文档索引](docs/README.md) · [当前上下文与工作包状态](docs/Context-Index.md)
- **产品与架构**：[功能简表](docs/product/ElymBot-功能简表.md) · [重构前功能盘点（历史资料）](docs/product/ElymBot-重构前功能盘点.md) · [Minimal Core 设计](docs/architecture/ElymBot-Minimal-Core设计.md) · [代码组织](docs/architecture/ElymBot-代码组织.md) · [重构待办清单](docs/重构待办清单.md)
- **开发与发布规范**：[项目边界与协作流程](AGENTS.md) · [界面约束](docs/rules/界面约束.md) · [发布与签名规则](docs/rules/发布与签名规则.md)
- **更新日志**：[Stable v0.3.0](updates/stable/v0.3.0/CHANGELOG.md) · [Alpha v0.4.0-alpha.4](updates/alpha/v0.4.0-alpha.4/CHANGELOG.md) · [Alpha v0.4.0-alpha.3](updates/alpha/v0.4.0-alpha.3/CHANGELOG.md) · [Alpha v0.4.0-alpha.2](updates/alpha/v0.4.0-alpha.2/CHANGELOG.md) · [Alpha v0.4.0-alpha.1](updates/alpha/v0.4.0-alpha.1/CHANGELOG.md)

## 许可证

本项目采用 [MIT License](LICENSE)。
