# ElymBot

![Stable](https://img.shields.io/badge/stable-v0.3.0-f59e0b)
[![Alpha](https://img.shields.io/badge/alpha-v0.4.0--alpha.5-0ea5e9)](updates/alpha/v0.4.0-alpha.5/CHANGELOG.md)
![Android](https://img.shields.io/badge/Android-minSdk%2026-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4.21-7F52FF?logo=kotlin&logoColor=white)
![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)

ElymBot 是一款原生 Android 个人助手。接入你选择的 OpenAI 兼容模型服务，就能在手机上用文字或图片对话。助手处理请求时，你可以查看工具进度、暂停、补充要求，或切到另一个会话继续聊天。

基础 App 可独立使用，插件按需安装。Alpha 可接入微信、Telegram、napcatqq 或 QQ 官方机器人。绑定主人的私聊接入主会话，其他获准私聊和群聊分别使用各自会话。还可让助手搜索网页、处理文件或定时提醒你。

[核心功能](#核心功能) · [下载与安装](#下载与安装) · [快速上手](#快速上手) · [统一资料空间](#统一资料空间) · [Alpha 插件上手](#alpha-插件上手) · [项目架构](#项目架构) · [开发环境](#开发环境) · [构建与测试](#构建与测试) · [文档与版本记录](#文档与版本记录)

## 核心功能

**Alpha.6 候选版** 新增小黑盒插件和任务中心。可在会话中请助手按主题、分区或用户主页查找帖子，也可以安排日常浏览和定时找帖。用法见[小黑盒与任务中心](#小黑盒与任务中心)。

**已发布的 Alpha.5** 支持 QQ 官方机器人。绑定主人的私聊接入主会话，其他获准私聊和群聊分别使用各自会话，群聊固定按 @ 机器人消息触发。还可在[资料空间](#统一资料空间)管理普通文件、聊天记录和附件。旧 Alpha 用户升级前请先看[升级说明](#下载与安装)。

**Stable v0.3.0** 的主要功能如下。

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

支持 **Android 8.0（API 26）** 及以上版本。Stable 和 Alpha 使用独立包名，可以同时安装，应用数据互不共享。

| 频道 | 版本 | 安装包 | 获取方式 |
| --- | --- | --- | --- |
| Stable | `v0.3.0`，code 9 | 日常使用选 `ElymBot-v0.3.0-release.apk`，调试版可另装。 | [GitHub 发行](https://github.com/undertaker33/ElymBot/releases/tag/v0.3.0-stable) · [Gitee 镜像](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.3.0-stable) · [更新日志](updates/stable/v0.3.0/CHANGELOG.md) |
| Alpha 已发布 | `v0.4.0-alpha.5`，code 13 | `ElymBot-v0.4.0-alpha.5.apk`，桌面名称为「ElymBot-α」。 | [GitHub 预发布](https://github.com/undertaker33/ElymBot/releases/tag/v0.4.0-alpha.5) · [Gitee 镜像](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.4.0-alpha.5) · [更新日志](updates/alpha/v0.4.0-alpha.5/CHANGELOG.md) |
| Alpha 候选版 | `v0.4.0-alpha.6`，code 14 | `ElymBot-v0.4.0-alpha.6.apk` | 尚未公开发布 · [更新日志](updates/alpha/v0.4.0-alpha.6/CHANGELOG.md) |

> [!WARNING]
> **Alpha.4 首次引入统一资料空间。** 从 Alpha.3 或更早版本升级时，请先另存重要资料，再卸载旧版「ElymBot-α」并重新安装。卸载会清除应用私有数据，自行选择的资料目录无需删除。从 Alpha.4 起可直接覆盖升级。无需卸载 Stable。
>
> 重装后请重新配置模型、选择资料目录，并从「插件 → 发现」安装所需插件。保留目录中的文件无法自动恢复原会话。

**从 Stable v0.2.0 等旧存储版本升级到 Stable v0.3.0** 时，覆盖安装会清除旧聊天、摘要、检查点和历史附件引用。请先另存重要内容，保留范围见 [Stable 升级提醒](updates/stable/v0.3.0/CHANGELOG.md)。

**插件版本**　两个频道的插件均要求 ARM64（`arm64-v8a`）。请从对应频道的「插件 → 发现」安装，勿跨频道混装。下载支持 GitHub 和 Gitee 双源切换与断点续传。

- Stable 的 QQ 和定时任务插件均为 `0.2.0`。
- 已发布的 Alpha.5 提供 QQ 官方机器人 `0.4.0-alpha.5`。Telegram、微信、定时任务和联网搜索沿用 `0.4.0-alpha.3`，napcatqq 沿用 `0.3.0-alpha.1`。
- Alpha.6 候选版新增小黑盒，更新定时任务，两款插件均为 `0.4.0-alpha.6`，要求 Alpha.6 或更高版本的 App。其余五款插件沿用 Alpha.5 的版本。

> [!CAUTION]
> **napcatqq 接入存在账号风险。**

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

- **Telegram**。在「插件 → 发现」安装 Telegram 插件，在「平台 → Telegram」填写 Bot Token，点「验证并连接」，再指定主人。可按群组、成员和论坛话题设置触发规则，频道帖子只读。
- **napcatqq**。安装并启用插件，在「平台」打开 napcatqq，首次选择账号类型后登录，出现二维码时用手机 QQ 扫码。共享账号直接使用当前登录账号。Bot 专属账号在线时，在「我的账号」输入个人 QQ 号码绑定或更换。群聊权限在「消息规则」中设置。
- **QQ 官方机器人**。从「插件 → 发现」单独安装 QQ 官方机器人插件，在「平台 → QQ 官方机器人」扫码登录。绑定主人的私聊接入主会话，其他获准私聊和群聊分别使用各自会话。可从给机器人发过私信的人中选择主人和其他私聊的准入范围，启用群聊后可按已在群里 @ 过机器人的成员设置范围。群聊固定按 @ 机器人消息触发。当前不接收频道消息或群内全部消息。需先在 QQ 开放平台创建或管理机器人，并按平台权限配置可用的私聊用户和群。
- **自动回复**。在「托管设置」中开启「自动回复」，再选择始终回复、指定时段或等待后回复。需人工接管时，可手动暂停当前账号的托管 15 分钟、30 分钟、1 小时或自定义时长，也可提前恢复。恢复后只处理符合规则的新消息。
- **ClawBot**。安装插件后，在「平台」打开「ClawBot」，用微信扫码连接。你在微信里发的消息会接续主会话，助手直接在微信中回复文字。使用支持视觉的模型时，可以发图提问，也可以引用之前的图片追问。停止连接后可手动恢复，登录状态有效时无需重扫。
- **权限中心**。从「设置 → 权限中心」按来源管理工具，包括 App 主会话、专属会话、已安装的平台和定时执行。QQ 账号工具总开关与本人、其他用户的来源权限分别设置。微信仅授权扫码本人。
- **联网搜索（Web Search）**。在「插件」页搜索「联网搜索」或 `web-search` 并安装。设备端网页读取无需 Key；搜索和正文提取需要 Tavily Key。配置页可探测服务并分别查看套餐和 Key 额度，基础搜索剩余次数为估算。三个工具可分别授权。
- **定时任务**。从平台页直达任务列表，按运行中、已暂停、已完成筛选。打开任务可查看运行记录，已完成的任务可点「重新启用」。缺少依赖时阻止执行，恢复前复核目标与授权。没有监控来源时不显示新建条件监控入口。

### 小黑盒与任务中心

以下为 Alpha.6 候选版用法。小黑盒需要 Android 9（API 28）及以上版本和可用的系统 WebView。日常浏览和找帖委托还需要 `0.4.0-alpha.6` 版定时任务插件。小黑盒和新版定时任务插件尚未上架公开市场。

1. **登录。** 安装小黑盒插件，启用主会话人格，在「平台 → 小黑盒」打开官网，由本人完成登录和验证。首次使用默认共享账号，自动回复关闭。使用 Bot 专属账号时，可在账号设置里填写主人的用户 ID。
2. **读帖。** 在权限中心为需要的会话授权，然后在主会话或专属会话中提出请求，例如「帮我找最近的游戏截图帖，读一篇并总结评论」。也可提供主题、近似标签、分区或用户主页链接。助手按账号实际可见的范围读取正文和评论，使用视觉模型时还可查看能取得的配图。即时阅读只在当前会话回答，不创建任务。
3. **安排阅读。** 安装或更新定时任务插件，从主会话右上角菜单或「设置 → 任务中心」新建任务。小黑盒配置页保留「日常浏览」和「委托管理」。每次阅读帖数与执行时间、总次数分开设置。手动创建不会向聊天记录追加消息。通过对话创建委托只能使用具备任务管理权限的主会话。
4. **查看结果。** 从任务详情查看实际阅读数、匹配数和运行记录。退出或切换账号后，依赖原账号的任务会暂停，恢复原账号和权限后可手动继续。原有定时任务列表、详情和编辑入口继续可用。

**消息配置。** 可为小黑盒选择人格，配置自动回复开关、时段、白名单或开放回复。开放回复需要设置次数上限。阅读授权不包含公开评论权限。无法确认应回复的父评论时，不发送该条回复。小黑盒暂不提供公开 @ 用户或主动发帖功能。

## 统一资料空间

Alpha.4 从「设置 → 资料空间」进入，无需安装插件。

1. **选目录。** 打开「目录选项 → 选择目录」，用系统选择器授权一个专用文件夹。里面现有和以后放入的普通文件都在授权范围内。未选目录时仍可查看和导出应用内的会话资料。
2. **找资料。** 在「目录」「会话」「类型」之间切换，或搜索文件、查看「最近打开」。聊天记录、摘要、检查点、工具结果和附件分开归档。打开聊天可切换「对话」和「JSONL」，打开附件可点「查看原消息」。
3. **处理文件。** Markdown 默认渲染，编辑时显示原文。普通视频可交给系统播放器打开。可新建文件夹、编辑文本、移动或重命名文件，也可另存至工作区、导出或分享。
4. **让助手查找。** 例如发送「在资料目录里找上周的会议纪要，列出待办」。主会话和已绑定的本人平台入口可按权限跨会话查找有效历史与附件。专属会话可查自己的历史和获准的普通文件。

助手修改、移动、重命名或删除普通文件时默认每次询问。文件读取和向外发送分别授权，可在「设置 → 权限中心」调整。目录中的 JSONL 是可读副本，外部编辑不会写回聊天。详见[资料空间使用与限制](docs/product/ElymBot-功能简表.md#资料空间使用)。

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
│   ├── wechat/                  # 微信 ClawBot 插件模块
│   ├── telegram/                # Telegram Bot API 插件模块
│   ├── qq-official/             # QQ 官方机器人插件模块
│   └── heybox/                  # 小黑盒插件模块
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

Alpha 频道使用 `-PelymbotReleaseChannel=alpha`，当前默认版本为 `0.4.0-alpha.6`、`versionCode=14`。版本参数见 [App 构建配置](app/build.gradle.kts)。

资料空间用法见[功能简表](docs/product/ElymBot-功能简表.md#资料空间使用)，聊天媒体与引用见[功能简表的相关说明](docs/product/ElymBot-功能简表.md#聊天媒体与引用)。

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
./gradlew :plugins:qq:assembleDebug :plugins:scheduled-tasks:assembleDebug :plugins:web-search:assembleDebug :plugins:wechat:assembleDebug :plugins:telegram:assembleDebug :plugins:qq-official:assembleDebug :plugins:heybox:assembleDebug
```

## 文档与版本记录

- **总览与状态**：[文档索引](docs/README.md) · [当前上下文与工作包状态](docs/Context-Index.md)
- **产品与架构**：[功能简表](docs/product/ElymBot-功能简表.md) · [重构前功能盘点（历史资料）](docs/product/ElymBot-重构前功能盘点.md) · [Minimal Core 设计](docs/architecture/ElymBot-Minimal-Core设计.md) · [代码组织](docs/architecture/ElymBot-代码组织.md) · [重构待办清单](docs/重构待办清单.md)
- **开发与发布规范**：[项目边界与协作流程](AGENTS.md) · [界面约束](docs/rules/界面约束.md) · [发布与签名规则](docs/rules/发布与签名规则.md)
- **更新日志**：[Stable v0.3.0](updates/stable/v0.3.0/CHANGELOG.md) · [Alpha v0.4.0-alpha.6 候选版](updates/alpha/v0.4.0-alpha.6/CHANGELOG.md) · [Alpha v0.4.0-alpha.5](updates/alpha/v0.4.0-alpha.5/CHANGELOG.md) · [Alpha v0.4.0-alpha.4](updates/alpha/v0.4.0-alpha.4/CHANGELOG.md) · [Alpha v0.4.0-alpha.3](updates/alpha/v0.4.0-alpha.3/CHANGELOG.md) · [Alpha v0.4.0-alpha.2](updates/alpha/v0.4.0-alpha.2/CHANGELOG.md) · [Alpha v0.4.0-alpha.1](updates/alpha/v0.4.0-alpha.1/CHANGELOG.md)

## 许可证

本项目采用 [MIT License](LICENSE)。
