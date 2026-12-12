# W06 · A08 后台运行与权限页面与首次配置可跳过步骤 Feedback

## 范围与基线

- 对应任务：`T03.15`（A08「后台运行与权限」页面及可在首次配置复用的可跳过权限步骤）。
- 隔离工作树基线：`1bd40d8`（只改本批次授权文件，未改动 `ElymBotApp.kt`、`MainActivity.kt`、`ElymBotHelp.kt`、诊断页、任何后台/数据宿主、根树、Git、ADB 或联网）。

## 实际实现

1. **独立 A08 页面与真实宿主端口（`app/src/main/kotlin/com/elymbot/android/ui/ElymBotBackgroundSettings.kt`）**：
   - 新增窄端口 `BackgroundSettingsPort` 与真实宿主适配 `AndroidBackgroundSettingsHost.asBackgroundSettingsPort()` / `rememberBackgroundSettingsPort()`，直接绑定 `ElymBotApplication.backgroundSettingsHost` 的 `refresh()`、`setWakeLockEnabled(Boolean)`、`setMessageNotificationsEnabled(Boolean)`、`resolveAction(BackgroundSettingsAction)`。不构造假宿主、假持久化或假路由。
   - 实现 `BackgroundSettingsPage`，完整消费 `AndroidBackgroundSettingsSnapshot` 全部 13 项状态与 `BackgroundSettingsAction` 全部 8 项动作：
     - **前台运行与保活**：静默前台服务（只读观测 `foregroundService` + 需求 `foregroundRuntimeRequirement`）、后台唤醒锁开关（`wakeLockEnabled` + 真实持锁观测 `wakeLock`，`null` 时禁用开关并如实显示「开关状态未知」）。
     - **通知与渠道**：新消息通知总开关（`messageNotificationsEnabled`，`null` 时禁用开关并如实显示「开关状态未知」）、通知权限（`notificationPermission` → `REQUEST_NOTIFICATION_PERMISSION`）、系统通知（`appNotifications` → `OPEN_APP_NOTIFICATIONS`）、新消息渠道（`messageNotificationChannel` → `OPEN_MESSAGE_NOTIFICATION_CHANNEL`）、静默服务渠道（`foregroundServiceChannel` → `OPEN_FOREGROUND_SERVICE_CHANNEL`）。
     - **系统与后台限制**：电池优化（`batteryOptimization` → `OPEN_BATTERY_OPTIMIZATION_LIST`）、后台运行限制（`appBackgroundRestriction` → `OPEN_APP_DETAILS`）、厂商自启动（`vendorAutoStart` → `OPEN_VENDOR_AUTO_START`）、子进程限制（`guestProcessLimit` → `OPEN_GUEST_PROCESS_LIMITS`）。
   - **如实反馈与零主动打扰**：
     - `BackgroundSystemStatus.UNKNOWN` 统一显示「状态未知」，不误报为已拒绝或已授权；`UNAVAILABLE` 显示「无公开入口」。
     - 仅在用户点击具体条目时调用 `resolveAction` 并通过 `ActivityResultContracts.RequestPermission` / `StartActivityForResult` 发起请求；初始化和切回页面均不主动弹窗、不主动跳转、不无故提示。
     - `Unavailable(reason)`（覆盖 `API_NOT_SUPPORTED`、`CHANNEL_STATE_UNKNOWN`、`NO_PUBLIC_SYSTEM_ACTION`、`NO_RESOLVABLE_ACTIVITY`、`PERMISSION_STATE_UNKNOWN`）、`NotNeeded`、Intent 启动异常及开关持久化返回 `false` 时，通过页面底部自动消失的暖色悬浮反馈条（带 `LiveRegionMode.Polite`）如实反馈。
     - 通过 `LifecycleResumeEffect`（`ON_PAUSE -> ON_RESUME`）与 ActivityResult 回调在离开系统设置或权限页返回后自动 `refresh(notifyUser = false)`；顶栏刷新按钮仅在点击时执行动效刷新（遵循 `LocalReducedMotion`）。
