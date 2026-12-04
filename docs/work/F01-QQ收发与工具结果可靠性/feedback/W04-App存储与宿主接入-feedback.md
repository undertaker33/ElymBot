# W04 App 存储与宿主接入 Feedback

日期：2026-12-04

状态：实现已冻结；App JVM 测试 48/48、Android 16 ARM64 隔离用户真机定向测试 8/8 通过。验证 APK：Alpha `0.2.0-alpha.3-f01-validation-debug`（versionCode 4）。

## 实际改动

| 文件 | 改动 |
| --- | --- |
| `app/src/main/kotlin/com/elymbot/android/data/ToolResultFileStore.kt` | 增加 App 私有、按会话隔离的结果文件存储。写入使用临时目录和原子替换；读取校验引用、元数据、字节数与 SHA-256，并按 UTF-8 字节分页；配额、并发、路径和符号链接均受限。删会话/人格时通过同一存储锁包住 Room 删除和对应结果目录清理。 |
| `app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt` | 在正常 AgentRequest 装配中注入 App 存储；删专属会话与人格时一并清理对应结果目录。QQ 帮助状态读取现有平台状态快照，不重复获取插件句柄。回退或重置后清理已送达的旧回执，保留 UNKNOWN/SENDING。 |
| `app/src/main/kotlin/com/elymbot/android/data/ReplyDeliveryStorage.kt` | 增加按会话删除 DELIVERED 旧回执的 DAO 操作；外部副作用查询继续保留 UNKNOWN/SENDING。 |
| `app/src/main/kotlin/com/elymbot/android/session/CommandTextProvider.kt`、`app/src/main/res/values/elymbot_ui_strings.xml`、`app/src/main/res/values-en/elymbot_ui_strings.xml`、`app/src/main/res/values/strings.xml`、`app/src/main/res/values-en/strings.xml` | 按 QQ 可用状态切换帮助内容；补齐中英文 QQ 管理命令说明和拒绝原因，帮助包含白名单、唤醒词、限流及管理命令权限。 |
| `app/src/test/kotlin/com/elymbot/android/data/ToolResultFileStoreTest.kt` | 覆盖原子存储、UTF-8 分页、结果/会话配额、篡改检测、路径和跨会话拒绝、符号链接以及删除锁。 |
| `app/src/androidTest/kotlin/com/elymbot/android/session/RoomReplySubmitterTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/data/ElymBotStorageTest.kt` | 覆盖完整长回复、回退后回执状态、动态帮助、正常 AgentRequest 注入、删会话/人格后的存储清理。删除测试使用独立服务 scope，并在关闭 Room 前取消并等待其后台观察任务结束。 |

## 验证

- 总控按 Alpha channel/version properties 连续执行：`.\gradlew.bat :app:testDebugUnitTest --offline --console=plain`、`.\gradlew.bat :app:assembleDebug --offline --console=plain`、`.\gradlew.bat :app:assembleDebugAndroidTest --offline --console=plain`。App JVM 测试通过 48/48，其中含 5 项 ToolResultFileStore 测试；Debug 与 AndroidTest APK 构建成功。
- 在 Meizu Android 16 ARM64 隔离用户上，以 `adb shell am instrument --user <测试用户> -w -e class <八项定向方法> com.elymbot.android.alpha.debug.test/androidx.test.runner.AndroidJUnitRunner` 执行 8 项定向仪器测试，8/8 通过。方法为 `RoomReplySubmitterTest` 的 `appTranscriptStoresTheCompleteLongReply`、`checkpointRollbackRetiresExecutionAndDetachesOnlyExternalEffects`、`helpIncludesQqManagementCommandsOnlyWhenQqIsAvailable`；`ElymBotStorageTest` 的 `sessionAgentRequestReceivesTheAppOwnedToolResultStore`、`deletingDedicatedSessionRemovesItsToolResultDirectory`、`deletingPersonaRemovesToolResultsFromItsEmptyDraftSessions`；`PlatformHostSafetyTest` 的 `platformMediaImportEnforcesHostByteCapAndRemovesRejectedPartialFiles`、`inboundImageReaderGatesCopyAndDeletesWhenAuthorizationChangesDuringRead`。
- 首次旧 APK 运行中删会话断言失败；重新构建当前 App/Test APK 后，该选择器通过。随后将删除测试的服务观察任务改为独立 scope，并在 fixture 关闭数据库前取消并 join。新 APK 上八项定向测试全部通过。
- 本 Worker 未运行构建、ADB 或 Git 写操作；构建与设备结果由总控执行。完整 QQ 收发、媒体及长回复验收由整包 W05 负责。
- UTF-8 guard：检查本 Feedback 文件，通过；未发现编码问题，无需修复。`git diff --check` 检查本 Feedback 与 `ElymBotStorageTest.kt`，无空白错误。
