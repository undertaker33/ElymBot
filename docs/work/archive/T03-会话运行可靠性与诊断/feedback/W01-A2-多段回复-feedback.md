# W01 · A2-02 多段回复与 AskUser Feedback

## 实施结果

- `AskUserQuestionToolSource` 保持单条普通回复和单个稳定提交 ID。问题里若在任意位置已有与结构化 `options` 匹配的 A/B/C 或 1/2/3 选项块，完整保留原问题文本，不再追加选项；未发现匹配块时，在同一条问题消息末尾添加无标题的编号列表。匹配同时检查标签顺序与选项文本，兼容详细问题选项和较短结构化选项。
- AskUser 工具描述要求问题直接、只保留必要提问；说明或铺垫先作为独立 `reply` 正文发送。`ReplyToolSource` 只在语义段落独立时拆分普通回复，不按每个换行或段落机械切片。`ContextCompiler` 仅在当前模型工具列表确实包含 AskUserQuestion 时注入简短的执行顺序提示。已核对 Runtime 按模型工具调用顺序执行；AskUserQuestion 进入等待后会闭合同批后续调用，因此说明正文须排在 AskUser 之前。
- 修复 App 仪器测试夹具：`seedRunningTurn` 为每个会话创建唯一 checkpoint ID；所有测试 scope 在关闭 Room 前等待 `cancelAndJoin`；延迟回复集成测试改为从 JSONL 权威历史断言用户消息数量，避免读取可能尚未同步的 Room 派生行。
- 修正跨新回合收据测试的初始化顺序：先完成 repository 恢复，再插入新的 RUNNING 回合与当前 APP pending 回复，避免首次调用会话流时把没有 ActiveExecution 的测试回合按恢复规则中断并取消。
- 修正 AskUser 聊天 UI 的文本断言：CommonMark 将题干段落与编号列表渲染为不同块，语义文本含额外空行；现在验证同一个可见文本节点包含问题和两个选项，并保留单消息断言。

改动文件：

- `core/src/main/kotlin/com/elymbot/core/tool/AskUserQuestionToolSource.kt`
- `core/src/main/kotlin/com/elymbot/core/tool/ReplyToolSource.kt`
- `core/src/main/kotlin/com/elymbot/core/context/ContextCompiler.kt`
- `core/src/test/kotlin/com/elymbot/core/tool/AskUserQuestionToolSourceTest.kt`
- `core/src/test/kotlin/com/elymbot/core/tool/ReplyToolSourceTest.kt`
- `core/src/test/kotlin/com/elymbot/core/context/ContextCompilerTest.kt`
- `app/src/androidTest/kotlin/com/elymbot/android/ReplyHostIntegrationTest.kt`
- `app/src/androidTest/kotlin/com/elymbot/android/session/RoomReplySubmitterTest.kt`
- `app/src/androidTest/kotlin/com/elymbot/android/AskUserChatUiTest.kt`

## 验证

