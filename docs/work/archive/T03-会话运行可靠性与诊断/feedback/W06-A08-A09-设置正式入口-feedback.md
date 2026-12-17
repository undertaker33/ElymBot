# W06 T03.15 · A08/A09 设置、首次配置与诊断正式入口 Feedback

日期：2026-12-09

## 范围与基线

- **工作基线**：分离提交 `c350d47`（保留工作区全部预置只读增量，包括 W05 两份诊断服务覆写、`ElymBotSettings.kt`、`ElymBotBackgroundSettings.kt`、`ElymBotDiagnostics.kt` 及其双语字符串资源和 `DiagnosticsPageTest.kt`）。
- **本批目标**：在仅写入授权清单的前提下，完成 T03.15 / A08、A09 三条正式页面入口接线、补充零外部依赖路由仪器测试，并向现有 A09 反馈追加总控 8/8 实机复验回执。
- **实际改动文件（严格位于允许清单内）**：
  - `app/src/main/kotlin/com/elymbot/android/ui/ElymBotApp.kt`
  - `app/src/main/kotlin/com/elymbot/android/ui/ElymBotHelp.kt`
  - `app/src/androidTest/kotlin/com/elymbot/android/T03SettingsRoutesUiTest.kt`（新增）
  - `docs/work/T03-会话运行可靠性与诊断/feedback/W06-A09-诊断页面-追加反馈.md`（追加总控 8/8 实机证据）
  - `docs/work/T03-会话运行可靠性与诊断/feedback/W06-A08-A09-设置正式入口-feedback.md`（本文件）
- **未修改文件说明**：
  - `app/src/main/kotlin/com/elymbot/android/MainActivity.kt`：因 `ElymBotApp` 新增参数均采用向后兼容默认值，`MainActivity` 无需修改，既有通知深链路由与状态恢复逻辑保持原样。
  - `app/src/main/res/{values,values-en}/elymbot_t03_settings_routes_strings.xml`：本批所需文案均已由既有双语资源（`elymbot_background_settings_strings.xml`、`elymbot_diagnostics_strings.xml`、`elymbot_ui_strings.xml`）完整覆盖，未新增冗余 XML。
  - 未触碰任何只读文件（`ElymBotSettings.kt`、`ElymBotBackgroundSettings.kt`、`ElymBotDiagnostics.kt`、App Graph、`diagnostics/*`、`runtime/background/*`、模型、存储或其他工作树）；未执行 Git 写操作、网络请求、ADB 或 Gradle。

## 关键实现决定

### 1. 设置 → 后台运行与权限（A08）

- 在 `ElymBotApp.kt` 新增 `Page.BackgroundSettings`，并通过 `rememberBackgroundSettingsPort()` 默认绑定 `ElymBotApplication.backgroundSettingsHost` 单一宿主（测试可经可选参数 `backgroundSettingsPort` 注入受控端口）。
- 将既有 `SettingsPage` 的 `onBackgroundSettings`、`backgroundStatusLabel`、`backgroundNeedsAttention` 接入真实 `AndroidBackgroundSettingsSnapshot`：
  - 状态摘要经 `resolveBackgroundSettingsSummaryStatusRes` 映射为「需处理 / 未知 / 正常」（复用既有双语资源），不把 `UNKNOWN` 伪装为「正常」，也不因无公开 API 的 `UNAVAILABLE` 误报异常；红点严格对应 `needsBackgroundSettingsAttention()`。
  - 在返回设置页（`LaunchedEffect(activeBackgroundPort, destination.key)`）及从外部系统设置返回前台（`LifecycleResumeEffect`）时刷新状态摘要。
- 路由深度、返回栈、`selectedRoot`、预测性返回与 `MotionMode.REDUCED` / 系统动画开关沿用 `c350d47` 模式；保留原有 `pendingNotificationRoute` 通知直达会话链路以及既有设置搜索、关于、常见问题返回路径。本批仅连接既有后台权限子系统，不新增虚构数据或虚构独立设置页。

### 2. 首次配置可选「通知与后台权限」步骤（A08）

