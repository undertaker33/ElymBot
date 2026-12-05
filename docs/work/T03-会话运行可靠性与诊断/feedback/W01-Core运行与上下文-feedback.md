# W01 · Core 运行与上下文 Feedback

## 实际结果

### 2026-12-05 · T03.01 Core 协议首批

- 新增执行键、原始发起者、host-attested 控制请求/动作/结果及脱敏执行快照；`AgentRequest.turnInitiator` 为尾部可选字段，旧 Kotlin 调用保持可编译。
- `ReActAgentRuntime` 在运行开始、模型/工具推进和终态发出不含正文、提示词、工具参数或凭据的快照。快照只用于观察，不表示可恢复。
- 未改历史读取/摘要接口、平台插件接口或工具接口。AskUser 与 Steer 的授权、送达判断和控制消费仍由 W02 与后续阶段接线；安全续跑投影和未开始工具调用的结构化闭合等 W03/W04 核对后再定。
- 变更文件：`core/src/main/kotlin/com/elymbot/core/contract/AgentContracts.kt`、`core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt`、`core/src/test/kotlin/com/elymbot/core/contract/CoreContractsTest.kt`、`core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt`。

## 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T03.01 协议首批（未完成包级验收） | `gradlew.bat :core:test --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；Core JVM | 通过，`:core:test` 成功。测试验证执行键/控制/快照契约，以及 ReAct 运行时开始、工具活动和终态快照；编译输出包含一条既有的协程测试 opt-in 警告。 | Core contracts 与 `ReActAgentRuntimeTest` |
| T03.02 运行终态状态投影（定向复验） | 首次运行 `gradlew.bat :core:test --tests com.elymbot.core.agent.ReActAgentRuntimeTest --offline --no-daemon --console=plain` 时，新增的活动工具超时用例复现 Flow exception transparency；将事件交付改为单协程 `channelFlow` 并融合 `Channel.RENDEZVOUS` 背压后，重跑同一命令。 | Gradle Wrapper 9.9.1；Core JVM | 首次失败证实 timeout 可中断工具状态 emit，导致无法再发送终态；修复后整个 `ReActAgentRuntimeTest` 通过。新增超时和后续模型失败用例验证 terminal snapshot 均为 `activeToolCall=false`；既有 collector cancellation 与 Reply 行为测试同时通过。 | `core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt` |

### 2026-12-05 · Hydrogen 审查返修

- 所有非 `RUNNING` 快照在发送前清除 `activeToolCall`，避免 timeout 或失败终态保留过期的活动状态。
- Runtime 将事件交付改为单协程 `channelFlow`，并用 rendezvous channel 保持顺序及收集者背压；没有创建异步持久化写入或缓冲队列。收集者取消仍向上传播，不伪造 `Finished`。
- 修复前的定向测试失败保留在上表，证明原始 timeout 路径会触发 Flow exception transparency；同一测试类复验通过后冻结本批待独立复核。

## 限制与待验

- Checklist 的 A03/A04/A05、A07/A08/A10 尚未完成；控制 DTO 尚未接入同轮运行状态机或宿主持久化。不能据此宣称 AskUser、暂停恢复、Stop 优先或跨进程续跑已可用。
- App 需由 W02 在穷尽 `AgentEvent` 的分支中接收 `AgentEvent.Snapshot` 并聚合跨会话状态。此批未做 App 构建。
- 工具准入查询续轮、失败/拒绝闭合结果与安全续跑 checkpoint 待 W03 核对；平台实时/历史来源字段待 W04 核对。未做插件组合、模拟器或真机验证。
