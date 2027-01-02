# W05 A09 · 导出分享保护与预览 Feedback

## 2026-12-09 · 后端支撑首段

### 改动

- `DiagnosticExportShareProtector.protectForShare(archiveFile)` 为单个 UUID 命名的诊断 ZIP 写入私有 sidecar 到期标记。写标记时通过 `CacheCleanupCoordinator` 持有该 ZIP 的资源租约；原 `DiagnosticExportCacheOwner` 只在标记有效期内跳过这个归档。
- TTL 默认且最大为 24 小时。标记跨 Activity/page 与应用进程生命周期留在现有 `diagnostics/exports` 缓存目录；到期后由同一个 owner 清除标记和归档。未分享的 ZIP 不带标记，仍按现有清理策略回收。
- `DiagnosticExportPreviewReader.readEntry(archiveFile, manifest, entryName)` 只读归档目录内的 ZIP；仅接受 manifest 明列的 `diagnostics.md`、`runtime.log`、`container.log`，校验唯一条目、归档与条目大小，限为 512 KiB，并在 ZIP 完整读取期间持有现有 coordinator 读租约。返回原 ZIP 中的严格 UTF-8 内容，不读取源日志或任意路径。
- 原型诊断导出清单行在 [高保真原型](../ElymBot_T03_高保真原型.html#L3925) 点击后显示文件内容并支持复制（[事件处理](../ElymBot_T03_高保真原型.html#L5430)）；reader 为该动作提供已脱敏 ZIP 内容。
- 本段尚未改 Android export service 或 UI；分享保护和文件预览只有在后续 service 接线后才由产品入口调用。

### 可供接线的接口

- 分享操作应在返回 `ACTION_SEND` Intent 前调用 `suspend DiagnosticExportShareProtector.protectForShare(handle.sourceFile())`；只有标记成功后才创建/交出 URI。标记不随 chooser 关闭或页面销毁释放，失败应留在页面作为导出动作失败。
- 文件预览可调用 `suspend DiagnosticExportPreviewReader.readEntry(handle.sourceFile(), handle.manifest, entryName)`。`entryName` 必须来自当前 handle 的 manifest；返回文本可直接绑定原型的可复制预览。
- SAF ActivityResult 跨重建最小宿主状态建议只存经过校验的 `archiveResourceId`（`diagnostic-<UUID>.zip` 文件名），恢复时由 service 在 owner 目录重新定位归档、重建 manifest 并获取新的资源租约。不要将私有绝对路径或失效的内存 handle 放入页面状态。

### 验证

| 检查 | 命令 | 实际结果 |
| --- | --- | --- |
| 分享到期、清理与 ZIP 预览 | `.\gradlew.bat :app:testDebugUnitTest --tests com.elymbot.android.diagnostics.DiagnosticExportLifecycleTest --offline --no-daemon --console=plain` | `BUILD SUCCESSFUL`；XML 记录 3 tests、0 failures、0 errors、0 skipped。覆盖 handle lease 释放后经 coordinator 重建仍保留分享归档并可预览、TTL 到期后清理、未分享归档仍可回收、ZIP manifest 内容一致以及非法路径/超限拒绝。 |

### 限制

- 24 小时是有界磁盘保护：系统 wall clock 明显前跳可能提前到期，回拨可能延后清理；TTL 后尚未打开的授权 URI 不保证可读。sidecar 保护来自真实文件，而本轮只用新 coordinator 重建验证跨进程恢复语义，未执行 Android 进程杀停或外部 App 测试。
- SAF ActivityResult 重建目前只有宿主恢复建议，没有改变现有 UI 状态或 export service。

## 2026-12-09 · FileProvider 隔离与真实延迟读取

### 修复

- 首个 Android 16 候选在 `ContentResolver.openInputStream` 处失败：diagnostics authority 被解析到 updates authority，抛出 `SecurityException`。生成的合并 Manifest 虽保留两个 authority，但两者使用相同的 `FileProvider` 组件类。
- 新增独立 `AndroidDiagnosticFileProvider` 组件，并仅将 diagnostics provider 声明改用该类；updates provider、两个 authority、`app_update_paths.xml` 与 `app_diagnostic_paths.xml` 的窄路径配置均保留。
- AndroidTest 真实核验两个 authority 各自解析到预期 ProviderInfo 和路径资源，并通过 updates provider 对其专属缓存路径完成读回。diagnostics 延迟读取测试经真实 `AndroidDiagnosticService` / `AndroidDiagnosticExportService` 创建并保护分享 Intent，释放页面 lease、执行 owner 清理后，再通过 manifest 预览和 `ContentResolver` 读取 ZIP。
- 稳定 API：`suspend AndroidDiagnosticService.createShareIntent(handle): Intent` 在交出 ACTION_SEND URI 前持久保护归档；`suspend AndroidDiagnosticService.previewExportFile(handle, entryName): String` 只读当前 handle manifest 明列的 ZIP 条目。未增加模型调用；SAF ActivityResult 跨重建仍需后续 host 状态接线。

### 验证

| 检查 | 命令或方法 | 实际结果 |
| --- | --- | --- |
| diagnostics JVM、App 与 AndroidTest 编译/组装 | `:app:testDebugUnitTest --tests com.elymbot.android.diagnostics.DiagnosticPipelineTest --tests com.elymbot.android.diagnostics.DiagnosticExportLifecycleTest --tests com.elymbot.android.diagnostics.DiagnosticSnapshotProjectionTest :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | `BUILD SUCCESSFUL`；JVM 37/37（30、3、4）通过；App 与 AndroidTest 源码编译通过。App APK 17,994,900 bytes，SHA-256 `1A4462234F389011394534A679C7BF0E33E2B43A0DE833C4BF538677F7F00BE3`；AndroidTest APK 2,224,303 bytes，SHA-256 `1664D686088E2069BCBFAD5E1DF552BD1B0CC66EE912D55E07BB903841351478`。<br>`DiagnosticPipelineTest`、`DiagnosticExportLifecycleTest`、`DiagnosticSnapshotProjectionTest`；`app/src/androidTest/kotlin/com/elymbot/android/diagnostics/AndroidDiagnosticExportServiceTest.kt` |
| Android 16 ARM64 实机 provider 与延迟读取回归 | `AndroidDiagnosticExportServiceTest#sharedExportSurvivesHandleReleaseAndCleanupForDelayedProviderRead`；`OfficialAppUpdateServiceTest#installerIntentUsesReadOnlyAppUpdateProviderUri` | `PASS`，2/2，0.301s。临时测试用户已删除，原用户已恢复。覆盖 diagnostics 延迟 ZIP 读取与 update URI provider 隔离。<br>上述两个 instrumentation selector |
| 独立交叉审核 | Hydrogen 只读复审 | Provider 组件隔离及测试夹具更新后 `PASS`。<br>A09 本批修复 |

### 限制

- 设备回归在目标 App 进程中通过 `ContentResolver` 核验，不启动 chooser 或真实外部接收 App；外部接收方打开授权 URI 的时间仍受 24 小时 marker TTL 限制。
