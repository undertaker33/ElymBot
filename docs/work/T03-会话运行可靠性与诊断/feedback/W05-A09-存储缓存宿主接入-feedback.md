# W05 A09 · 存储缓存宿主接入 Feedback

## 改动

- `ElymBotApplication` 的 `AppGraph` 在创建既有 `CacheCleanupCoordinator` 后装配 `AndroidCacheSettingsHost`；`internal val cacheSettingsHost` 将 host 暴露给 Settings 层。其 `inspect()` 和 `clean()` 分别返回 `List<CacheOwnerInspectionResult>` 与 `List<CacheOwnerCleanupResult>`，包括 owner ID、usage/result 与 failed 状态。
- host 在 coordinator inspect/clean 前调用 `AndroidDiagnosticExportService.registerCacheOwner()`。注册仍使用该 service 原有 `cacheRegistrationMutex` 和 `cacheOwnersRegistered` 状态，不在 host 内新增另一套注册锁。inspect 与 clean 使用和各 owner 相同的 AppGraph coordinator。
- Application 通过 `registerAdditionalCacheOwners` suspend callback 将 `ResumableArtifactTransfer.registerCacheOwner(applicationContext, cleanupCoordinator)` 注入既有注册流程。调用在 service 原有注册锁保护下与工具结果、运行日志、诊断导出、容器日志及 PRoot owner 一起完成。此 callback 注入保留 Application 作为跨功能装配边界，避免诊断服务新增对 pluginpackage 的反向 import。
- 扩展 `AndroidCacheSettingsHostTest`，确认 inspect/clean 各自先触发 owner 初始化检查，但注册动作只发生一次，且 inspect 不执行 clean。

## 范围与待接入

- 本 slice 只接入存储缓存 host，不修改 Compose、Settings UI、导航或文案。Settings 后续可通过 Application 的 `cacheSettingsHost` 调用 typed ports。
- 媒体目录和目录索引没有在本次注册中发现/添加对应 owner；因此不报告它们为零。下载 owner 只覆盖既有 `resumable-artifacts/*.part`；已交接至 `plugin-downloads` / `app-updates` 的制品不在该 partial owner 范围。
- `ToolResultFileStore` 的现有 inspect 能力与各 owner 的保护/未知语义沿用各自实现；此 slice 不改 owner 分类规则。

## 定向验证

- JVM selector：`com.elymbot.android.diagnostics.AndroidCacheSettingsHostTest`。
- 静态核对：`git diff --check` 通过；改动仅限 Application、诊断导出注册 seam、一个 host JVM test 和本 Feedback。host 的两个方法保留 typed owner result，Application 只暴露 `cacheSettingsHost`，未暴露 coordinator。
- 定向验证（Windows、本地 Android SDK）：

  ```powershell
  $env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
  .\gradlew.bat :app:testDebugUnitTest --tests com.elymbot.android.diagnostics.AndroidCacheSettingsHostTest --offline --no-daemon --console=plain
  ```

  `BUILD SUCCESSFUL`（32 个任务执行，2 分 7 秒）；该 selector 2/2 通过，0 失败、0 错误、0 跳过。App Kotlin 与单测 Kotlin 编译通过。
- 四份范围文件均为 UTF-8、无 BOM、以 LF 结尾且无行尾空白。未执行 ADB。
