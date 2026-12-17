# W05 A08 通知宿主与 Application 装配反馈

## 实际改动

- `ElymBotApplication` 的 AppGraph 只创建一个 `PlatformMessageNotificationHost` 和一个 `SharedPreferencesPlatformMessageNotificationPreferenceStore`。同一偏好实例交给通知宿主与 `AndroidBackgroundSettingsHost`；SessionService 的事件回调闭包只把事件转交给该通知宿主。
- Application 的 `ActivityLifecycleCallbacks` 通过 started/stopped Activity 实例更新应用可见性。`PlatformNotificationActivityVisibilityTracker` 以 Activity 身份去重生命周期回调；目标会话只从 SessionService 当前 `viewedConversation.value` 读取，并仅在至少一个 Activity 已启动时传给通知宿主。会话读取、可见性快照与通知宿主更新在同一 tracker 临界区串行，避免 stop 后被先前计算的可见快照覆盖。
- 通知宿主继续在实际发布通知时读取 Android Keyguard 状态；Application 不缓存锁屏状态或维护第二份 UI viewed 状态。
- 新增 `PlatformNotificationActivityVisibilityTrackerTest`，覆盖 Activity 快速停止后重启、多 Activity 重叠、重复 started/stopped 回调、最后一个 Activity 停止后清空可见会话，以及并发停止不能被先前快照覆盖。

## 接口交接

- 依赖 W02 的具体 `ElymBotSessionService.viewedConversation: StateFlow<String?>` 与尾部构造参数 `notificationEventSink: (PlatformMessageNotificationEvent) -> Unit = {}`。
- 事件内容由 W02 按已确认条件生成；该 App 入口只转交 `PlatformMessageNotificationEvent`，不接触消息正文、发送者、路径或凭据。
- Activity 可见性和当前查看会话分别由 Android 生命周期与 SessionService 提供；通知宿主在防抖批次实际发布时重新读取系统通知权限、渠道与锁屏状态。

## 验证与待验

- `git diff --check` 通过；源码核对确认 AppGraph 只构造一次通知宿主与偏好存储，并将同一偏好实例传给通知宿主和设置宿主。新并发测试未运行。未运行 Gradle、ADB 或设备操作，符合本轮执行限制。
- W02 接口合入后，先运行 `PlatformNotificationActivityVisibilityTrackerTest`、`PlatformMessageNotificationTest` 与 `AndroidBackgroundSettingsHostTest` 定向 JVM 测试，并编译 App；随后由总控安排现有冷/热通知路由和前台/锁屏通知设备验收。
- 定向测试未运行，构建与真实 Android 通知行为仍待验。该反馈不声明 W02 通知事实生产链已接通或设备通知已通过。