2. **可复用首次配置可跳过步骤（同文件）**：
   - 提供 `BackgroundPermissionsSetupStep`、`BackgroundPermissionGuideStepState`（`PENDING` / `SATISFIED` / `SKIPPED`）、`isBackgroundPermissionGuideSatisfied()` 与 `resolveBackgroundPermissionGuideStepState(snapshot, skipped)`。
   - 复用同一 `BackgroundSettingsUiController`：展示标题（`heading()`）、状态胶囊（`可跳过` / `已跳过` / `已就绪`）、通知权限（在 `appNotifications` 为 `DISABLED`/`UNKNOWN` 时补充系统通知项）与电池优化入口（均具备 `Role.Button`、`stateDescription` 与 ≥63dp 触控高度），以及明确的「跳过此步」按钮（点击即调用 `onSkip`，不触发任何权限请求或系统跳转）。
3. **设置页可选入口回调（`app/src/main/kotlin/com/elymbot/android/ui/ElymBotSettings.kt`）**：
   - 为 `SettingsPage` 增加默认值向后兼容的可选参数：`onBackgroundSettings: (() -> Unit)? = null`、`backgroundStatusLabel: String? = null`、`backgroundNeedsAttention: Boolean = false`。
   - 当 `onBackgroundSettings == null` 时行为与既有调用方完全一致（不展示无路由的死入口）；当传入回调时，在第二分组中以等高 `SettingsEntry` 展示「后台运行与权限」并参与页面搜索。
4. **双语同名独立字符串资源**：
   - `app/src/main/res/values/elymbot_background_settings_strings.xml`（57 项）与 `app/src/main/res/values-en/elymbot_background_settings_strings.xml`（57 项，键集 100% 一致、英文文件无中文残留、无说明性小字）。
5. **局部 AndroidTest（`app/src/androidTest/kotlin/com/elymbot/android/BackgroundSettingsUiTest.kt`）**：
   - 5 项测试覆盖：① 全量快照字段渲染、禁止主动跳出、仅点击触发运行时权限与系统 Intent、`LifecycleResumeEffect` 返回刷新；② `UNKNOWN` / `UNAVAILABLE` 如实反馈与 `setWakeLockEnabled` / `setMessageNotificationsEnabled` 读写及 `null` 禁用态；③ `BackgroundPermissionsSetupStep` 无障碍语义、显式跳过与返回刷新至已就绪；④ `SettingsPage` 可选入口默认隐藏、提供回调后可搜索并触发；⑤ 真实 `ElymBotApplication.backgroundSettingsHost` 双向切换并在 `finally` 还原原偏好值。

## 精确集成起点（供下一阶段接入 `ElymBotApp.kt` / `ElymBotHelp.kt`）

- **稳定内部 API**：
  - `BackgroundSettingsPort`、`AndroidBackgroundSettingsHost.asBackgroundSettingsPort()`、`rememberBackgroundSettingsPort()`
  - `BackgroundSettingsPage(back: () -> Unit, current: Boolean = true, port: BackgroundSettingsPort = rememberBackgroundSettingsPort(), onLaunchPermission: ((String) -> Unit)? = null, onLaunchSettingsIntent: ((Intent) -> Unit)? = null)`
  - `BackgroundPermissionsSetupStep(skipped: Boolean, onSkip: () -> Unit, modifier: Modifier = Modifier, current: Boolean = true, port: BackgroundSettingsPort = rememberBackgroundSettingsPort(), onSnapshotChanged: ((AndroidBackgroundSettingsSnapshot) -> Unit)? = null, onOpenFullSettings: (() -> Unit)? = null, onLaunchPermission: ((String) -> Unit)? = null, onLaunchSettingsIntent: ((Intent) -> Unit)? = null)`
  - `BackgroundPermissionGuideStepState`、`AndroidBackgroundSettingsSnapshot.isBackgroundPermissionGuideSatisfied()`、`resolveBackgroundPermissionGuideStepState(snapshot, skipped)`、`AndroidBackgroundSettingsSnapshot.needsBackgroundSettingsAttention()`
  - `SettingsPage(..., onBackgroundSettings: (() -> Unit)? = null, backgroundStatusLabel: String? = null, backgroundNeedsAttention: Boolean = false)`
