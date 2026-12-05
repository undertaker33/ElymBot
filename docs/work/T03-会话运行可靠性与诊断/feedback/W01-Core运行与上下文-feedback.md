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

### 2026-12-05 · T03.01 平台来源与可选设置能力

- 新增 `PlatformInboundSource.REAL_TIME/BACKFILL` 和可选 `PlatformInboundSourceAwareSink`。旧 `PlatformInboundSink.accept(envelope)` 继续表示实时输入；`acceptBackfill` 要求非空策略版本、`CONTEXT_ONLY` 且不能使用成员私有历史可见性。宿主仍须在接收每条输入时复核安装、账号、路由和当前策略。
- 新增可选 `PlatformHistoryScopeProvider`，返回宿主认证账号、当前策略版本、获准路由和该账号最后一次已送达回复的远端消息 ID/序号。该快照是补拉范围提示，不替代逐条准入；媒体来源必须在回调租约结束前由宿主复制。
- 新增可选 `QqAutoLoginSettingsHandle`，提供独立版本的读取和更新。未实现此能力的旧插件保持现有自动登录行为；旧设置 DTO、旧 handle 抽象方法和方法签名未改。
- 变更文件：`core/src/main/kotlin/com/elymbot/core/contract/PlatformPluginContracts.kt`、`core/src/main/kotlin/com/elymbot/core/contract/QqPlatformSettingsContracts.kt`、`core/src/test/kotlin/com/elymbot/core/contract/CoreContractsTest.kt`。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T03.01 平台来源/范围与 QQ auto-login Core API（未完成接线） | `gradlew.bat :core:test --tests com.elymbot.core.contract.CoreContractsTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；Core JVM | 通过。测试覆盖旧一参 sink 调用、实时默认来源、带版本 context-only backfill、无版本/触发态 backfill 拒绝、宿主范围/回复锚点结构及 auto-login 默认开启。 | `core/src/test/kotlin/com/elymbot/core/contract/CoreContractsTest.kt` |
| 旧平台与 QQ settings ABI 形状 | `javap -classpath core/build/classes/kotlin/main -p -s` 检查既有 `PlatformInboundSink`、`PlatformInboundEnvelope`、`PlatformRuntimeHost`、`QqPlatformSettingsHandle`、`QqPlatformSettingsSnapshot`、`QqPlatformSettings`；同时核对改动只追加新接口/类型。 | 当前 Core 编译类；JVM descriptor | 已有入口 descriptor 保留：一参 `PlatformInboundSink.accept`、原三参 envelope 构造/copy、原 `launchGuest`、原 QQ Handle 方法及原 settings 构造/copy。未用历史插件 AAR 做运行时链接验证。 | `core/src/main/kotlin/com/elymbot/core/contract/PlatformPluginContracts.kt`、`core/src/main/kotlin/com/elymbot/core/contract/QqPlatformSettingsContracts.kt` |

### 2026-12-05 · T03.02 Runtime ToolQuery 与类型化 Reply 接线

- Runtime 在每个模型步骤前按当前 `ToolQueryReceipt` 集合刷新工具定义；插件工具默认不展示。只有注册表成功执行当前轮 `ToolQuery` 后，才把其真实签发的凭据保留到下一模型步骤；同一个模型批次其余调用不提前消费刚查询的结果。
- 同轮凭据包含工具、安装身份、会话、execution/attempt、turn 与 scope。Runtime 为定义广告和执行上下文都传递宿主提供的 `turnInitiator`；注册表每次仍按当前安装与权限重新授权。新的 execution 不继承前一轮凭据。
- 回复纠偏读取结构化错误码、`SAFE_TO_RETRY` 与 `NO_EFFECT`，只对参数无效或 Reply 明确拒绝的无副作用结果纠偏；成功投递继续以 `ReplyToolSource` 的接受事实计数，不改回复成功语义。
- 变更文件：`core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt`、`core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt`。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T03.02 ReAct ToolQuery 接线与 Reply 回归 | `gradlew.bat :core:test --tests com.elymbot.core.agent.ReActAgentRuntimeTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；Core JVM | 通过，33 tests、0 skipped、0 failures、0 errors。首次编译新增用例时有两处 Kotlin 测试夹具语法错误，修正后同命令通过。测试覆盖未查调用拒绝、成功查询后下一模型步只显示对应安装并执行、receipt 不跨安装/执行轮、查询后权限撤销拒绝、host initiator 传递；同类现有 Reply 参数纠偏及成功投递语义通过。 | `core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt` |
| 本批差异检查 | `git diff --check` | Git 工作树；Windows | 通过，无空白错误。 | `core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt`、`core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt` |

