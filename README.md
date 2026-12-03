# ElymBot

![Stable version](https://img.shields.io/badge/stable-v0.1.0-f59e0b)
![Android](https://img.shields.io/badge/Android-minSdk%2026-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4.21-7F52FF?logo=kotlin&logoColor=white)
![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)

ElymBot 是基于 Kotlin 和 Jetpack Compose 的原生 Android 个人助手。App 管理本地会话和界面，Core 提供 App 与已启用插件共用的宿主 Agent、模型接入和工具执行。

[功能概览](#功能概览) · [技术栈](#技术栈) · [项目结构](#项目结构) · [开发环境](#开发环境) · [构建与测试](#构建与测试) · [文档与版本记录](#文档与版本记录)

Stable **v0.1.0** 是当前公开稳定版，已通过 T01 用户验收。Alpha **v0.2.0-alpha.2** 已在 GitHub 与 Gitee 以版本 tag 发布，两个平台的三项资产均与本地候选字节一致。双源索引已同步并通过匿名读取和官方根签名核验。设备端公开更新与 T02 整体验收仍待完成。详细证据见 [当前上下文](docs/Context-Index.md#current-status) 和 [W07 集成与验收记录](docs/work/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/feedback/W07-集成与验收-feedback.md#alpha-2-publication-status-2026-12-03)。

## 功能概览

| 模块 | 当前 Alpha.2 能力 |
| --- | --- |
| 人格与会话 | 创建、编辑、搜索和按标签筛选人格；使用可切换人格的主会话或固定归属的专属会话；各会话分别保存历史和检查点，支持批量删除和新消息提示。 |
| 聊天 | 文字和图片输入、停止和重试。模型返回完整响应后，Reply 可分条投递并按内容调整间隔。支持五种可改名的 Slash Command。 |
| 模型 | 配置 OpenAI 兼容服务、API Key 和模型 ID，拉取模型列表并设置文本与视觉用途；提供可用性、视觉和结构化工具调用探测。 |
| 上下文与工具 | Core 按模型预算装配上下文并压缩较早历史；HistoryRead 可回读保留的原始对话；时间感知默认开启，工具调用按序执行。 |
| 插件与平台 | 可安装和管理独立签名插件；目录列出可用插件并可由 Agent 推荐，安装由用户发起；平台接入设置按需启用。 |
| 定时任务 | 主会话支持创建和经确认修改定时任务，任务入口可继续查看详情，并可手动运行。 |
| 设置 | 主题可选择浅色、深色或跟随系统；「关于」显示完整安装版本、MIT 许可和项目链接，也可检查应用更新。 |

T01「Core 和基础 App 重构」已于 2026-11-22 验收通过，详见 [交付回顾](docs/work/T01-Core和基础app重构/feedback/W01-总控与集成-feedback.md#2026-11-22-用户验收与包级关闭)。Stable v0.1.0 的正式版功能记录见 [Stable 更新日志](updates/stable/v0.1.0/CHANGELOG.md)。

当前没有预置人格、模型服务或 API Key。首次使用时先在人格库创建人格，再配置可用的 OpenAI 兼容服务并选择文本模型；图片对话还需配置合适的视觉路由。「上下文」中的「时间感知」默认开启。

`plugins/qq` 和 `plugins/scheduled-tasks` 是独立 Android Library 模块，可构建 AAR 用于开发验证；插件模块不作为基础 APK 的项目依赖。支持插件市场的 App 按所属频道读取签名目录。

## 技术栈

| 层次 | 技术 |
| --- | --- |
| Android App | Kotlin、Jetpack Compose、Room、AndroidX Lifecycle |
| Agent 与模型 | Kotlin/JVM Core、Kotlin Coroutines、OkHttp、Kotlin Serialization |
| 模型协议 | OpenAI 兼容 Chat Completions |
| 构建 | Gradle Wrapper 9.9.1、Android Gradle Plugin 9.5.1、JDK 17 |
| Android SDK | `minSdk 26` · `compileSdk 37` · `targetSdk 37` · Build Tools 37.0.0 |
| Kotlin 与 Compose | Kotlin 2.4.21 · Compose BOM 2026.09.00 |

版本以 [Gradle 版本目录](gradle/libs.versions.toml)、[Wrapper 配置](gradle/wrapper/gradle-wrapper.properties) 和 [App 构建配置](app/build.gradle.kts) 为准。

## 项目结构

```text
ElymBot/
├── app/                         # Android 入口、Compose 界面、本地数据和依赖装配
├── core/                        # 与 Android Framework 和具体插件无关的宿主 Agent 与模型实现
├── plugins/
│   ├── qq/                      # QQ Android Library 模块
│   └── scheduled-tasks/         # 定时任务 Android Library 模块
├── docs/                        # 产品决策、架构、工作包和开发记录
├── updates/                     # Alpha 和 Stable 的版本目录与更新日志
├── AGENTS.md                    # 项目边界、实施约束和 Git 流程
└── README.md                    # 项目介绍与开发入口
```

基础 APK 的项目依赖为 `:core`。可选插件实现留在各自模块；AAR 用于开发构建，面向 Alpha 分发的插件使用独立签名文件包。

## 开发环境

准备 JDK 17、Android SDK Platform 37 和 Android Build Tools 37.0.0。可在 Android Studio 中打开仓库，或使用仓库自带的 Gradle Wrapper：

```sh
git clone https://github.com/undertaker33/ElymBot.git
cd ElymBot
./gradlew :app:assembleDebug
```

Windows PowerShell 使用 `cd ElymBot` 和 `.\gradlew.bat :app:assembleDebug`。

调试 APK 输出到 `app/build/outputs/apk/debug/app-debug.apk`。

### 首次运行与模型配置

1. 打开「人格库」并创建人格。仓库不会预置示例人格。
2. 从底栏打开「配置」，添加 OpenAI 兼容服务，填写服务地址、API Key 和模型 ID。
3. 将可用模型分配给文本用途。文本模型支持视觉时可直接发送图片；否则配置视觉模型。

API Key 在 App 中配置。不要把真实密钥写入 README、源码、测试输入、日志或仓库配置文件。

## 构建与测试

在 macOS 或 Linux 中使用 `./gradlew`；在 Windows PowerShell 中使用 `.\gradlew.bat`，后接相同的任务名：

```sh
# 构建基础 App
./gradlew :app:assembleDebug

# 运行 Core JVM 测试
./gradlew :core:test

# 构建 Android 仪器测试 APK
./gradlew :app:assembleDebugAndroidTest

# 连接 Android 设备或模拟器后运行仪器测试
./gradlew :app:connectedDebugAndroidTest

# 单独构建可选 Android Library 模块
./gradlew :plugins:qq:assembleDebug :plugins:scheduled-tasks:assembleDebug
```

## 文档与版本记录

- [当前上下文与工作包状态](docs/Context-Index.md)
- [重构待办清单](docs/重构待办清单.md)
- [功能盘点与产品决策](docs/product/ElymBot-重构前功能盘点.md)
- [Minimal Core 设计](docs/architecture/ElymBot-Minimal-Core设计.md) · [代码组织](docs/architecture/ElymBot-代码组织.md)
- [界面约束](docs/rules/界面约束.md) · [工作包规则](docs/rules/WorkPackageRules.md) · [发布与签名规则](docs/rules/发布与签名规则.md)
- [工作记录](docs/records/工作记录.md) · [T01 任务书](docs/work/T01-Core和基础app重构/T01-Core和基础app重构.md)

- [Stable v0.1.0 更新日志](updates/stable/v0.1.0/CHANGELOG.md)
- [Alpha v0.2.0-alpha.2 更新日志](updates/alpha/v0.2.0-alpha.2/CHANGELOG.md)

## 许可证

本项目采用 [MIT License](LICENSE)。
