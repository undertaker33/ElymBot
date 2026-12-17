# W05 A2-22 · 综合缓存验收 Feedback

## 任务书依据

- A2-22 要在可回收项、活动工具引用、挂起引用、活动日志/容器、正在导出的诊断包和用户附件同时存在时执行统计与清理；只删除允许回收项，并保持受保护内容可用。
- 本次仅新增综合 Android instrumentation 用例和本 Feedback，复用生产缓存 owner、协调器 lease 与各自既有 JVM 回归，不改生产实现。

## 综合用例

- 新增 [CompositeCacheCleanupIntegrationTest](../../../../../app/src/androidTest/kotlin/com/elymbot/android/diagnostics/CompositeCacheCleanupIntegrationTest.kt)，通过一个真实 `CacheCleanupCoordinator` 注册 `ToolResultFileStore`、`RuntimeDiagnosticLogStore`、`BoundedRedactedContainerLogStore`、`DiagnosticExportCacheOwner`、`ProotTemporaryDirectoryCacheOwner` 与 `ElymBotDataRepository.assetCacheCleanupOwner()`。
- 同一轮统计/清理时同时保留工具结果精确读 lease、工具会话保护 lease、运行日志与容器日志读 lease、活动容器 producer、真实 `DiagnosticExportTransaction` 写 lease、活动 PRoot OS lease 和 Room 附件引用。各类别同时准备可回收结果、轮转日志、闲置导出、孤儿媒体及已退出的 PRoot 目录。
- 断言 inspect/clean 分类一致、各 owner 删除计数正确，闲置工具结果回读为 `NOT_FOUND`；受保护结果、日志、活动容器、导出 ZIP、活动 PRoot 内容和用户附件仍可读取。逐项释放 lease 后再次清理，确认工具结果、轮转日志/容器、闲置导出和 PRoot 目录转为可回收。
- PRoot owner 在存在活动 OS lease 时按当前实现返回 `usage = null, failed = false`，不作可能影响活动 guest 的文件锁探测；用例照此断言，并通过 `cleanAll()` 验证活动目录保留、stale 目录删除。

## 定向验证

| 轮次 | 实际结果 | 处理或证据 |
| --- | --- | --- |
| 首轮 | AndroidTest 构建通过；仪器运行在创建 PRoot 临时目录时以 `IOException: App cache directory is unavailable` 退出，未进入综合断言。 | 修正测试夹具，在创建真实 PRoot lease 前显式建立缓存根目录。 |
| Android 16 首次复跑 | 媒体 owner 统计期望 `CacheOwnerUsage(1, 18, 1, 32)`，实测 `CacheOwnerUsage(0, 0, 0, 0)`。 | `repository.initialize()` 会先清理无引用附件；夹具当时在初始化前写入媒体文件，故初始化已将其清除。将两份媒体文件写入移至初始化之后，统计和内容断言保留。 |
| Android 16 最终复跑 | 基线 `af9b87c` 加本选择器改动；`CompositeCacheCleanupIntegrationTest` 返回 `STATUS_CODE 0`、`OK (1 test)`，无跳过。 | AndroidJUnitRunner 设备选择器：`-e class com.elymbot.android.diagnostics.CompositeCacheCleanupIntegrationTest`。Flyme Android 16 / API 36 隔离用户。App APK SHA-256：`0079AA959022679E1CDE5CEB4DF6BFD02B384BF89C3C7F8819086B0D13E589E4`；AndroidTest APK SHA-256：`160F96B1D95B92BE892EB0B7E12101487B29190DB52F97AE0A1FF5ED12F15EAF`。 |

构建命令：`.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline`。设备复验使用 AndroidJUnitRunner 的 `-e class` selector；Gradle `--tests` 不作为 connected AndroidTest 的设备选择器。

## 证据边界

- PRoot 首轮失败发生在测试夹具，原因是传给 `ProotTemporaryDirectoryLease.create()` 的缓存根目录尚未创建；已补齐夹具目录前置条件。
- Android 16 最终复跑确认修正后的夹具统计与综合清理断言通过。媒体文件写入顺序是测试夹具修正；未改生产实现、统计或内容断言。
- 本项是 Android 16 / API 36 隔离用户上的仪器测试，使用合成缓存输入；不等同于并行真实 App 用户操作、进程恢复或用户验收。既有 `ToolResultFileStoreTest`、`DiagnosticPipelineTest`、`DiagnosticExportLifecycleTest`、`ProotGuestProcessTest` JVM 证据补充覆盖各 owner 与 lease 生命周期。
