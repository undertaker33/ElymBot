# W02 · Android 会话与持久化 Feedback

## 实际结果

### 2026-12-05 · JSONL 独立存储首批

- 新增 `JsonlSessionHistoryStore`，按会话哈希文件名存放 JSONL 事件；追加历史消息、回执状态、轮次状态、检查点和摘要提交，共用 Core 现有 `HistoryReader` / `HistorySummaryStore` 接口。稳定消息 ID 与 transcript 位置幂等，读路径支持方向游标、轮次范围、页大小及 token 截断。
- 对不完整末行执行尾部修复；完整但格式错误或版本不支持的记录明确失败，不静默跳过。摘要提交校验完成轮次覆盖、历史可见性及重叠边界；检查点截断后续轮次记录时同步清理被截断的摘要、轮次状态和检查点。
- App 增加直接 `kotlinx.serialization.json` 依赖。Core 以 `implementation` 引入而未向 App 暴露序列化 API；Android `org.json` 不能满足本 JVM 单元测试使用的实现一致性。
- 变更文件：`app/src/main/kotlin/com/elymbot/android/data/JsonlSessionHistoryStore.kt`、`app/src/test/kotlin/com/elymbot/android/data/JsonlSessionHistoryStoreTest.kt`、`app/build.gradle.kts`。

## 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.04` JSONL 存储单元范围 | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; .\gradlew :app:testDebugUnitTest --offline --console=plain --tests com.elymbot.android.data.JsonlSessionHistoryStoreTest` | Windows PowerShell；Gradle Wrapper 9.9.1；本机 Android SDK；临时目录合成数据 | App 与测试源码编译成功，3 个 JSONL 定向 JVM 用例通过：重复追加/并发幂等、重开后尾行修复与分页；摘要替换/检查点截断；轮次范围与 Unicode token 截断。未连接账号、平台或设备。 | `app/src/test/kotlin/com/elymbot/android/data/JsonlSessionHistoryStoreTest.kt` |

Checklist 的 `T03.04` 未完成，以上只覆盖独立 JSONL 数据层的合成单元范围。

### 2026-12-05 · Hydrogen 独立复审修正与复验

- 复审发现摘要覆盖错误地假定轮次序号连续；回滚会删除后续轮次但保留会话序号缺口。现在校验实际存在的覆盖轮次首尾与候选边界一致，并要求范围内每个实际轮次均为 `COMPLETED`，不再按整数序号计数。
- 复审发现消息的物理落盘次序可能与逻辑 `(turnSequence, messageIndex)` 不同，例如较早轮次回执晚于下一轮用户输入。移除了物理追加顺序限制，保留消息 ID 与 transcript position 冲突检查；读取仍按 position 排序。
- 追加和原子重写均循环写入直到缓冲区耗尽；追加前先校验父目录及已有目标是普通文件，并使用 `NOFOLLOW_LINKS` 打开，避免先打开后检查。
- 返工后首次定向测试未进入 W02 测试阶段：`:core:compileKotlin` 被并行 W03 未完成的 `ToolRegistry.kt` 编辑阻断。W03 报告 Core 编译恢复后，重新执行下表命令，JSONL 类全部通过；该阻断不是 W02 代码错误。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.04` Hydrogen 复审返工定向复验 | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; .\gradlew :app:testDebugUnitTest --offline --console=plain --tests com.elymbot.android.data.JsonlSessionHistoryStoreTest` | Windows PowerShell；Gradle Wrapper 9.9.1；本机 Android SDK；临时目录合成数据 | 通过，5/5 测试通过（失败 0、错误 0、跳过 0）；包含回滚后轮次序号有缺口时的摘要覆盖、拒绝未完成轮次，以及物理乱序追加后逻辑有序读取并保持 ID/位置冲突拒绝。 | `app/src/test/kotlin/com/elymbot/android/data/JsonlSessionHistoryStoreTest.kt` |

`git diff --check -- app/build.gradle.kts` 与 W02 源码、测试、反馈的尾随空白检查通过。

## 历史限制（截至 2026-12-05 JSONL 首批）

- 尚未把 JSONL 接入 `ElymBotApplication`、`ContextCompiler`、`ReActAgentRuntime` 或 `ElymBotSessionService`；`RoomHistoryStore` 仍是当前活跃历史入口。
- 尚未新增或验证 Room v10 升级迁移、旧历史清理、配置/绑定/插件业务数据保留，也未切换会话预览、未读、附件和回复投影。未执行覆盖升级夹具。
- 当前锁为 JVM 进程内每会话 `Mutex`；多进程同时写入未验证。检查点是历史边界记录，不是可跨进程接续的 Agent continuation checkpoint；没有自动恢复任意运行阶段。
- 送达事实、投递队列、回执恢复、每会话执行队列、平台入站路由与图片引用尚未接入本存储。下一阶段需保留旧 `HistoryReader` / `HistorySummaryStore` 调用及游标语义，完成新入口装配和旧库迁移后再执行 T03.04 覆盖升级验收。

### 2026-12-06 · 正式历史入口、Room v10→11 与恢复投影

