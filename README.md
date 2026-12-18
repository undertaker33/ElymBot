# ElymBot

![Stable](https://img.shields.io/badge/stable-v0.3.0-f59e0b)
![Alpha](https://img.shields.io/badge/alpha-v0.3.0--alpha.3-0ea5e9)
![Android](https://img.shields.io/badge/Android-minSdk%2026-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4.21-7F52FF?logo=kotlin&logoColor=white)
![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)

ElymBot 是独立运行的原生 Android 个人助手，基于 Kotlin 与 Jetpack Compose 构建。App 负责本地界面、会话持久化与依赖装配，独立的 Kotlin/JVM Core 承载宿主 Agent、上下文管理、模型接入与工具执行；QQ、定时任务等扩展能力以独立插件形式按需安装。

[核心功能](#核心功能) · [下载与安装](#下载与安装) · [快速上手](#快速上手) · [项目架构](#项目架构) · [开发环境](#开发环境) · [构建与测试](#构建与测试) · [文档与版本记录](#文档与版本记录)

## 核心功能

| 方向 | 主要能力 |
| --- | --- |
| 人格与会话 | 自定义人格的名称、简介、提示词、封面与头像，支持搜索、收藏与标签筛选；提供可切换人格的主会话与固定人格归属的专属会话；支持多会话并行生成、批量删除与未读提示。 |
| 对话与指令 | 支持文字与图片输入、停止与重试；长对话自动压缩较早历史，内置 `HistoryRead` 回读原始记录；提供 `/help`、`/mark`、`/checkpoint`、`/reset`、`/persona` 等可改名的 Slash Command。 |
| 模型与路由 | 接入 OpenAI 兼容服务，支持拉取模型列表或手动填写模型 ID，分别配置文本与视觉用途，支持可用性、视觉和结构化工具调用探测。 |
| 节奏与工具 | 回复可拆分为多条并按内容调整发送间隔；默认开启时间感知，工具按调用顺序执行，支持回读历史、查询时间与检索官方插件目录。 |
| 插件与平台 | 支持在应用内浏览、按版本选择、安装与卸载独立签名插件；目前提供 **QQ** 平台接入与 **定时任务** 插件，按需启用。 |
| 界面与更新 | 支持浅色、深色和跟随系统主题。提供减少动效、应用内常见问题搜索，以及双源更新检查和断点续传下载。 |

## 下载与安装

支持 **Android 8.0（API 26）** 及以上版本。

| 频道 | 当前版本 | 说明 | 获取方式 |
| --- | --- | --- | --- |
| Stable | `v0.3.0`，code 9 | 正式稳定版，适合日常使用（提供正式版与可共存调试版）。QQ 和定时任务插件均为 0.2.0。 | [GitHub 发行](https://github.com/undertaker33/ElymBot/releases/tag/v0.3.0-stable) · [Gitee 镜像](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.3.0-stable) · [Stable v0.3.0 更新日志](updates/stable/v0.3.0/CHANGELOG.md) |
| Alpha | `v0.3.0-alpha.3`，code 8 | 预览版（桌面名称「ElymBot-α」），使用独立包名，可与 Stable 并存。QQ 插件为 0.2.0-alpha.2，定时任务插件为 0.2.0-alpha.1。 | [GitHub 发行](https://github.com/undertaker33/ElymBot/releases/tag/v0.3.0-alpha.3) · [Gitee 镜像](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.3.0-alpha.3) · [Alpha v0.3.0-alpha.3 更新日志](updates/alpha/v0.3.0-alpha.3/CHANGELOG.md) |

> 应用内更新与插件下载支持 GitHub / Gitee 双源切换与断点续传；QQ 插件运行环境目前面向 ARM64 设备。

表中列出已公开发行版本。Stable v0.3.0 已完成 T03 原始 Checklist 36/36 验收。使用旧聊天存储的版本升级时会清除旧聊天记录，请先另行保存重要内容。升级影响和已知限制见 [Stable 更新说明](updates/stable/v0.3.0/CHANGELOG.md)，验收记录见[当前上下文](docs/Context-Index.md#t03-实施进度)。

## 快速上手

应用不会预置人格、模型服务或 API Key。首次安装后可按以下步骤配置：

1. **创建人格**：从底栏进入「人格」，新建一个自定义人格。
2. **添加模型服务**：从底栏进入「配置」，添加 OpenAI 兼容服务，填写服务地址、API Key 与模型 ID（或直接拉取模型列表）。
3. **分配模型用途**：为文本用途选择可用模型；若需图片对话且文本模型不支持视觉，再配置视觉模型。
4. **按需安装插件**：前往「插件」安装 QQ 或定时任务插件，并在「平台」或主会话中按需启用。

> API Key 仅保存在设备本地配置中，请勿将真实密钥写入源码、README、测试输入或日志文件。

首次配置分为两页，先配置模型与主会话，再设置通知和后台权限。模型尚未就绪时可选择「稍后」进入第二页，第二页也可稍后退出，返回可回到模型页。已配置完成时可进入下一页并开始对话。

**开发候选** `v0.4.0-alpha.1` 尚未公开发布。源码增加联网插件，并调整 napcatqq 的接入与托管。napcatqq、定时任务和联网均为独立插件，可按需安装。基础 APK 不预装插件。安装、权限和验收限制见 [T04 工作包](docs/work/T04-多平台接入与联网能力/T04-多平台接入与联网能力-spec.md)。napcatqq 依赖 NapCat QQ 的运行环境，登录可能触发 QQ 账号安全提醒或下线。用户反馈风险提醒后已暂停真实联验，跨端自身消息识别和同步尚未验证。

升级 T04 受影响插件时，请先卸载旧版受影响插件，再安装新版插件，重新登录并配置账号、绑定和权限。新旧插件数据与绑定不迁移，无关 App 数据保留。联网插件的网页读取可无 Key 使用，搜索与正文提取需要 Tavily Key。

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
│   └── web/                     # 联网插件模块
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

# 单独构建可选插件模块 AAR
./gradlew :plugins:qq:assembleDebug :plugins:scheduled-tasks:assembleDebug :plugins:web:assembleDebug
```

## 文档与版本记录

- **总览与状态**：[文档索引](docs/README.md) · [当前上下文与工作包状态](docs/Context-Index.md)
- **产品与架构**：[功能盘点与产品决策](docs/product/ElymBot-重构前功能盘点.md) · [Minimal Core 设计](docs/architecture/ElymBot-Minimal-Core设计.md) · [代码组织](docs/architecture/ElymBot-代码组织.md) · [重构待办清单](docs/重构待办清单.md)
- **开发与发布规范**：[项目边界与协作流程](AGENTS.md) · [界面约束](docs/rules/界面约束.md) · [发布与签名规则](docs/rules/发布与签名规则.md)
- **更新日志**：[Stable v0.3.0](updates/stable/v0.3.0/CHANGELOG.md) · [Alpha v0.3.0-alpha.3](updates/alpha/v0.3.0-alpha.3/CHANGELOG.md)

## 许可证

本项目采用 [MIT License](LICENSE)。