- 在 `ElymBotHelp.kt` 的 `AppSetupPage` 中接入既有 `BackgroundPermissionsSetupStep`，展示通知权限、系统通知（仅在关闭/未知时）与电池优化真实状态及「跳过此步」「查看全部权限」操作。
- 跳过与显式继续均真实有效且系统权限永不阻断完成：
  - 底部操作栏固定呈现「开始聊天」（当模型与主会话就绪时，不受系统权限状态限制）与「稍后」（`service.skipAppGuide()` 并返回），避免长内容或小屏遮挡操作按钮（同时保护 `FaqSettingsTest` 既有断言）。
  - 点击「查看全部权限」经 `Destination(Page.BackgroundSettings, backPages = screen.backPages + Page.AppSetup)` 导航至正式后台权限页；`Page.AppSetup` 接入 `stateHolder.SaveableStateProvider(screen.key)`，并将 `permissionsStepSkipped`、`verified`、`verificationIssue` 纳入 `rememberSaveable`，返回后完整保留表单状态与上层返回栈（支持从首页引导条或 FAQ 进入的多级返回）。
  - 已完成首次配置的用户（`AppGuideStatus.Ready` / `Skipped`）不会触发首页引导条重跑，可直接经 `设置 → 后台运行与权限` 进入正式设置页。

### 3. 常见问题右上角「问题诊断」→ `DiagnosticsPage`（A09）

- 在 `ElymBotHelp.kt` 的 `HelpHeader` 新增可选右侧操作区，并在 `FaqPage` 接入胶囊按钮「问题诊断」（遵循胶囊裁切与有界波纹约束，响应 `LocalReducedMotion`），不影响常见问题标题语义、搜索、分类筛选、条目前后跳与关于/版本显示。
- 在 `ElymBotApp.kt` 新增 `Page.Diagnostics`（默认以 `backPages = listOf(Page.Faq)` 进入并纳入 `SaveableStateProvider`），通过 `rememberDiagnosticService()` 直接取用 `ElymBotApplication.diagnosticService` 单图实例（测试可注入受控 `AndroidDiagnosticService`）。
- 完整且仅映射受支持的 `DiagnosticRepairTarget` 与模型配置入口，杜绝死目标与进入页面即调用模型：
  - `onConfigureModels` → 切至 `ConfigurationCategory.Models` 并导航 `Destination(Page.Models, backPages = screen.backPages + Page.Diagnostics)`，`Page.Models` 对所有非空 `backPages` 子路由保留独立分类态与返回栏，返回即回到 `DiagnosticsPage`。
  - `DiagnosticRepairTarget.BackgroundSettings(action)` → 通过 `activeBackgroundPort.resolveAction(action)` 派发真实权限请求或系统设置 `Intent`（回调返回时刷新本地快照）；若返回 `NotNeeded` 则刷新本地快照；若返回 `Unavailable` 或系统页面拉起失败，则兜底导航到 `Destination(Page.BackgroundSettings, backPages = screen.backPages + Page.Diagnostics)`，不出现无效点击。
  - `DiagnosticRepairTarget.OpenPlatforms` → 导航至既有 `Destination(Page.Platform)`。
  - `DiagnosticRepairTarget.OpenSession(sessionId)` → 异步调用 `service.resolveSessionOwner(sessionId)` 并核对目标会话与对应人格仍存在且当前页面未切离（`destination.key == originKey`）后再打开对应主会话或专属会话；若会话已不存在则停留在诊断页并刷新本地快照，不跳空白页。
- 返回 `Page.Faq` 复用 `SaveableStateProvider`，保留此前 FAQ 搜索词、分类筛选与展开状态；导出按钮全部走既有 `DiagnosticsPage` UI 与 `AndroidDiagnosticService`，未另建数据通道；智能诊断仍仅由页面「智能诊断」按钮显式触发。

## 新增路由仪器测试与精确选择器

新增 `app/src/androidTest/kotlin/com/elymbot/android/T03SettingsRoutesUiTest.kt`（共 4 项），全部经由受控 `ElymBotUiService` 代理、`FakeBackgroundSettingsPort`、内存 `FakeDiagnosticExportOperations`、`RecordingModelGateway`、`RecordingDiagnosticPlatformActions` 与权限/设置 Intent 拦截回调运行，**不依赖外部系统权限 Activity、模型凭据、网络、平台运行态或真实模型，无数据库或系统偏好残留**：

