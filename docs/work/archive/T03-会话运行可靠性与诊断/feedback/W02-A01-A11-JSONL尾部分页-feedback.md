# W02-A01-A11 JSONL 尾部分页 Feedback

## 实际结果

- 在 `app/src/androidTest/kotlin/com/elymbot/android/session/RoomJsonlPositionLedgerTest.kt` 增加 `jsonlHistoryPagesAndAppTranscriptPreserveIdentityOrderTimePreviewAndUnread`。测试通过真实 `ElymBotDatabase`、`ElymBotDataRepository`、`JsonlSessionHistoryStore` 和 `ElymBotSessionService` 建立两轮 App 会话；Agent Runtime 使用确定性夹具，不使用 `RoomHistoryStore`。
- 测试以每页 2 条读取两轮消息。具体断言为：旧到新两页恰好覆盖 `input 1 / reply 1 / input 2 / reply 2` 的稳定 ID 和 `(turnSequence, messageIndex)` 顺序；新到旧分页反转页序后得到相同 ID 顺序；跨页无重复 ID；重复追加最后一条返回 `false` 且 ID 列表不变；App transcript 的 ID、文本和时间戳与 JSONL 权威记录一致；预览依次更新为两条助手回复；新消息使未读置为 `true`，`setViewedConversation(sessionId)` 后归为 `false`。
- 当前聊天展示从 `ElymBotSessionService.conversation()` 的 `historyStore.observeMessages(sessionId)` 读取完整 transcript；`JsonlSessionHistoryStore.read(HistoryReadRequest)` 的游标分页用于受限历史读取，尚未接入 App 聊天展示分页。因此该测试分别核对真实存储分页结果和完整 App transcript 投影，不改变生产路径。

## 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.04 A01/A11` | `gradlew.bat :app:assembleDebugAndroidTest`；AndroidTest 精确选择器 `com.elymbot.android.session.RoomJsonlPositionLedgerTest#jsonlHistoryPagesAndAppTranscriptPreserveIdentityOrderTimePreviewAndUnread` | Gradle 9.9.1；Android 16 / API 36 | 编译与 APK 打包成功；总控随后运行该选择器，1 项通过，耗时 3.633 秒 | `app/src/androidTest/kotlin/com/elymbot/android/session/RoomJsonlPositionLedgerTest.kt` |
| `T03.04 A01/A11` | 静态核对历史和 App 展示调用链 | 当前工作区源码 | JSONL store 提供带方向与位置游标的分页读；App `conversation()` 消费完整 `observeMessages()`，摘要预览取完整历史；`setViewedConversation()` 更新会话未读状态 | `app/src/main/kotlin/com/elymbot/android/data/JsonlSessionHistoryStore.kt`；`app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt` |

## 限制与待验

- 测试使用合成 Agent Runtime，不连接真实模型；分页与 App Service / Room / JSONL 投影的 AndroidTest 通过，不代表真实模型或外部渠道验收。
- 本项核对 App transcript 的稳定 ID、顺序、文本和时间映射；当前聊天展示仍消费完整 transcript。Compose 时间分组标签、滚动分页视觉行为和消息量较大时的渲染性能属于 T03.14 A11，不由本项代替。

## 集成候选复验补充：并行会话取消与未读

