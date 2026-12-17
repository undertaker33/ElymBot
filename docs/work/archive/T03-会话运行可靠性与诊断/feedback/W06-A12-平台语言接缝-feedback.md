# W06 · A12 应用语言平台接缝 Feedback

## 2026-12-09 · 应用语言平台实现

### 基线

- 平台实现起于 `e99c8fe`。总控在任何 Gradle 验证前将 detached baseline 推进到 `58ddddd`，并保留 W02 Room12 与两份语言设置 overlay；后续验证结果按实际获准构建时的基线和文件组合记录。

### 实际改动

- 增加 `AppLanguageMode` 和同包级 internal 入口 `currentAppLanguageMode()` / `setAppLanguageMode(mode)`，供设置页读取和更改应用语言。模式固定为 `SYSTEM`（空 locale list）、`SIMPLIFIED_CHINESE`（`zh-CN`）和 `ENGLISH`（`en`）；选择通过 `AppCompatDelegate.setApplicationLocales` 应用，语言列表读取自 AppCompat 当前覆盖，不额外维护偏好项。
- AppCompat 通过版本目录 `1.7.0` 加入 App 模块。`MainActivity` 改为 `AppCompatActivity`，保留启动页安装顺序、Compose content、edge-to-edge、通知路由的 `onCreate`/`onNewIntent` 与 saved-state 处理。
- Manifest 声明 `en` 与 `zh-CN` locale config，并登记 AppCompat `AppLocalesMetadataHolderService` 的 `autoStoreLocales=true` 元数据，供 API 26–32 存储应用语言；Activity 与启动页转入 AppCompat 兼容主题。
- 新增 helper JVM 单元测试，覆盖 locale tag、三种模式映射和未知 locale 回退。
- 英语资源覆盖证据保持在 [A12 英语资源核对与补齐 Feedback](W06-A12-英语资源核对与补齐-feedback.md)，本反馈仅记录平台接缝。

### 改动文件

- `gradle/libs.versions.toml`
- `app/build.gradle.kts`
- `app/src/main/AndroidManifest.xml`
- `app/src/main/res/values/splash.xml`
- `app/src/main/res/xml/elymbot_locales.xml`
- `app/src/main/kotlin/com/elymbot/android/MainActivity.kt`
- `app/src/main/kotlin/com/elymbot/android/AppLanguageMode.kt`
- `app/src/test/kotlin/com/elymbot/android/AppLanguageModeTest.kt`
- `docs/work/T03-会话运行可靠性与诊断/feedback/W06-A12-平台语言接缝-feedback.md`

### 验证

| 检查项 | 方法 | 类别 | 结果 |
| --- | --- | --- | --- |
| 新增和修改的 Manifest、主题、locale config XML | PowerShell `[xml]` 解析三个 XML 文件 | 静态检查 | 3 个文件均解析通过 |
| 补丁空白 | `git diff --check` | 静态检查 | 通过 |
| AppCompat locale API 与自动存储 metadata | 检查本地缓存的 AppCompat 1.7.0 / AndroidX Core 源码中实际 API 声明 | 依赖 API 静态核对 | 找到 `AppCompatDelegate.getApplicationLocales()` / `setApplicationLocales()`、`LocaleListCompat` 的空列表/语言 tag API，以及 `AppLocalesMetadataHolderService` 的 `autoStoreLocales` metadata 入口 |
| 版本目录 TOML 解析 | `py -c "import tomllib; tomllib.load(open('gradle/libs.versions.toml', 'rb'))"` | 静态检查 | 未能运行：当前 Python 无法加载标准库 `encodings`；不代表 TOML 内容解析失败 |
| `AppLanguageModeTest` 与 App 源集编译 | Gradle | 自动化测试 / 编译 | 结果见下方 Gradle 验证 |

### Gradle 验证（验证基线 `58ddddd`）

