# W03 A2 · 重试后压缩 Feedback

## 当前结果

- 在现有 `ReplyHostIntegrationTest#missingTextModelPersistsThreeInputsAndOneRetryUsesEachOnce` 和 `#missingModelBacklogSurvivesSessionReopenAndNewInputCompletesThroughReply` 中补充 turn 序号边界与覆盖关系断言。两条路径分别检查直接重试与重开会话后新输入成功；失败阶段不应提前产生覆盖，成功回复只覆盖本次实际携带的历史未答输入，且保留原始 turn 与 message ID。
- 在 `JsonlSessionHistoryStoreTest` 增加真实 JSONL store 与 `ContextCompiler` 联用的压缩回归：序 1、2 为失败输入，序 3 是包含真实助手历史回复的成功恢复轮，序 4 是未重试失败；要求提交 `[1,3]`，拒绝不含回复的 `[1,2]` 与跨越真实失败的 `[1,4]`，压缩后原消息及早期 `FAILED` 状态仍保留。另有普通后续回复、失败轮、成功静默和跨会话隔离控制。
- JVM 场景进一步加入关联组预算边界：若 `[1→3, 2→4, 3]` 中序 4 属于近期保留轮，压缩不能跳过序 2 留下序 1/3 的前缀；整个组放不下时不调用摘要模型、不提交摘要。另验证 `STOPPED` 输入实际进入后续成功回复后可按显式关系压缩，源状态仍为 `STOPPED`；没有实际 assistant 历史回复或未覆盖的 `STOPPED` 轮仍阻断。
- 总控报告 Android 16 真机红测 `retryred`：Core 已新增覆盖字段但 App 尚未接线时，直接重试和重开后新输入两个选择器分别期望 `answeredByReplyTurnSequence` 为 3、4，实际均为 `null`；前置和 distinct turn 检查已通过。该结果由总控执行，本轮未操作 ADB。
- 夹具调整：`appendTurnState(COMPLETED, answeredInputTurnSequences=...)` 必须在持久化当前轮真实 assistant HISTORY 消息之后调用，才构成有效覆盖；此前 `retry1` 因测试先写终态、后写回复而读到 `null`，测试夹具按实际完成顺序修正。
- 总控报告 Android 16 Flyme 隔离用户的 `retrydev` 两条 ReplyHost 测试与 `AppCompactCommandIntegrationTest#appCompactCommitsStrictReductionAndHistoryReadRetainsOriginalTurns` 通过，无跳过。总控还报告夹具修正后的 `retry2` 中 `JsonlSessionHistoryStoreTest` 7/7、`ContextCompilerTest` 35/35；预算切分、STOPPED 与交叉依赖测试在该轮后追加，仍待最新定向复验。
- 总控最新报告：`retry5` 的 `ContextCompilerTest` 36/36、`JsonlSessionHistoryStoreTest` 8/8 通过，包含预算切断关联组、真实回复校验、STOPPED 来源状态与 `[1→3, 2→4, 3]`/4 recent 边界。`retryfinal` 在 Android 16 Flyme 隔离用户上 3/3 通过，包含两个 ReplyHost 入口和 App `/compact` 原文保留；无跳过，验证后已清理临时用户。

## 验证与待验

| 选择器或方法 | 当前结果 |
| --- | --- |
| `ReplyHostIntegrationTest#missingTextModelPersistsThreeInputsAndOneRetryUsesEachOnce` | `retryred` 在 App 接线前观察到预期序 3、实际 null；总控 `retryfinal` 的 Android 16 真机 `OK (3 tests)` 通过，覆盖字段与 distinct turn 断言通过。 |
| `ReplyHostIntegrationTest#missingModelBacklogSurvivesSessionReopenAndNewInputCompletesThroughReply` | `retryred` 在 App 接线前观察到预期序 4、实际 null；总控 `retryfinal` 的 Android 16 真机 `OK (3 tests)` 通过，重开后新输入覆盖与历史 ID 保留断言通过。 |
| `JsonlSessionHistoryStoreTest#retryCoverageAllowsCompactionThroughAnsweredFailedTurnsAndStopsAtUncoveredTurn` | 总控 `retry5` 的 `JsonlSessionHistoryStoreTest` 8/8 通过；验证拒绝不含回复和包含真实未答失败的范围，实际压缩 `[1,3]` 并保留原文。 |
| `JsonlSessionHistoryStoreTest#retryCoverageRequiresCompletedNonSilentAssistantReplyAndStaysSessionScoped` | 总控 `retry5` 的 `JsonlSessionHistoryStoreTest` 8/8 通过；普通后续回复、失败、静默、无实际 assistant 回复与跨会话关系均不会推断覆盖。 |
| `JsonlSessionHistoryStoreTest#stoppedInputRemainsStoppedWhileAnExplicitSuccessfulReplyMakesItCompactable` | 总控 `retry5` 报告随 `JsonlSessionHistoryStoreTest` 8/8 通过；STOPPED 源轮有真实 assistant 回答和显式覆盖后可压缩，源状态保持 STOPPED，未覆盖 STOPPED 仍阻断。 |
| `ContextCompilerTest#compactHistoryStopsBeforeInterleavedCoverageWhoseReplyIsRecent` | 总控 `retry5` 报告 `ContextCompilerTest` 36/36 通过；4 为近期轮时，缺失关联回复阻止整个前缀组，模型未调用。 |
| `ReplyHostIntegrationTest#missingTextModelPersistsThreeInputsAndOneRetryUsesEachOnce`、`#missingModelBacklogSurvivesSessionReopenAndNewInputCompletesThroughReply`、`AppCompactCommandIntegrationTest#appCompactCommitsStrictReductionAndHistoryReadRetainsOriginalTurns` | 总控 `retryfinal` 报告 Android 16 Flyme 隔离用户 `OK (3 tests)`，无跳过；直接重试、重开后新输入及 `/compact` 原文保留断言通过。 |

## 限制与待验

- 本轮只新增测试与 Feedback，没有改生产代码；未自行运行 Gradle 或 ADB。验证结果均由总控执行并报告。当前没有待验选择器。
