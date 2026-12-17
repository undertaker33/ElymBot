# W05 A2-17/18 后台与通知验收反馈

日期：2026-12-13

## 既有证据与无 QQ 登录路径

- `PlatformForegroundServiceLifecycleTest` 已覆盖真实 Android `PlatformForegroundService` 的 promotion、停止及重试，使用合成运行态，不需要 QQ 登录。它没有验证正式平台状态投影、后台/锁屏持续运行或通知抽屉呈现。
- 生产运行态投影把 `WAITING_FOR_LOGIN` 也视为需要前台服务。设备验收可在隔离 Android 临时用户中安装候选 App 和 QQ 平台插件，从正式平台页启动插件，在等待登录时停止，不扫描二维码或完成登录；先在正式「后台运行与权限」页面记录平台、容器和前台服务状态，再从 App 切到后台并锁屏观察，解锁返回 App 后复查状态，最后从正式平台页停止插件，确认服务停止且等待至少 6 秒未自行重启。若插件未进入 `WAITING_FOR_LOGIN`，记录实际状态并保持待验，不用手工合成状态替代该流程。
- W07 记录的既有通知事实生产及冷/热 Activity 路由选择器结果仍有效。本次最小缺口是：A2-17 的正式平台到后台服务设备流程；A2-18 的 Android 通知实际发布/合并、目标会话显隐及锁屏呈现。仅冷/热路由通过不证明通知已在系统中显示。

## 本次新增独立 AndroidTest

新增 `A2BackgroundNotificationDeviceTest`，只调用生产 `PlatformForegroundService` 与生产 `PlatformMessageNotificationHost`；通知输入和平台运行态均为合成内容，不登录 QQ、不写入平台容器或消息数据库。

| Checklist 项 | 选择器 | 覆盖 | 证据边界 |
| --- | --- | --- | --- |
| A2-17 | `com.elymbot.android.runtime.background.A2BackgroundNotificationDeviceTest#syntheticPlatformForegroundServiceSurvivesOptionalObservationThenStopsWithoutRestart` | 在真实 Android 服务上发布合成 REQUIRED 状态，读取系统服务前台状态；可选停留供人工切后台/锁屏观察；随后发布 NOT_REQUIRED，确认服务停止并观察 6 秒不重启。 | 不覆盖插件注册、正式平台状态投影、QQ/容器状态或系统后台策略下的真实平台运行。 |
| A2-18 | `com.elymbot.android.runtime.background.A2BackgroundNotificationDeviceTest#realNotificationHostPostsMergedEventsAndRespectsVisibleSession` | 用生产通知宿主、内存偏好和合成无正文事件；读取 Android `NotificationManager` 活跃通知，验证同会话合并、目标会话前台且解锁时抑制、其他会话可合并发布。可选保留通知供人工观察。 | 不触发真实 W02 平台事件生产器或冷/热点击导航；活跃通知断言不等同锁屏视觉验收。既有 W02 生产器与 Activity 路由证据需结合使用。 |

## 设备运行参数与前置条件

- 两个观察窗口默认关闭，不增加等待。需要人工检查时，通过 instrumentation 参数分别传入 `a2_foreground_observe_seconds=1..180` 或 `a2_notification_observe_seconds=1..180`；测试在目标状态就绪时输出不含会话或消息数据的 `A2_FOREGROUND_OBSERVATION_READY` / `A2_NOTIFICATION_OBSERVATION_READY` 标记，然后停留指定秒数。前者可在窗口内将 App 切后台并锁屏；后者保留合成通知供系统通知抽屉/锁屏观察。
- 使用隔离 Android 临时用户和匹配的 App/AndroidTest 候选。通知选择器要求该用户已授予 `POST_NOTIFICATIONS`，且 App 通知与 `platform_messages` 渠道均启用；目标会话抑制断言要求观察窗口后设备已解锁。测试不请求权限、不改变系统权限或锁屏状态。
- 通知测试在窗口结束后撤销自己发布的通知；若测试前不存在 `platform_messages` 渠道，则清理本次新建渠道。测试偏好和事件去重键只保存在内存。

## 当前结果

### A2-18 通知与路由