- 整类：`com.elymbot.android.T03SettingsRoutesUiTest`
  1. `com.elymbot.android.T03SettingsRoutesUiTest#settingsBackgroundRouteOpensTogglesRefreshesAndReturnsPreservingSettingsSearch`
     - 验证 `设置 → 后台运行与权限` 状态摘要/红点、设置搜索过滤、进入页面、拦截通知权限与电池优化动作、切换唤醒锁、返回设置页后状态刷新为「正常」且红点消失，以及系统返回路径（标准动效模式）。
  2. `com.elymbot.android.T03SettingsRoutesUiTest#appSetupOptionalPermissionsSupportSkipFullSettingsRoundTripAndNeverGateCompletion`
     - 验证首页引导进入 `首次配置` 展示「通知与后台权限」、点击才派发权限请求、点击「跳过此步」更新为「已跳过」、进入「查看全部权限」并返回后保留「已跳过」状态及原返回栈、已完成用户不强制重跑且可由设置直达、以及未授权系统权限时「开始聊天」仍可显式完成进入聊天（减少动效模式）。
  3. `com.elymbot.android.T03SettingsRoutesUiTest#faqDiagnosticsRouteRestoresFaqStateHandlesAllRepairTargetsAndNeverAutoCallsModel`
     - 验证 `设置 → 常见问题` 带搜索与展开态点击右上角「问题诊断」、进入本地预检与导出 Markdown 期间模型调用次数始终为 `0`、`onConfigureModels`、`BackgroundSettings(REQUEST_NOTIFICATION_PERMISSION)`、`BackgroundSettings(OPEN_APP_DETAILS)` 不可用回退至后台权限页、返回 FAQ 完整还原搜索与展开态、`OpenSession` 打开已验证会话以及 `OpenPlatforms` 跳转平台页（减少动效模式）。
  4. `com.elymbot.android.T03SettingsRoutesUiTest#staleOpenSessionTargetStaysSafeAndNotificationRouteWorksFromNewSettingsPages`
     - 验证失效 `OpenSession` 目标安全停留在诊断页并刷新快照而不跳空白页，以及在新增诊断/设置路由上收到 `PlatformNotificationRouteState` 仍可直达目标会话（保留 `c350d47` 深链）。

## 验证状态（源码核对完成，构建与真机测试待总控执行）

| Checklist 项 | 方法或范围 | 验证级别 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.15 / A08 / A09` | 改动源码、既有调用方签名（`MainActivity.kt`、`QqPlatformUiTest.kt`、`TaskAndUpdateLifecycleTest.kt`）、双语字符串键与反馈 Markdown UTF-8/链接核对 | 本地静态源码与文档核对（按本批约束未执行 Gradle / ADB / 网络 / Git 写操作） | 源码与资源引用一致，现有 `ElymBotApp` / `FaqPage` / `AppSetupPage` 调用方完全向后兼容，无新增硬编码文案或外部副作用。 | `app/src/main/kotlin/com/elymbot/android/ui/ElymBotApp.kt`；`app/src/main/kotlin/com/elymbot/android/ui/ElymBotHelp.kt`；`app/src/androidTest/kotlin/com/elymbot/android/T03SettingsRoutesUiTest.kt` |
| `T03.15 / A08 / A09` | 编译、JVM 单测与 Android 16 独立临时用户仪器测试 | **待总控执行**（共享构建/ADB 槽位释放后运行） | 尚未构建或上机执行；下附推荐命令与回归测试选择器。 | `app/src/androidTest/kotlin/com/elymbot/android/T03SettingsRoutesUiTest.kt`；`app/src/androidTest/kotlin/com/elymbot/android/FaqSettingsTest.kt`；`app/src/androidTest/kotlin/com/elymbot/android/AboutSettingsTest.kt`；`app/src/androidTest/kotlin/com/elymbot/android/PrimaryPageSearchTest.kt` |

### 推荐总控构建与验证命令

1. **离线编译、JVM 路由单测与组装测试包**：
   ```powershell
   .\gradlew.bat :app:testDebugUnitTest :app:compileDebugKotlin :app:compileDebugAndroidTestKotlin :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain --tests com.elymbot.android.ui.NavigationTransitionTest
   ```
2. **Android 16 独立临时用户仪器测试（建议先跑本批新增路由测试，再跑受邻近页面影响的既有回归类）**：
   - 新增正式路由测试：
     - `com.elymbot.android.T03SettingsRoutesUiTest`（4 项）
   - 邻近既有回归测试（验证设置搜索、关于/版本、FAQ 搜索与既有首次配置路径未受破坏）：
     - `com.elymbot.android.FaqSettingsTest`
     - `com.elymbot.android.AboutSettingsTest`
     - `com.elymbot.android.PrimaryPageSearchTest#settingsSearchOnlyShowsMatchingActionAndCloseRestoresBoth`