- JSONL 已成为 App 活动会话历史的唯一事实来源。Application 由 W05 在唯一装配点创建单个 `JsonlSessionHistoryStore`，传给 Repository、ContextCompiler、Runtime 和 SessionService；生产 `RoomHistoryStore` 移入 AndroidTest 夹具。Room 保留 outbox、投递 gate、会话/执行锚点和恢复所需元数据。
- SessionService/Repository 的输入、检查点、轮次状态及已送达助手消息采用 Room 先提交、JSONL 后幂等投影；启动 reconcile 可从持久锚点补投影。投递 resolve 未改变一行、gate 未送达、执行已退休或历史文件读取失败时，不呈现/不恢复对应记录。助手消息只在 gate 确认送达后投影为 `COMPLETED`，其所在 turn 的 FAILED/INTERRUPTED 状态保持不变；回退不会因重复 reconcile 复活旧执行。
- v10→11 migration 退出旧消息/历史表的活跃投影并清除旧历史，同时保留模型配置、人格、绑定、插件与任务数据；旧投递/入站身份按 RETIRED、STALE、UNKNOWN 语义保留必要审计锚点，避免把 scrub 后的旧文作为空回复重试。迁移由独立 migration owner 修改数据库与 fixture，相关变更纳入本候选验证。
- 附件引用清理在完整可信 JSONL 引用读取失败时 fail closed；媒体复制期间的租约阻止清理删除正在转为持久引用的文件。平台入站显示时间取经验证 inbox 的 receivedAt，缺失时才使用 turn 持久开始时间。
- 首轮 Android 仪器运行 6 项中 5 项通过；`submissionsAreAtomicIdempotentAndHistoryWaitsForTheGate` 失败（expected 2, actual 0）。复核确认 fixture 直接更新 Room delivery 状态后立即读 JSONL，绕过正式启动 reconcile；同时收口正式投影为仅将已送达且可见 gate 的对应助手消息标为 COMPLETE，不改写失败 turn。fixture 改为走 Repository startup reconcile，并验证两条稳定消息、未送达不可见和重复回补不追加。
- 新候选由总控在 Android 16 ARM64 临时用户实测；总控确认测试前后恢复原用户并删除临时用户。与该设备候选对应的 APK 字节和 SHA 已核对一致：App 18,546,621 bytes，SHA-256 `FA070C0B5F4E56E73EEF1421301CFA9F90C0C65AA22ED44B0521B0A8A21D9528`；AndroidTest APK 2,472,462 bytes，SHA-256 `F743E19E440721DE977D38A513FFBE74B2B99CF3444621BBE6CA025F2D677CB1`。版本为 `0.2.0-debug` / versionCode `2`。

| 检查 | 命令或操作 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- |
| W02 App 与 AndroidTest 编译 | `$env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; .\gradlew.bat :app:compileDebugAndroidTestKotlin --offline --no-daemon --console=plain` | BUILD SUCCESSFUL；主代码依赖和 AndroidTest Kotlin 编译通过。 | `app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/RoomReplySubmitterTest.kt` |
| ADB 候选构建和 W05 JVM | `$env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; .\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest --offline --no-daemon --console=plain --tests com.elymbot.android.runtime.background.PlatformForegroundRuntimeTest` | BUILD SUCCESSFUL；84 tasks（14 executed），W05 `PlatformForegroundRuntimeTest` 7/7 通过；两 APK 打包成功。总控核对本次 APK 字节与 SHA 与下方真机样本相同。 | `app/src/test/kotlin/com/elymbot/android/runtime/background/PlatformForegroundRuntimeTest.kt` |
| W02 Android 仪器 | 总控在 Android 16 ARM64 临时用户中运行下列 9 个 W02 方法。 | 新候选 9/9 通过。首轮 5/6 及失败原因见上；迁移、回执 gate/重启/回退、可见性、附件清理竞争及 QQ 时间映射复验通过。 | `app/src/androidTest/kotlin/com/elymbot/android/data/Room10To11MigrationTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/RoomReplySubmitterTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/data/JsonlAttachmentCleanupTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/PlatformHostSafetyTest.kt` |

新候选的 9 个仪器方法：

- `Room10To11MigrationTest.migrationClearsRoomHistoryAndPreservesConfigurationRoutesAndTaskData`
- `RoomReplySubmitterTest.submissionsAreAtomicIdempotentAndHistoryWaitsForTheGate`
- `RoomReplySubmitterTest.reopenedRepositoryRestoresValidPendingAndLeavesFinishedDeliveriesOutOfTheQueue`
- `RoomReplySubmitterTest.checkpointRollbackRetiresExecutionAndDetachesOnlyExternalEffects`
- `RoomReplySubmitterTest.roomCommittedCheckpointProjectsAfterRestartAndRollbackDoesNotResurrectIt`
- `RoomReplySubmitterTest.transcriptHidesHistoryMessageWithoutAVisibleProjectionEvenWhenNoDeliveryExists`
- `JsonlAttachmentCleanupTest.malformedHistoryPreventsCleanupAndValidReferencesProtectSharedAssets`
- `PlatformHostSafetyTest.cleanupCannotDeleteAnAssetAcrossTheCopyToRoomReferenceWindow`
- `PlatformHostSafetyTest.runningPlatformTurnUsesInboxReceivedTimeAndIgnoresOlderSameSequenceRows`

以上为 T03.04 历史迁移与相关恢复路径的验证证据，不代表 T03.04 全项或 T03 整包验收完成。

## 当前限制与待验

- T03.05/03.06 尚未完成。Core 已有 AskUser 送达协调契约，但 W02 还未把 Room 的 exact `(executionKey, submissionMessageId)` durable lookup 和送达通知接入宿主；按总控安排，当前先冻结等待静态复审。
- 不支持任意运行阶段的跨进程自动续跑；正在执行且外部结果未知的副作用保持 UNKNOWN/核验路径，不自动重放。跨进程多写者 JSONL 尚未验证。
- 设备结论来自总控实测；W02 本轮不直接操作 ADB。