- 环境：Gradle Wrapper 9.9.1 / Windows 11；`ANDROID_HOME` 与 `ANDROID_SDK_ROOT` 在命令进程内指向已安装 Android SDK。
- 首次离线运行 `:app:testDebugUnitTest --tests com.elymbot.android.AppLanguageModeTest --offline --no-daemon --console=plain` 在 `:app:processDebugNavigationResources` 阶段失败，测试未启动；缺少缓存的 `emoji2-views-helper:1.4.0`、`lifecycle-viewmodel:2.11.0` 和 `lifecycle-livedata:2.11.0`。获总控授权后，使用项目配置仓库在线解析依赖重跑，未改变版本或仓库配置。
- 定向 JVM 测试命令：`.\gradlew.bat :app:testDebugUnitTest --tests com.elymbot.android.AppLanguageModeTest --no-daemon --console=plain`。结果 `BUILD SUCCESSFUL`（1m44s）；JUnit XML 为 `tests=3, failures=0, errors=0, skipped=0`。
- APK 组装命令：`.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --no-daemon --console=plain`。结果 `BUILD SUCCESSFUL`（1m35s，77 actionable tasks）。产物身份：

| 产物 | 字节数 | SHA-256 |
| --- | ---: | --- |
| `app-debug.apk` | 19,160,965 | `6E08E01C188F2EF08F02067A151B7D0358B006586F7837CF913A4F94AEE3E7DC` |
| `app-debug-androidTest.apk` | 2,299,391 | `71EBE0D14322AA7E84E003CE939034C3D382062B8FE55E6E2CCBEB98E911FFCE` |

- AndroidTest Kotlin 编译给新 `SettingsLanguageUiTest.kt:162:21` 一条非阻塞警告：`Condition is always 'true'.`；本反馈未修改该 UI 文件。
- 本次 Gradle worker 仅组装 AndroidTest APK，未自行运行仪器测试或 ADB；后续总控 Android 16 实测见下节。

### Android 16 真机追加验收（总控执行）

- 总控使用本节所列 Debug / AndroidTest APK 在 Android 16 的独立临时用户运行，AndroidJUnitRunner 返回 `OK (5 tests)`，耗时 `29.811s`。执行后已恢复原用户、删除临时用户并确认测试数据清除。
- 设置语言入口、分组、搜索及重建保持：
  - `com.elymbot.android.SettingsLanguageUiTest#languageEntrySharesFirstSettingsGroupIsSearchableAndPreservesSettingsAcrossRecreate`
  - `com.elymbot.android.SettingsLanguageUiTest#selectedEnglishLanguagePersistsAcrossActivityRelaunch`
- AppCompatActivity 改动后的通知路由：
  - `com.elymbot.android.runtime.background.PlatformNotificationActivityRouteTest#coldStartFromLegalNotificationIntentConsumesRealRoomSessionRoute`
  - `com.elymbot.android.runtime.background.PlatformNotificationActivityRouteTest#warmNotificationPendingIntentReachesExistingActivityThroughOnNewIntent`
  - `com.elymbot.android.runtime.background.PlatformNotificationActivityRouteTest#malformedNotificationIntentDoesNotCreateOrConsumeANavigationRoute`
- 设备测试使用的 APK 身份为上表记录的 `app-debug.apk` 与 `app-debug-androidTest.apk`。

### 限制与待验

- 尚未验证 API 26–32 的自动语言存储及通过 Android 系统「应用语言」界面切换；Android 16 App 内选择、Activity 重建与重新启动的实测结果见上节。
- 非 Activity 资源读取当前仍使用原有 context：`PlatformMessageNotificationHost` 的通知正文/条数及通知渠道文案、`PlatformForegroundService` 的前台服务渠道/通知文案、`AndroidCommandTextProvider` 的命令回复、`ElymBotSessionService` 的空会话/图片标题。API 26–32 切换应用语言后，若这些文案也需随应用语言变化，应由各自文件负责人评估并在读取前使用 `ContextCompat.getContextForLanguage(context)`。当前反馈未修改这些共享服务。
- 通知渠道目前只在渠道不存在时创建；已存在渠道的系统名称和说明不会由此接缝自动刷新。
