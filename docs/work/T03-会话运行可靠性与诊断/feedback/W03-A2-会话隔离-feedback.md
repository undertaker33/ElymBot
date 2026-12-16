# W03 A2-08/10 · 会话隔离与 AskUser Feedback

## 实际改动

- 在 `AppTurnControlIntegrationTest` 增加 `appAskUserAnswersAndConcurrentSessionsStayIsolatedOnTheRealHost`。测试通过正式 `ElymBotSessionService`、`ReActAgentRuntime`、Room、JSONL 历史和脚本 `ModelGateway` 运行宿主链路。
- 用例先让主会话 A 发出带三个选项的 AskUser，再让会话 B 以 `2` 开始自己的 Turn，并在模型边界等待。断言 A 仍处于等待且没有被 B 的输入回答；B 完成期间 A 的 Turn 仍为 RUNNING。B 忙碌时同会话第二次发送被拒绝，B 不产生第二个 Turn。随后 A 以选项编号和自由文本各回答一次，两个 `ANSWER` 控制均绑定 A 原有的 execution、attempt 和 turn sequence，A 只保留一个 Turn。用例检查两个会话各自的最终回复进入 JSONL。
- 同一选择器还尝试从 B 调用 Steering，预期因 B 没有活动 Turn 而收到 `Busy`，A 的 AskUser 等待保持不变。
- 增加 `appLateAnswerAfterStopDoesNotResumeTheStoppedTurn`。主会话等待 AskUser 时停止原 Turn，再发送迟到文本。判据为原 Turn 保持 `STOPPED`、不生成 `ANSWER` 控制；迟到文本只进入新的 sequence 2 Turn。
- 复用既有 `RoomJsonlPositionLedgerTest#appAnswerRequiresExactOriginalAppInitiator` 对不同 App actor、来源和原始输入 ID 的拒绝断言，以及 `#appAskUserCapabilityIsSessionLocalAndInvalidatedForReadOnlySession` 对跨会话能力隔离和只读绑定拒答的断言；未修改该文件。

## 验证

| Checklist 项 | 选择器 | 本 Worker 结果 |
| --- | --- | --- |
| A2-08 独立队列 | `AppTurnControlIntegrationTest#appAskUserAnswersAndConcurrentSessionsStayIsolatedOnTheRealHost` | 已新增真实 App/Core 宿主仪器用例，等待总控执行。覆盖 A 等待 AskUser、B 同时运行并完成、A 继续等待、B 同会话重入拒绝。 |
| A2-10 AskUser 问答 | `AppTurnControlIntegrationTest#appAskUserAnswersAndConcurrentSessionsStayIsolatedOnTheRealHost`、`AppTurnControlIntegrationTest#appLateAnswerAfterStopDoesNotResumeTheStoppedTurn`、既有 `RoomJsonlPositionLedgerTest#appAnswerRequiresExactOriginalAppInitiator`、`#appAskUserCapabilityIsSessionLocalAndInvalidatedForReadOnlySession` | 新用例已写，尚未执行。多选项回答、自由文本回答、原 Turn 身份保持、跨会话隔离和停止后的新 Turn 判据由脚本模型覆盖。 |