## 已知限制与边界

- **路由实机验证待跑**：本轮严格遵守禁止 Gradle/ADB/Git 写操作约束，`c350d47` + 本批正式路由接线尚未编译或上机运行。
- **后端真实分享修复由 W05 独立推进**：本批未修改 `AndroidDiagnosticService.kt`、`AndroidDiagnosticExportService.kt` 或任何 `FileProvider` 配置；在 W05 完成真实 provider authority 修复并在真机验证前，不宣称真实系统分享已通过。
- **通知独立入口范围**：本批已通过 `设置 → 后台运行与权限` 接入既有 `AndroidBackgroundSettingsHost`（含新消息通知开关、通知权限、系统通知与两个通知渠道入口）；若后续仍需拆分独立「设置 → 通知」二级入口，待接线验收后再按需单列。

---

## 2026-12-09 追加轮次 · 设置离页 IME 与 FAQ/About 视口

### Android 16 基线结果（视口修复前）

| 范围 | 方法 | 验证级别 | 实际结果 | APK 证据 |
| --- | --- | --- | --- | --- |
| `T03SettingsRoutesUiTest` 与 `DiagnosticsPageTest` | 总控在 Android 16 独立临时 QA 用户运行正式路由类与诊断页类 | 真机仪器测试 | 正式路由 `OK (4 tests)`；诊断页 `OK (9 tests)`。 | App APK 20,355,994 B，SHA-256 `2DC085FEFFE52D04CE2B1A293F48EB6FD54FB5FDA30719311F109D8D914D05C5`；AndroidTest APK 2,819,283 B，SHA-256 `DA390FDDCD5594584B64E2F71444FF7D71EE06A09C485909CF108A339D71A0E3` |
| 邻近 FAQ/About 回归 | 同一 Android 16 仪器批次 | 真机仪器测试 | 两个完整测试类未通过。FAQ 第 52 行 About 项处于视口外；About 第 62 行完整动态版本字符串处于视口外。Neon 复核 FAQ 后续 heading 断言也会在软键盘仍显示时被遮挡；同类 About 完整版本行不可见亦在独立 `1bd40d8` 后台功能 APK 上复现。 | `FaqSettingsTest.kt`；`AboutSettingsTest.kt` |

- 上述 15 项批次中，正式路由与诊断页共 13 项通过；临时 QA 用户已由总控在测试后清理。

### 本轮窄修复

- `ElymBotApp.kt` 在已有 destination key 变化、清除焦点的同步分支调用软件键盘控制器 `hide()`，让设置搜索 IME 随离开设置页面收起。设置搜索状态、页面返回栈与既有导航保持。
- `FaqSettingsTest.kt` 先滚动到精确 About 行，再在同一滚动位置读取 FAQ 与 About 两行 bounds；保留 FAQ 行点击、搜索过滤、后续 heading、模型配置往返、首次配置入口与返回断言。
- `AboutSettingsTest.kt` 保留由 APK versionName、versionCode、releaseChannel 和 debug 构建信息生成的完整版本精确匹配；先确认该字符串节点存在及 MIT 标签可见，再将完整版本行滚入视口并断言显示。短版本、版本行标题、MIT 和 app bar / 系统返回及无搜索 About 重开断言均保留。

### 本轮验证