| 项目 | 环境与结果 | 证据 |
| --- | --- | --- |
| 首轮 14 项 Android 16 API 36 联测 | 前 13 项通过；第 14 项 `com.elymbot.android.data.ElymBotStorageTest#parallelSessionsKeepCancellationAndUnreadStateIsolated` 在 `messageDao().forTurn(first.id, firstTurn.sequence)` 断言失败：期望 `[first question]`，实际 `[]`。此前断言已观察到第一会话 `STOPPED`、第二会话 `COMPLETED`，且停止第一会话后第二会话仍在运行。该轮耗时 24.792 秒。 | 本轮 App APK SHA-256 `4D392A2D988F42DAFF455B568A027D5D3C9F9A05FA62C533F59B9E8A7552B671`；AndroidTest APK SHA-256 `A2B26093AEA550C54B6C8AC3778CDFE85B66DF08FFD7BAD783074EC9A51B9459` |
| 第二轮 Android 16 API 36 复验 | 合成凭据状态 selector 通过，跨会话隔离的第一条 JSONL/App transcript 断言通过；第二会话在 turn `COMPLETED` 后立即读取 JSONL 时只有 `[second question]`，未等到异步回复投递。期望 `[second question, reply]`，实际 `[second question]`，该项耗时 6.492 秒。该轮确认了回复提交后投影仍异步完成，未据此判定生产缺陷。 | 本轮 App APK SHA-256 `4D392A2D988F42DAFF455B568A027D5D3C9F9A05FA62C533F59B9E8A7552B671`；AndroidTest APK SHA-256 `07E2EFC4F9E5E55EC2120467B233DFD37985B55DF5713C41B6710074A90BA2E5` |
| 测试断言修正 | 测试核对每个会话的完整 JSONL USER/ASSISTANT 历史和 `ElymBotSessionService.conversation()` transcript，保留停止/完成状态、取消隔离、输入与回复次数及顺序、会话内外消息 ID 唯一性，并显式排除对侧会话的消息 ID 和原文；第二会话先有界等待回复 `historyVisibilityGate` 投递为 `DELIVERED` 且 Room 类别变为 `PROJECTED_REPLY`，再读取历史。另核对 Room 持久未读与 App 会话摘要未读。 | `app/src/androidTest/kotlin/com/elymbot/android/data/ElymBotStorageTest.kt` |
| 首次 AndroidTest 复编 | `:app:assembleDebugAndroidTest --offline --no-daemon --console=plain` 未通过编译：Storage 测试的本地 JSONL 读取 helper 未声明为 `suspend`；同批状态投影测试调用了 `CredentialDao` 不存在的 `hasCredential`。均是 AndroidTest 源码编译错误，未生成新测试包，未触及生产源码。 | `ElymBotStorageTest.kt`；`AppStatusCommandIntegrationTest.kt` |
| 修正后 AndroidTest 组装 | `:app:assembleDebugAndroidTest --offline --no-daemon --console=plain`，Gradle 9.9.1 | `BUILD SUCCESSFUL`，31 秒，60 项任务（5 执行、55 最新）；App APK 为 19,492,537 bytes / SHA-256 `4D392A2D988F42DAFF455B568A027D5D3C9F9A05FA62C533F59B9E8A7552B671`；AndroidTest APK 为 3,247,350 bytes / SHA-256 `07E2EFC4F9E5E55EC2120467B233DFD37985B55DF5713C41B6710074A90BA2E5`。本轮仅组装，未执行 ADB 或 selector。<br>App/AndroidTest APK；`ElymBotStorageTest.kt`；`AppStatusCommandIntegrationTest.kt` |
| 二轮失败后的测试修正 | 已增加对第二会话实际回复的有界投递/投影等待与 `PROJECTED_REPLY` 类别核对；等待条件要求回复在 JSONL 可见且 `historyVisibilityGate` 投递状态为 `DELIVERED`，Room 消息类别为 `PROJECTED_REPLY`。 | `ElymBotStorageTest#parallelSessionsKeepCancellationAndUnreadStateIsolated` |
| 异步投递同步修正后 AndroidTest 组装 | `:app:assembleDebugAndroidTest --offline --no-daemon --console=plain`，Gradle 9.9.1 | `BUILD SUCCESSFUL`，30 秒，60 项任务（5 执行、55 最新）；App APK 为 19,492,537 bytes / SHA-256 `4D392A2D988F42DAFF455B568A027D5D3C9F9A05FA62C533F59B9E8A7552B671`；AndroidTest APK 为 3,251,261 bytes / SHA-256 `3D5F8AF6D8473B7B7E1719401CBFFF1FB055464AF0E844DB41010EA8026439A4`。本轮仅组装，未执行 ADB 或 selector。<br>App/AndroidTest APK；`ElymBotStorageTest.kt` |
| 修正后 Android 16 API 36 定向复验 | 总控使用上行 APK 对 `com.elymbot.android.data.ElymBotStorageTest#parallelSessionsKeepCancellationAndUnreadStateIsolated` 运行 AndroidJUnitRunner | `OK (1 test)`，5.902 秒；测后恢复原用户并删除 QA 临时用户。App APK 为 19,492,537 bytes / SHA-256 `4D392A2D988F42DAFF455B568A027D5D3C9F9A05FA62C533F59B9E8A7552B671`；AndroidTest APK 为 3,251,261 bytes / SHA-256 `3D5F8AF6D8473B7B7E1719401CBFFF1FB055464AF0E844DB41010EA8026439A4`。<br>`ElymBotStorageTest#parallelSessionsKeepCancellationAndUnreadStateIsolated` |
