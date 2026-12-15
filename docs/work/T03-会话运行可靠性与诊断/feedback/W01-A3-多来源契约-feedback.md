# W01 A3 多来源契约 Feedback

## 范围

本记录对应原始 Checklist 第 1 项 T03.01 A03/A04/A05。工作仅补 Core JVM 契约测试，未改 Core 生产实现、App 或插件；本 Worker 未运行 Gradle、ADB 或设备验证。

## Core 契约与复用测试

- 新增 `ReActAgentRuntimeTest#runtimePreservesHostNormalizedIdentityAcrossAppAndQqInputs`：以同一 ReAct runtime 顺序执行 App 与 QQ 两个 host-normalized 输入。实际 ToolRegistry/ToolSource 调用分别观测 `inputMessage`、`turnInitiator`、session、execution、attempt、turn、history 上界和 tool step/call ordinal；两路身份与执行坐标保持各自请求的值。该测试验证 Core 接收并传递宿主提供的可信元数据，不模拟或宣称完成来源鉴权。
- 扩展 `ReActAgentRuntimeTest#modelBoundaryPauseCanBeRebuiltWithoutResettingTheModelBudget`：为已暂停请求带入 App 原始消息与 `AgentTurnInitiator`，核对 durable checkpoint 保存同一 initiator，原请求恢复后事件仍属于同一 execution/attempt，模型预算继续原 checkpoint 计数。
- 扩展 `ContextCompilerTest#coalescesOnlyAdjacentAssistantChunksWithinHistoricalTurn`：历史读取夹具另含与当前实时输入同文、但 turn 等于 `upperBoundExclusive` 的记录。核对 Core 向 HistoryReader 传递会话与排他上界，历史记录不重复混入 transcript，当前输入只在历史之后出现一次。
- 复用 `ReActAgentRuntimeTest#pluginToolsRequireTurnQueryAndReceiptDoesNotAuthorizeAnotherInstallation`：同一宿主来源的插件 A/B 注册中，ToolQuery 对 Alpha 的成功 receipt 只允许 Alpha，Beta 调用被拒；实际 Alpha `ToolExecutionContext` 保留原 QQ `inputMessage`、`turnInitiator` 与 `toolStepOrdinal=3/toolCallOrdinal=0`。其中 `ToolAccessPolicy` 是合成宿主准入策略，证据只说明 Runtime 将可信上下文交给宿主策略，不证明真实 App 或 QQ 发送者权限。
- 复用 `ReActAgentRuntimeTest#pauseWaitsForActiveToolBoundaryAndResumeContinuesSameToolBatch` 与 `ReActAgentRuntimeTest#askUserContinuationRebuildsSameExecutionWithoutResubmittingTheDeliveredQuestion`，分别覆盖工具安全边界暂停后继续同一批次、续跑 checkpoint 与原 initiator 不匹配时拒绝恢复。

## 宿主边界与未验条件

- Core `AgentControlCoordinator.submit` 的契约注释要求调用方先认证 `AgentControlRequest.principal`；实现检查执行键、幂等与运行状态，不认证渠道/发起者。`ReActAgentRuntime.control` 直接委托给 coordinator。因此“普通群 B 不能回答或转向发起人 A 的运行”必须由真实 App/W02 入站、排队和 control 授权链证明；本记录不使用测试授权者冒充该结果。
- 静态宿主接线：`ElymBotSessionService` 从平台入队记录的 channel/conversation/account/actor/messageId 创建平台 `AgentTurnInitiator`；App 输入以 App 路由和已保存消息 ID 创建 initiator，并随 `ActiveExecution` 传入 `AgentRequest`。Core 测试核对它的消费契约，不证明真实 QQ 发起、普通群消息入队或 B 被拒绝；这些需要 W02/W04 真实来源测试。
- 历史与实时分离的证据是 Core `ContextCompiler` 对 HistoryReader 排他上界与 current input 顺序的合成契约测试；它不替代 JSONL 存储、App 历史授权、QQ 补拉/去重及重连交错验证。
- 尚未运行新增和复用选择器；没有设备或真实渠道证据。原始 Checklist 第 1 项保持未勾选，待总控验证 Core 选择器并结合 W02/W04 宿主证据评估闭合。

## 建议选择器

```text
:core:test --tests com.elymbot.core.agent.ReActAgentRuntimeTest.runtimePreservesHostNormalizedIdentityAcrossAppAndQqInputs --tests com.elymbot.core.agent.ReActAgentRuntimeTest.modelBoundaryPauseCanBeRebuiltWithoutResettingTheModelBudget --tests com.elymbot.core.agent.ReActAgentRuntimeTest.pluginToolsRequireTurnQueryAndReceiptDoesNotAuthorizeAnotherInstallation --tests com.elymbot.core.context.ContextCompilerTest.coalescesOnlyAdjacentAssistantChunksWithinHistoricalTurn --tests com.elymbot.core.agent.ReActAgentRuntimeTest.pauseWaitsForActiveToolBoundaryAndResumeContinuesSameToolBatch --tests com.elymbot.core.agent.ReActAgentRuntimeTest.askUserContinuationRebuildsSameExecutionWithoutResubmittingTheDeliveredQuestion --offline
```

### 2026-12-15 · 总控复验与独立审核

总控在 `453f8b1` 加本项增量上执行 `.\gradlew.bat --offline :core:test --tests *ReActAgentRuntimeTest --tests *ContextCompilerTest`，分别通过 90 和 36 项，共 126/126，无失败或跳过。Hydrogen 独立静态审查通过。原始第 1 项暂不勾选，App 普通群 B 的拒绝与排队仍待联合验证。
