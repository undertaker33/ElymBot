# W05 A09 · 媒体缓存统计 Feedback

## 改动

- `ElymBotDataRepository.assetCacheCleanupOwner(): CacheCleanupOwner` 提供 owner 工厂，owner ID 为 `media-assets`。owner 复用同一引用快照 helper 和 `PrivateAssetStore`，不再另行定义一套媒体归属规则。
- 引用集合使用现有权威来源：JSONL 附件路径、Room attachment 路径、平台入站媒体路径及人格封面路径。生产 `cleanupUnreferencedAssets()` 也改为复用该 helper，保留 JSONL 读取失败时安全跳过、取消继续传播的现有语义。
- `PrivateAssetStore.inspectUnreferenced()` 和 `removeUnreferenced()` 共用一次 no-follow 普通文件扫描，并在同一 `assetLock` 下核对 `cleanupGeneration`、引用路径和 `activePaths`。Coordinator lease 使用 `PrivateAssetStore.cacheResourceId(relativePath)` 作为稳定 opaque ID；路径本身不进入 ID。
- 每个受管普通文件计 1 项，字节数取 `BasicFileAttributes.size()`；inspect 不读媒体内容、不修改文件。符号链接和非普通项不计数、不跟随、不删除。清理只统计成功删除的文件，保留已引用和活动 lease 保护，并按既有路径规则清理空目录。
- 引用快照不可用时 inspect 返回 `usage = null`，不报零；clean 安全失败且不删除。Room/平台引用读取或文件遍历异常由 coordinator 报告为 failed/unknown。Generation 变化时 inspect 返回 unknown；clean 沿用生产逻辑放弃本轮清理。

## 注册交接与范围

- `ElymBotApplication` 在现有 `registerAdditionalCacheOwners` 回调中，保留 `ResumableArtifactTransfer` 下载 owner 注册，并用同一个 `CacheCleanupCoordinator` 调用 `repository.assetCacheCleanupOwner()` 注册媒体 owner。该回调由 `AndroidDiagnosticExportService` 的现有注册 mutex 与幂等状态保护，在 Settings host inspect/clean 前完成。
- Owner 只包含 `PrivateAssetStore` 的 app-private `media/` 根。工作区/其他路径不会被枚举。媒体目录缺失在权威引用已成功读取的前提下表示当前没有可测文件；引用读取失败不会被折算为零。

## 定向验证

- 既有 Android 仪器测试 `com.elymbot.android.data.JsonlAttachmentCleanupTest` 已扩展为覆盖：坏 JSONL 时 inspect unknown 且 clean 不动文件；正常时 JSONL/人格封面和活动 lease 保护；Coordinator lease 保护；真实孤立文件的精确 item/byte 统计与清理；支持 symlink 时保留链接和外部目标。
- 静态核对：`git diff --check` 通过；工作区改动仅限 `ElymBotApplication.kt`、`PrivateAssetStore.kt`、`ElymBotDataRepository.kt`、既有 `JsonlAttachmentCleanupTest.kt` 与本 Feedback。
- 按分工未运行 Gradle 或 ADB，等待总控分配验证槽。

## 编译问题修正

- 总控报告的组合编译发现 `PrivateAssetStore.removeUnreferenced()` 公有声明暴露模块内的 `CacheCleanupResult`。调用方核对仅涉及 App 主源码和同模块 Android 测试，因此将该实现入口收窄为 `internal`。
- Java NIO `Path` 的平台类型使 `directories += dir` 被推断成不可重新赋值，改为 `directories.add(dir)`。
- 本次只修正上述两处；未运行 Gradle 或 ADB，等待总控复验。

## Android 16 隔离复验反馈

- 总控使用组合 APK 在 Android 16 隔离用户运行 `JsonlAttachmentCleanupTest#malformedHistoryPreventsCleanupAndValidReferencesProtectSharedAssets`，失败在首个 lease 统计断言：期望 14 字节，实测 11 字节；protected 项数 4 符合预期。
- 夹具直接写入 `shared.png` 1 字节、`jsonl.png` 1 字节、`owner-orphan.png` 5 字节、`active.png` 4 字节。按 `BasicFileAttributes.size()` 求和为 11；symlink 不计入文件候选。实际结果与生产统计口径一致，修正过时断言，不改生产代码。
- 同一方法后续两处 protected 字节断言也依次多计 3 字节，现改为 6（JSONL 1 + shared 1 + active 4）和 2（JSONL 1 + shared 1）。该次运行在首个断言处终止，后续断言尚未由设备执行。
- 总控已恢复原用户并移除临时用户。本工作树未执行 ADB、安装 APK 或运行仪器测试；后续 standalone APK 构建结果见下方。

## 独立 APK 构建

- 命令：`gradlew :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain`，通过命令级 Android SDK 环境运行。结果：`BUILD SUCCESSFUL`，77 actionable tasks。
- `app/build/outputs/apk/debug/app-debug.apk`：19,446,593 字节，SHA-256 `14E14C55E5A3EA500786091937609960AA41B40FB1B95FDE164554F5E6F84481`。
- `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`：2,475,119 字节，SHA-256 `A6C15A51F6FBF921D82F1AD201B8AE1BCF424543313C550A4CF09EB5419041F5`。
- 构建未运行设备测试。待复验的唯一仪器测试选择器：`com.elymbot.android.data.JsonlAttachmentCleanupTest#malformedHistoryPreventsCleanupAndValidReferencesProtectSharedAssets`。

## Android 16 API 36 复验结果

- 总控使用上方记录的 standalone App 与 AndroidTest APK，在 Android 16 API 36 隔离环境运行唯一选择器 `com.elymbot.android.data.JsonlAttachmentCleanupTest#malformedHistoryPreventsCleanupAndValidReferencesProtectSharedAssets`：`OK (1 test)`，耗时 2.021 秒。
- 对应 APK：App SHA-256 `14E14C55E5A3EA500786091937609960AA41B40FB1B95FDE164554F5E6F84481`；AndroidTest SHA-256 `A6C15A51F6FBF921D82F1AD201B8AE1BCF424543313C550A4CF09EB5419041F5`。
- 总控确认原用户已恢复、临时用户已移除；本次设备复验由总控执行。
