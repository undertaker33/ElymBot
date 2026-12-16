# W01 A3 平台契约 Feedback

## 范围与测试入口

本反馈记录 T03.01 A07/A08/A10 的平台契约定向补验。测试只在 `BuildConfig.RELEASE_CHANNEL == "stable"` 且 Android instrumentation runner 显式传入 `t03LegacyQqPluginProbe=true` 时运行，并要求使用没有 App 数据、没有 QQ 插件的新临时 Android 用户。测试通过官方发行目录安装 QQ `0.1.0`，核对真实插件包在当前 Stable 宿主下可进入 `ACTIVE`。

测试保存空的平台启动选择，不调用平台启动、登录、刷新登录或重连操作，并断言 QQ 运行态保持 `STOPPED`。运行入口：

`ActiveLegacyQqPluginCompatibilityTest#activeOfficialLegacyQqPluginDegradesOptionalSettingsAndKeepsCredentialFreeProjection`

## 覆盖条件

- 从活跃插件管理器读取 QQ `0.1.0` 实例，确认缺少可选 `QqAutoLoginSettingsHandle` 时 App 设置页仍可读取旧设置；auto-login 投影为空，更新操作返回 `SettingsUnavailable`。
- 核对旧版本仍提供的命令设置映射到同一安装身份，revision 和默认设置有效。
- 在 CredentialVault 保存合成凭据 marker，检查模型设置投影、QQ 设置投影、`/status` 回执及活跃平台状态投影均不包含该 marker。`/status` 同时显示本测试人格和模型名称。
- 检查 `platformConnections` 等到 QQ availability 为 `Active` 并投影运行状态。
- 测试结束卸载本次官方 QQ 插件并删除本次模型服务。唯一测试人格和 Main 会话留在临时 Android 用户中，由总控结束时删除该用户清理。

## 复用证据与边界

- `CoreContractsTest#legacyPlatformSinkKeepsLiveCallShapeAndBackfillIsExplicit` 覆盖旧一参 sink 调用形状与显式 backfill 契约。
- `QqOneBotBackfillBridgeTest#missingSourceAwareSinkAndUnverifiedSnapshotNeverStartHistoryQueries` 覆盖缺少 source-aware sink 时不发历史查询。
- `AppStatusCommandIntegrationTest#statusCommandUsesAppHostSnapshotAndDoesNotCallModelOrWriteHistory` 已覆盖 CredentialVault marker 对四态 `/status` 的负测，但其平台槽位没有活跃插件。本次 selector 补上官方旧插件 `ACTIVE` 的平台投影负测。
- `QqAutoLoginSettingsBridgeTest#uiProjectionCarriesTheTypedInstallGenerationAndIndependentRevision` 和 `PlatformHostSafetyTest#qqAutoLoginActionRequiresMainSessionAndReportsUnavailableRuntime` 是旧能力 DTO/无 runtime 的分项证据；本次通过活跃旧插件补上缺能力时的宿主结果。

## 执行状态

本 Worker 未构建、未运行 instrumentation、未操作 ADB。实现和复验结果由总控登记如下；未改生产源码或 Git 状态。

### 2026-12-14 · 总控构建与活跃旧插件复验

- 候选输入为 `86a84b5` 加当前工作区，Stable `Debug 0.2.0-debug`、`versionCode=2`。总控运行 `:app:assembleDebug :plugins:qq:assembleDebug :plugins:scheduled-tasks:assembleDebug :app:assembleDebugAndroidTest :core:dependencies --offline --console=plain --configuration runtimeClasspath`，组合构建与依赖解析成功。Core runtimeClasspath 只有 Kotlin stdlib、coroutines、OkHttp、serialization-json 与 re2j；本记录不扩大为资源隔离验收。
- Android 16 / API 36 新临时用户中，用 runner 参数 `-e t03LegacyQqPluginProbe true` 执行本文件列出的 selector；AndroidJUnitRunner 返回 `STATUS_CODE 0`、`OK (1 test)`。
- 官方 QQ `0.1.0` 在当前 Stable 宿主插件管理器中达到 `ACTIVE`，未启动平台或登录。auto-login 可选接口缺失时，旧设置及 commandSettings 投影有效，auto-login 投影为空，更新返回 `SettingsUnavailable`。模型、设置、命令回执及 `Active` 平台状态投影均未包含合成 CredentialVault marker；命令状态包含测试人格与模型名称，平台仍为 `STOPPED`。
- 验证后已切回原 Android 用户、卸载测试包、移除临时用户并确认清理。
- 据组合构建、Core 依赖解析、旧能力降级及凭据投影复验，Checklist 原始第 2 项 T03.01 A07/A08/A10 已勾选；原始进度更新为 8/36。A2 23/23 仍独立计算。
- Gemini 4 Hydrogen High 独立审核：通过。