- 总控在 Android 16 上运行 `controls-next.log` 对应候选时，两项新选择器均以 15 秒 `TimeoutCancellationException` 失败，合计 0/2 通过；日志没有保留超时对应的测试阶段。之后的编译反馈先后发现嵌套脚本网关不能调用测试类成员扩展，以及 `awaitTurnStatus` 调用仍传入 `ElymBotDatabase`。已把文本提取器移到文件级，并将调用修正为传 `SessionFixture`。
- 当前源码已为 AskUser 能力与 JSONL 等待、B 模型进入、A 答案到达模型、停止后清理、Turn 状态和回复投影分别添加 `phase=` 超时诊断。失败诊断只含 Turn 状态、失败类型、生成/回答能力、UI issue、历史条数及 Answer 控制数，不含对话正文或会话 ID。该诊断版本尚未由总控重跑；本 Worker 未运行 Gradle、ADB 或 Android 仪器测试。
- 2026-12-13 复验反馈：`signed-int8.log` 确认 B 的 sequence 1 与停止后的 sequence 2 均为 `FAILED/PROTOCOL`。原因是脚本模型用带正文的 `STOP` 结束回合，Core 按无 `reply` 工具调用处理并继续请求纠正回复，导致预设全局模型步骤错位。已将 B、A 最终回复和停止后的新 Turn 改为 `reply` 工具调用，并为每个成功回复补空 `STOP` 收尾调用。`awaitTurnStatus` 现在遇到非预期终态立即失败并输出失败类型、历史条数及脚本模型调用计数。此修订未由本 Worker 执行构建或仪器测试，待总控复跑。
- 后续编译反馈发现阶段诊断读取私有模型调用计数；已将两个脚本网关的计数属性改为测试类内可见。按总控指示另为既有 `RoomReplySubmitterTest` 增加缺失的 `assertNull` import。均未由本 Worker 编译验证。
- 2026-12-13 `controls-receipts3` 真机复验中，四项覆盖有三项通过；唯一失败是新增并发 AskUser 用例在第 286 行期待 Room 控制意图仍保留答案文本。源码和既有 `RoomJsonlPositionLedgerTest#appAnswerIsDurableBeforeCoreAndAcceptedProjectionRecoversExactlyOnce` 确认成功投影会将控制意图置为 `PROJECTED` 并清空 `messageText`，Room 消息位置复用为空的 `POSITION_ANCHOR`；答案正文以稳定 control ID 保存于 JSONL。此处是测试检查层选择错误，不是生产投影丢失。已改为按 control ID 检查两条 JSONL USER/HISTORY 答案、原 Turn 序号和可见性，同时断言 Room 锚点为空、控制文本已清理、状态为 PROJECTED。修改后待总控复验；本 Worker 未运行构建或设备测试。
- 用例断言正式 App/Core 宿主与 JSONL 行为；模型输入由脚本 `ModelGateway` 提供，不代表真实模型验收。AskUser 气泡布局属于 A2-02 UI 验收，不由本 Worker 的宿主用例替代。

## 2026-12-13 · Android 16 API 36 复验

| 验证范围 | 选择器 | 实际结果 |
| --- | --- | --- |
| 主会话 AskUser 与第二会话并发、选项和自由文本回答 | `AppTurnControlIntegrationTest#appAskUserAnswersAndConcurrentSessionsStayIsolatedOnTheRealHost` | `controls4`，Android 16 API 36 真机，`OK (1 test)`。B 在 A 等待 AskUser 期间独立完成；同一忙碌会话的第二次发送被拒绝。A 的选项编号与自由文本回答均到达原 Turn，execution/attempt/sequence 不变；Room 控制状态、JSONL 答案正文、锚点和 A/B 独立回复断言通过。 |
| 停止后的迟到文本不恢复旧 Turn | `AppTurnControlIntegrationTest#appLateAnswerAfterStopDoesNotResumeTheStoppedTurn` | `controls-receipts3`，Android 16 API 36 真机，`STATUS_CODE 0`。已停止的 sequence 1 保持 `STOPPED`；迟到文本只形成 sequence 2 新 Turn，未写入旧 Turn 的 `ANSWER` 控制。 |

此前 `signed-int8` 的 `FAILED/PROTOCOL` 属于脚本模型以裸 `STOP` 返回非空文本造成的协议错位；脚本已改成通过 `reply` 完成，并补足空 `STOP` 收尾。上述后续真机结果验证了修正后的 AskUser 和会话隔离闭环。结合既有 AskUser UI 选择器，A2-08 与 A2-10 的宿主验收通过；真实模型解析准确率和其他界面的 UI 验收不在本 Feedback 范围内。

## 文件

- `app/src/androidTest/kotlin/com/elymbot/android/session/AppTurnControlIntegrationTest.kt`
- `app/src/androidTest/kotlin/com/elymbot/android/session/RoomReplySubmitterTest.kt`
- `docs/work/T03-会话运行可靠性与诊断/feedback/W03-A2-会话隔离-feedback.md`
