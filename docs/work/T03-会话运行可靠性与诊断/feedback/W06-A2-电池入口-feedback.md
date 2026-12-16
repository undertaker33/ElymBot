# W06 · A2-01 应用电池入口

## 改动

设置页、首次引导和诊断修复统一使用 `OPEN_APP_BATTERY`。AndroidBackgroundSettingsHost 使用当前安装包名生成 `package:` URI，优先解析 `android.settings.VIEW_ADVANCED_POWER_USAGE_DETAIL`，无可用处理器时回退到同一应用的系统详情。两者均不可用时沿用不可用提示。保留系统返回回调和恢复前台刷新，厂商自启动与子进程限制状态不作推断。

## 验证

在基线 `13a2259` 的 Android Debug 工作树执行 `./gradlew :app:testDebugUnitTest --tests '*AndroidBackgroundSettingsHostTest' --tests '*DiagnosticSnapshotProjectionTest'` 对应两组测试，共 10 项通过。同批聊天用例的首轮失败及修复见聊天渲染反馈。通过 `:app:compileDebugAndroidTestKotlin` 编译 BackgroundSettingsUiTest、T03SettingsRoutesUiTest 和 DiagnosticsPageTest。

总控提供 Android 16 Flyme 的目标 Intent 探测结果。本次页面工作树未操作设备。待在设置或诊断页点电池优化，核对本应用电池详情，返回核对系统状态刷新。无详情入口机型的回退仅静态核对。

执行 `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -PelymbotReleaseChannel=alpha`，Alpha Debug 0.2.0-alpha.2-debug（3）与配套仪器 APK 构建通过，设备执行交总控。

## A2-01 返回刷新返工

总控在 Android 16 临时用户中从后台运行与权限进入本应用系统详情，停留期间通过 ADB 将调试包加入电池优化白名单。结果回调和恢复前台均触发刷新，两次仍读到受优化限制，稍后手动刷新才读到已忽略。

总控延长停留复验，启动后约 68 毫秒收到恢复回调，系统详情仍在前台。随后五次定时重读均早于真实返回。启动约 11.4 秒后窗口重新获焦，系统已报告忽略优化，页面仍显示受限。

保留原有结果回调和生命周期刷新。仅在成功启动电池设置、窗口失焦后重新获焦且页面仍为当前页时，额外静默刷新一次。已移除临时探针和定时重读。新增 BackgroundSettingsUiTest 的提前恢复场景，覆盖获焦后状态变化和后续无关焦点切换。此阶段待总控仪器复验和真机双向复验，结果见下文。

## 2026-12-13 · API 36 焦点与真机复验

- 复审页面实现未发现探针或轮询：正式页面通过 `LocalWindowInfo.isWindowFocused` 的状态流观察窗口焦点；只有成功启动电池设置后经历失焦、重新获焦且页面仍为当前页，才额外静默刷新一次。原有 Activity Result 与生命周期恢复刷新保留。
- `BackgroundSettingsUiTest#rendersSnapshotFieldsLaunchesOnlyOnClickAndRefreshesOnResume` 与 `#batteryReturnRefreshesOnceWhenFocusReturnsAfterEarlyResume` 在最新 Android 16 仪器轮次 `focus2` 均通过。提前收到 `RESUMED` 时不提前消费等待焦点状态；焦点恢复后读取新系统状态并只额外刷新一次，后续无关焦点变化不重复刷新。后者使用测试 `WindowInfo` 控制焦点序列，不是产品探针。
- Android 16 API 36 真机从正式 App「后台运行与权限 → 电池优化」打开本应用系统详情。停留约 8 秒后，通过 ADB 将调试包加入 Device Idle 白名单并返回，页面自动显示已忽略电池优化，无需手动刷新。再次打开并停留约 6 秒后移除白名单，返回页面自动显示仍受电池优化限制，同样无需手动刷新。结束后已恢复测试前的白名单状态。
- 隔离用户的系统详情单选按钮点按未能改变状态，因此系统状态通过 ADB 切换；本轮证明了正式 App 入口、系统返回后的实际状态刷新和两个方向的状态映射，不证明用户手动点选系统单选按钮的效果。焦点等待期间离开页面或取消系统操作的独立真机情形未单独执行；代码在页面不再是当前页时会清除等待状态。
