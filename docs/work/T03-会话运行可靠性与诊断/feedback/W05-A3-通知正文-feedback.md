# W05 A3 通知正文 Feedback

## 实施结果

- 已确认实时通知只在正式 QQ 入站通过现有认证、路由和持久化准入后生成；事件携带该次入站文本与附件类型的短时显示内容。送达回复只在权威历史投影首次成功后携带已确认的回复正文。上下文历史、未知、拒绝、重复、未送达和历史补拉路径不新增通知。
- 通知按同一会话使用 Android `MessagingStyle` 展示人格、已知联系人/群聊名称、群成员发送者、附件类型及正文；名称缺失时使用本地化通用标签，不显示外部账号或会话 ID。定时任务完成时沿用持久层清除标题的约定，正文投递仍使用真实送达内容，任务身份显示本地化「定时任务结果」。
- 同会话的新批次会合并到仍处于 Android 系统活动列表中的通知，最多保留 25 条消息预览及 32 个会话的短时内存状态。通知被清除、目标会话在前台免打扰、应用通知开关关闭或宿主退出后移除预览，不从身份去重存储恢复正文。
- 正文仅存在于事件传递、有限通知批次、宿主内存和 Android 系统通知内容中；偏好仍仅保存有界事件身份。Intent 继续只包含已有的会话路由，系统公开版本仅显示 ElymBot 和数量；完整私有版本设置为 `VISIBILITY_PRIVATE`。既有权限、渠道偏好、去重、前台抑制和点击路由逻辑保留。
- 已新增 JVM 预览格式与敏感字符串 `toString` 核对；已有 producer AndroidTest 断言真实提交文本、首次送达正文及可用任务名称；A2 设备测试增加息屏通知公开版本脱敏、唤醒后查询、跨去抖批次合并及清除后不复活检查。

## 验证与交接

| 检查 | 命令或操作 | 结果 | 证据 |
| --- | --- | --- | --- |
| 源码与测试改动 | 本 Worker 按 W05 A3 授权文件范围修改 | 已完成；未运行 Gradle、ADB 或设备测试。 | `app/src/main/kotlin/com/elymbot/android/runtime/background/PlatformMessageNotificationContent.kt`、`PlatformMessageNotificationHost.kt`、`PlatformMessageNotificationContract.kt`、`app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`、`app/src/main/kotlin/com/elymbot/android/data/ElymBotDataRepository.kt` |
| 定向 JVM 选择器 | `PlatformMessageNotificationTest#notificationMessagePreviewIncludesAttachmentsAndRedactsDiagnosticStrings` | 待总控运行。 | `app/src/test/kotlin/com/elymbot/android/runtime/background/PlatformMessageNotificationTest.kt` |
| 正式生产者 AndroidTest | `PlatformMessageNotificationProducerTest#notificationProducerAppliesLiveInboundGatesAndProjectsDeliveredRepliesOnce` | 待总控运行；包含合成认证入站和送达投影，不代表真实 QQ 收发。 | `app/src/androidTest/kotlin/com/elymbot/android/session/PlatformMessageNotificationProducerTest.kt` |
| Android 真实设备息屏选择器 | `A2BackgroundNotificationDeviceTest#screenOffNotificationKeepsPrivateMessageQueryableAfterWake`，Instrumentation 参数 `a2_locked_message_content_opt_in=true` | 待总控在隔离 Android 用户运行。需要通知权限、已启用的 `platform_messages` 渠道、设备已锁定且息屏；测试会核对息屏状态、系统活动通知私有正文、脱敏 public version，随后唤醒查询并恢复息屏。 | `app/src/androidTest/kotlin/com/elymbot/android/runtime/background/A2BackgroundNotificationDeviceTest.kt` |

设备选择器准备与执行：先在隔离测试用户安装本轮 App 和 AndroidTest APK，授予通知权限并确认渠道未关闭；锁定设备后执行 `adb shell input keyevent 26`，再通过 `AndroidJUnitRunner` 运行上述 class#method，并传入 `-e a2_locked_message_content_opt_in true`。用实际安装的 test instrumentation 包名组装 `adb shell am instrument -w -e a2_locked_message_content_opt_in true -e class com.elymbot.android.runtime.background.A2BackgroundNotificationDeviceTest#screenOffNotificationKeepsPrivateMessageQueryableAfterWake <test-package>/androidx.test.runner.AndroidJUnitRunner`。测试会在断言期间唤醒屏幕，结束时恢复息屏；未验证 OEM 锁屏界面的最终绘制差异。

## 2026-12-14 · 收敛返工与总控复验记录