### 2026-12-05 · T03.03 上下文预算与压缩复审返工

- 默认 ContextBudget 为 256,000 窗口、48,000 输出预留、208,000 有效输入与压缩触发线、96,000 压缩目标、4,096 摘要输出上限；小窗口按有效输入比例缩放目标。96,000 不再作为常规裁剪线：低于 208,000 且未被模型拒绝的上下文保持原历史。超有效输入上限才回退移除可选信息；实际收到模型 ContextLimit 时调用独立的一次强制恢复入口。
- 历史投影保留未答用户事实，旧摘要不能覆盖未答、截断或近期轮次。新候选摘要只选择首个受保护实际轮次之前的完整前缀；实际序号有缺口时仍可连续投影。中断助手草稿不进入模型上下文。小窗口摘要按当前 `inputLimitTokens` 和输出预留限制输入/输出，候选占用严格下降才提交。
- 完整文件清单：`core/src/main/kotlin/com/elymbot/core/context/ContextBudget.kt`、`core/src/main/kotlin/com/elymbot/core/context/ContextCompiler.kt`、`core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt`、`core/src/test/kotlin/com/elymbot/core/context/ContextCompilerTest.kt`、`docs/work/T03-会话运行可靠性与诊断/feedback/W01-Core运行与上下文-feedback.md`。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T03.03 ContextBudget、投影与超限恢复 | 首轮 `gradlew.bat :core:test --tests com.elymbot.core.context.ContextCompilerTest --offline --no-daemon --console=plain`；最终 `gradlew.bat :core:test --tests com.elymbot.core.context.ContextCompilerTest --tests com.elymbot.core.agent.ReActAgentRuntimeTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；Core JVM | 首轮夹具出现 2 个失败；复审后首次合并回归 57 项中 1 项失败，因服务端报 ContextLimit 时本地估算低于 96,000，未尝试工具批次摘要。改为实际拒绝路径也尝试一次压缩后，最终 57/57 通过：ContextCompilerTest 24/24、ReActAgentRuntimeTest 33/33，失败 0、错误 0、跳过 0。用例覆盖 96,000–208,000 保留、稀疏 answered–unanswered–answered 边界、小窗摘要输入输出预算、超限一次恢复、工具批次闭合及终态行为。 | `core/src/test/kotlin/com/elymbot/core/context/ContextCompilerTest.kt`、`core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt` |
| 本阶段差异检查 | `git diff --check -- core/src/main/kotlin/com/elymbot/core/context/ContextBudget.kt core/src/main/kotlin/com/elymbot/core/context/ContextCompiler.kt core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt core/src/test/kotlin/com/elymbot/core/context/ContextCompilerTest.kt docs/work/T03-会话运行可靠性与诊断/feedback/W01-Core运行与上下文-feedback.md` | 当前 Windows 工作树 | 通过；检查范围仅为本阶段文件。 | 上述 5 个文件 |

## 限制与待验

- Checklist 的 A03/A04/A05、A07/A08/A10 尚未完成；控制 DTO 尚未接入同轮运行状态机或宿主持久化。不能据此宣称 AskUser、暂停恢复、Stop 优先或跨进程续跑已可用。
- App 需由 W02 在穷尽 `AgentEvent` 的分支中接收 `AgentEvent.Snapshot` 并聚合跨会话状态。此批未做 App 构建。
- 插件工具 ToolQuery 成功凭据与执行时权限复核已在 Core ReAct runtime 接通；跨进程续跑 checkpoint、AskUser/暂停恢复仍未接入。脱敏进度文本暂未进入 AgentEvent（本批保留事件构造 ABI 与 active 状态），后续由 W02 消费方案再接。平台 source/scope 与 auto-login 能力只有 Core contract，W02/W04 的宿主、插件持久化和 UI 接线尚待交付。未做 App 构建、插件 AAR 实际链接、模拟器或真机验证。
