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

### 2026-12-09 · 原始发起者与 AskUser 投递事实桥接

- 首次正式 App 输入和已授权 QQ trigger 将宿主验证后的原始 `MessageRoute` 与稳定 message ID 写入 `AgentRequest.turnInitiator`。scheduled trigger 与 generic retry 维持 null，避免从当前入口错误重建发起身份。
- `RoomReplySubmitter` 实现可选 `AskUserReplyDeliveryLookup`：仅在四元执行键一致、Room turn 仍为 RUNNING 且未退休、指定 submission 的可见性 gate 已 DELIVERED 时返回 true。App transcript 和平台 delivery 都在持久 gate 成功投影到 JSONL 后，按 submission 的原始 key 通知可选 runtime control；重复或不匹配 ID 仍由 Core 精确拒绝。
- 新增 Room lookup 定向仪器测试；在既有 App send→reply→重启测试中断言真实首轮 request 携带 App route 与对应用户消息 ID。Android 16 ARM64 临时用户两项方法均通过，证据只覆盖发起者传递和 durable lookup 半段，不证明正式 AskUser 对话闭环。
- 这批未接活动轮 Answer/Steer、Pause/Resume、QQ「继续」接管或跨进程续跑。现有普通 App `send()` 在活动轮仍走原 Busy 行为；目前没有持久化的同轮控制意图，Room 与 Core 进程内控制队列无法原子提交，故未将非原子 control 回调作为已接通能力。

| 检查 | 命令或操作 | 实际结果 | 证据 |
| --- | --- | --- | --- |
| App/AndroidTest 编译与候选组装 | `:app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | 首次构建发现 service 持有的旧 `ReplySubmitter` 静态类型无法直接访问可选 lookup；改为显式 capability cast 后 BUILD SUCCESSFUL，50 秒，77 tasks（11 executed）。App `19,089,939` bytes，SHA-256 `A505863AA734E7EDD599089CB9F181F4E3FEEA373213B135743B38EEEE01E5C2`；AndroidTest `2,696,925` bytes，SHA-256 `0A90108B5C7BBC2DCBFE5EA825D13040D4E016F92D39F1C2003670A36894996D`。`compileDebugKotlin` 与 `compileDebugAndroidTestKotlin` 通过。 | `app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`、`app/src/main/kotlin/com/elymbot/android/session/RoomReplySubmitter.kt` |
| 发起者来源和精确 delivery lookup 真机复验 | 总控在 Android 16 ARM64 临时用户运行 `com.elymbot.android.session.RoomJsonlPositionLedgerTest#appSendFeedbackReplyAndRestartKeepOnePositionSequence`、`com.elymbot.android.session.RoomReplySubmitterTest#askUserDeliveryLookupRequiresExactRunningExecutionAndVisibleDeliveredGate` | `OK (2 tests)`，2.172 秒，测试临时用户清除且原用户恢复。App `19,089,939` bytes，SHA-256 `A505863AA734E7EDD599089CB9F181F4E3FEEA373213B135743B38EEEE01E5C2`；AndroidTest `2,696,925` bytes，SHA-256 `0A90108B5C7BBC2DCBFE5EA825D13040D4E016F92D39F1C2003670A36894996D`。 | `app/src/androidTest/kotlin/com/elymbot/android/session/RoomJsonlPositionLedgerTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/RoomReplySubmitterTest.kt` |

- **本轮冻结 allowlist：** `app/src/main/kotlin/com/elymbot/android/ui/ElymBotUiService.kt`、`app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`、`app/src/main/kotlin/com/elymbot/android/session/RoomReplySubmitter.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/PlatformHostSafetyTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/RoomJsonlPositionLedgerTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/RoomReplySubmitterTest.kt` 和本 Feedback。生产差异仅 SessionService 的 owner resolver、initiator 传递与 delivery callback，以及 Room submitter 的可选 lookup；本批未添加活跃轮 Answer/Steer/Stop host port。Core 发现 lookup 后可启用 AskUser，故该 capability 的生产启用必须与可靠 Answer/Stop 入口配对；当前候选只作为隔离验证字节，不单独切换为可对话闭环的产品行为。