### 2026-12-06 · App 到期回复投影夹具复核

- 总控在 Android 16 ARM64 对前一候选执行 18 项 W02 仪器方法，17/18 通过；唯一失败为 `RoomReplySubmitterTest#appTranscriptReplyRemainsHiddenUntilDueReleaseAndThenBlocksRetry` 等待 10 秒超时。前一候选的生产恢复、迁移、附件竞争和位置回归结果保持有效。
- 核对后确认 Room 字段名和 PENDING/APP_TRANSCRIPT 查询条件正确。夹具在 Room 事务外通过 `openHelper.writableDatabase.execSQL` 把 `availableAtEpochMillis` 改为过去时间，绕开 Room 事务提交后的 InvalidationTracker 刷新；服务 collector 因而可能继续等最初的 30 秒定时器。仅将该夹具 SQL 放进 `database.withTransaction`，让正式 SessionService collector 收到更新并执行正式到期释放与 JSONL gate 投影。保留释放前隐藏且可重试、释放后可见且不可重试断言，以及 10 秒显式 await；没有修改生产代码或延长等待上限。

| 检查 | 命令或操作 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- |
| AndroidTest 编译与唯一失败方法新候选组包 | `$env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; .\gradlew.bat :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | BUILD SUCCESSFUL；主代码和 AndroidTest Kotlin 编译成功。App APK 18,567,414 bytes，SHA-256 `325A97E0858D4506BA8099C6CF460E6A8FDF20BEE57417E53C9E34478D57A7BD`；AndroidTest APK 2,491,511 bytes，SHA-256 `61311C2F3649939DFA3D1686DB788A4C9608C4FCE17B05EFE61B3AE30473AF4E`。本次设备复验待总控运行。 | `app/src/androidTest/kotlin/com/elymbot/android/session/RoomReplySubmitterTest.kt` |
| 唯一失败方法复验 | 总控在 Android 16 ARM64 临时用户复跑 `RoomReplySubmitterTest#appTranscriptReplyRemainsHiddenUntilDueReleaseAndThenBlocksRetry` | `OK (1 test)`，1.745 秒、退出码 0；总控确认测试后恢复原用户并清理临时用户。App APK SHA 与前次 17/18 候选完全相同；仅 AndroidTest APK 为上述新哈希。复用前次 17 个通过结果并复跑唯一失败项，合并证据为 18/18。前次夹具绕开 Room transaction、未通知 collector 导致的 10 秒超时仍保留为失败证据。 | `app/src/androidTest/kotlin/com/elymbot/android/session/RoomReplySubmitterTest.kt` |

### 2026-12-06 · 会话投影并发边界与 Compose 夹具复验

- Repository 增加进程内每会话投影互斥边界，覆盖 Room 投影预留、JSONL 写入和 Room 锚点完成；outbox 恢复在相同边界内读取 Room 现状并补投影，保留既有 JSONL 时间且对不一致载荷 fail closed。已送达回复恢复也用该边界，避免恢复与实时投影交错。
- SessionService 的 App 到期回执在获取会话锁后，于有界的 `NonCancellable` 收尾中完成 Room gate 与 JSONL 投影；平台发送保持锁外，确定已送达后在平台投递锁和会话锁内提交 Room 终态并投影。App、重试、定时和平台入站在上下文快照前先恢复已送达历史。
- Hydrogen 独立复审确认上述生产并发修复通过。Android 16 ARM64 上新增的 `RoomJsonlPositionLedgerTest.feedbackReservationAndRecoveryShareOneSessionProjectionBoundary`、`RoomReplySubmitterTest.appNextTurnWaitsForDeliveredTranscriptAtContextCut`，以及位置重启、App 到期释放、图片租约清理和取消检查点恢复四项相邻用例均通过。测试后总控恢复原用户并清理临时用户。
- 复验 `ReplyHostIntegrationTest.newInputCancelsOlderPendingReplyAndKeepsDeliveredReplyOnce` 时，首次总控命令误用包名前缀，runner 返回 `ClassNotFound`，该次未执行；改用正确类名后，旧 helper 在点击 chat menu 后立即点击「会话」，未等待锚定菜单的异步挂载。最初在 `onNodeWithText` 处失败，4.081 秒结束，未进入历史断言。
- 按授权只改 AndroidTest 夹具：等待菜单的「会话」节点及 Compose idle；将该类的历史断言从已退役的 `RoomHistoryStore` 改为 Application 活动历史使用的 `filesDir/session-history` JSONL `HistoryReader` 路径。之后同一正确类名仍在等待 20 秒后无法找到「会话」节点，23.665 秒结束；新 JSONL helper 因测试仍停在导航阶段而未被执行。该 UI 入口夹具问题尚未闭合，等待进一步复核；未修改生产 UI 或 SessionService。