| 范围 | 方法或命令 | 环境 | 结果 | 证据 |
| --- | --- | --- | --- | --- |
| Core AskUser、Reply 与 ContextCompiler 定向回归 | `gradlew.bat :core:test --tests com.elymbot.core.tool.AskUserQuestionToolSourceTest --tests com.elymbot.core.tool.ReplyToolSourceTest --tests com.elymbot.core.context.ContextCompilerTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；Windows Core JVM | `BUILD SUCCESSFUL`，53/53：AskUser 7、Reply 11、ContextCompiler 35；0 失败、0 错误、0 跳过。首次将较长规则放入全局系统提示后，4 项小窗口回归超限；改为仅工具可用时注入简短提示后复跑通过，未放宽上下文预算。 | 三个 Core 测试类 |
| 修改文件空白检查 | `git diff --check -- core/src/main/kotlin/com/elymbot/core/tool/AskUserQuestionToolSource.kt core/src/main/kotlin/com/elymbot/core/tool/ReplyToolSource.kt core/src/main/kotlin/com/elymbot/core/context/ContextCompiler.kt core/src/test/kotlin/com/elymbot/core/tool/AskUserQuestionToolSourceTest.kt core/src/test/kotlin/com/elymbot/core/tool/ReplyToolSourceTest.kt core/src/test/kotlin/com/elymbot/core/context/ContextCompilerTest.kt app/src/androidTest/kotlin/com/elymbot/android/ReplyHostIntegrationTest.kt app/src/androidTest/kotlin/com/elymbot/android/session/RoomReplySubmitterTest.kt app/src/androidTest/kotlin/com/elymbot/android/AskUserChatUiTest.kt` | Windows 工作树 | 通过，无空白错误。 | 本节所列九个源码与测试文件 |
| App 仪器联测首轮 | `RoomReplySubmitterTest` 全类 + `ReplyHostIntegrationTest#oneDelayedReplyReleasesAtItsDeadlineWithoutAnotherModelOrUserWrite`；AskUser UI 定向测试及控制用例 | Android 16 真机集成联测，由总控执行 | Reply / Room 批次 18/19 通过；AskUser 控制批次 12/13 通过。前一批唯一失败为 `newTurnHidesCancelledAppReceiptFromInterruptedPreviousTurnAndKeepsOtherStates`：首次会话读取初始化 repository 时，恢复逻辑正确中断尚无 ActiveExecution 的新回合并取消 APP pending，夹具却预期它仍待投递；现改为先初始化再插入新回合。后一批唯一失败为 `normalRunningStaysStopOnlyWhileAskUserShowsLeftStopRightSendAndBlankGuard`：精确比较原始换行与 CommonMark 渲染空行不符；现改为断言同一个气泡语义节点包含问题及两项选项。以上两项修复尚待总控复跑。 | 对应 Android 测试选择器；Room / Chat UI 测试文件 |

建议总控执行的定向测试选择器：

- `com.elymbot.android.session.RoomReplySubmitterTest#outputAndExecutionLimitFailuresUseDedicatedUiIssues`
- `com.elymbot.android.session.RoomReplySubmitterTest#submissionsAreAtomicIdempotentAndHistoryWaitsForTheGate`
- `com.elymbot.android.session.RoomReplySubmitterTest#laterMessagesUseLengthAndSuggestedPauseWithOneScheduleForEveryTarget`
- `com.elymbot.android.session.RoomReplySubmitterTest#newTurnHidesCancelledAppReceiptFromInterruptedPreviousTurnAndKeepsOtherStates`
- `com.elymbot.android.ReplyHostIntegrationTest#oneDelayedReplyReleasesAtItsDeadlineWithoutAnotherModelOrUserWrite`
- `com.elymbot.android.AskUserChatUiTest#normalRunningStaysStopOnlyWhileAskUserShowsLeftStopRightSendAndBlankGuard`

## 2026-12-12 · AskUser 与回执集成复验

- 总控在 Android 16 / API 36 隔离用户、普通 Debug App 候选上复跑。App SHA-256：`747E97EC00AAFE837E9DA25CEF1777794F79C36C2369FEA7BFC352AEDFEA3546`；AndroidTest SHA-256：`89B275F5655F017FEF7C4434F4181A5B575055881DEDE078DC4464DAE7F1B442`。
- `reply-int2.log` 的 AndroidJUnitRunner 为 `OK (3 tests)`：`RoomReplySubmitterTest#newTurnHidesCancelledAppReceiptFromInterruptedPreviousTurnAndKeepsOtherStates`、`AskUserChatUiTest#normalRunningStaysStopOnlyWhileAskUserShowsLeftStopRightSendAndBlankGuard`、`ChatMarkdownUiTest#longPressCopiesOriginalMarkdownFromRenderedBubble` 均通过。AskUser 问题与选项保持同一气泡，Room 回执投影复验通过，渲染气泡长按后可复制原文。
- 脚本模型/仪器夹具证据，不代表真实 LLM 或正式聊天页的完整验收；此前 `controls-int1.log` 与 `delivery-int1.log` 的失败作为首轮历史记录保留，以上复验只覆盖其中对应的 AskUser UI 和 Room 回执选择器。