- **路由与引导状态交接边界**：
  - `ElymBotApp.kt`：新增 `Page.BackgroundSettings`（`depth = 1`，`back()` 返回 `Page.Settings`），在 `Page.Settings` 传入 `onBackgroundSettings = { if (current) navigate(Destination(Page.BackgroundSettings)) }`，并渲染 `BackgroundSettingsPage(back = backFromScreen, current = current)`。
  - `ElymBotHelp.kt`（`AppSetupPage`）：在首次配置步骤持久化/状态模型就绪后，将权限步的 `skipped` 与 `onSkip` 传入 `BackgroundPermissionsSetupStep`，通过 `onSnapshotChanged` + `resolveBackgroundPermissionGuideStepState` 同步步骤进度，且在 `SATISFIED` 或 `SKIPPED` 时均放行「开始聊天」。

## 改动文件与 SHA-256

| 仓库相对路径 | 变更类型 | 大小（字节） | SHA-256 |
| --- | --- | ---: | --- |
| `app/src/main/kotlin/com/elymbot/android/ui/ElymBotBackgroundSettings.kt` | 新增 | 53,381 | `4DBF7ACF20B9687FF2D4E4A181C8522631EA8E0C10AFF40406E2E55570886CF6` |
| `app/src/main/kotlin/com/elymbot/android/ui/ElymBotSettings.kt` | 修改 | 11,249 | `FE2E109B82253F67BF707D83B7E686AA4E551C28452F9911781F8C48868ED768` |
| `app/src/main/res/values/elymbot_background_settings_strings.xml` | 新增 | 4,258 | `8BA92CEE2160D00B2F208A14F87BF84E839E2E2050033B240096E04B2C7A5F11` |
| `app/src/main/res/values-en/elymbot_background_settings_strings.xml` | 新增 | 4,401 | `384BAAE07DAE9E8AD20B2A1B8E1C12BAF9BE06E2E8E10BD21874580FAD35B5F8` |
| `app/src/androidTest/kotlin/com/elymbot/android/BackgroundSettingsUiTest.kt` | 新增 | 26,026 | `2907103274B2F6C92A939E874ECAE3E911F764F04771A4F3EFE85E0A80BD78F2` |

## 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.15`（A08 资源与键集核对） | PowerShell XML 遍历比对双语 `elymbot_background_settings_strings.xml`（静态核对） | Windows / PowerShell 5.1 | 通过：默认 57 项、英文 57 项、键差异 0、英文中文残留 0 | `app/src/main/res/values/elymbot_background_settings_strings.xml`、`app/src/main/res/values-en/elymbot_background_settings_strings.xml` |
| `T03.15`（A08 编译与 APK/AndroidTest 打包） | `.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain`（仅当前进程注入 Android SDK 路径） | Gradle 9.9.1 / Kotlin / Windows（离线） | `BUILD SUCCESSFUL`（37s）；`:app:compileDebugKotlin` 与 `:app:compileDebugAndroidTestKotlin` 针对本批全部改动文件 0 错误 0 告警；产出 `app-debug.apk`（`18,076,760` bytes，SHA-256 `A2BA3F66E8AAEF2E2456D3DFBDDC42162E822CE9DCFDB7B42A6C023CD1CA92BC`）与 `app-debug-androidTest.apk`（`2,226,295` bytes，SHA-256 `DF2D66DA28EACE16B5EA6BE5BF1073BB283841DC27AB1A3E22F00ACC7EB019AB`） | `app/build/outputs/apk/debug/app-debug.apk`、`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |
| `T03.15`（既有 JVM 单测回归尝试） | `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | Gradle 9.9.1 / Windows（离线） | `:app:compileDebugKotlin`、`:app:assembleDebug`、`:app:compileDebugAndroidTestKotlin` 均通过；`:app:compileDebugUnitTestKotlin` 停在基线既有文件 `app/src/test/kotlin/com/elymbot/android/diagnostics/DiagnosticSnapshotProjectionTest.kt:194`（缺少 `messageNotificationChannel` / `messageNotificationsEnabled` 参数，属范围外 W05 诊断测试，按边界未修改） | `app/src/test/kotlin/com/elymbot/android/diagnostics/DiagnosticSnapshotProjectionTest.kt` |

