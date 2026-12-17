# W05 A09 · 下载缓存统计 Feedback

## 改动

- `ResumableArtifactTransfer` 提供 `registerCacheOwner(context, coordinator)`，以 `resumable-artifacts` 注册 `CacheCleanupOwner`。调用方应在现有 coordinator 创建后注册一次；本切片没有修改 Application、AppGraph 或 Settings，因此尚未接入生产注册路径。
- owner 只管理应用缓存目录下既有 `resumable-artifacts/*.part` 普通文件。每个普通 `.part` 文件计 1 项，字节数取 `NOFOLLOW_LINKS` 文件属性中的实际长度，不读取文件内容。
- 检查和清理在 IO 调度器上执行，并与实际传输和现有修剪共享 `maintenanceLock` / `activePaths`。实时传输中的 partial 及 coordinator 按 `cacheResourceId(partFile)` 建立的租约均列为受保护项。
- `inspect` 不创建目录或租约，不打开文件，不跟随符号链接。缓存根目录或 partial 目录不存在时返回已测得的零；无法访问或目录不安全时抛出 I/O 错误，由 coordinator 返回未知/失败，不记为零。符号链接和非普通 `.part` 项不进入计数，且清理不会跟随它们。
- 显式清理删除未活动、未租约保护的普通 `.part`，只汇总成功删除项的属性大小。传输中的 TTL/容量自动修剪、恢复、源选择及交接逻辑未改动。

## 范围边界

- 完成传输会把文件交接至调用方指定目录。当前正式调用方使用 `plugin-downloads` 与 `app-updates`；这两处 APK/插件包不属于 partial owner。`VerifiedPluginDownload` 与 `VerifiedAppUpdateApk` 通过句柄的 `close()` 删除交接文件。本切片没有为这些目录增加统计/清理 owner，也没有把它们报告成已由缓存清理保护；后续 owner 需分别核对交接句柄、安装分享与文件生命周期。
- 此切片未修改 Application、AppGraph、设置页、其他缓存 owner 或工作包外文件。

## 定向验证

- 新增 Android 仪器测试：`com.elymbot.android.runtime.pluginpackage.ResumableArtifactTransferTest#cacheOwnerInspectsOnlyInactivePartsAndProtectsLiveTransferAndHandoff`。覆盖不存在目录不创建、inactive/live partial 分类、检查不改文件、清理保留实时传输与非目标项，以及交接文件仍可用。
- 静态核对：`git diff --check` 通过；三份范围文件均为 UTF-8、无 BOM 且以单个 LF 结尾；工作区改动仅限本反馈、owner 与对应仪器测试。
- Windows 本地 Android SDK 构建：

  ```powershell
  $env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
  .\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain
  ```

  结果为 `BUILD SUCCESSFUL`，77 个任务执行，耗时 2 分 56 秒。App 与 AndroidTest Kotlin 源码均编译通过；此命令只组装 APK，未执行仪器测试或 ADB。
- 候选制品指纹：

  | 制品 | 字节数 | SHA-256 |
  | --- | ---: | --- |
  | `app/build/outputs/apk/debug/app-debug.apk` | 19,411,561 | `7126AB9E3E971DF865D2AA219F65EA66D90EE0279A7210F22189B13B2E54C7D3` |
  | `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` | 2,448,071 | `8F4C4FE5680E12C0EA3BD4BCFB2A1E8BF9CCFCA6422718E7306CF84E6C21D68A` |
- AndroidTest 唯一对应 selector 为 `com.elymbot.android.runtime.pluginpackage.ResumableArtifactTransferTest#cacheOwnerInspectsOnlyInactivePartsAndProtectsLiveTransferAndHandoff`；该 selector 的设备执行与复验状态见下节。

## Android 16 定向复验记录

- 总控报告的首次 Android 16 仪器执行在 owner 检查前失败：`partFiles(context).single { it != inactivePart }` 因测试夹具中的 `directory.part` 也匹配 `.part` 后缀而抛出 `Collection contains more than one matching element`。该次失败没有覆盖 owner 检查或清理行为。
- 测试选择器已限定为 `Files.isRegularFile(path, NOFOLLOW_LINKS)` 且排除 inactive fixture；现有非普通目录和符号链接断言保留。生产 owner 源文件未改。
- 修复后只运行 `:app:assembleDebugAndroidTest --offline --no-daemon --console=plain`（命令局部设置 `ANDROID_HOME`），`BUILD SUCCESSFUL`，5 个任务执行、55 个任务为最新状态，耗时 32 秒。AndroidTest Kotlin 编译通过；没有再次运行仪器测试或 ADB。
- 修复后制品指纹：App APK 仍为 19,411,561 bytes，SHA-256 `7126AB9E3E971DF865D2AA219F65EA66D90EE0279A7210F22189B13B2E54C7D3`；AndroidTest APK 为 2,627,443 bytes，SHA-256 `6D56780D29D015A8D0A6842A67409D914ACAD1FD2041B291E0A27382772BFE82`。
- Android 16 ARM64 真机复验使用上述修复后制品，唯一 selector `com.elymbot.android.runtime.pluginpackage.ResumableArtifactTransferTest#cacheOwnerInspectsOnlyInactivePartsAndProtectsLiveTransferAndHandoff` 返回 `OK (1 test)`，耗时 0.364 秒。测试使用 loopback 控制的 artifact transfer，覆盖活动 partial 与 handoff 期间保护；测试后已切回原用户并确认 QA 临时用户删除。设置缓存页与 AppGraph owner 注册接线不在此 selector 覆盖范围内。