### 2026-12-09 · App 活动轮 AskUser Answer 持久意图

- 在正式 App `send()` 路径加入同轮 Answer：只接受当前执行的 exact key、原始 App `turnInitiator`，且 Core snapshot 为 `WAITING_FOR_ANSWER` 的纯文本输入。它不会创建新 turn，也不会把普通 QQ、定时、retry 或其他 principal 的输入当作 Answer。
- 新增 Room `session_control_intents` 表（Room 11→12）。控制意图先以稳定 `controlId`、执行四元组、认证后的 App principal、action、文本和 PERSISTED 状态提交，再调用 Core；持久化失败不会先交给模型。Core 明确拒绝后记录 REJECTED；调用结果不确定时记录 UNKNOWN，保留可查询意图但不自动重放。Core Accepted 后记录 ACCEPTED，再由同一个消息 ID/时间写入 JSONL；投影故障留待下一次同会话 readiness 修复，成功后状态为 PROJECTED 并清除 Room 中的文本副本。已退休或不同 attempt 的旧 outbox 不会投射为新 attempt 的历史。
- AskUser delivery lookup 收窄为同一执行键下，提交行与 DELIVERED gate 均匹配，且同 ID 的助手消息已成为 Room `PROJECTED_REPLY`；仅 gate 到达但 JSONL 投影尚未完成时返回 false。
- 本批没有跨进程续跑契约；PERSISTED、ACCEPTED、UNKNOWN 意图在无同执行 checkpoint 时均不自动重放。当前闭环只包括正式 App 活动轮 Answer；Steer、外部 Answer、QQ「继续」、暂停/恢复和 checkpoint store 后续配对。

| 检查 | 命令或操作 | 实际结果 | 证据 |
| --- | --- | --- | --- |
| 首次 App/AndroidTest 编译 | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; .\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | App Kotlin 编译通过；AndroidTest 编译因新用例缺 `kotlinx.coroutines.flow.first` 导入失败。补入测试 import 后重跑。 | `app/src/androidTest/kotlin/com/elymbot/android/session/RoomJsonlPositionLedgerTest.kt` |
| App 与 AndroidTest 候选组装 | 同上命令 | BUILD SUCCESSFUL，53 秒，77 tasks（9 executed）；`compileDebugKotlin`、`compileDebugAndroidTestKotlin` 均通过。App APK `17,977,324` bytes，package `com.elymbot.android.debug`，versionCode `2` / versionName `0.2.0-debug`，SHA-256 `CFA836544C720E9DBA670FC08350AEFE5A13BBFD4EAE9F83D0DA186EE95856C2`；AndroidTest APK `2,238,723` bytes，package `com.elymbot.android.debug.test`，SHA-256 `53E073FCA4B793F5A665B0BAD6E12A6F423A2A15CB825CB3695F8A2DF7607D3C`。 | `app/src/main/kotlin/com/elymbot/android/data/SessionControlStorage.kt`、`app/src/main/kotlin/com/elymbot/android/data/ElymBotDatabase.kt`、`app/src/main/kotlin/com/elymbot/android/data/ElymBotDataRepository.kt`、`app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`、`app/src/main/kotlin/com/elymbot/android/session/RoomReplySubmitter.kt`、`app/src/androidTest/kotlin/com/elymbot/android/data/Room11To12MigrationTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/RoomJsonlPositionLedgerTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/RoomReplySubmitterTest.kt` |
| Android 16 ARM64 定向候选 | 总控待在临时用户运行：`RoomJsonlPositionLedgerTest#appAnswerIsDurableBeforeCoreAndAcceptedProjectionRecoversExactlyOnce`、`RoomJsonlPositionLedgerTest#rejectedAppAnswerRemainsQueryableAndDoesNotCreateAnotherTurn`、`RoomJsonlPositionLedgerTest#unknownAppAnswerIsRetainedAndNeverReplayed`、`RoomJsonlPositionLedgerTest#appAnswerRequiresExactOriginalAppInitiator`、`RoomJsonlPositionLedgerTest#answerControlIdCannotBeReusedForAnotherIntent`、`RoomReplySubmitterTest#askUserDeliveryLookupRequiresExactRunningExecutionAndVisibleDeliveredGate`、`Room11To12MigrationTest#migrationAddsControlIntentTableAndPreservesExistingSessionData` | 本记录追加时尚未执行；设备结果由总控后续回填。 | `app/src/androidTest/kotlin/com/elymbot/android/data/Room11To12MigrationTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/RoomJsonlPositionLedgerTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/RoomReplySubmitterTest.kt` |

