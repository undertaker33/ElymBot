# W02 A08 通知事件生产 Feedback

## 2026-12-09 · 宿主事件生产与可见会话状态

- `ElymBotSessionService` 暴露 `internal val viewedConversation: StateFlow<String?>`，供 Application 通知可见性跟踪消费。`setViewedConversation` 先同步发布新会话并递增代次，再初始化和准备历史；初始化后、历史准备后以及清除 Room 未读状态的事务内均核对当前代次和会话身份。删除当前会话时也递增代次并清空可见会话，阻止已过期的进入操作覆盖新路由。
- 实时平台输入只有在现有认证和路由检查成功、持久化事务返回 `Accepted` 且具有 session/inbox 标识时才产生 `LIVE_INBOUND / COMMITTED` 事件。事件使用持久化 inbox 行 ID，不包含消息正文。重复、拒绝、上下文历史、公共群历史、纯文本斜杠命令及缺少路由标识均不产生事件。
- 为从 AndroidTest 驱动正式 `HostPlatformInboundSink.accept`，`ElymBotSessionService` 增加仅内部的 active-handle access seam。测试 fake 只提供安装身份和 `PlatformPluginHandle`/QQ 设置快照；服务仍执行有效安装检查、账号比对、设置 revision 校验、路由/白名单验证和原 Room 提交事务。
- 可见已送达助手回复继续经 JSONL 持久化和现有 `markReplyHistoryProjected` Room 转换。仅当该转换实际更新一行时，存储层才在既有每会话历史投影锁内、Room 事务提交后回调事件 sink。`scheduledTaskRunInboxDao.getForTurn` 与其 `SCHEDULED` 来源用于区分 `SCHEDULED_RESULT` 和 `REPLY_DELIVERY`。启动历史协调仍使用不带事件回调的原入口，未知、未送达和回放路径不发布通知。
- 原 `projectDeliveredHistoryMessage` 返回语义及 AskUser 到达通知保留。检查确认当前查询只接受 Room `OUTBOX` 行，而成功投影会将其改为 `PROJECTED_REPLY`；因此重复调用当前返回 `false`，新事件由成功标记的一次性转换单独判定。
- 新增 `PlatformMessageNotificationProducerTest`，通过正式 `HostPlatformInboundSink.accept` 覆盖首次认证实时消息提交、已持久化绑定/session 与事件同一性、重复、账号不匹配、上下文历史和斜杠命令抑制；通过正式 App `send` 与 Room `ReplySubmitter` 运行正常回复和 scheduled 来源回复，检查事件身份、来源、送达状态、JSONL 可见投影与重复投影不重发。

| 检查 | 命令或操作 | 结果 | 证据 |
| --- | --- | --- | --- |
| 范围与空白检查 | `git diff --check -- app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt app/src/main/kotlin/com/elymbot/android/data/ElymBotDataRepository.kt docs/work/T03-会话运行可靠性与诊断/feedback/W02-A08-通知事件生产-feedback.md` | 通过；未见空白错误。AndroidTest 后续源改动待复查。 | `app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`、`app/src/main/kotlin/com/elymbot/android/data/ElymBotDataRepository.kt` |
| W05 tracker 定向 JVM 测试 | `:app:testDebugUnitTest --offline --no-daemon --console=plain --tests com.elymbot.android.runtime.background.PlatformNotificationActivityVisibilityTrackerTest` | `BUILD SUCCESSFUL`，1 分 21 秒，退出码 0。 | `app/src/test/kotlin/com/elymbot/android/runtime/background/PlatformNotificationActivityVisibilityTrackerTest.kt` |
| 初次 AndroidTest 组装 | `:app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | 首次失败于测试回调将 `NewlyProjectedDeliveredHistoryMessage` 放入通知事件列表。测试断言已修正为跟踪重复投影回调次数。 | `app/src/androidTest/kotlin/com/elymbot/android/session/PlatformMessageNotificationProducerTest.kt` |
| AndroidTest 重新组装 | `:app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | `BUILD SUCCESSFUL`，1 分 15 秒，退出码 0。App APK 保持原件：19,562,373 字节，SHA-256 `1EE09C06E940CD90204DF29934FE91E4F05DD597503DE6CB0A2839B4513BB513`；新 AndroidTest APK：2,325,391 字节，SHA-256 `128D32346EBECB10871EAC372A71AB7D0EB74F234F25914B7D48B776802C3B32`。 | APK 身份仅作本次构建证据；未运行设备测试。 |
| 通知事件生产 AndroidTest | Android 16 ADB 执行 `com.elymbot.android.session.PlatformMessageNotificationProducerTest#notificationProducerAppliesLiveInboundGatesAndProjectsDeliveredRepliesOnce` | `OK (1 test)`，2.681 秒。测试经认证 fake plugin runtime/inbound sink 与 fake notification host 验证提交和投影事件。总控已切回原 Android 用户并确认 QA 用户删除。 | `app/src/androidTest/kotlin/com/elymbot/android/session/PlatformMessageNotificationProducerTest.kt`；运行 APK 指纹见上表。 |

本轮仅修改宿主 session/repository、一个 session AndroidTest 与本 Feedback。W05 Application、活动可见性跟踪器和 W05 Feedback 均保留原样。设备结果覆盖受控 fake plugin runtime/inbound sink 与 fake notification host；OS 锁屏通知显示及真实 QQ 通知行为未在此测试。