| 检查 | 命令或操作 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- |
| 并发修复与 AndroidTest 源码编译、候选打包 | `$env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; .\gradlew.bat :app:compileDebugKotlin :app:compileDebugAndroidTestKotlin :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | BUILD SUCCESSFUL，77 tasks，2 分 8 秒。App `com.elymbot.android.debug`，versionCode `2`、versionName `0.2.0-debug`，17,832,764 bytes，SHA-256 `7F2B1D4734C75EE6C6A9EF1448D0586C71386E74D92F38CF06C741E2559D2089`；AndroidTest `com.elymbot.android.debug.test`，2,185,195 bytes，SHA-256 `1E7B3D0ACB4790091496323FC3A4D2F5E178F8A0BCD4313916FE8A2800E171A6`。 | `app/src/main/kotlin/com/elymbot/android/data/ElymBotDataRepository.kt`、`app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/RoomJsonlPositionLedgerTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/RoomReplySubmitterTest.kt` |
| 菜单 readiness 与 JSONL 夹具修订 AndroidTest 打包 | `$env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; .\gradlew.bat :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | BUILD SUCCESSFUL，60 tasks（5 executed）。App 字节和 SHA 与上方完全相同；AndroidTest 2,686,796 bytes，SHA-256 `3A87D9626880276040E735C5479E48185D1FAFAF2F334774276487E7DBD7B855`。 | `app/src/androidTest/kotlin/com/elymbot/android/ReplyHostIntegrationTest.kt` |
| 并发和相邻路径仪器验证 | 总控在 Android 16 ARM64 临时用户运行上述两项并发回归、`RoomJsonlPositionLedgerTest.appSendFeedbackReplyAndRestartKeepOnePositionSequence`、`RoomReplySubmitterTest.appTranscriptReplyRemainsHiddenUntilDueReleaseAndThenBlocksRetry`、`PlatformHostSafetyTest.cleanupCannotDeleteAnAssetAcrossTheCopyToRoomReferenceWindow`、`RoomReplySubmitterTest.cancelledCheckpointRestoreCompletesBeforeNextSendAndCannotEraseItAfterRestart` | 6/6 通过；原用户恢复，临时用户删除。另有一次正确选择器运行的 Compose 入口失败见上文，未执行到 JSONL history assertions。 | 对应 AndroidTest 文件列于本行方法名 |
| Compose 入口单方法夹具复验 | 总控在 Android 16 ARM64 临时用户运行 `com.elymbot.android.ReplyHostIntegrationTest#newInputCancelsOlderPendingReplyAndKeepsDeliveredReplyOnce` | 菜单节点 readiness 等待 20 秒后仍找不到「会话」，23.665 秒结束，未触达请求和历史断言；总控恢复原用户并删除临时用户。前一错误类名的 `ClassNotFound` 记录为未执行。待新的静态定位后再决定是否修改夹具。 | `app/src/androidTest/kotlin/com/elymbot/android/ReplyHostIntegrationTest.kt` |

### 2026-12-07 · Reply Host 请求路径匿名诊断夹具

- 总控确认上一轮仪器已越过会话菜单、输入和发送；`awaitSession` 成功证明专属会话已落 Room，但本地模型 server 在 20 秒内没有收到请求。为定位此断点，只扩展目标 AndroidTest 的既有 `awaitInitialRequest(session.id)` 诊断 helper，没有改生产代码、系统网络配置或请求时限。
- 失败信息现在只采集本轮持久 turn 状态与 failure kind、专属会话存在标志、会话发送 issue 枚举、fixture 文本模型/端点配置布尔值、server IPv4 listener 就绪与 cleartext 布尔值、默认代理类型和收到的请求数。诊断不输出 URL、地址/端口、会话 ID、凭据或请求正文；模型请求仍最多等待原有 20 秒，运行结束后的状态采集仍最多 5 秒。
- 复用测试规则已有 `awaitInitialRequest(session.id)` helper；`ReplyHostIntegrationTest` 的历史断言继续读取 Application 正式使用的 `filesDir/session-history` JSONL store。Compose 入口继续按启用态等待正式菜单/输入节点，无固定延时。

| 检查 | 命令或操作 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- |
| 匿名诊断夹具 AndroidTest 编译与组包 | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; .\gradlew.bat :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | BUILD SUCCESSFUL，42 秒，60 tasks（8 executed）。AndroidTest APK `2,692,876` bytes，SHA-256 `73203D496ABB32818DC9B8C8F97BCE6B8F792DC81EE2E5F14B808F4B64766DBE`。配套 App 未重建，`17,832,764` bytes，SHA-256 `7F2B1D4734C75EE6C6A9EF1448D0586C71386E74D92F38CF06C741E2559D2089`，`com.elymbot.android.debug` versionCode `2` / versionName `0.2.0-debug`。 | `app/src/androidTest/kotlin/com/elymbot/android/ReplyHostIntegrationTest.kt` |
| 真机单方法诊断复验 | 待总控在 Android 16 ARM64 临时用户运行 `com.elymbot.android.ReplyHostIntegrationTest#newInputCancelsOlderPendingReplyAndKeepsDeliveredReplyOnce` | 待执行。此前同一测试已到达 `awaitSession`，但 fixture server 在 20 秒内收到 0 个请求；新候选应以匿名状态字段定位实际断点。 | `app/src/androidTest/kotlin/com/elymbot/android/ReplyHostIntegrationTest.kt` |

### 2026-12-08 · INTERNAL 发包前失败阶段判别

