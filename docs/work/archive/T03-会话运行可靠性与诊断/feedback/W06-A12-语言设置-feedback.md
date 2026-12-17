# W06 · A12 语言设置界面 Feedback

## 实际结果

### 改动文件（仅限本切片授权范围）

- `app/src/main/kotlin/com/elymbot/android/ui/ElymBotSettings.kt`
- `app/src/main/res/values/elymbot_language_settings_strings.xml`（新建）
- `app/src/main/res/values-en/elymbot_language_settings_strings.xml`（新建）
- `app/src/androidTest/kotlin/com/elymbot/android/SettingsLanguageUiTest.kt`（新建）
- `docs/work/T03-会话运行可靠性与诊断/feedback/W06-A12-语言设置-feedback.md`（新建）

未触碰 `ElymBotApp.kt`、`MainActivity.kt`、`AndroidManifest.xml`、Gradle 配置、版本字段、其他 Feedback 文件或独立工作树；未执行 Git 写入、Gradle 构建、ADB 操作或网络请求。

### 关键实现决定

- **设置页分组与入口**：在 `SettingsPage` 首个分组的「外观」「动画效果」之后新增「语言」行，不新增额外分组；复用现有矢量图标 `R.drawable.elym_chat` 与现有 `SettingsEntry` 列表，自动纳入 `PrimaryPage` 既有搜索过滤（按标题「语言」/「Language」匹配），右侧以简洁 `valueLabel` 展示当前语言模式。
- **双语资源与语言原生名**：
  - `app/src/main/res/values/elymbot_language_settings_strings.xml` 定义 `elym_language`（`语言`）、`elym_language_system`（`跟随系统`）以及标记 `translatable="false"` 的原生名 `elym_language_zh_cn`（`简体中文`）与 `elym_language_en`（`English`）。
  - `app/src/main/res/values-en/elymbot_language_settings_strings.xml` 定义 `elym_language`（`Language`）与 `elym_language_system`（`Follow system`），保持 `values-en/` 纯英文无中文字符，原生名按 Android 默认资源回退机制在双语界面一致展示。
- **底部暖色单选弹层与真实状态读取**：
  - 复用 `ElymBotSettings.kt` 中与「外观」「动画效果」一致的暖色 `Sheet` + `selectableGroup` + `Role.RadioButton` 模式，无任何说明性小字或伪造成功提示。
  - 按冻结平台契约从 `com.elymbot.android` 导入 `AppLanguageMode`（`SYSTEM`、`SIMPLIFIED_CHINESE`、`ENGLISH`）、`currentAppLanguageMode()` 与 `setAppLanguageMode(mode: AppLanguageMode)`，保持 `SettingsPage` 签名向后兼容。
  - 通过 `LocalConfiguration.current`（含 `configuration.locales.toLanguageTags()`）、`LifecycleResumeEffect` 以及行点击/选择后的刷新计数重新读取真实 `currentAppLanguageMode()`，响应 Activity 配置更新与切回前台，不以本地假状态覆盖平台结果。
  - 选择项点击时先关闭弹层（`languageOpen = false`），仅当 `mode != languageMode` 时才调用 `setAppLanguageMode(mode)`，避免重复写入未变更选项。
- **正式入口 UI 仪器测试（`SettingsLanguageUiTest.kt`）**：
  - 使用 `createEmptyComposeRule()` + `ActivityScenario.launch(MainActivity::class.java)` 从正式 `MainActivity` 进入设置页，全程读取真实应用资源（`createConfigurationContext` + `Resources.getSystem().configuration.locales` + `activity.getString`），不硬编码文案，不涉及外部账号或系统权限界面。
  - 覆盖首分组顺序与 `0.dp..2.dp` 相邻性、设置页搜索过滤与关闭恢复、选择当前项关闭弹层且不触发重建、简中 ↔ 英文双向切换触发真实 `Activity` 重建并保留 `Page.Settings` 目标页、切换回「跟随系统」及跨重启（relaunch）持久化，并在正常结束与 `finally` 中安全恢复测试前语言模式。
  - 对可滚动容器内的设置行与弹层单选项均先调用 `performScrollTo()`，并在重建窗口期对 `fetchSemanticsNodes()` 捕短暂无 Compose 根节点状态，适配小窗口与真实重建时序。

