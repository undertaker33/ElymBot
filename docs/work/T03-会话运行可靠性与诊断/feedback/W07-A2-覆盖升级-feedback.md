# W07 A2-23 · Alpha.1 → Alpha.2 正式覆盖升级 Feedback

日期：2026-12-13

## 候选基线与制品身份

- 构建起始基线为 `b0e92d9` 加已审核的后台修复；生产差异指纹核对与提交 `8f6a6d6` 一致。
- 构建命令：`.\gradlew.bat :app:assembleRelease -PelymbotReleaseChannel=alpha -PelymbotAlphaBaseVersionName=0.3.0 -PelymbotAlphaSequence=2 -PelymbotAlphaVersionCode=7 --offline`。
- `aapt`、构建配置 `BuildConfig`、`apksigner` 和 `create-app-release-sidecar.ps1 -ValidateOnly` 身份核验均通过。候选 APK 为 `ElymBot-v0.3.0-alpha.2.apk`，包名 `com.elymbot.android.alpha`，版本 `0.3.0-alpha.2`，`versionCode=7`；大小 14,272,849 字节，SHA-256 `E56F1F379DD9FE366CB63DBF406B958EB067BB9ABF1F8883B0D5061FB1AB96AC`。
- APK 使用与 Alpha.1 一致的正式签名，证书 SHA-256 `FD4EF592C4DDB82BB26411F977180F689313E8138F1795BA18064B301CF1928F`。APK 内目录根 DER SHA-256 `CE097AC1F107E93D5D2F899376171C70F29A59AB60500924278B0358B1A871A2` 与仓库信任根一致。
- 使用 PowerShell 7.6.9 执行 `pwsh -NoLogo -NoProfile -File scripts/create-app-release-sidecar.ps1 -AppApkPath app/build/outputs/apk/release/app-release.apk -ApkAssetName ElymBot-v0.3.0-alpha.2.apk -Variant release -ExpectedChannel alpha` 生成 sidecar；其 SHA-256 为 `CFFC71AE5EB5E5950487DC5439D662A3E653C192CF47CD0EEF294D7895C2D1D3`。APK 已复制到版本目录 `release-assets/`，根目录 `elymbot-release.json` 与 `SHA256SUMS.txt` 均完成核对；目标文件创建前已确认不存在，归档未覆盖文件。双源当前仍为 Alpha.1（versionCode 6），QQ 与定时任务插件仍为 `0.2.0-alpha.1`；本次只归档 App APK。

## A2-23 · 首轮隔离设备覆盖升级观察

- 环境：Flyme，Android 16 / API 36，T03 隔离用户。首轮升级前在该用户安装 Alpha.1 正式版并启用 `qq-0.2.0-alpha.1` 与 `scheduled-tasks-0.2.0-alpha.1` 插件；未登录 QQ、未扫码。
- 覆盖前准备合成人格、未配置模型时留下的失败聊天消息及重试状态、一条未来的单次任务，并关闭后台唤醒锁。随后使用 `adb install -r` 安装 Alpha.2 正式签名候选。
- 「关于」页显示 `0.3.0-alpha.2` / `versionCode=7`，与构建配置和 APK 身份一致。
- 首轮覆盖后观察到聊天内容和重试状态、设置、两个插件的安装启用状态均保留；未来任务的名称、提示、日期、时区和启用状态均保留。安装使用同包名、同正式证书的 `versionCode=6 → 7` 候选，未观察到旧 v10 清理历史行为。

## A2-17 · 后台停止与恢复观察

- 同一 Android 16 / API 36 隔离用户中，从正式平台入口分两轮启动到等待扫码状态，再一键停止。两轮停止后前台服务和平台容器均退出，App 宿主保留。
- 第一轮切至 Home 并锁屏约 10 秒后返回，观察到宿主恢复。第二轮停止后等待超过 60 秒，前台服务和容器没有自行重启。
- 未登录 QQ、未扫码或验证真实消息收发；结果覆盖等待登录时的平台停止、后台锁屏后返回和停止后的不自启边界。