- Flyme Android 16 / API 36 隔离用户中，锁屏选择器 `A2BackgroundNotificationDeviceTest#lockedDevicePostsNotificationForVisibleSessionWhenOptedIn` 以 `-e a2_locked_notification_opt_in true` 运行通过：锁定后系统 `platform_messages` 显示通知；点亮但未解锁时显示一个应用标题和一组消息；解锁后 AndroidJUnitRunner 返回 `STATUS_CODE 0`、`OK (1 test)`。该选择器先设置 `isAppVisible=true, visibleSessionId=A`，最多等 60 秒锁定，再投递 A 的两条合成事件并断言 `number=2`，发出通知后最多等 180 秒解锁。
- `realNotificationHostPostsMergedEventsAndRespectsVisibleSession` 的 45 秒观察窗口中，人工确认后台和锁屏各显示两组通知。B 阶段首次读数 `expected=2, actual=1` 对应仍在系统中的旧通知；修正为等待读取新计数后，后续正常路径运行 `OK (1 test)`、无跳过，B 阶段读到 `number=2` 后断言成功。前台查看目标会话时其通知被抑制，查看 A 时 B 的两条事件合并发布。测试结束后已恢复原通知权限状态。
- AndroidTest 参数 `a2_notification_observe_seconds=0` 按范围校验失败，是非法参数负向核对，不计为验收通过。
- `PlatformNotificationActivityRouteTest` 三项在同一 Android 16 / API 36 隔离用户全部 `STATUS_CODE 0`；冷启动与热 PendingIntent 均进入对应的唯一合成会话聊天界面，URI 不匹配的非法 Intent 不创建或消费路由。锁屏、路由和计数复验的候选标识及细节见[独立 A2-18 通知与路由复验反馈](W05-A2-通知路由复验-feedback.md)。

### A2-17 容器停止修复

- 设备复现：Flyme Android 16 / API 36 隔离用户安装 App Alpha.1 (6) 与市场 QQ 插件 0.2.0-alpha.1。在等待扫码时切后台并锁屏 10 秒，静默前台服务仍在运行且容器仍活；唤醒锁状态为 `DISABLED`。返回后仍等待扫码。一键停止后页面、服务和锁均显示已停止/释放，但 `libproot.so`、`bash`、`Xvfb` 与 `qq` 的父子进程树两分钟后仍存活，冷启动后再次复现。进程树与 zygote 共享进程组，因此停止实现不按进程名或进程组发送信号。
- 根因：Android 36.1 的 `java.lang.Process.destroyForcibly()` 在当前运行时仅委托 `destroy()`，没有升级到 `SIGKILL`；宿主原流程忽略 `stop()` 的 `false`，并继续让插件清空运行句柄及状态。
- 修复：启动时由 `/system/bin/sh` 包装器写出自身 PID 并等待宿主确认；宿主读取并复核 `/proc/<pid>/stat` 的 PID、父 PID 和 starttime 后才放行 `exec` 到 PRoot。停止时每次发信号前复核同一身份，只向单一 PID 发送 `SIGQUIT`，超时后再次复核再发送 `SIGKILL`；不使用进程名或进程组。未确认进程退出时返回失败并保留临时目录租约；`close()` 和 App 宿主停止入口均显式传播失败。
- JVM 定向检查：总控运行 `:app:testDebugUnitTest --tests com.elymbot.android.runtime.container.ProotGuestProcessTest --offline`，7/7 通过、无跳过。覆盖退出清理、精确 PID 信号、`SIGQUIT` 到 `SIGKILL` 升级、身份不符时不发信号且不释放租约，以及 `/proc/<pid>/stat` 含右括号进程名时的 starttime 解析。该结果是宿主 JVM 合成进程检查，不证明 Android 设备上的 Linux 信号行为。
- AndroidTest：`A2BackgroundNotificationDeviceTest#syntheticPlatformForegroundServiceSurvivesOptionalObservationThenStopsWithoutRestart` 经 `notify3` 在 Flyme Android 16 / API 36 隔离用户运行，`STATUS_CODE 0`。此用例使用合成平台运行投影，只证明真实 Android 前台服务的状态转换，不覆盖正式插件状态投影、PRoot 容器停止或 Android 进程树。
- A2-17 真机关闭项待复验：使用包含此修复的候选，从正式平台入口启动市场 QQ 插件并停留在等待扫码状态；确认一键停止后前台服务、平台和容器状态一致，目标 PID 及其 guest 进程均已退出，临时目录租约释放，且等待期间不自行恢复。未完成该设备复验前不以合成前台服务结果关闭 A2-17。