### 精确 UI 选择器清单（供集成与复验对照）

| 目标控件 | Compose 语义选择器 | 说明 |
| --- | --- | --- |
| 底部导航「设置」页签 | `hasText(settingsTitle) and hasClickAction()` | `settingsTitle` 取 `R.string.elym_settings` |
| 设置页标题 | `hasText(settingsTitle) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)` | 重建后校验仍停留在设置页 |
| 设置行（通用） | `hasText(title) and hasClickAction() and !hasSetTextAction()` | 排除搜索输入框，匹配「外观」「动画效果」「语言」等行 |
| 语言设置行（含右侧当前值） | `hasText(languageTitle) and hasText(valueLabel) and hasClickAction() and !hasSetTextAction()` | 校验合并语义节点同时含标题与右侧模式文案 |
| 设置页搜索触发 / 输入 / 关闭 | `onNodeWithContentDescription(search)` / `hasContentDescription(search) and hasSetTextAction()` / `onNodeWithContentDescription(closeSearch)` | `R.string.elym_search` / `R.string.elym_close_search` |
| 底部弹层语言单选项 | `hasText(optionLabel) and isSelectable()` | `isSelectable()` 仅匹配弹层内 `Role.RadioButton` 行，不与背后设置行 `valueLabel` 冲突 |

## 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.15` / `A12` | 静态核对：严格无 BOM UTF-8 解码、XML 解析、双语键与 `values-en/` 零 CJK 校验、源码字符串键引用对照与冻结 API 签名核对 | Windows PowerShell 5.1（只读检查） | **通过**：本次新建/修改的 5 份文件均为严格 UTF-8（无 BOM），XML 解析合法，`values-en/elymbot_language_settings_strings.xml` 零中文与全角字符，源码仅引用已定义资源与冻结 `com.elymbot.android` 契约 | [ElymBotSettings.kt](../../../../../app/src/main/kotlin/com/elymbot/android/ui/ElymBotSettings.kt) · [elymbot_language_settings_strings.xml](../../../../../app/src/main/res/values/elymbot_language_settings_strings.xml) · [values-en/elymbot_language_settings_strings.xml](../../../../../app/src/main/res/values-en/elymbot_language_settings_strings.xml) · [SettingsLanguageUiTest.kt](../../../../../app/src/androidTest/kotlin/com/elymbot/android/SettingsLanguageUiTest.kt) |
| `T03.15` / `A12` | 构建与真机仪器测试（`:app:compileDebugAndroidTestKotlin` / `SettingsLanguageUiTest`） | 未执行（本切片禁止构建、ADB 与 Git 写入） | **待总控集成后执行** | [SettingsLanguageUiTest.kt](../../../../../app/src/androidTest/kotlin/com/elymbot/android/SettingsLanguageUiTest.kt) |

## 限制与待验

- **平台侧契约静态核对已对齐，仍待编译验证**：已核对工作树中同包 `app/src/main/kotlin/com/elymbot/android/AppLanguageMode.kt` 的 `internal enum class AppLanguageMode { SYSTEM, SIMPLIFIED_CHINESE, ENGLISH }`、`internal fun currentAppLanguageMode(): AppLanguageMode` 与 `internal fun setAppLanguageMode(mode: AppLanguageMode)` 签名与本切片引用完全一致；因本切片禁止构建，编译联调交由总控执行。
- **未执行编译与设备验证**：按分工约束本切片未运行 Gradle 构建、单元测试、仪器测试或 ADB 操作；总控集成后需在隔离 QA 临时用户或安全恢复环境下运行 `SettingsLanguageUiTest` 以及既有 `PrimaryPageSearchTest` / `AppearanceSettingsTest` 复验真实重建、小窗口滚动、重启持久化与无回归（特别关注 `PrimaryPageSearchTest.settingsSearchOnlyShowsMatchingActionAndCloseRestoresBoth` 在较小屏幕高度下新增一行后的滚动余量）。
- **原生名回退键审计提示**：`elym_language_zh_cn`（`简体中文`）与 `elym_language_en`（`English`）在默认资源标记了 `translatable="false"` 而不写入 `values-en/`，以符合 Android 本地化规范与 `values-en/` 单语言约束；若沿用早期未过滤 `translatable="false"` 的脚本统计 `miss_trans`，需将原生名排除。
