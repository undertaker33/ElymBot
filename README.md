# ElymBot

![Version](https://img.shields.io/badge/version-0.1.0-f59e0b)
![Android](https://img.shields.io/badge/Android-minSdk%2026-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4.21-7F52FF?logo=kotlin&logoColor=white)
![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)

ElymBot 是基于 Kotlin 和 Jetpack Compose 的原生 Android 个人助手。App 管理本地会话和界面，Core 提供 App 与已启用插件共用的宿主 Agent、模型接入和工具执行。

[功能概览](#功能概览) · [技术栈](#技术栈) · [项目结构](#项目结构) · [开发环境](#开发环境) · [构建与测试](#构建与测试) · [文档与发布记录](#文档与发布记录)

## 功能概览

| 模块 | 当前能力 |
| --- | --- |
| 人格与会话 | 创建、编辑、搜索和按标签筛选人格；使用一个可切换人格的主会话，也可从人格入口创建固定归属的专属会话；各会话分别保存历史和检查点，支持批量删除和新消息提示。 |
| 聊天 | 文字和图片输入、完整模型回复、停止和重试；支持五种可改名的 Slash Command。 |
| 模型 | 配置 OpenAI 兼容服务、API Key 和模型 ID，拉取模型列表，分配文本与视觉模型，并查看可用性、视觉和结构化工具调用探测结果。 |
| 上下文与工具 | Core 按模型预算装配上下文、压缩较早历史并保留原文；内置 HistoryRead，支持宿主按序调用工具并接收结果。 |
| 设置 | 支持浅色、深色和跟随系统；「关于」页从 Android 已安装应用信息读取版本，并显示 MIT 许可及项目链接。 |

T01「Core 和基础 App 重构」已于 2026-11-22 验收通过，详见 [交付回顾](docs/work/T01-Core和基础app重构/feedback/W01-总控与集成-feedback.md#2026-11-22-用户验收与包级关闭)。

当前没有预置人格、模型服务或 API Key。首次使用时先在人格库创建人格，再配置可用的 OpenAI 兼容服务并选择文本模型；图片对话还需配置合适的视觉路由。配置页的「上下文」和「工具」分类目前没有独立配置内容。

QQ、语音、定时任务和其他独立工具属于后续可选扩展。`plugins/qq` 和 `plugins/scheduled-tasks` 是独立 Android Library 构建模块，可产出 AAR 用于构建验证；当前基础 App 尚未提供下载、安装、加载和卸载插件包的完整流程。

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
├── AGENTS.md                    # 项目边界、实施约束和 Git 流程
└── README.md                    # 项目介绍与开发入口
```

基础 APK 的项目依赖为 `:core`。可选插件实现留在各自模块；模块存在或 AAR 构建成功并不表示已有可下载、可安装或可运行的发布包。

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

### 本地插件文件包

`scripts/package-plugin.ps1` 从插件 release AAR 构建单插件 DEX JAR，并按 App 文件包格式生成签名包。调用时必须显式传入发布者、版本、ABI、入口类和调用者提供的 RSA PEM 私钥路径；脚本不生成密钥，也不读取隐式密钥。QQ 等显式资源需同时提供对应的 SHA-256。生成的发布 DEX、文件包和暂存文件留在忽略的 `build/` 目录；仓库不包含发布签名私钥、签名发布包或 QQ rootfs。

```powershell
$PublisherId = 'your-publisher-id'
$Version = 'your-plugin-version'
$SigningPrivateKeyPath = 'path/to/your-plugin-key.pem'
.\scripts\package-plugin.ps1 `
  -PluginId 'scheduled-tasks' `
  -PublisherId $PublisherId `
  -Version $Version `
  -HostApi 'elymbot-plugin-api-v1' `
  -Abis @('arm64-v8a') `
  -EntryClass 'com.elymbot.android.plugins.tasks.ScheduledTasksPluginEntrypoint' `
  -SigningPrivateKeyPath $SigningPrivateKeyPath
```

### 本地插件目录与 App 更新元数据

本地发行目录由 **scripts/create-official-plugin-directory.ps1** 从已签名的插件包生成。它验证插件发布者签名、清单和 payload，使用显式传入的目录根 RSA 私钥签名目录，并将验证过的文件快照写入忽略的 build 输出。脚本不生成密钥、不上传发布资产；输出的 directory-root.der 只供人工审核，不会自动加入 App。要保留既有发行版本，调用时同时传入 -PreviousDirectoryJsonPath 与 -PreviousDirectorySignaturePath。

PowerShell 7 示例；输入实际发布材料与 URL，不使用占位生产地址：

    $PluginPackagePath = Read-Host "已签名 .elymbot-plugin 文件路径"
    $PublisherPublicKeyDerPath = Read-Host "对应发布者公钥 DER 路径"
    $GitHubPackageUrl = Read-Host "GitHub Release 中该包的 HTTPS 资产 URL"
    $DirectoryRootPrivateKeyPemPath = Read-Host "目录根 RSA 私钥 PEM 路径"
    $DirectoryArgs = @{
        PluginPackagePath = $PluginPackagePath
        PublisherPublicKeyDerPath = $PublisherPublicKeyDerPath
        GitHubPackageUrl = $GitHubPackageUrl
        DirectoryRootPrivateKeyPemPath = $DirectoryRootPrivateKeyPemPath
    }
    $GiteePackageUrl = Read-Host "可选的同制品 Gitee HTTPS 镜像 URL，留空则跳过"
    if ($GiteePackageUrl) { $DirectoryArgs.GiteePackageUrl = $GiteePackageUrl }
    .\scripts\create-official-plugin-directory.ps1 @DirectoryArgs

输出包含本地索引生成所需的 elymbot-plugin-directory.json 与 elymbot-plugin-directory.sig、本次已签插件包，以及供人工审核的根公钥 DER。对外 Release 附件发布插件包本体；目录 JSON 和 `.sig` 作为本地发布索引输入，不单独上传。目录根 PEM 由发布方显式提供，脚本不生成密钥。

App 更新 sidecar 使用 **scripts/create-app-release-sidecar.ps1**。它用 Android SDK 的 aapt 与 apksigner 检查候选 APK 的包名、版本和当前 updater 信任的正式证书，再从同一只读快照生成 elymbot-release.json 与 APK。该脚本不会改版本、上传资产或调用系统安装器：

Alpha Release 使用显式频道和版本属性构建；后续 Alpha 版本按发布顺序提升 `versionCode`：

    .\gradlew.bat :app:assembleRelease "-PelymbotReleaseChannel=alpha" "-PelymbotAlphaVersionCode=2" "-PelymbotAlphaVersionName=0.2.0-alpha.1"

    $CandidateApkPath = Read-Host "已签名候选 APK 路径"
    $ApkAssetName = Read-Host "GitHub Release 使用的 APK 资产文件名"
    .\scripts\create-app-release-sidecar.ps1 -AppApkPath $CandidateApkPath -ApkAssetName $ApkAssetName

sidecar 与 APK 快照留在忽略的 build/outputs 目录；sidecar 供本地共享索引脚本验证使用，对外 Release 只上传 APK。索引记录 APK 的大小、摘要和 GitHub/Gitee 直链。`connectedDebugAndroidTest` 需要已授权的 Android 设备或运行中的模拟器。测试覆盖情况及环境按实际工作包 Feedback 记录，不以命令清单代替验收结果。

### 共享签名发布索引

`scripts/create-signed-release-index.ps1` 将 App sidecar 与 APK、插件目录 JSON 与签名合并到一个 `release-index.json`。它校验 sidecar 与 APK 的包名、数值版本、SHA-256 和 updater 正式签名；插件目录使用目录根 PEM 对原始 JSON 与 `.sig` 验签，并检查目录条目格式。随后以同一目录根密钥对 payload 原始 UTF-8 JSON 使用 RSA PKCS#1 v1.5 / SHA-256 签名。新结果写到唯一的 `build/outputs/release-index/` 子目录，不覆盖旧文件；脚本不会上传文件。

每次发布先在 GitHub 与 Gitee 的同一 tag 建立 Release，上传同名且字节相同的 APK 与插件包，并确认匿名 HTTPS 直链可读取；再生成并同步索引。目录 JSON、目录 `.sig` 和 App sidecar 是本地生成索引的输入，Release 只需发布制品文件本体。Gitee 制品链接使用 Release 附件直链，例如 `https://gitee.com/<owner>/<repo>/releases/download/<tag>/<asset-name>`。静态索引在 GitHub `release-index` 分支根和 Gitee `main` 分支根各放同一份 `release-index.json`。客户端索引地址固定为 [GitHub raw](https://raw.githubusercontent.com/undertaker33/ElymBot/release-index/release-index.json) 与 [Gitee raw](https://gitee.com/untarz/elymbot-plugin-download/raw/main/release-index.json)。

第一次发布 Alpha 时不传旧索引，只生成 `alpha` 频道；之后传入当前索引。每次生成插件目录时，把上一个目录 JSON 和 `.sig` 作为历史输入，以保留仍可安装的插件版本。所选频道由本次输入完整替换，另一频道从已验签索引保留。App、QQ 与定时任务插件目录可同时放在一个频道中：

    $IndexArgs = @{
        Channel = 'alpha'
        DirectoryRootPrivateKeyPemPath = (Read-Host '目录根 PEM 输入路径')
        AppSidecarJsonPath = 'build/outputs/official-app-releases/<release>/release-assets/elymbot-release.json'
        AppApkPath = 'build/outputs/official-app-releases/<release>/release-assets/<app.apk>'
        AppGitHubUrl = 'https://github.com/<owner>/<repo>/releases/download/<tag>/<app.apk>'
        AppGiteeUrl = 'https://gitee.com/<owner>/<repo>/releases/download/<tag>/<app.apk>'
        PluginDirectoryJsonPath = 'build/outputs/official-plugin-directories/<release>/release-assets/elymbot-plugin-directory.json'
        PluginDirectorySignaturePath = 'build/outputs/official-plugin-directories/<release>/release-assets/elymbot-plugin-directory.sig'
    }
    $ExistingIndexPath = Read-Host '已有 release-index.json 路径；首次发布留空'
    if ($ExistingIndexPath) { $IndexArgs.ExistingIndexPath = $ExistingIndexPath }
    .\scripts\create-signed-release-index.ps1 @IndexArgs

`<release>`、`<tag>`、`<owner>`、`<repo>` 和资产名需替换为实际值。命令会将当前频道换成输入的 App/目录记录；首次仅发布 Alpha 时可省略未发布的目录块。输出只用于人工核对并同步到两个静态索引位置，发布人与渠道仍由维护者控制。

创建 PR 前更新 `app/build.gradle.kts` 的 `versionName` 和 `versionCode`，并在候选 App 的「关于」页核对显示版本。

## 文档与发布记录

- [当前上下文与工作包状态](docs/Context-Index.md)
- [重构待办清单](docs/重构待办清单.md)
- [功能盘点与产品决策](docs/product/ElymBot-重构前功能盘点.md)
- [Minimal Core 设计](docs/architecture/ElymBot-Minimal-Core设计.md) · [代码组织](docs/architecture/ElymBot-代码组织.md)
- [界面约束](docs/rules/界面约束.md) · [工作包规则](docs/rules/WorkPackageRules.md)
- [工作记录](docs/records/工作记录.md) · [T01 任务书](docs/work/T01-Core和基础app重构/T01-Core和基础app重构.md)

- [v0.1.0 更新日志](updates/v0.1.0/CHANGELOG.md)

## 许可证

本项目采用 [MIT License](LICENSE)。