- **本批冻结 allowlist：** `app/src/main/kotlin/com/elymbot/android/data/SessionControlStorage.kt`、`app/src/main/kotlin/com/elymbot/android/data/ElymBotDatabase.kt`、`app/src/main/kotlin/com/elymbot/android/data/ElymBotDataRepository.kt`、`app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`、`app/src/main/kotlin/com/elymbot/android/session/RoomReplySubmitter.kt`、`app/src/androidTest/kotlin/com/elymbot/android/data/Room11To12MigrationTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/RoomJsonlPositionLedgerTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/RoomReplySubmitterTest.kt` 和本 Feedback。APK 只证明编译与组装；上表七个设备 selector 尚待总控执行。

### 2026-12-09 · AskUser App Answer 顺序与入口收敛

- Answer 控制意图与隐藏的 `POSITION_ANCHOR` 在同一 Room 事务中写入，之后才调用 Core 控制入口。Core 在控制调用返回前快速追加助手结果时，历史追加读取到已占用的位置；接受的 Answer 使用原锚点位置投影。新增的 `acceptedAppAnswerKeepsItsReservedPositionBeforeAnImmediateCoreReply` 从正式 `ElymBotSessionService.send()` 入口触发，Core 假体在控制结果返回前追加回复，并断言 JSONL 的 Answer 排在回复之前。
- 全局 `RoomReplySubmitter` 保留 durable lookup 实现，传给 AgentRequest 前由 SessionService 包装：只有原始 App route 和消息 ID 完全匹配、且不是 scheduled/platform turn 的请求才获得 `AskUserReplyDeliveryLookup`。retry 入口不传 `turnInitiator`。既有 App Answer service fixture 实际消费该 capability；新增 `retryServicePathDoesNotExposeAskUserDeliveryCapability` 通过正式 `retry()` 入口检查实际 AgentRequest 不带该 capability。QQ 与 scheduled 入口另由当前包装条件和 `askUserDeliveryCapabilityIsScopedToTheExactAppInitiator` 边界用例覆盖；本轮没有 QQ 或定时任务设备操作。
- 既有 Android 16 ARM64 七个 selector 的首轮结果为 6 PASS、1 FAIL。唯一失败为 `RoomReplySubmitterTest#askUserDeliveryLookupRequiresExactRunningExecutionAndVisibleDeliveredGate`：第 139 行 `PROJECTED_REPLY` 分类断言通过，第 140 行 `submitter.isReplyDelivered(key, messageId)` 断言失败。夹具调用 `repository.initialize()` 触发启动恢复，把手工构造的 RUNNING turn 标为 INTERRUPTED，durable lookup 因而拒绝该执行。夹具应直接调用当前 repository 的 `projectDeliveredHistoryMessage(turn.sessionId, messageId)`；当前代码保持直接投影并保留 RUNNING 状态和可见 gate 的原断言。该失败 selector 尚待总控在 Android 16 ARM64 临时用户复验。
- 明确拒绝和未知结果继续保留查询状态，控制锚点留在不可见类别且不写入 JSONL。未知结果没有自动重放。已接受投影仍通过稳定 control ID 幂等追加，Room 11→12 迁移保留已有会话数据。

