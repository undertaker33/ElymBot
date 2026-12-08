# W05 通知 Activity 路由追加反馈

日期：2026-12-08

## 范围

本记录只覆盖通知点击进入 `MainActivity` 的冷/热启动接收、待处理状态保存和一次性消费。首段通知宿主文件及既有 Feedback 保持冻结；本批没有修改 Manifest、Compose 页面、`ElymBotApp`、Application 或 W02 服务。

## 实现与接线合同

- `MainActivity.onCreate` 和 `onNewIntent` 共用现有通知目的地 decoder；只有 action、session ID extra 与 data URI 中的 session ID 一致时才接受。
- `platformNotificationRouteState.pending` 是单槽 `StateFlow<PlatformNotificationRouteRequest?>`。每个请求使用 UUID，最新不同目标替换待处理目标；同一待处理目标重复投递幂等。Activity saved state 保存一个待处理目标及最多 32 个最近已消费 ID，并在恢复时重新验证目标编码。消费成功或明确丢弃后才清除 Activity 当前 Intent 中的通知路由字段。
- 精确消费入口为 `MainActivity.consumePlatformNotificationRoute(requestId: String, resolvedOwnerId: String?)`。调用方必须先查询真实 session owner；有效 owner 返回 `PlatformNotificationSessionRoute(requestId, sessionId, ownerId)`，空值或非法 owner 只丢弃该 request。过期 request ID 不会消费更新的 pending 目标。
- `ElymBotApp` 目前没有 route state 输入端口；`ElymBotUiService` 也没有 session ID 到 persona owner 的查询。后续最小接线需要 Compose owner 接收 `PlatformNotificationRouteState`，并由 W02 服务提供已完成语义的 `suspend fun resolveSessionOwner(sessionId): String?`（或等价、能区分查询未完成与不存在的会话事实源）。确认有效后调用 Activity 消费方法，再用 `Destination(Page.Chat, ownerId = route.ownerId, sessionId = route.sessionId)` 导航；不能只按 Intent 跳转。
- Manifest 没有设置 `launchMode`，没有改动；现有 PendingIntent 使用 `CLEAR_TOP | SINGLE_TOP`。本批不启用通知事件源。

## 验证

| Checklist 项 | 方法或命令 | 验证级别 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.12 / A08` | `gradlew.bat :app:testDebugUnitTest --offline --no-daemon --console=plain --tests com.elymbot.android.runtime.background.PlatformNotificationRouteStateTest --tests com.elymbot.android.runtime.background.PlatformMessageNotificationTest` | 隔离检出 JVM 定向测试；App 与单测 Kotlin 编译 | `BUILD SUCCESSFUL`；路由状态 7/7、既有通知合同 7/7，无失败或错误。覆盖 restore 后 request ID 保留、已消费 ID 拒绝重放、过期消费保护、单次消费、重复/替换目标及既有 URI 校验。 | `app/src/test/kotlin/com/elymbot/android/runtime/background/PlatformNotificationRouteStateTest.kt`；`app/src/test/kotlin/com/elymbot/android/runtime/background/PlatformMessageNotificationTest.kt` |

本批未构建 APK、未运行 Android 仪器或 ADB。已验证 JVM 状态合同与 Kotlin 编译；实际 `onNewIntent` 系统生命周期及消费后的 Compose 页面跳转仍待 UI/W02 接线后验证。