## 限制与待验

- 本轮不执行 Git、ADB 或真机操作；`BackgroundSettingsUiTest` 已编入 `app-debug-androidTest.apk`，待合并正式路由后由总控在独立 Android 临时用户中执行 `com.elymbot.android.BackgroundSettingsUiTest` 并结合真实系统权限弹窗、系统设置页返回刷新及深浅/动效主题完成真机验收。
- `ElymBotApp.kt` 路由接入与 `AppSetupPage` 首次配置权限步状态持久化/串联留待下一阶段集成完成。

## 2026-12-09 复验补充：未知权限状态与点击命中

- `ElymBotBackgroundSettings.kt`：`wakeLockEnabled` 或 `messageNotificationsEnabled` 为 `null` 时显示现有“开关状态未知”文案的只读行，不再把未知值投影为关闭的无障碍 Switch。反馈横幅现在作为滚动内容下方的 Column 底槽参与布局，避免覆盖最下方系统设置项；保留原有淡入/滑动、减弱动态效果、阴影和点击关闭。
- `BackgroundSettingsUiTest.kt`：覆盖未知状态无 toggle 节点、保留已知开关交互；假端口记录权限/厂商自启动/访客进程限制的实际 `resolveAction` 顺序，以验证反馈出现后连续点击仍分别到达正确操作。两个生命周期用例在 `scenario.onActivity` 创建测试 owner，并通过 instrumentation 主线程改变生命周期状态。
- 静态核对：只读检查上述生产与测试改动，并确认本轮写入未触及其他 W06 文件。尚未运行 Gradle；等待总控分配共享构建窗口后，执行 `:app:assembleDebug :app:assembleDebugAndroidTest`，再按共享窗口安排运行受影响的 UI 仪器测试。此补充目前没有新增自动化运行结果或设备验收证据。

## 2026-12-09 构建复验

- 为保持已知开关的状态信息，wake-lock 偏好值已知时继续显示 `snapshot.wakeLock.toLabelRes()`（当前持有/未持有/状态未知）；只有偏好值本身为 `null` 时才显示无开关的偏好状态未知行。消息通知开关不添加该副标题。
- 命令：`.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain`（PowerShell 当前进程设置 `ANDROID_HOME`）。结果：`BUILD SUCCESSFUL in 40s`，77 actionable tasks（11 executed、66 up-to-date）。`:app:compileDebugKotlin` 与 `:app:compileDebugAndroidTestKotlin` 均通过；编译输出未见 Kotlin 编译警告。Gradle 提示存在使 Gradle 10 不兼容的弃用特性，未展开定位其来源。
- 产物：`app/build/outputs/apk/debug/app-debug.apk`，19,381,033 bytes，SHA-256 `0B62FA3C1B94A798982344F722685C3A2FED0A1D3BE7D31831ED7D9D78F6B167`；`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`，2,758,950 bytes，SHA-256 `F60A6C954F0B9F2FD5B49DAA663623AE499C6F816130780AA6684867248FE679`。
- 本次只组装 APK，未执行 Android 仪器测试或 ADB。后续针对 `BackgroundSettingsUiTest` 的五个精确方法选择器为：`com.elymbot.android.BackgroundSettingsUiTest#rendersSnapshotFieldsLaunchesOnlyOnClickAndRefreshesOnResume`、`com.elymbot.android.BackgroundSettingsUiTest#unknownAndUnavailableReportTruthfullyAndSwitchesUpdateThroughPort`、`com.elymbot.android.BackgroundSettingsUiTest#setupPermissionStepIsAccessibleExplicitlySkippableAndRefreshesOnResume`、`com.elymbot.android.BackgroundSettingsUiTest#settingsPageOptionalBackgroundEntryInvokesCallbackAndRespectsSearch`、`com.elymbot.android.BackgroundSettingsUiTest#realApplicationBackgroundSettingsHostPersistsAndRestoresSwitches`。本批修复直接影响前 3 项，构建后仍需总控按设备窗口完成仪器复验。