| 检查 | 命令或操作 | 实际结果 | 证据 |
| --- | --- | --- | --- |
| Android 16 ARM64 控制切片首轮 selector | 总控在临时用户运行上文七个 selector | 6/7 通过；唯一失败为 `RoomReplySubmitterTest#askUserDeliveryLookupRequiresExactRunningExecutionAndVisibleDeliveredGate` 的第 140 行 `isReplyDelivered` 断言。第 139 行 `PROJECTED_REPLY` 分类断言已通过。根因为测试夹具初始化把 RUNNING turn 恢复为 INTERRUPTED；当前夹具使用直接 `projectDeliveredHistoryMessage`，保留既有精确断言，待设备复验。 | `app/src/androidTest/kotlin/com/elymbot/android/session/RoomReplySubmitterTest.kt` |
| 正式入口顺序与 retry capability 回归 | AndroidTest 源码：`RoomJsonlPositionLedgerTest#acceptedAppAnswerKeepsItsReservedPositionBeforeAnImmediateCoreReply`、`RoomJsonlPositionLedgerTest#retryServicePathDoesNotExposeAskUserDeliveryCapability` | 两项均已加入 AndroidTest 源码并通过 AndroidTest Kotlin 编译；尚未运行仪器。另有 App Answer capability 使用现有正式 `send()` + `AgentRuntimeControl` fixture 验证。 | `app/src/androidTest/kotlin/com/elymbot/android/session/RoomJsonlPositionLedgerTest.kt` |
| App 与 AndroidTest 候选组装 | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; $env:ANDROID_SDK_ROOT = $sdkPath; .\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | BUILD SUCCESSFUL，1 分 27 秒，77 tasks（11 executed）。App APK `18,425,070` bytes，SHA-256 `7B3564DD74E881752F412F311D17F5D47F31E854E6AAE086E00C9442D2CFC96A`；AndroidTest APK `2,574,281` bytes，SHA-256 `22BAFF7130B0E4857AFC4AC9AA3F6107E964F1D07F6BE3552DCCD0DAEB32B507`。仅构建与 AndroidTest 编译，不代表设备测试通过。 | `app/build/outputs/apk/debug/app-debug.apk`、`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |

- **当前冻结 allowlist：** `app/src/main/kotlin/com/elymbot/android/data/SessionControlStorage.kt`、`app/src/main/kotlin/com/elymbot/android/data/ElymBotDatabase.kt`、`app/src/main/kotlin/com/elymbot/android/data/ElymBotDataRepository.kt`、`app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`、`app/src/main/kotlin/com/elymbot/android/session/RoomReplySubmitter.kt`、`app/src/androidTest/kotlin/com/elymbot/android/data/Room11To12MigrationTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/RoomJsonlPositionLedgerTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/RoomReplySubmitterTest.kt` 和本 Feedback。`HistoryStorage.kt`、Core、通知、QQ 控制实现及其他工作包文件未纳入本切片。

### 2026-12-09 · Accepted 恢复与迁移夹具修正

- 总控在 Android 16 ARM64 复验当前 Answer 候选为 9/10 通过：此前覆盖的七个 selector、快速 Core 回答顺序和 exact scope 均通过。唯一失败为 `RoomJsonlPositionLedgerTest#retryServicePathDoesNotExposeAskUserDeliveryCapability` 的终态断言：AgentRuntime 在入口发出 capability 与 initiator 信号后，Room turn 仍为 RUNNING。独立排查确认这是测试在 `finalizeExecution()` 前读取状态的时序问题，不是 retry capability 行为失败。保留 capability=false 和 initiator=null 断言，夹具改为等待 `TurnDao.observeForSession` 发出同一 turn sequence、不同 attemptId 的 COMPLETED 状态，不使用固定延时。
- 修正首次 readiness 恢复：Repository 先把已接受的 Answer outbox 投影到 JSONL 并清空 Room；随后 SessionService 旧逻辑再次把 ACCEPTED 意图提升为含明文 outbox。现在若 JSONL 已有 Answer，SessionService 校验 ID、会话、turn、预留位置、role、text、category 与创建时间均和意图及 Room 一致，在同一 Room 事务中将 outbox/anchor 收敛为空 `POSITION_ANCHOR` 并把意图标为 PROJECTED。恢复回归在首次 `conversation.first()` 后立即断言状态和无明文，第二次 readiness 仍验证单条 JSONL 记录。
- Room 10→current 夹具现从当前 Room schema 删除 v11 的 `historyRestoreCheckpointId` 和 v12 的 `session_control_intents`，确认其缺失后以 `user_version=10` 打开完整升级链，并断言最终版本 12。Room 9→current 夹具另外删除 v10 的 `scheduledTaskId`；经完整链迁移后用 reply submission 保留该行，断言其按 v10→11 语义成为已清空的 RETIRED 行、submission 保留且新列为空。

