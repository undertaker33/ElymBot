# W05 A2-18 通知与路由复验反馈

日期：2026-12-13

## 实施

- `A2BackgroundNotificationDeviceTest#lockedDevicePostsNotificationForVisibleSessionWhenOptedIn` 增加独立锁屏选择器。选择器默认通过 JUnit assumption 跳过；显式传入 `-e a2_locked_notification_opt_in true` 后，将前台可见状态设为 `isAppVisible=true, visibleSessionId=A`，最多等 60 秒检测 Keyguard 锁定，再发送 A 的两条合成事件并核对 Android 活跃通知 `number=2`。通知发出后保留最多 180 秒等解锁；日志标记为 `A2_LOCKED_NOTIFICATION_READY`、`A2_LOCKED_NOTIFICATION_UNLOCKED` 或 `A2_LOCKED_NOTIFICATION_UNLOCK_TIMEOUT`。
- `PlatformNotificationActivityRouteTest` 的冷启动和热启动测试改为使用唯一合成会话标题，并断言该标题在 Compose 聊天界面可见。等待通知路由消费和界面呈现均使用 `createEmptyComposeRule().waitUntil` 推进 Compose 帧。非法 Intent 仍核对不创建或消费路由。
- 合成会话由 `AndroidTestAppFixtureRule` 管理。Fixture 记录测试前会话 ID，测试结束删除本次新增会话；删除服务失败时以 Room 删除兜底。测试不写入生产会话或通知偏好。

## 设备复验

| 覆盖 | 操作与结果 | 证据 |
| --- | --- | --- |
| 锁屏目标会话通知 | Flyme Android 16 / API 36 隔离用户运行 `A2BackgroundNotificationDeviceTest#lockedDevicePostsNotificationForVisibleSessionWhenOptedIn`，传入 `-e a2_locked_notification_opt_in true`。锁定后系统 `platform_messages` 显示一条通知；点亮屏幕但保持未解锁时，屏幕显示一个应用标题和一组消息；随后解锁，AndroidJUnitRunner 返回 `STATUS_CODE 0`、`OK (1 test)`。 | App SHA-256：`0079AA959022679E1CDE5CEB4DF6BFD02B384BF89C3C7F8819086B0D13E589E4`；AndroidTest SHA-256：`F211B8ADAC48A30F1A48FADC3F530380CDCBBF7E882F13F1E5A922F5808F2B17`。 |
| 冷/热路由及非法 Intent | Flyme Android 16 / API 36 隔离用户运行 `PlatformNotificationActivityRouteTest` 三项；冷启动和热 PendingIntent 均进入对应合成会话聊天界面，非法路由不创建或消费导航，三项均 `STATUS_CODE 0`。 | App SHA-256：`0079AA959022679E1CDE5CEB4DF6BFD02B384BF89C3C7F8819086B0D13E589E4`；AndroidTest SHA-256：`4AB8F906870A93B90EAB7E4F4FAD1B99388D9263C4262ED61E4C57C4E43CCB98`。 |
| 后台及锁屏通知窗口 | `realNotificationHostPostsMergedEventsAndRespectsVisibleSession` 使用 45 秒观察窗口；人工观察确认 App 在后台及锁屏时各有两组通知。B 阶段首次读取到仍在系统中的旧 `number=1` 通知，随后修正为等待读取更新后的计数。 | 观察窗口参数：`-e a2_notification_observe_seconds 45`。 |
| 更新计数与前台显隐 | 修正后不带观察窗口运行 `realNotificationHostPostsMergedEventsAndRespectsVisibleSession`，AndroidJUnitRunner `OK (1 test)`、无跳过；B 阶段等待系统读数更新至 `number=2` 后断言成功。前台查看 A 时 A 通知被抑制，查看 A 时 B 的两条事件合并为 B 通知。测试结束后已恢复原通知权限状态。 | 正常路径 selector 未传观察参数。 |

## 已知边界

- 通知正文和事件均为合成输入；未登录 QQ，未触发 W02 真实平台事件生产器。
- `a2_notification_observe_seconds=0` 会按参数校验失败；该次负向调用不计入验收通过。
- 设备复验覆盖 Android 通知系统呈现和 Activity 路由；App 内锁屏背景运行服务仍由 A2-17 单独验收。
