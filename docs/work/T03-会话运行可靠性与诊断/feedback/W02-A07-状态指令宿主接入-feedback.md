# W02 A07 状态指令宿主接入 Feedback

## 实现

- Core `CommandNames` 增加可选 `status` 名称和 `CommandAction.Status`。默认 `CommandNames()` 不识别 `/status`，App 通过现有命令名称设置提供默认名及自定义别名；缺参数可执行，多余参数按既有无效指令回执处理。
- App `send` 的 `/status` 路由在会话历史恢复锁和轮次执行路径之外完成只读查询。它仍检查会话存在及无平台路由绑定，并只追加现有内存命令回执；不创建 Turn、不调用 Agent、不写 JSONL 或 Room 聊天记录。
- 状态只在当前 Room RUNNING Turn 与活动执行的完整 execution key 相符时采用活动快照，并报告空闲、运行、暂停、等待回答及短暂停止/收尾/恢复状态。活动轮次使用其 RunSnapshot 中的模型和人格；空闲时读取当前文本模型分配及会话人格。检查点来自当前 Room 锚点。
- 上下文使用同一 App 图中的 `ContextCompiler.inspectContext`，范围截至会话 `nextTurnSequence`，不调用模型、不提交摘要。回执显示本地估算来源、当前编译器输入预算、压缩触发/目标、已提交摘要覆盖及当前检查点。
- App 状态别名不进入平台默认名称或平台自定义名称回退；平台既有五种命令解析及权限保持原样。若存量命令别名已占用 `status`，既有别名保留，状态别名暂不参与解析；现有名称保存逻辑继续拒绝重复别名。

## 变更文件

- `core/src/main/kotlin/com/elymbot/core/contract/CommandContracts.kt`
- `core/src/main/kotlin/com/elymbot/core/command/DefaultSlashCommandParser.kt`
- `core/src/test/kotlin/com/elymbot/core/command/DefaultSlashCommandParserTest.kt`
- `app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`
- `app/src/main/kotlin/com/elymbot/android/session/CommandTextProvider.kt`
- `app/src/main/kotlin/com/elymbot/android/ElymBotApplication.kt`
- `app/src/main/kotlin/com/elymbot/android/ui/ElymBotUiService.kt`
- `app/src/main/kotlin/com/elymbot/android/ui/ElymBotSettings.kt`
- `app/src/main/res/values/elymbot_ui_strings.xml`
- `app/src/main/res/values-en/elymbot_ui_strings.xml`
- `app/src/androidTest/kotlin/com/elymbot/android/session/AppStatusCommandIntegrationTest.kt`

## 验证

| 检查 | 操作或 selector | 结果 |
| --- | --- | --- |
| Core 指令解析 | `:core:test --tests 'com.elymbot.core.command.DefaultSlashCommandParserTest.parsesOnlyConfiguredStatusNameWithoutArguments' --offline --no-daemon --console=plain` | PASS，56 秒 |
| App 编译 | `:app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | App `assembleDebug` 成功。AndroidTest 首轮因新测试源文件在手工空白清理时误删行尾字符而失败；第一次修复后，仪器测试编译仍因三处历史属性误成 `.textt` 失败。再次精确修复后 APK 构建成功。产品源码未受影响。 |
| AndroidTest APK | `:app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | PASS，1 分 8 秒；仪器测试已编译，尚未在设备执行。 |
| Android 16 仪器测试 selector | `AppStatusCommandIntegrationTest#statusCommandUsesAppHostSnapshotAndDoesNotCallModelOrWriteHistory` | 未由本 worker 执行；本次无 ADB。 |
| XML 与 whitespace | 解析中英文资源 XML；检查 tracked diff 及新文件末尾空白、LF | PASS，无尾随空白，文件以 LF 结束。 |

| APK | 字节数 | SHA-256 |
| --- | ---: | --- |
| `app/build/outputs/apk/debug/app-debug.apk` | 19,412,849 | `B28461EEE2502CFC8C3A07C9F980C5858957A0289C4DD06C654EC0CE499F36F3` |
| `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` | 2,441,091 | `ACC6E7994D3B210E9F6EB87717D6A4B96774E5F5B94F7775D45B781C9A2B8CA6` |

## 限制

App 当前 `ContextCompiler` 使用 `DefaultModelContextBudgetProvider`，该 Provider 对所有模型返回默认预算。状态回执显示的是当前编译器的输入预算：256,000 总窗口、48,000 输出预留、208,000 输入预算及触发线、96,000 回落目标；它不声称是模型服务商报告的小窗口上限。按模型收紧预算仍需后续 A07 Core/模型预算工作。

该本地估算不联系模型、不写摘要。当前 API 以已持久化历史和摘要估算，不含运行中尚未持久化的工具批次或工具 Schema；回执明确标为本地估算。Android 16 设备验收结果见下节。

## Android 16 定向验证

| selector | 结果 |
| --- | --- |
| `AppStatusCommandIntegrationTest#statusCommandUsesAppHostSnapshotAndDoesNotCallModelOrWriteHistory` | PASS，Android 16，`OK (1 test)`，2.797 秒；使用上表中完全匹配的 App 与 AndroidTest APK fingerprints。 |

真机验证结束后已切回原用户，并确认临时测试用户已删除。此项未覆盖真实模型请求、QQ 命令或 App 界面的状态卡片。

## 2026-12-15 · 上下文预算展示宿主投影

- App 将同一个 `ModelContextBudgetProvider` 交给上下文编译器和配置投影。配置随当前文本模型选择更新，未选择文本模型或预算不可用时无预算快照。读取不发起模型请求。
- 当前默认 Provider 对未知模型使用默认预算，窗口 256,000、工作预留 48,000、有效输入及触发线 208,000、回落目标 96,000。项目现有模型配置没有服务商窗口元数据，展示不推断模型上限。
- 新增 `ContextBudgetProjectionTest`，覆盖注入小窗口、默认预算、未选择模型及预算不可用。定向测试结果由总控统一核验。

独立 Hydrogen 预算审查通过。最终 App JVM 的 `ContextBudgetProjectionTest` 4/4 通过，魅族 API 36 隔离用户的 `ContextBudgetSectionTest` 1/1 通过。设备批次共 10/10，临时用户和数据已清理。Debug SHA-256 为 `E2BA941914617B0133FD8A19B19BB36237066E168233B44895CB12ACEF1F01BA`，AndroidTest SHA-256 为 `964498B20C5BD3A11F70534821B944CC72408C622C024E087A9FF363A697F37F`。