- 总控在上个候选 Android 16 ARM64 临时用户复跑目标方法，28.904 秒后仍未收到请求。匿名观测为 `requests=0`、专属会话存在、turn `FAILED/INTERNAL`、会话 issue `Failed`、fixture 模型已选择且端点配置存在、IPv4 listener 就绪、localhost 和 IPv4 cleartext 均允许、默认代理类型 `DIRECT`。总控恢复原用户并删除临时用户。该结果排除测试 server 未启动、模型 fixture 未接线、cleartext 拦截和系统代理路径；尚不能判定异常来自 Core 运行循环还是 App `runTurn` 外围。
- 核对现有边界：`ElymBotSessionService.runTurn()` 的泛化 Throwable catch 会把异常存为可重试 `INTERNAL`；Core `ReActAgentRuntime.run()` 的 Exception catch 会发 `FAILED/INTERNAL` 且 `retryable=false`，并先发送失败 execution snapshot。原先日志不包含异常类型或栈。为避免修改 Core 或引入生产诊断，目标合成 AndroidTest 在发送前订阅现有 `executionSnapshots` Flow，失败时只打印安全标量：retryable、snapshot phase/model/tool counts/failure kind、Room 用户位置锚点/outbox 状态、JSONL 用户投影数量。它们足以区分 Core 与 App catch，并确认历史投影边界；没有采集任何消息正文或凭据。
- 首次组包因诊断代码将 `HistoryRole` 与字符串直接比较而在 AndroidTest Kotlin 编译失败；已改用枚举名。修正后 App 与 AndroidTest 候选均编译、组包成功，未更改生产代码。

| 检查 | 命令或操作 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- |
| 失败候选组包 | 总控 Android 16 ARM64 临时用户运行 `com.elymbot.android.ReplyHostIntegrationTest#newInputCancelsOlderPendingReplyAndKeepsDeliveredReplyOnce` | 28.904 秒，requests 0；专属会话存在；turn FAILED/INTERNAL；模型 fixture、IPv4 listener、cleartext 与 DIRECT proxy 检查均通过。原用户恢复，临时用户清理。 | `app/src/androidTest/kotlin/com/elymbot/android/ReplyHostIntegrationTest.kt` |
| AndroidTest 初次编译 | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\\Sdk'; $env:ANDROID_HOME = $sdkPath; .\\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | BUILD FAILED；唯一错误为 AndroidTest 诊断代码 `HistoryRole == String` 类型不匹配。修正后重跑成功。 | `app/src/androidTest/kotlin/com/elymbot/android/ReplyHostIntegrationTest.kt` |
| 阶段判别诊断候选组包 | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\\Sdk'; $env:ANDROID_HOME = $sdkPath; .\\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | BUILD SUCCESSFUL，37 秒，77 tasks（5 executed）。App `17,868,399` bytes，SHA-256 `867F055A2105E9E88C8D545B1AE52776153A5D6E381D1CE2414D100BC1B65277`；AndroidTest `2,698,000` bytes，SHA-256 `70FD01B5285C39213F82C392CF8A948578D2E9B168537B62C8760D00212B9790`。设备复验待总控执行。 | `app/src/androidTest/kotlin/com/elymbot/android/ReplyHostIntegrationTest.kt` |
| 阶段判别诊断单方法复验 | 总控在 Android 16 ARM64 临时用户运行 `com.elymbot.android.ReplyHostIntegrationTest#newInputCancelsOlderPendingReplyAndKeepsDeliveredReplyOnce` | 27.982 秒，FAILED/INTERNAL retryable=true、最后快照 RUNNING/modelCalls 0/toolCalls 0，USER anchor 已提交且 JSONL USER 数量 1。区分为 App Throwable fallback；详见下方 cause chain 根因。临时用户清理、原用户恢复。 | `app/src/androidTest/kotlin/com/elymbot/android/ReplyHostIntegrationTest.kt` |

### 2026-12-08 · App Throwable 回退异常类型与栈定位

- 阶段判别候选在 Android 16 ARM64 临时用户运行目标方法，27.982 秒后 requests 仍为 0。turn 为 `FAILED/INTERNAL retryable=true`；捕获到的最后 execution snapshot 是 `RUNNING`、model/tool counts 为 0；Room USER 位置锚点已提交、没有 pending outbox、JSONL 恰有一条 USER。该组合表明历史输入投影已完成，SessionService 进入 Core 的 RUNNING 事件后从 App `runTurn` Throwable fallback 收尾；需用栈区分 App 事件消费错误与逃出 Core 的非 Exception throwable。
- 按总控授权加入最小合成测试取样：`ElymBotSessionService` 的 `@VisibleForTesting`、默认 null 回调只在目标仪器测试中临时赋值，挂在 `ElymBotApplication.uiService` 返回的实际 SessionService 实例（与 MainActivity 使用同一实例），fixture teardown 清空。App Throwable fallback 只向回调传 session 内存匹配键、异常类名和至多 16 条 App/Core 包栈帧（类、方法、源文件和行）；不读取异常 message、不记录日志、不落库，诊断输出不含会话 ID/正文/URL/地址/凭据。
- 修改范围仅为 `ElymBotSessionService.kt`、`ReplyHostIntegrationTest.kt` 与本 Feedback；未修改 Core/W01 文件。短命取样 hook 的 cause chain 将异常归属到 Core `ToolRegistry` ICU 初始化；W03 负责 Core 热修，W02 随后移除 hook。