## 设备清理与结论

- 测试结束切回原用户；仅在 T03 隔离用户卸载临时测试 APK、Debug APK 和 Alpha APK。核对原用户与隔离用户均不含这三个 App 包，保留 T03 隔离用户。
- 本轮保留为 A2-23 首次覆盖安装证据，记录字段在该轮可见且保留；当前不据此关闭 A2-23。
- 后续审阅发现较早失败轮可能卡住压缩，相关验证与修复已安排。修复后的候选需要再次核对覆盖升级和数据保留；此前首轮设备结果继续保留作对照。A2-17 后台停止修复的设备观察通过。
- 这是总控执行的内部候选复验，不表示 Alpha.2 已发布或用户验收完成。实际 QQ 登录与消息流程仍未覆盖。

## A2-23 · 最终修复候选覆盖升级复验

### 候选归档身份

- 候选源码基线：`1c03818`。正式签名参数与首轮候选相同，证书 DER 渠道核验通过。
- 归档 APK：`updates/alpha/v0.3.0-alpha.2/release-assets/ElymBot-v0.3.0-alpha.2.apk`；14,277,101 字节，SHA-256 `90339B1DC72D300F53601FC7BC8DC6C9E94579E80FD95FCCA063C5B307CF1647`。
- APK 实算 SHA、`SHA256SUMS.txt` 与 `elymbot-release.json` 的 APK SHA 一致；sidecar 版本身份为 `com.elymbot.android.alpha`、`0.3.0-alpha.2`、`versionCode=7`。归档 `CHANGELOG.md` 标题和版本与 sidecar 一致，更新说明也记录助手先行说明与待回答问题分开、AskUser 问题和选项同消息呈现及失败轮重试压缩行为。

### Android 15 / API 35 MuMu 隔离用户复验

- 升级前安装 Alpha.1 正式版 `versionCode=6`，APK SHA-256 `8ECC1376DEAFFDB7F82381193B552F747DA725CC2E8F2B8E9F733C309D242C94`。通过正式入口建立并激活合成人格，在未配置模型时连续发送三条输入，形成三条原文及末尾单个失败块和重试入口；安装并启用市场定时任务插件 `0.2.0-alpha.1`，建立未来单次任务，并关闭后台唤醒锁。
- 停止 App 后，以 `adb install -r --user <isolated-user>` 将同签名 Alpha.2 候选覆盖安装到同一隔离用户。包信息核对显示 `versionCode=7`；「关于」页显示 `v0.3.0` 与 `0.3.0-alpha.2 (7)`。
- 覆盖后合成人格仍激活，三条原文顺序、单个尾部失败块和重试入口保留；后台唤醒锁仍关闭；定时任务插件版本与启用状态保留。任务名称、提示、启用状态、`2028-12-15 10:47 Asia/Shanghai` 的单次计划和下次运行时间均保留，复验期间未触发。
- 结束后切回原用户并删除临时用户；核对仅原用户保留，设备上无 Alpha 包。该轮未登录 QQ。

### 结论与范围

- 归档身份、更新说明和正式安装包已对应最终签名候选；Android 15 / API 35 隔离用户覆盖升级与要求的数据保留项通过。首轮 Flyme Android 16 结果仍保留在上方，作为独立历史记录。
- A2-23 正式覆盖升级通过，可在 Checklist 勾选。该结果为总控执行的内部候选验证，不代表 Alpha.2 已发布或用户验收完成；真实 QQ 登录和消息收发不在本轮范围。

## 2026-12-13 · Alpha.2 候选归档与后台/诊断入口复验

### 最终候选归档

