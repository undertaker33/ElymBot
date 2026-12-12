# W06 · A2-01 应用电池入口

## 改动

设置页、首次引导和诊断修复统一使用 `OPEN_APP_BATTERY`。AndroidBackgroundSettingsHost 使用当前安装包名生成 `package:` URI，优先解析 `android.settings.VIEW_ADVANCED_POWER_USAGE_DETAIL`，无可用处理器时回退到同一应用的系统详情。两者均不可用时沿用不可用提示。保留系统返回回调和恢复前台刷新，厂商自启动与子进程限制状态不作推断。

## 验证

在基线 `13a2259` 的 Android Debug 工作树执行 `./gradlew :app:testDebugUnitTest --tests '*AndroidBackgroundSettingsHostTest' --tests '*DiagnosticSnapshotProjectionTest'` 对应两组测试，共 10 项通过。同批聊天用例的首轮失败及修复见聊天渲染反馈。通过 `:app:compileDebugAndroidTestKotlin` 编译 BackgroundSettingsUiTest、T03SettingsRoutesUiTest 和 DiagnosticsPageTest。

总控提供 Android 16 Flyme 的目标 Intent 探测结果。本次页面工作树未操作设备。待在设置或诊断页点电池优化，核对本应用电池详情，返回核对系统状态刷新。无详情入口机型的回退仅静态核对。

执行 `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -PelymbotReleaseChannel=alpha`，Alpha Debug 0.2.0-alpha.2-debug（3）与配套仪器 APK 构建通过，设备执行交总控。