#### 修复后签名候选设备复验（2026-12-13）

- 候选身份：生产代码基线 `8f6a6d6`，官方 Alpha 签名 App `0.3.0-alpha.2`（versionCode `7`），SHA-256 `E56F1F379DD9FE366CB63DBF406B958EB067BB9ABF1F8883B0D5061FB1AB96AC`；市场 QQ 插件 `0.2.0-alpha.1`。在 Flyme Android 16 隔离用户从 Alpha.1 同签名覆盖安装。
- 正式平台入口两轮启动均到达等待扫码。首轮回到 Home、熄屏并锁屏 10 秒时，平台仍为运行态，静默前台服务 `103` 存在，guest 进程树仍活；解锁后正式页面恢复等待扫码状态。
- 两轮均从正式入口一键停止：页面显示停止、系统前台服务消失；按 App UID 检查时仅剩宿主 App 主进程，`libproot.so`、`bash`、`Xvfb` 和 `qq` 均已退出。第一轮停止后手动再次启动成功，并再次到达等待扫码。
- 第二轮停止后连续观察超过 60 秒，系统未重新启动前台服务，按 UID 检查仍仅有宿主进程；未自行恢复。观察期间没有再次手动启动。A2-17 设备验收通过。
- 临时目录租约释放由 `ProotGuestProcessTest` JVM 测试覆盖；正式包本轮不读取 App 私有目录。复验结束后已切回原用户，仅卸载 T03 隔离用户中的三个测试包；原用户和隔离用户均无 Debug、AndroidTest 或 Alpha 包，长期 QA 用户保留。
## 2026-12-15 · A3 后台受限与网络恢复复验

- 独立 Hydrogen 复审通过。魅族 Android 16 / API 36 隔离用户中，`PlatformForegroundRejectionTest` 1/1 通过。注入可控的系统启动异常，确认记录拒绝事件、相同要求不循环启动、显式重试才再次尝试。未实际修改系统后台限制设置。
- Debug SHA-256 为 `FD2D01A5A6B01CC6BB3C54DDE01AD8BE68F98EAA19D601AC2A2054FC97123368`，AndroidTest SHA-256 为 `469585A868FBA2597D58E4243110E3D5F3AF5F45305F252FCCC5EBDC2FB97228`。
- 随后的网络定向复验 `AppPlatformNetworkRecoveryEventsTest` 6/6 通过，覆盖 Android 默认回调实际注册与注销、合成丢失和恢复、初始离线与注册失败。未实际切换设备网络。Debug SHA-256 为 `275F0D59C5BC18B7F62840A407A3CEF3790C4781577F5DFB9D10D20C7A5D00D4`，AndroidTest SHA-256 为 `420FC598BE387B90BD3C5578B931DF8AFC731711CE02CDB4686B4C1259258711`。
- 两批结束后均已切回原用户并清理临时用户和测试数据。既有通知权限、息屏服务、唤醒锁和目录清理证据见本页及[插件卸载](W05-A3-插件卸载-feedback.md)。

### 原始第 25 项证据汇总

- [平台启停](W02-A3-平台启停-feedback.md) 的正式市场 QQ 清理轮使用 Debug `45B19DEF…`、AndroidTest `30668308…`，新隔离用户传入 `platformManualNotifications=denied`。测试在 ready 前核验通知权限拒绝，随后 `start-hold` 到 ready、写入 stop、cleanup 均通过。系统服务与唤醒锁从 1/1 变为 0/0，卸载完成、数据目录不存在且状态目录为空。另轮允许通知后启动、主动停止及恢复后保持停止已通过。
- 未单独保存通知权限系统转储。拒绝状态由测试 ready 前断言核验。息屏运行与停止、唤醒锁及目录保护另有 [A2-17](W05-A2-后台通知验收-feedback.md) 和 [插件卸载](W05-A3-插件卸载-feedback.md) 的设备及 JVM 证据。无活动平台释放见[无人格保活状态](W05-A3-保活状态-feedback.md)。
- 后台拒绝通过可控异常验证日志及重试，网络恢复使用真实回调注册和合成网络事件，未实际切网。真实 QQ 在线续连仍属后续验收范围。临时用户和测试数据均已清理。