- 源码分支为 `T03-会话运行可靠性与诊断`，HEAD `2df7a89`，构建包含本轮 `app/src/main` 修改。命令：`.\gradlew.bat :app:assembleRelease -PelymbotReleaseChannel=alpha -PelymbotAlphaBaseVersionName=0.3.0 -PelymbotAlphaSequence=2 -PelymbotAlphaVersionCode=7 --offline`。
- 新签名 APK 为 `ElymBot-v0.3.0-alpha.2.apk`，包名 `com.elymbot.android.alpha`，版本 `0.3.0-alpha.2`，`versionCode=7`，14,273,777 字节，SHA-256 `1FBC2FC31F6544F52EE9DCC9EA28606D188FB5C8F2FD24A5282CF2A09BE08004`。`aapt`、Alpha `BuildConfig`、正式签名、包内公开目录根 DER 与仓库信任根、sidecar `-ValidateOnly` 身份核验均通过。
- `scripts/create-app-release-sidecar.ps1` 按正式签名 Alpha 渠道生成 sidecar，SHA-256 为 `A068D0757FF4647590F5E18BB20E78DB63FA8DEC56028BECC70570D8A305DF65`。归档 APK、`elymbot-release.json` 和 `SHA256SUMS.txt` 的摘要一致。更新日志与归档版本一致，本次资产仅含 APK。双源仍为 Alpha.1（`versionCode=6`），QQ 和定时任务插件仍为 `0.2.0-alpha.1`，本次未改索引。

### 后台与诊断入口复验

- 总控报告 AndroidBackgroundSettingsHostTest `6/6`、DiagnosticSnapshotProjectionTest `4/4` 通过。Flyme Android 16 T03 隔离用户上的 Debug 仪器选择器 `BackgroundSettingsUiTest#rendersSnapshotFieldsLaunchesOnlyOnClickAndRefreshesOnResume`、`#unknownAndUnavailableReportTruthfullyAndSwitchesUpdateThroughPort`、`DiagnosticsPageTest#localChecksDefaultToIssuesOnlyExpandAllAndTriggerRepairTargets`、`T03SettingsRoutesUiTest#settingsBackgroundRouteOpensTogglesRefreshesAndReturnsPreservingSettingsSearch` 和 `#faqDiagnosticsRouteRestoresFaqStateHandlesAllRepairTargetsAndNeverAutoCallsModel` 共 `5/5` 通过。
- 总控在同一 Flyme 设备的 T03 隔离用户安装新签名 Alpha 包。从「设置 → 后台运行与权限」核对通知权限、系统通知、新消息通知和新消息渠道入口仍可用，后续系统与后台限制分组正常。静默前台服务运行状态和唤醒锁仍保留；「关于」页显示 `v0.3.0` 与 `0.3.0-alpha.2 (7)`。后台运行与权限页面和诊断页面均不再提供静默服务渠道入口。
- 两次设备操作后均切回机主并卸载测试包，保留 T03 隔离用户。本次没有重跑 Alpha.1 到 Alpha.2 覆盖升级，继续引用上方未受本轮后台和诊断入口改动影响的数据保留证据。未验证 OEM 对后台服务通知的静音策略，不据此声称修复 OEM 静音。

## 2026-12-13 · Alpha.2 通知权限最终候选归档与旧开关复验

### 最终候选归档

- 源码基线为 `d0167af` 加本轮工作区修改。构建命令与前轮相同：`.\gradlew.bat :app:assembleRelease -PelymbotReleaseChannel=alpha -PelymbotAlphaBaseVersionName=0.3.0 -PelymbotAlphaSequence=2 -PelymbotAlphaVersionCode=7 --offline`。
- 新签名 APK 为 `ElymBot-v0.3.0-alpha.2.apk`，包名 `com.elymbot.android.alpha`，版本 `0.3.0-alpha.2`，`versionCode=7`，14,274,597 字节，SHA-256 `8854B37EF0743FA2025D7BE1906457E867E02E228E214EE6DAD4A28997F45074`。`aapt`、Alpha `BuildConfig`、正式签名、包内公开目录根 DER 与仓库信任根、sidecar `-ValidateOnly` 身份核验均通过。
- `scripts/create-app-release-sidecar.ps1` 生成的 sidecar SHA-256 为 `63CCB6461F7E55E681474BE721CFE6DE85D6979D72D440984EFE790866F35BA9`。归档 APK 摘要与 `elymbot-release.json`、`SHA256SUMS.txt` 一致。本次只交付 APK，双源 App 和插件版本沿用 Alpha.1，本次未改索引。