| 检查 | 命令或操作 | 实际结果 | 证据 |
| --- | --- | --- | --- |
| W02 修改后 App 与 AndroidTest 候选组装 | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; $env:ANDROID_SDK_ROOT = $sdkPath; .\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | BUILD SUCCESSFUL，2 分 48 秒，77 tasks（11 executed、66 up-to-date）。App APK `18,427,473` bytes，SHA-256 `F91BADFFDC1D08D723031D4B4BDF0C040A8653DE7AFACE1FEA66F8EA5AF88DAE`；AndroidTest APK `2,758,473` bytes，SHA-256 `060BB0EDF0E5038623C1E9B367FB539A1D1B6BC49D782CD1B06A455C3D3ED6B2`。仅证明编译与组装，未运行设备测试；此 AndroidTest APK 在下述 retry attempt identity 谓词修正前生成，等待 AndroidTest-only 重组包。App 源码未因该测试夹具修正变化。 | `app/build/outputs/apk/debug/app-debug.apk`、`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |
| Android 16 ARM64 恢复、顺序、retry 与 Room 9/10/11 迁移 | 总控在 Android 16 ARM64 临时用户运行 `RoomJsonlPositionLedgerTest#appAnswerIsDurableBeforeCoreAndAcceptedProjectionRecoversExactlyOnce`、`RoomJsonlPositionLedgerTest#acceptedAppAnswerKeepsItsReservedPositionBeforeAnImmediateCoreReply`、`RoomJsonlPositionLedgerTest#retryServicePathDoesNotExposeAskUserDeliveryCapability`、`Room9To10MigrationTest#migrationFromVersion9RunsThroughCurrentAndRetiresHistorySafely`、`Room10To11MigrationTest#migrationClearsRoomHistoryAndPreservesConfigurationRoutesAndTaskData`、`Room11To12MigrationTest#migrationAddsControlIntentTableAndPreservesExistingSessionData` | `5/6 PASS`，17.554 秒；Answer 首次恢复无 Room 明文、快速 Core reply 顺序、v9/v10/v11 迁移均通过。唯一失败为 retry selector 15 秒超时：旧 AndroidTest APK 按 `previousTurn.sequence + 1` 等待，但 retry 更新原 turn 的 execution/attempt 身份且复用同一 sequence。测试 predicate 已修为等待同 sequence、不同 attemptId、COMPLETED。总控确认恢复原用户并删除临时用户。 | `app/src/androidTest/kotlin/com/elymbot/android/session/RoomJsonlPositionLedgerTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/data/Room9To10MigrationTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/data/Room10To11MigrationTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/data/Room11To12MigrationTest.kt` |
| AndroidTest-only retry fixture 重组包 | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; $env:ANDROID_SDK_ROOT = $sdkPath; .\gradlew.bat :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | BUILD SUCCESSFUL，1 分 10 秒，60 tasks（5 executed、55 up-to-date）。复用 App APK `18,427,473` bytes，SHA-256 `F91BADFFDC1D08D723031D4B4BDF0C040A8653DE7AFACE1FEA66F8EA5AF88DAE`；新 AndroidTest APK `2,758,473` bytes，SHA-256 `12EE1C1FA2C9A89761BFDB8DC67582404C8F936BC2FF3AF3B3F6CA4956908383`。仅测试夹具改变；待总控复跑下列唯一失败 selector。 | `app/build/outputs/apk/debug/app-debug.apk`、`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |
| Android 16 ARM64 retry 夹具复验 | 总控在临时用户运行 `RoomJsonlPositionLedgerTest#retryServicePathDoesNotExposeAskUserDeliveryCapability` | `OK (1 test)`，2.085 秒。App APK `18,427,473` bytes，SHA-256 `F91BADFFDC1D08D723031D4B4BDF0C040A8653DE7AFACE1FEA66F8EA5AF88DAE`；AndroidTest APK `2,758,473` bytes，SHA-256 `12EE1C1FA2C9A89761BFDB8DC67582404C8F936BC2FF3AF3B3F6CA4956908383`。此前同 App 代码下其它五个 selector 均通过，合并结果为 6/6；总控恢复原用户并确认临时用户已清除。 | `app/src/androidTest/kotlin/com/elymbot/android/session/RoomJsonlPositionLedgerTest.kt`、`app/build/outputs/apk/debug/app-debug.apk`、`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |

- **本次冻结 allowlist：** `app/src/main/kotlin/com/elymbot/android/data/SessionControlStorage.kt`、`app/src/main/kotlin/com/elymbot/android/data/ElymBotDatabase.kt`、`app/src/main/kotlin/com/elymbot/android/data/ElymBotDataRepository.kt`、`app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`、`app/src/main/kotlin/com/elymbot/android/session/RoomReplySubmitter.kt`、`app/src/androidTest/kotlin/com/elymbot/android/data/Room11To12MigrationTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/data/Room10To11MigrationTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/data/Room9To10MigrationTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/RoomJsonlPositionLedgerTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/RoomReplySubmitterTest.kt` 和本 Feedback。未改 Core、通知、QQ 控制实现或其他工作包文件。

### 2026-12-10 · JSONL 生产切换后存储复验

- 在 `cc1552b` checkout 对 `8a24186` 将 App 活动会话历史切换至 JSONL 后的当前源码运行 `:app:testDebugUnitTest --tests com.elymbot.android.data.JsonlSessionHistoryStoreTest --offline --no-daemon --console=plain`（Gradle Wrapper 9.9.1，Windows 本地 Android SDK）。JUnit XML 报告 `TEST-com.elymbot.android.data.JsonlSessionHistoryStoreTest.xml` 记录 5 tests、0 skipped、0 failures、0 errors；报告时间为 2026-12-10 08:37:45 UTC。覆盖重复追加、残行修复、store 重开、分页不重叠/顺序、摘要替换与 checkpoint 截断。
- 对应仪器证据见上方 Android 16 ARM64 v10→current 迁移记录：迁移方法通过，核对旧历史清除，并保留模型凭据、人格、模型配置、平台绑定和带插件来源的定时任务运行数据；该批次唯一失败为 retry 测试夹具超时，后续同 Feedback 已记录修正 selector 通过。上方亦记录 Android 16 `RoomJsonlPositionLedgerTest#appSendFeedbackReplyAndRestartKeepOnePositionSequence` 通过 6/6；它关闭并重建 Room、JSONL store 和 Repository，重启初始化后核对消息 ID、位置及内容保持一致。当前生产历史实现仍由 Application 单点装配的 JSONL store 提供。
- 这些证据覆盖 Checklist T03.04 A01/A02 行中的迁移保留、JSONL 单一历史来源、重复追加、残行恢复和重新初始化场景；只证明 JVM 合成数据及已有 Android 仪器迁移/存储图重建场景，不代表整包或用户验收。
