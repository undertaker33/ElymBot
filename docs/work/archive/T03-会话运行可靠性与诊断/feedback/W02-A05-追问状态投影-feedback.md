# W02 A05 追问状态投影 Feedback

## 目标与实现

`Conversation.canAnswerAskUser` 由 `ElymBotSessionService.conversation(sessionId)` 的既有会话流按当前会话计算。只有同时满足以下事实时才为 `true`：

- 该 session 仍持有当前 `ActiveExecution`，Core 快照的完整 `AgentExecutionKey` 与活动轮次相同，阶段为 `WAITING_FOR_ANSWER`，Room 最新 Turn 仍为同一执行的 `RUNNING`。
- Room/JSONL 中原始用户输入仍可见且属于该 Turn；`AgentTurnInitiator` 精确匹配 App 主机路由、会话和原输入消息 ID。QQ、定时、缺少或不匹配发起者不会获得 App 回答能力。
- 会话当前没有平台路由绑定。会话流观察到绑定变化后，投影立即撤销；回答入口在既有 session 锁内和 Room 事务内再次检查绑定，保持原 `send` 与 Answer 提交路径。

回答后状态只随 Core 发出的执行快照变化，不由 App 伪造运行阶段。停止或活动执行失效时，服务清除对应快照；另一个会话的状态不共享该能力。

## 验证

| 检查 | 操作或 selector | 结果 | 证据 |
| --- | --- | --- | --- |
| App 与 AndroidTest 组装 | `:app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | `BUILD SUCCESSFUL`，3 分 36 秒，退出码 0。App APK：19,171,597 字节，SHA-256 `9DC265EA33264F1253C3C3CAD03A88645FB4970460134F3C4970B3995604F6B3`。AndroidTest APK：2,349,579 字节，SHA-256 `A92EE848C6859B6B3F2C0F29C2FBBADCE997DF4D237D83FFD12EFE4E9784E683`。之后为修正测试收集顺序修改了 AndroidTest 源；该 AndroidTest APK 指纹不对应当前测试源码，需重新组装。App 源未再改。 | 本次构建产物身份。 |
| 修正后的 AndroidTest 重新组装 | `:app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | `BUILD SUCCESSFUL`，44 秒，退出码 0。AndroidTest APK：2,723,336 字节，SHA-256 `5D954746177C9FFCC2F09C1653D3FE28E1BCDC17907FD8C64E59645D24450193`。App APK 保持 19,171,597 字节，SHA-256 `9DC265EA33264F1253C3C3CAD03A88645FB4970460134F3C4970B3995604F6B3`。 | 修正后的 AndroidTest 源已重新编译并组装。 |
| 现有回答恢复仪器测试增强 | `com.elymbot.android.session.RoomJsonlPositionLedgerTest#appAnswerIsDurableBeforeCoreAndAcceptedProjectionRecoversExactlyOnce` | Android 16 ADB 最初在 `RoomJsonlPositionLedgerTest.kt:257` 失败（期望 `ACCEPTED`，实际 `PROJECTED`）。修正测试 collection 顺序后复验 `OK (1 test)`，4.275 秒。 | `app/src/androidTest/kotlin/com/elymbot/android/session/RoomJsonlPositionLedgerTest.kt` |
| 会话范围与可写准入仪器测试 | `com.elymbot.android.session.RoomJsonlPositionLedgerTest#appAskUserCapabilityIsSessionLocalAndInvalidatedForReadOnlySession` | Android 16 ADB：PASS。覆盖另一个 session 不继承能力、绑定路由后能力关闭、只读会话的 Answer 不到达 Core。 | 同上 |
| 停止清理仪器测试 | `com.elymbot.android.session.RoomJsonlPositionLedgerTest#appAskUserCapabilityClearsWhenTurnIsStopped` | Android 16 ADB：PASS。覆盖真实 Service 停止当前挂起 Turn 后能力关闭。 | 同上 |
| Android 16 ADB 批次 | 冻结候选共 7 个 selector：W02 上述三个 selector；W06 `AskUserChatUiTest#normalRunningStaysStopOnlyWhileAskUserShowsLeftStopRightSendAndBlankGuard`、`#waitingAskUserPreservesPendingDraftImageAndClearsOnlyMatchingAnswerText`、`#readOnlyConversationIgnoresCanAnswerAskUserAndKeepsComposerHidden`、`#realConversationCanAnswerAskUserTrueRevealsEchoAfterBrowsingHistoryAndBlocksCheckpoints` | 6 PASS，1 FAIL，21.197 秒。W02 的会话范围/只读与停止 selector 通过；四个 W06 UI selector 通过。回答恢复 selector 在 `RoomJsonlPositionLedgerTest.kt:257` 失败：期望 `ACCEPTED`，实际为 `PROJECTED`。总控确认在断言前收集新 `conversation()` flow 会调用 `ensureSessionHistoryReady` 并提前恢复该 intent。总控确认设备测试用户已清理。 | Android 16 ADB 实测；失败仅来自新测试的恢复边界观察顺序。 |
| Android 16 ADB 定向复验 | `com.elymbot.android.session.RoomJsonlPositionLedgerTest#appAnswerIsDurableBeforeCoreAndAcceptedProjectionRecoversExactlyOnce`；使用 App APK SHA-256 `9DC265EA33264F1253C3C3CAD03A88645FB4970460134F3C4970B3995604F6B3` 与修正后 AndroidTest APK SHA-256 `5D954746177C9FFCC2F09C1653D3FE28E1BCDC17907FD8C64E59645D24450193` | `OK (1 test)`，4.275 秒。结合前述同批次六项通过，候选 7 项均通过。总控确认已切回原 Android 用户并删除临时测试用户。 | Android 16 ADB 实测；仅复跑此前失败 selector。 |

回答恢复测试已调整顺序：先断言 Answer intent 的 `ACCEPTED` 与投影 outbox，再在原本的首次恢复 collection 中等待能力关闭，保留之后第二次 collection 的幂等恢复检查。修正后的 AndroidTest APK 已重新组装并通过定向 Android 16 复验。跨进程 AskUser 恢复仍不在本次验证范围内。

## 限制

App 当前通过 `ReActAgentRuntime(modelGateway, contextCompiler, historyStore)` 构造运行时，没有提供 `AgentContinuationStore`。因此本实现只投影当前进程中仍活动、身份匹配的 AskUser 等待；不声称进程重启后可恢复此等待，也未验证跨进程继续。进程重启后没有活动执行与匹配快照时，回答能力保持关闭。