| 检查 | 命令或操作 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- |
| 阶段判别诊断真机单方法 | 总控在 Android 16 ARM64 临时用户运行 `com.elymbot.android.ReplyHostIntegrationTest#newInputCancelsOlderPendingReplyAndKeepsDeliveredReplyOnce` | 27.982 秒，requests 0；FAILED/INTERNAL retryable=true，snapshot RUNNING/modelCalls 0/toolCalls 0，USER anchor 已提交且 JSONL USER 数量为 1。原用户恢复，临时用户清理。复用更早 6 项并发与相邻 W02 PASS。 | `app/src/androidTest/kotlin/com/elymbot/android/ReplyHostIntegrationTest.kt` |
| Throwable 类型/栈候选组包 | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\\Sdk'; $env:ANDROID_HOME = $sdkPath; .\\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | BUILD SUCCESSFUL，1 分 12 秒，77 tasks（11 executed）。App `18,299,006` bytes，SHA-256 `7C38D3B6F6466496995B8406062DC8FCE14BB0D3A3C17EBB7773ECACA2FA3AC6`；AndroidTest `2,699,851` bytes，SHA-256 `2C58D23C7E8E6D14FFE4179778FA294D9950C314329A16706F5D46DF54D384EE`。后续同 cause-chain APK 重试见下表。 | `app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`、`app/src/androidTest/kotlin/com/elymbot/android/ReplyHostIntegrationTest.kt` |

- 上述候选复跑进一步定位为 `java.lang.ExceptionInInitializerError`，在 `ReActAgentRuntime.kt:262` 构造 `ToolRegistry` 时发生；模型请求仍为 0，显示异常从 Core 初始化逃逸后由 App `runTurn` Throwable fallback 收尾。上一候选只采集外层类型。W03 负责 Core `ToolRegistry` 初始化审查与修复；W02 不修改 Core。
- 当前 W02 只扩展合成测试取样器，捕获最多三层 exception cause，每层最多八条 App/Core 栈帧，无 message。新 cause-chain 候选待组包和总控单方法复验，以读取内部初始化根异常并完成 W02/W03 精确交接。

| 检查 | 命令或操作 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- |
| 外层 Throwable 诊断单方法 | 总控在 Android 16 ARM64 临时用户运行 `com.elymbot.android.ReplyHostIntegrationTest#newInputCancelsOlderPendingReplyAndKeepsDeliveredReplyOnce` | 约 28 秒，外层类型 `ExceptionInInitializerError`，栈指向 Core `ReActAgentRuntime.kt:262` 创建 `ToolRegistry`；requests 0。原用户恢复，临时用户清理。 | `core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt` |
| Cause chain 诊断候选组包 | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\\Sdk'; $env:ANDROID_HOME = $sdkPath; .\\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | BUILD SUCCESSFUL，59 秒，77 tasks（11 executed）。App `18,298,885` bytes，SHA-256 `4E3EF1F47873D80F8361FF5AC8DD2E38E37D8C2C5D84701BA956B160DF0F83F5`；AndroidTest `2,700,179` bytes，SHA-256 `23CF97777DFA062DCBDD324EE108FBA9FB5B0948EDCB07E4EB046272F9EC3AE7`。 | `app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`、`app/src/androidTest/kotlin/com/elymbot/android/ReplyHostIntegrationTest.kt` |
| Cause chain 诊断单方法复验 | 总控在 Android 16 ARM64 临时用户运行 `com.elymbot.android.ReplyHostIntegrationTest#newInputCancelsOlderPendingReplyAndKeepsDeliveredReplyOnce` | 首次 fixture 唯一键冲突发生在测试业务开始前；同二进制重试 28.052 秒捕获 `ExceptionInInitializerError → PatternSyntaxException`，栈指向 `ToolRegistry.kt:840`，requests 0。总控恢复原用户、清理临时用户。 | `app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`、`app/src/androidTest/kotlin/com/elymbot/android/ReplyHostIntegrationTest.kt` |

### 2026-12-08 · ToolRegistry 根因交接与测试夹具清理

- 首个 cause-chain 候选在 fixture 启动时失败，约 0.425 秒；总控确认 `AndroidTestAppFixture.kt` 对 `conversations.mainKey` 唯一键冲突，尚未进入业务测试。总控以原样 APK 重试后，目标方法执行 28.052 秒，诊断得到 `ExceptionInInitializerError → java.util.regex.PatternSyntaxException`，栈定位在 `ToolRegistry` 类初始化（`ToolRegistry.kt:840`），请求数 0。总控恢复原用户并删除临时用户。
- W03 修复 Core Android ICU Regex 初始化兼容，Core 定向 `ToolRegistry` 回归 13/13 通过并由总控同步到根目录。W02 删除 SessionService 的临时异常取样 hook，以及测试中的 snapshot/cause/network 诊断探针；保留测试正式聊天入口的活动会话/启用态 readiness 和 Application JSONL history 断言。先前两阶段请求失败和 6 项相邻 W02 通过证据均保留在本 Feedback。
- `AndroidTestAppFixture.start()` 现在在 Room 事务内重新读取 Main，再选择更新或插入，避免事务外 `previousMain` 快照被 Application 的并行初始化过期使用。若锁内发现 App 已创建引用现存 persona 的 Main 且 fixture 外读到 null，会保存该真实 Main 用于 teardown 恢复；若 Main 指向本次测试临时 persona，则按 fixture 创建的数据清理，避免遗留 FK 到被删除 persona。