### 通知权限与旧开关覆盖复验

- 总控报告 `AndroidBackgroundSettingsHostTest` `8/8`。此前 Debug 候选上，完整 `BackgroundSettingsUiTest` 与 `T03SettingsRoutesUiTest#settingsBackgroundRouteOpensTogglesRefreshesAndReturnsPreservingSettingsSearch`、`#appSetupOptionalPermissionsSupportSkipFullSettingsRoundTripAndNeverGateCompletion` 共 `8/8` 通过；其后仅调整首次申请、手动入口及权限策略，最终正式签名包按下述场景复验。
- Flyme Android 16 T03 隔离用户安装最终签名包。首次打开应用时请求一次通知权限，分别允许、拒绝或关闭提示后冷启动，均未再次自动弹出。拒绝或关闭后手动点权限入口会再次请求；选择始终拒绝后再点入口会打开系统通知设置。若系统权限提示尚未操作，即使 App 进程结束，系统仍可能保留原对话框，这不是 App 发起的新请求。
- 设置页通知分组仅有“通知权限”一项。页面保留“平台保活服务”状态行，本轮未启动平台。Android 系统查询到通知渠道 importance 为 4，使用默认铃声，振动和角标开启；此项核验系统配置，不代表实际声响保证。
- 覆盖前在正式页面关闭前一签名版 `1FBC2FC3…` 的旧通知总开关并核对状态为 `false`。覆盖安装新版 `8854B37E…` 后，设置页仅显示通知权限且初始状态为关闭。点击入口进入系统通知设置页面、不做更改返回后，页面显示已授权，冷启动后仍为已授权；「关于」页显示 `0.3.0-alpha.2 (7)`。
- 本轮未重跑 Alpha.1 至 Alpha.2 的完整旧数据覆盖升级，仍引用上方未受本轮权限流程改动影响的数据保留证据。结束后已切回原用户、卸载隔离用户中的测试包并核对无残留。

## 2026-12-13 · Alpha.2 通知设置提示签名候选复验

### 候选归档与身份

- 构建基线为 `30587b9` 加本轮 App 生产差异。构建命令：`.\gradlew.bat :app:assembleRelease -PelymbotReleaseChannel=alpha -PelymbotAlphaBaseVersionName=0.3.0 -PelymbotAlphaSequence=2 -PelymbotAlphaVersionCode=7 --offline`。
- 当前归档 APK `ElymBot-v0.3.0-alpha.2.apk` 为 14,279,073 字节，SHA-256 `60104A08D8E6A5EF0DCA5E701291C972E8C888E51DD70AB9DCBB6732BACF60CD`；sidecar SHA-256 `AB40344D1340FDD2938F66A6A5A6AF467EF3C25DF591A12389AEB4F7220BED6D`。`aapt`、`apksigner`、Alpha `BuildConfig` 渠道、包内目录根 DER 与仓库公开根、`create-app-release-sidecar.ps1 -ValidateOnly` 均通过。APK、sidecar 与 `SHA256SUMS.txt` 摘要一致。
- 总控确认双源 Alpha App 仍为 Alpha.1，QQ 与定时任务插件仍为 `0.2.0-alpha.1`，本次未更新索引。

### 通知权限提示设备复验

