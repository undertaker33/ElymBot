# W03 A2 · 失败轮压缩修复 Feedback

## 当前结果

- 已沿重试与后续输入共用的 Core 上下文编译路径接入覆盖追踪。`CompiledContext.includedUnansweredUserInputTurnSequences` 只记录该次实际编译并成功收到模型响应的历史未答轮；`AgentEvent.Finished` 仅在执行完成且非静默时携带这些序号。响应失败、停止或成功静默不产生有效覆盖。
- App 将实际序号交给 JSONL `turn_state` 完成事件的 `answeredInputTurnSequences` 字段，关系与回复轮终态写在同一 append-only 事件中。HistoryReader 仅在同一会话的源轮仍为失败或停止、回复轮完成且非静默并已有可见非空助手历史回复时，向用户记录投影 `answeredByReplyTurnSequence`；投影不会改写原有 `FAILED` 或 `STOPPED` 状态，也不会改变可重试性。原始用户消息和先前追加的失败状态事件不改写。
- Core 只把显式覆盖的用户记录视为已答。提交摘要时，失败或停止源轮必须由候选范围内的有效回复轮覆盖；未覆盖失败或停止轮、运行轮、失败回复、成功静默和其他会话仍被拒绝。
- 压缩前缀按覆盖关系闭合：被压缩的失败输入与对应回复必须一起进入摘要材料；回复仍受近期轮或其他保护边界限制时，当前候选组停止，不会挖掉缺少回复的输入后继续拼接后续轮次。

## 验证结果

| 选择器或方法 | 当前结果 |
| --- | --- |
| `ContextCompilerTest` | 总控 `retry4` 报告 `35/35` 通过；新增交叉依赖边界后总控 `retry5` 报告 `36/36` 通过，含 `compactHistoryStopsBeforeInterleavedCoverageWhoseReplyIsRecent`。 |
| `ReActAgentRuntimeTest` | 总控报告 `85/85` 通过。 |
| `JsonlSessionHistoryStoreTest` | 总控 `retry4` 报告 `7/7` 通过；新增 STOPPED 覆盖边界后 `retry5` 报告 `8/8` 通过，含 `retryCoverageAllowsCompactionThroughAnsweredFailedTurnsAndStopsAtUncoveredTurn`、`retryCoverageRequiresCompletedNonSilentAssistantReplyAndStaysSessionScoped`、`stoppedInputRemainsStoppedWhileAnExplicitSuccessfulReplyMakesItCompactable`。细节见 [W03 A2 重试后压缩 Feedback](W03-A2-重试后压缩-feedback.md)。 |
| `ReplyHostIntegrationTest#missingTextModelPersistsThreeInputsAndOneRetryUsesEachOnce` | 总控报告 Flyme Android 16 隔离用户 Debug 真机验证通过，覆盖前序多轮失败后直接重试成功。 |
| `ReplyHostIntegrationTest#missingModelBacklogSurvivesSessionReopenAndNewInputCompletesThroughReply` | 总控报告 Flyme Android 16 隔离用户 Debug 真机验证通过，覆盖会话重开后新增输入与积压一并成功。 |
| `AppCompactCommandIntegrationTest#appCompactCommitsStrictReductionAndHistoryReadRetainsOriginalTurns` | 总控报告 Flyme Android 16 隔离用户 Debug 真机验证通过，原始历史可回读。 |

Flyme Android 16 隔离用户 Debug 真机三项 `retryfinal` 由总控报告全部通过。以上 Gradle 与设备验证由总控执行并转报；本 worker 未运行 Gradle、ADB、模拟器或真机。

## 兼容性边界

- JSONL 的 `answeredInputTurnSequences` 为可选字段；旧记录读取为空集合，新版本仍保留每轮独立追加的原始失败或停止状态以及历史消息。
- 本修复为 Core `HistoryRecord`、`AgentEvent.Finished` 和 `CompiledContext` 增加了公共 data class 字段，会改变 JVM 构造器及 `copy` 方法签名，未证明任意旧插件二进制均可链接。静态核查已发行 Alpha.1 市场 QQ 与定时任务插件源码及 `classes.dex`，未发现这些类型的引用；兼容结论仅限已核查的两个包，不扩展到外部插件。