| 检查 | 命令或操作 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- |
| Cause chain 真机诊断 | 总控在 Android 16 ARM64 临时用户运行目标 `ReplyHostIntegrationTest` 方法 | 28.052 秒，`ExceptionInInitializerError → PatternSyntaxException`，定位 `ToolRegistry` 静态初始化；请求数 0。临时用户删除，原用户恢复。 | `core/src/main/kotlin/com/elymbot/core/agent/ToolRegistry.kt` |
| W02 fixture 竞态修复及 W03 Core 热修候选组包 | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\\Sdk'; $env:ANDROID_HOME = $sdkPath; .\\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | BUILD SUCCESSFUL，54 秒，77 tasks（14 executed）。App `18,297,455` bytes，SHA-256 `A4702346AA4ACCDDE35D85F15AEAD6B3A049A36A688C284F68F1ED6BE8620AC7`；AndroidTest `2,687,807` bytes，SHA-256 `D2DBD8600CC9A4BA701D76C65E95DD59AB634ADA7C2E46B9B6DE2998CD2473EE`。仪器复验待总控执行。 | `app/src/androidTest/kotlin/com/elymbot/android/AndroidTestAppFixture.kt`、`app/src/androidTest/kotlin/com/elymbot/android/ReplyHostIntegrationTest.kt` |
| 主聊天端到端复验 | 总控在 Android 16 ARM64 临时用户运行 `com.elymbot.android.ReplyHostIntegrationTest#newInputCancelsOlderPendingReplyAndKeepsDeliveredReplyOnce` | `OK (1 test)`，10.254 秒，退出码 0。总控确认测试后恢复原用户并清理临时用户数据。 | `app/src/androidTest/kotlin/com/elymbot/android/ReplyHostIntegrationTest.kt` |

### 2026-12-08 · A10 QQ 自动登录偏好宿主桥接

- `QqPlatformSettingsUiState.autoLoginSettings` 只在当前已启用的插件安装实现 `QqAutoLoginSettingsHandle` 时投影；状态包含宿主取得的 `ToolInstallationIdentity` 和插件自动登录偏好自己的 `QqAutoLoginSettingsSnapshot.revision`。旧插件缺少可选能力时留空，不从普通平台规则 revision 或账号绑定构造映射。
- 新增的默认兼容 action 为 `updateQqAutoLoginSettings(sessionId, expectedInstallation, expectedRevision, enabled)`。SessionService 先校验 Room 中唯一 Main 会话，再通过 `PluginRuntimeManager.withActivePluginHandle` 锁定指定 installation identity，进入句柄后再次核验 Main 身份，并由插件按独立 revision 执行更新。成功返回 Completed，冲突映射为 SettingsConflict，缺失 runtime/能力或存储拒绝映射为 SettingsUnavailable；不写入账号绑定或权限配置。
- W06 可直接消费 `QqPlatformAutoLoginSettingsUiState(installationIdentity, snapshot)` 与上述 action。页面没有在本批改动。

| 检查 | 命令或操作 | 实际结果 | 证据 |
| --- | --- | --- | --- |
| A10 JVM 合成测试 | `:app:testDebugUnitTest --offline --no-daemon --console=plain --tests com.elymbot.android.session.QqAutoLoginSettingsBridgeTest` | BUILD SUCCESSFUL，2/2；覆盖 Saved/Conflict/Unavailable 映射、typed installation identity 与独立 revision 投影、缺能力的空状态。 | `app/src/test/kotlin/com/elymbot/android/session/QqAutoLoginSettingsBridgeTest.kt` |
| App 与 AndroidTest Kotlin 编译 | `:app:compileDebugKotlin :app:compileDebugAndroidTestKotlin --offline --no-daemon --console=plain` | BUILD SUCCESSFUL。初次把 `--tests` 同时附给 compile task 的命令被 Gradle 拒绝配置；分开编译和 test task 后通过。 | `app/src/main/kotlin/com/elymbot/android/ui/ElymBotUiService.kt`、`app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/PlatformHostSafetyTest.kt` |
| Main 身份与无 runtime 回退仪器测试首轮 | 总控在 Android 16 ARM64 临时用户运行 `com.elymbot.android.session.PlatformHostSafetyTest#qqAutoLoginActionRequiresMainSessionAndReportsUnavailableRuntime` | 失败发生在生产动作调用前：`PlatformHostSafetyTest.kt:225` 的 `getMain()` 为空。测试只建了内存 Room 并调用 `repository.initialize()`；初始化无 Persona 时不会创建 Main。总控恢复原用户并清理临时用户。 | `app/src/androidTest/kotlin/com/elymbot/android/session/PlatformHostSafetyTest.kt` |
| 首轮隔离 App 与 AndroidTest APK 组装 | `:app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | BUILD SUCCESSFUL，77 tasks（5 executed）。App `17,853,540` bytes，SHA-256 `EC5BA2379C50FE73C843DC2979F39E540BA62DC5B7A1539D75C97764FFB54261`；AndroidTest `2,483,489` bytes，SHA-256 `008B1028028E68E8893EBF2FDA3168F92FD4556FA9F65196DDCE9A25105EB9D3`。此测试包因夹具缺少 Persona/Main 被替换。 | `app/build/outputs/apk/debug/app-debug.apk`、`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |

- 真实旧 QQ 插件的可选能力缺失场景尚未通过动态插件仪器测试；真实 QQ 安装、偏好跨重启及启动行为也尚待插件/设备联测。总控负责 Android 设备操作。本轮只改服务契约、宿主桥、上述定向测试与本反馈，不编辑页面或原根工作树。

#### A10 仪器夹具前置修复

- 首轮 Android 16 运行未触及宿主 action：空的内存数据库没有 Persona，`repository.initialize()` 因而没有创建 Main。测试现在先插入独立临时 Persona，再经正式初始化建立 Main 与 empty checkpoint，然后从 Main 创建专属会话。