| 范围 | 命令或操作 | 验证级别 | 实际结果 |
| --- | --- | --- | --- |
| `NavigationTransitionTest` | `:app:testDebugUnitTest --offline --no-daemon --console=plain --tests com.elymbot.android.ui.NavigationTransitionTest` | 定向 JVM 测试 | `BUILD SUCCESSFUL`。 |
| App 与 AndroidTest | `:app:compileDebugKotlin :app:compileDebugAndroidTestKotlin :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | 源集编译与 APK 组装 | `BUILD SUCCESSFUL`，77 项任务；在当前 Shell 临时提供 Android SDK 环境变量后运行，未写入 `local.properties`。 |

- App APK：`app/build/outputs/apk/debug/app-debug.apk`，20,365,158 B，SHA-256 `CC4506C8C3DDD638FF1492F3DC7F1DAD9154E1DFABDCF7274D0F0C0BE0D30D00`。
- AndroidTest APK：`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`，2,824,083 B，SHA-256 `DCB547AC3FAC5599622C75D2DDE8BFE48F6AB721BF73AC55A6B95E115B837031`。
- Android 16 新候选复验待总控执行：`FaqSettingsTest#searchableFaqFiltersAnswersAndModelConfigurationReturnsToFaq`、`AboutSettingsTest#searchableAboutShowsInstalledVersionAndBothBackActionsReturnToSettings`、`T03SettingsRoutesUiTest`（4 项）。本 Worker 未操作 ADB。
---

## 2026-12-09 Android 16 新候选复验与 About 重开边界

| 范围 | 方法 | 验证级别 | 实际结果 |
| --- | --- | --- | --- |
| `T03SettingsRoutesUiTest` | 新 IME 修正候选上的正式路由类 | Android 16 真机临时 QA 用户仪器测试 | `OK (4 tests)`。 |
| `FaqSettingsTest#searchableFaqFiltersAnswersAndModelConfigurationReturnsToFaq` | 新 IME 修正候选上的 FAQ 搜索、模型配置与返回路径 | Android 16 真机临时 QA 用户仪器测试 | 通过，保留 FAQ 搜索、heading、配置模型往返与首次配置路径。 |
| `AboutSettingsTest#searchableAboutShowsInstalledVersionAndBothBackActionsReturnToSettings` | 新 IME 修正候选上的 About 版本与返回路径 | Android 16 真机临时 QA 用户仪器测试 | 首次 About 的精确完整版本显示、MIT 标签和 app bar 返回通过；无搜索 About 第二次打开的实际触摸未完成，失败于旧 `aboutEntry.performClick()`。整批 `5/6`，耗时 34.854 秒。 |

- 本批 App APK：20,365,158 B，SHA-256 `CC4506C8C3DDD638FF1492F3DC7F1DAD9154E1DFABDCF7274D0F0C0BE0D30D00`；AndroidTest APK：2,824,083 B，SHA-256 `DCB547AC3FAC5599622C75D2DDE8BFE48F6AB721BF73AC55A6B95E115B837031`。该 AndroidTest APK 尚不含本轮最后追加的 About 测试夹具调整。
- Neon 复核第二次无搜索 About 行位于 Settings 可滚动区靠近悬浮 dock 的位置；单独的 `performScrollTo()` 与 `assertIsDisplayed()` 不足以证明点击坐标没有被 dock 覆盖。相关测试文件：`app/src/androidTest/kotlin/com/elymbot/android/AboutSettingsTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/FaqSettingsTest.kt`、`app/src/androidTest/kotlin/com/elymbot/android/T03SettingsRoutesUiTest.kt`。
- 本轮仅在 `AboutSettingsTest.kt` 将第二次入口访问改为：定位同时具有滚动动作且包含精确 About matcher 的 Settings 滚动祖先，执行大幅向上真实滑动到底部，等待空闲，再断言 About 行可见并用触摸点击。完整版本和两种返回断言保持。
- 总控已恢复原 Android 用户并删除临时 QA 用户与测试数据。最后这项测试夹具修订的编译与单用例复验待总控释放 Gradle 槽位后执行；本 Worker 未操作 ADB。

---

## 2026-12-09 Android 16 locale 候选正式路由复验

| 范围 | 方法 | 验证级别 | 实际结果 |
| --- | --- | --- | --- |
| FAQ、About 与语言设置 | Android 16 locale/AppCompat 候选上的对应 MainActivity 仪器用例 | 真机仪器测试 | FAQ、About（含精确版本、MIT、第二次 About 触摸打开及系统返回）和两项 `SettingsLanguageUiTest` 均通过。 |
| 正式设置路由 | `T03SettingsRoutesUiTest` 四项 | 真机仪器测试 | 四项均在未过滤设置列表直接点击条目后未进入目标页：后台权限标题两处（原运行记录第 166、240 行）；常见问题标题两处（第 355、492 行）。整批 `4/8`，耗时 `56.03s`。 |