## 2026-12-09 Android 16 仪器复验

- 使用上节已记录 SHA-256 的 `app-debug.apk` 与 `app-debug-androidTest.apk`，总控在 Android 16 上运行 `com.elymbot.android.BackgroundSettingsUiTest` 全类，结果 `OK (5 tests)`，耗时 17.324 秒。
- 测试后已恢复原用户并删除临时用户。该结果覆盖本轮未知偏好无 Toggle、反馈出现后的连续点击命中、生命周期刷新及同类其余场景；未新增设备标识或测试残留。

## 2026-12-12 修复无专属系统入口占位行

- `ElymBotBackgroundSettings.kt`：移除「后台运行限制」「厂商自启动」「子进程限制」三行及其分隔线。前者此前只打开通用应用详情页；后两项的宿主动作固定返回 `UNAVAILABLE / NO_PUBLIC_SYSTEM_ACTION`。同时删除只供这三行显示状态的 helper。保留电池优化入口及宿主状态采集、后台诊断逻辑。
- `BackgroundSettingsUiTest.kt`：对 `UNAVAILABLE` 与 `UNKNOWN` 状态快照均断言三行不存在；验证通知权限与电池优化仍触发各自动作，且隐藏行未解析通用应用详情、自启动或子进程动作。
- 初次组装中 App Debug 已成功，AndroidTest 编译因新增的无效顶层 `assertDoesNotExist` import 失败；移除该 import 后，节点断言使用 Compose 测试节点交互现有成员方法。重跑命令：`.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain`（PowerShell 进程内设置 `ANDROID_HOME`）。Gradle 9.9.1，`BUILD SUCCESSFUL in 38s`，77 actionable tasks（9 executed、68 up-to-date）；App 与 AndroidTest Kotlin 编译通过，既有项目编译警告未涉及本次文件。
- 产物：`app/build/outputs/apk/debug/app-debug.apk`，19,446,889 bytes，SHA-256 `ec1e504751c8f465e60b2b85d586b4cbdebfbf2b0264835772475f594fc75f18`；`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`，2,502,131 bytes，SHA-256 `ff180e66460f7df7dae298ab2a0dba32fc82e3aa377642aa3e6b74da794ca3b5`。`aapt` 核对 App 为 `com.elymbot.android.debug`、`versionCode=2`、`versionName=0.2.0-debug`；仪器测试包为 `com.elymbot.android.debug.test`。
- 受本次改动影响的精确仪器测试选择器：`com.elymbot.android.BackgroundSettingsUiTest#rendersSnapshotFieldsLaunchesOnlyOnClickAndRefreshesOnResume`、`com.elymbot.android.BackgroundSettingsUiTest#unknownAndUnavailableReportTruthfullyAndSwitchesUpdateThroughPort`。本 Worker 仅组装 APK，未运行仪器测试或 ADB；总控复验结果见下。
- 总控在 Android 16 / API 36 上运行上述两个精确选择器，结果 `OK (2 tests)`，耗时 10.19 秒。测试后已切回原用户并删除 QA 临时用户；本轮 Worker 未操作 ADB。