- MuMu Android 15 / API 35 T03 隔离用户首次安装正式签名包。首次打开仅出现 Android 系统通知权限请求。允许后，从「设置 → 后台运行与权限 → 通知权限」打开居中提示；选择取消不跳转。再次进入并确认“前往设置”后，进入本应用系统通知设置页，返回后不重复弹出提示。「关于」页显示 `v0.3.0` 与 `0.3.0-alpha.2 (7)`。
- 同一模拟器的 Debug 预授权候选上，`BackgroundSettingsUiTest` 全类及 `T03SettingsRoutesUiTest` 中后台页面、首次配置权限两条用例共 `10/10` 通过。此组为 Debug 测试结果，独立于上述正式签名包手动复验。
- 测试后已切回原用户、删除临时用户，确认无测试包残留并关闭模拟器。本轮未重跑旧数据覆盖升级，不涉及存储迁移。通知设置说明不含正文预览，不做逐 OEM 适配；真实息屏通知行为仍待验证。

## 2026-12-13 · Alpha.2 电池优化确认与弹层修复最终签名复验

### 最终候选归档身份

- 源码基线为 `2c74220` 加本轮 App 生产差异。构建命令：`.\gradlew.bat :app:assembleRelease -PelymbotReleaseChannel=alpha -PelymbotAlphaBaseVersionName=0.3.0 -PelymbotAlphaSequence=2 -PelymbotAlphaVersionCode=7 --offline`。
- 最终候选 APK `ElymBot-v0.3.0-alpha.2.apk` 为 14,284,081 字节，SHA-256 `7283B881D34DB4E9322C1090C01E89342961DD72DF212067A3D71B2469BFB48E`；sidecar SHA-256 `EB5CDB67850D7B02472D15F06347A1EEE7B21E4400862F352833D79FC5F60069`。`aapt`、正式签名、Alpha `BuildConfig` 渠道、包内公开 DER 与仓库信任根、sidecar `-ValidateOnly` 均通过；APK、sidecar 与 `SHA256SUMS.txt` 摘要一致。双源仍为 Alpha.1，QQ 与定时任务插件仍为 `0.2.0-alpha.1`，未更新索引。

### JVM 与 Debug 回归

- 总控报告 `AndroidBackgroundSettingsHostTest` `8/8` 与 `DiagnosticSnapshotProjectionTest` `4/4` 通过。
- Flyme Android 16 T03 隔离 Debug 用户首轮 13 项中有 1 项失败，定位为提示弹窗焦点变化使 App 先返回前台并过早刷新。修复后重跑 `BackgroundSettingsUiTest` 全类与 `T03SettingsRoutesUiTest` 的后台页、首次配置、诊断修复和 FAQ 选择器，共 `13/13` 通过。
- 首轮签名候选的电池优化确认操作进入 `com.android.settings/.applications.InstalledAppDetails`，显示 ElymBot-α；返回后状态刷新。指令名称 Sheet 使用 `0.8 deliberateSwipe` 快速上滑 4 次，标题位置稳定，末项 `compact` 可见，保存入口可达，连续 6 帧文字位置一致。

### 最终签名包魅族实机复验

- 总控在 Flyme Android 16 T03 隔离用户安装最终签名包。首次启动仅出现系统通知权限请求。点击「电池优化」并确认后，系统打开 `com.android.settings/.applications.InstalledAppDetails` 中的 ElymBot-α 应用详情；返回后电池状态正常刷新，没有再次弹出提示。
- 指令名称 Sheet 连续上滑 3 次后标题位置稳定，末项 `compact` 和保存入口仍可见。「关于」页显示 `v0.3.0` 与 `0.3.0-alpha.2 (7)`。模拟器中断后无法重启，最终签名包的实机复验改在魅族完成。
- 本轮未修改系统开关，未在 ColorOS 设备复验；真实息屏通知仍待验证。结束后已切回原用户、卸载隔离测试包并核对无残留，保留 T03 用户。本轮不是全量旧数据覆盖升级验证。