| 检查 | 命令或操作 | 实际结果 | 证据 |
| --- | --- | --- | --- |
| 修复夹具后的 App 与 AndroidTest 组装 | `:app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | BUILD SUCCESSFUL，77 tasks（5 executed）。App `17,853,540` bytes，SHA-256 `EC5BA2379C50FE73C843DC2979F39E540BA62DC5B7A1539D75C97764FFB54261`；AndroidTest `2,483,724` bytes，SHA-256 `2FD0761869B7F148D7951D970551DA506DCE8AAF8AF8C94E2D5B297A6930F09D`。总控待重跑该单方法。 | `app/src/androidTest/kotlin/com/elymbot/android/session/PlatformHostSafetyTest.kt` |
| 修复夹具后 Main 身份与无 runtime 回退仪器测试 | 总控在 Android 16 ARM64 临时用户运行 `com.elymbot.android.session.PlatformHostSafetyTest#qqAutoLoginActionRequiresMainSessionAndReportsUnavailableRuntime` | `OK (1 test)`，0.779 秒，退出码 0。所用 App 与 AndroidTest SHA/大小与上行一致；总控确认测试临时用户已删除并恢复原用户。真实旧 QQ 插件仍未动态加载。 | `app/src/androidTest/kotlin/com/elymbot/android/session/PlatformHostSafetyTest.kt` |

### 2026-12-08 · 通知直达会话 owner 查询端口

- `ElymBotUiService` 新增只读兼容端口 `suspend fun resolveSessionOwner(sessionId: String): String?`，旧实现默认返回 `null`。SessionService 初始化后读取 Room：只对唯一规范的主会话行或有效专属会话行返回持久 `personaId`；缺失、未知类型、非法主会话状态或缺少人格时返回 `null`。该端口不暴露 QQ 账号、插件安装身份或对话内容，可供 W05 通知直达与 W06 会话路由在主机服务上使用。
- 新增 `PlatformHostSafetyTest.resolveSessionOwnerUsesAccessiblePersistedSessionAndPersona`，覆盖空 Room 冷启动、Main、Dedicated、缺失会话、不支持类型、非法 Dedicated `mainKey` 及重复 Main 情况。APK 由总控在 Android 16 ARM64 临时用户运行，测试后恢复原用户并删除临时用户。

| 检查 | 命令或操作 | 实际结果 | 证据 |
| --- | --- | --- | --- |
| App 与 AndroidTest 编译及候选组装 | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; .\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | BUILD SUCCESSFUL，2 分 3 秒，77 tasks（14 executed）。App `19,089,939` bytes，package `com.elymbot.android.debug`，SHA-256 `643EB90C4D39673EB02655350D1872079BDDE9B5790EC4CCA3D0060ECE5B4458`；AndroidTest `2,696,925` bytes，package `com.elymbot.android.debug.test`，SHA-256 `9E7F9324EE96209306DBF7B0A65CF9F243721A5F9BCBA25F65CAD5E494E9D434`。 | `app/src/main/kotlin/com/elymbot/android/ui/ElymBotUiService.kt`、`app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/PlatformHostSafetyTest.kt` |
| Owner 查询真机单方法 | 总控在 Android 16 ARM64 临时用户运行 `com.elymbot.android.session.PlatformHostSafetyTest#resolveSessionOwnerUsesAccessiblePersistedSessionAndPersona` | `OK (1 test)`，0.810 秒；总控确认恢复原用户并删除临时用户。 | `app/src/androidTest/kotlin/com/elymbot/android/session/PlatformHostSafetyTest.kt` |
| 空库夹具复核 | Hydrogen 静态审核首个真机候选的测试路径 | 发现原夹具在调用 owner 查询前直接插入 Persona，因此当时的通过结果未覆盖空 Room 冷初始化。测试现改为先调用 `resolveSessionOwner("main")` 并断言 null，再通过 `service.savePersona` 创建首个 Persona/Main，并补非法 Dedicated `mainKey`；仅改仪器测试，待新 AndroidTest APK 复验。 | `app/src/androidTest/kotlin/com/elymbot/android/session/PlatformHostSafetyTest.kt` |
| 冷启动夹具 AndroidTest APK 重建 | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; .\gradlew.bat :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | BUILD SUCCESSFUL，27 秒，60 tasks（5 executed）。App 保持 `19,089,939` bytes / SHA-256 `643EB90C4D39673EB02655350D1872079BDDE9B5790EC4CCA3D0060ECE5B4458`；AndroidTest `2,696,925` bytes / SHA-256 `8897383B0C237FDAFE011B6892B38812E04018A576AECC4BFF7A8B708E1BBADE`。目标方法待总控真机复验。 | `app/src/androidTest/kotlin/com/elymbot/android/session/PlatformHostSafetyTest.kt` |
| 冷启动 owner 查询真机复验 | 总控在 Android 16 ARM64 临时用户运行 `com.elymbot.android.session.PlatformHostSafetyTest#resolveSessionOwnerUsesAccessiblePersistedSessionAndPersona` | `OK (1 test)`，0.600 秒。测试从空 Room 通过正式 `resolveSessionOwner("main")` 初始化，再经 `service.savePersona` 建立首个人格/Main；验证合法 Main/Dedicated 返回人格 ID，缺失/不支持类型/非法 Dedicated `mainKey`/重复 Main 返回 null。App `19,089,939` bytes，SHA-256 `643EB90C4D39673EB02655350D1872079BDDE9B5790EC4CCA3D0060ECE5B4458`；AndroidTest `2,696,925` bytes，SHA-256 `8897383B0C237FDAFE011B6892B38812E04018A576AECC4BFF7A8B708E1BBADE`。总控确认恢复原用户并删除临时用户。 | `app/src/androidTest/kotlin/com/elymbot/android/session/PlatformHostSafetyTest.kt` |