- 本批 App APK：19,366,957 B，SHA-256 `E18B9745D8CE345C71CB6D441DB909EA7F6849A3D25E66621306D71D50718ECD`；AndroidTest APK：2,368,003 B，SHA-256 `2281136146136FAC1A3446696CA3B0FD389B0ED43FE9F1B422BE5ED94F56D12E`。
- 失败点均位于新增语言设置行之后的未过滤设置列表直达路径。前一候选 `58ddddd` 上四项正式路由通过；本批仅定位到列表点击与进入目标标题之间的失败，尚无证据判断为产品导航问题。总控已恢复原 Android 用户并移除临时 QA 用户与测试数据。
- 本轮仅调整 `T03SettingsRoutesUiTest.kt` 的未过滤设置条目夹具：通过精确目标 matcher 定位包含该条目的垂直滚动祖先，`ScrollBy` 滚至其报告的最大偏移并核对实际位置，再断言目标可见并执行真实触摸点击；保留搜索过滤路径。返回设置后，先确认同一设置滚动容器存在，再滚回偏移 `0` 并保留原设置标题断言，以处理 `PrimaryPage` 在滚动时折叠标题的既有行为。
- 本轮 AndroidTest 源集与 APK 组装：`:app:assembleDebugAndroidTest --offline --no-daemon --console=plain`，`BUILD SUCCESSFUL`（28s）。复用了已核对一致的 App APK：19,366,957 B，SHA-256 `E18B9745D8CE345C71CB6D441DB909EA7F6849A3D25E66621306D71D50718ECD`；新 AndroidTest APK：2,984,783 B，SHA-256 `19DF08472E710737F6BABB1336A02D304F69BBB749D2F43A568B990672721586`。
- 当前测试夹具尚未上机复验。定向选择器为 `T03SettingsRoutesUiTest` 四项；相邻回归选择器为 `FaqSettingsTest#searchableFaqFiltersAnswersAndModelConfigurationReturnsToFaq`、`AboutSettingsTest#searchableAboutShowsInstalledVersionAndBothBackActionsReturnToSettings`、`SettingsLanguageUiTest#languageEntrySharesFirstSettingsGroupIsSearchableAndPreservesSettingsAcrossRecreate`、`SettingsLanguageUiTest#selectedEnglishLanguagePersistsAcrossActivityRelaunch`。本 Worker 未操作 ADB。

---

## 2026-12-10 正式路由滚动夹具几何修订

- Neon 只读几何审阅指出：无条件滚至最大偏移时，短可用视口（`H ≤ 389dp`）可能把后台设置项推到 `PrimaryPage` 折叠标题或其上层遮罩下方；`assertIsDisplayed()` 不足以判定行可触摸。FAQ 项位置更低。该判断是基于布局源码与设备规格的风险说明，不代表失败瞬间的实际视口已测得；当时设备视口/遮罩未采集，设备分辨率为 `1080×2400`、`440 dpi`、字体缩放 `1`，方向未记录，仍不能据此确认产品路由缺陷。
- `T03SettingsRoutesUiTest.kt` 现用精确目标行定位非懒加载 Settings 滚动祖先，读取滚动视口裁剪边界、目标行未裁剪位置与尺寸及 `VerticalScrollAxisRange`，计算将行中心置于视口中心的单次偏移并限幅；执行后核对实际滚动值，再断言行可见并执行真实触摸点击。返回顶部与标题断言、搜索过滤路径保留。后台设置标题等待失败时会附带标题节点数量以及可获取的视口、行与滚动范围信息。
- 本轮仅组装 AndroidTest：`:app:assembleDebugAndroidTest --offline --no-daemon --console=plain`，`BUILD SUCCESSFUL`（30s）。复用 App APK：`19,366,957 B` / SHA-256 `E18B9745D8CE345C71CB6D441DB909EA7F6849A3D25E66621306D71D50718ECD`；新 AndroidTest APK：`2,986,565 B` / SHA-256 `9FFE4413D1F604A0276A03C7019E5E92B8F9AA61D73770957F3022E5601F2337`。
- 新夹具待总控在 Android 16 临时用户中复验，目标为 `T03SettingsRoutesUiTest#settingsBackgroundRouteOpensTogglesRefreshesAndReturnsPreservingSettingsSearch` 与 `T03SettingsRoutesUiTest#appSetupOptionalPermissionsSupportSkipFullSettingsRoundTripAndNeverGateCompletion`。本 Worker 未操作 ADB。

