# W05 A08 Activity 通知路由接线反馈

## 2026-12-09

### 改动

- `MainActivity` 将 `platformNotificationRouteState.pending` 和 `::consumePlatformNotificationRoute` 传入 `ElymBotApp` 的既有参数，覆盖冷启动与 `onNewIntent` 热启动入口。
- 新增 `PlatformNotificationActivityRouteTest`。测试用正式 `ElymBotApplication.uiService` 在 Room 中创建专属会话并核对 owner；覆盖合法显式通知 Intent 冷启动、发送不可变 PendingIntent 到已有 Activity、以及 URI 与额外会话 ID 不匹配的非法 Intent。
- 未改 `ElymBotApp`、服务、Application、Manifest 或现有 W06 UI 测试。冷/热测试通过路由消费状态核对 Activity 桥接；Compose 导航目标的独立假服务覆盖沿用 W06 现有测试。

### 验证

- 命令：`.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain`
- 结果：`BUILD SUCCESSFUL`；主 App 与 AndroidTest Kotlin 编译通过，两个 Debug APK 均已组装。首轮 AndroidTest 编译发现 JUnit rule 属性暴露 internal fixture 类型，改为公开 `TestRule` 属性后复跑通过。
- 候选 App：`app/build/outputs/apk/debug/app-debug.apk`，18,257,397 bytes，SHA-256 `BF9A22BE324F6AF10633B8A934FC8730F9C6B977A03533203417D97260B2A434`。
- 候选 AndroidTest：`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`，2,769,490 bytes，SHA-256 `822F5276FD1854C34BD6343BB23BCAE5CF4EB6B7BD78585970841A2F01680DEA`。
- 待设备执行的定向选择器：`com.elymbot.android.runtime.background.PlatformNotificationActivityRouteTest`（3 项）；`com.elymbot.android.ElymBotUiIntegrationTest#notificationRouteOpensTargetSessionAcrossInitDifferentPersonaMainAndBackHistory`（W06 回归）。此工作者未运行 ADB 或设备测试。

### 限制

- 当前证据为源码编译与候选 APK 组装。真实 Android Activity 冷/热通知点击及无效 Intent 的设备结果由总控使用上述两个选择器补验。

## 2026-12-09 · Activity 生命周期夹具修订

### 原因与修复

- AndroidX `ActivityScenario` 的关闭回调会按当前 `Activity.intent` 对照初始 action/data。合法通知路由消费后，`MainActivity` 清除已处理的 intent 字段，导致 fixture 丢弃该 Activity 的 `DESTROYED` 通知并等待超时。该现象来自测试夹具，不是生产路由故障。
- `PlatformNotificationActivityRouteTest` 改用 `Instrumentation.startActivitySync` 和 `ActivityLifecycleMonitor`。启动按返回的同一个 Activity 实例等待 `RESUMED`，清理按 `===` 对应实例等待 `DESTROYED`；热入口仍用真实显式不可变 `PendingIntent.send()`。
- W06 路由用例等待目标 `viewedSessions`、唯一回复文本和 `R.string.elym_chat_menu`，人格名以任一实际可见语义节点核对，不再要求名称唯一。回到 Gallery 后核对页面标题、创建人格动作、两个可点击人格卡及会话列表不存在。

### 复验

- 命令：`.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain`
- 结果：`BUILD SUCCESSFUL`；主 App 与 AndroidTest Kotlin 编译通过，双 APK 已组装。此 worker 未运行 ADB/设备测试。
- App：`app/build/outputs/apk/debug/app-debug.apk`，18,257,397 bytes，SHA-256 `BF9A22BE324F6AF10633B8A934FC8730F9C6B977A03533203417D97260B2A434`。
- AndroidTest：`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`，2,770,108 bytes，SHA-256 `A82EE951F9881834B18BFE3D472EE0D7372B19541990F5C50F37B730535E929D`。
- 总控设备复验选择器：
  1. `com.elymbot.android.runtime.background.PlatformNotificationActivityRouteTest#coldStartFromLegalNotificationIntentConsumesRealRoomSessionRoute`
  2. `com.elymbot.android.runtime.background.PlatformNotificationActivityRouteTest#warmNotificationPendingIntentReachesExistingActivityThroughOnNewIntent`
  3. `com.elymbot.android.runtime.background.PlatformNotificationActivityRouteTest#malformedNotificationIntentDoesNotCreateOrConsumeANavigationRoute`
  4. `com.elymbot.android.ElymBotUiIntegrationTest#notificationRouteOpensTargetSessionAcrossInitDifferentPersonaMainAndBackHistory`

## 2026-12-09 · Android 16 Activity 实测及 Gallery 语义收敛

- 总控在 Android 16 ARM64 隔离临时用户对前三个 `PlatformNotificationActivityRouteTest` selector 执行了真实 Activity 测试，`OK (3 tests)`；冷启动、同实例 PendingIntent 热启动和非法 URI 均通过。该结果来自 App SHA-256 `BF9A22BE324F6AF10633B8A934FC8730F9C6B977A03533203417D97260B2A434` 与 AndroidTest SHA-256 `A82EE951F9881834B18BFE3D472EE0D7372B19541990F5C50F37B730535E929D` 的候选。
- 同批唯一失败在 W06 回归返回 Gallery 后以纯文本定位「人格」，因为顶栏/底栏两个节点都匹配。已改为 Gallery Heading 语义键定位。只重建 AndroidTest APK；App 字节保持不变。总控只需复验第 4 个 selector。
- 当前 App 仍为 18,257,397 bytes，SHA-256 `BF9A22BE324F6AF10633B8A934FC8730F9C6B977A03533203417D97260B2A434`；新 AndroidTest 为 2,770,326 bytes，SHA-256 `D4D0212B6FE04B90C35874689E977F2621CF630955DC43D421F1F50BF0F95EDB`。新 AndroidTest 已完成离线编译和组装，W06 selector 的新候选设备结果待总控复验。