- 根据总控复验反馈调整：入站联系人/群名解析按确切渠道、账号、安装实例和发起人绑定；主会话 owner 私聊使用 `platform_owner_bindings`，普通 App 主会话回复不复用 owner 名称。Room 名称查询失败时，已提交入站仍以正文和通用身份继续投递通知；`CancellationException` 原样传播。
- 定时任务投递正文使用确认送达内容，完成态按既有 DAO 清除标题的行为显示稳定本地化「定时任务结果」。通知展示时间仅采用正数时间戳；长文本截断预算为附件标签保留完整后缀。
- 新增 producer 覆盖主会话 owner 私聊名称、群聊与成员名、长文本保留附件类型且不显示原始文件名；现有 producer 用真实 Room 状态机从 `RUNNING` 执行 `finish` 清除任务名后再断言标记与真实送达正文。另增真实 Room `RoomReplySubmitter`/`ReplyDeliveryDao` UNKNOWN 外部投递反例：`UNKNOWN` 回执留在 `OUTBOX`，历史通知投影返回 false 且无回调。
- 总控回传的返工前证据（不覆盖本次新改动）：Gradle Wrapper 离线执行 `:app:assembleDebug`、`:app:assembleDebugAndroidTest` 与 `:app:testDebugUnitTest --tests *PlatformMessageNotificationTest` 通过，定向 JVM `PlatformMessageNotificationTest` 为 8/8；API 36 隔离用户中 `PlatformMessageNotificationProducerTest`、`A2BackgroundNotificationDeviceTest#realNotificationHostPostsMergedEventsAndRespectsVisibleSession` 与 `#screenOffNotificationKeepsPrivateMessageQueryableAfterWake` 的 instrumentation raw result 均为 0。息屏证据为合成通知在 Dozing 且 showing 状态下可查正文与脱敏公开版本，唤醒后仍可查询；测试完成后已恢复原用户并卸载测试包。
- 本次返工后未运行构建或设备测试，以上历史结果不能关闭本次新增覆盖。总控需按原离线构建与定向测试命令重验，并在 API 36 隔离用户重跑上述 producer、通知合并/前台抑制、息屏正文/公开版本选择器；另运行 `PlatformMessageNotificationProducerTest#ownerAndGroupInboundNotificationsUseScopedDisplayNamesAndKeepAttachmentLabels` 核对 owner/group、附件与真实入站身份。

## 2026-12-14 · 总控复验闭环

- 返工修正：producer AndroidTest 中用 `try/finally` 回收 PNG 夹具 `Bitmap`，不再调用不支持 `.use` 的 Bitmap API；owner/group 事件改为在 5 秒上限内按通知来源和正文/发送者条件等待，不以平台 `messageId` 与 inbox UUID 比较后无限等待。
- 入站路径核对：producer 测试经 `ElymBotSessionService.HostPlatformInboundSink.accept` 进入实际宿主入站准入、持久化和通知生产代码，使用 Room 内存库及假 QQ 句柄构造入站，不代表真实 QQ 网络收发。生产逻辑只对已接受的实时触发、非公共历史、非纯命令生成事件。主会话显示名要求来源与 owner binding 的插件、实例、渠道、账号、会话和发起人全部匹配；群名与成员名分别按插件、渠道、账号、安装实例、群范围和候选 ID 查询。
- owner/group 断言：owner 私聊核对主会话、人格、联系人名、发送者名与正文；群入站核对事件关联已持久化 inbox 和会话、群名、群成员名、群标记及会话路由绑定，并检查持久化图片/文件段、附件标签后缀和正文不含原始文件名。候选显示名由测试直接写入 Room，故验证的是已观察候选在真实宿主入站链路中的解析与展示，不覆盖 QQ 候选观察事件的真实网络适配。

| 检查 | 命令或操作 | 结果 | 证据 |
| --- | --- | --- | --- |
| 离线构建与定向 JVM | `.\gradlew.bat --offline :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest --tests *PlatformMessageNotificationTest --continue` | 通过；`PlatformMessageNotificationTest` 8/8。 | 总控 2026-12-14 复验；本地未运行。 |
| producer 与活动通知仪器测试 | 魅族 Android 16 / API 36 的 QA 隔离用户，Debug `0.2.0-debug`；运行两个 `PlatformMessageNotificationProducerTest` 用例及 `A2BackgroundNotificationDeviceTest#realNotificationHostPostsMergedEventsAndRespectsVisibleSession`。 | `OK (3 tests)`，三项 instrumentation `STATUS_CODE: 0`；覆盖 owner/group、UNKNOWN 不通知、通知合并及前台会话抑制。 | 总控 2026-12-14 设备复验；测试为合成入站/回执，不代表真实 QQ 收发。 |
| 息屏通知仪器测试 | 同一 API 36 隔离用户，执行 `A2BackgroundNotificationDeviceTest#screenOffNotificationKeepsPrivateMessageQueryableAfterWake`，参数 `a2_locked_message_content_opt_in=true`；先按 `KEYCODE_SLEEP` 进入息屏。 | `OK (1 test)`，`STATUS_CODE: 0`；`Dozing` 与 `showing` 均为 true，息屏时可查询私有正文和脱敏公开版本，唤醒后仍可查询。 | 总控 2026-12-14 设备复验；未验证 OEM 锁屏界面的最终绘制差异。 |
| 测试用户清理 | 测试后切回原用户、卸载测试包并核验原用户及 QA 用户无残留。 | 已完成；长期用户保留。 | 总控 2026-12-14 设备复验。 |

以上总控复验关闭本轮新增 producer、通知宿主和息屏选择器。真实 QQ 收发及 OEM 锁屏最终绘制仍未验证。