---

## 2026-12-10 Android 16 正式设置路由复验

| 选择器 | Android 16 临时用户仪器结果 |
| --- | --- |
| `T03SettingsRoutesUiTest#settingsBackgroundRouteOpensTogglesRefreshesAndReturnsPreservingSettingsSearch` | 过滤后的设置搜索入口及后台设置权限/状态流程通过；第二次未过滤后台设置入口已滚至报告的最大偏移并完成可见行触摸，但 `T03SettingsRoutesUiTest.kt:173` 的后台设置标题等待超时。 |
| `T03SettingsRoutesUiTest#appSetupOptionalPermissionsSupportSkipFullSettingsRoundTripAndNeverGateCompletion` | 首次配置中的可选权限与完整权限页往返通过；后续未过滤后台设置入口滚至最大偏移并完成可见行触摸，但 `T03SettingsRoutesUiTest.kt:250` 的后台设置标题等待超时。 |
| `T03SettingsRoutesUiTest#faqDiagnosticsRouteRestoresFaqStateHandlesAllRepairTargetsAndNeverAutoCallsModel` | 通过。 |
| `T03SettingsRoutesUiTest#staleOpenSessionTargetStaysSafeAndNotificationRouteWorksFromNewSettingsPages` | 通过。 |

- 整批 `2/4` 通过，耗时 `35.082s`。候选为 70fda7a App 与 AndroidTest APK：App `19,366,957 B` / SHA-256 `E18B9745D8CE345C71CB6D441DB909EA7F6849A3D25E66621306D71D50718ECD`；AndroidTest `2,984,783 B` / SHA-256 `19DF08472E710737F6BABB1336A02D304F69BBB749D2F43A568B990672721586`。
- 测后总控已恢复原用户并确认临时用户移除。两项标题等待失败已交只读排查；当前证据仅能确认列表滚动、目标可见和触摸动作均已执行，尚未确定点击后未进入目标页的原因，不据此推断产品导航缺陷。

---

## 2026-12-10 Android 16 正式设置路由几何夹具复验

| 选择器 | Android 16 临时用户仪器结果 |
| --- | --- |
| `T03SettingsRoutesUiTest#settingsBackgroundRouteOpensTogglesRefreshesAndReturnsPreservingSettingsSearch` | 通过；先前未过滤后台设置入口的标题等待失败在几何居中夹具下通过，过滤搜索入口、权限操作、状态刷新与返回断言均保留。 |
| `T03SettingsRoutesUiTest#appSetupOptionalPermissionsSupportSkipFullSettingsRoundTripAndNeverGateCompletion` | 通过；先前首次配置往返通过、未过滤后台设置入口失败的路径现均通过。 |
| `T03SettingsRoutesUiTest#faqDiagnosticsRouteRestoresFaqStateHandlesAllRepairTargetsAndNeverAutoCallsModel` | 通过。 |
| `T03SettingsRoutesUiTest#staleOpenSessionTargetStaysSafeAndNotificationRouteWorksFromNewSettingsPages` | 通过。 |

- 冻结的 70fda7a 候选在 Android 16 返回 `OK (4 tests)`，耗时 `25.898s`。App APK：`19,366,957 B` / SHA-256 `E18B9745D8CE345C71CB6D441DB909EA7F6849A3D25E66621306D71D50718ECD`；AndroidTest APK：`2,986,565 B` / SHA-256 `9FFE4413D1F604A0276A03C7019E5E92B8F9AA61D73770957F3022E5601F2337`。
- 两项先前失败路径与共享滚动夹具的另外两项路由现均通过。测后总控已恢复原 Android 用户并确认临时用户删除。该记录只证明本批四项真机仪器测试通过，不代表用户验收或发布已发生。
