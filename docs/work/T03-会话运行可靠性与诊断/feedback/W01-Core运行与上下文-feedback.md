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

### 2026-12-05 · T03.02 同轮控制协调器与 AskUser 送达门槛

- 保留旧 `AgentRuntime.run(request)` 抽象；新增可选 `AgentRuntimeControl` 控制端口与内部单写者协调器。控制请求绑定完整 `AgentExecutionKey`，宿主先认证与授权；`Accepted` 仅表示已排队，实际阶段由同一运行者在安全边界推进。Stop 优先于排队动作；暂停、继续、回答和转向不跨执行。
- AskUser 问题的 submission ID 必须先登记为当前唯一待确认项。只有宿主报告 `historyVisibilityGate=true` 且 durable delivery `DELIVERED` 后，匹配执行键与 submission ID 的通知才接受；接受通知不直接变更阶段，运行者在安全边界切到 `WAITING_FOR_ANSWER`。错误执行键、错误或迟到消息 ID、重复回执与停止后的回执均不会打开等待状态。当前只交付独立协调器与端口契约，尚未接入 ReActRuntime 或 W02 宿主回执。
- 变更文件：`core/src/main/kotlin/com/elymbot/core/contract/AgentRuntimeControl.kt`、`core/src/main/kotlin/com/elymbot/core/agent/AgentControlCoordinator.kt`、`core/src/test/kotlin/com/elymbot/core/agent/AgentControlCoordinatorTest.kt`、本 Feedback。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| 控制队列与 AskUser 精确送达 JVM 回归 | `gradlew.bat :core:test --tests com.elymbot.core.agent.AgentControlCoordinatorTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；Core JVM | 通过，7 tests、0 failures、0 errors、0 skipped。覆盖执行键隔离、重复/重入拒绝、暂停仅于安全边界生效及恢复、Steer 同轮、未进入等待时拒绝 Answer、精确 delivery 后再转 WAITING_FOR_ANSWER、错误/迟到/重复回执拒绝，以及停止优先。 | `core/src/test/kotlin/com/elymbot/core/agent/AgentControlCoordinatorTest.kt` |
| 控制协调器差异检查 | `git diff --check -- core/src/main/kotlin/com/elymbot/core/contract/AgentRuntimeControl.kt core/src/main/kotlin/com/elymbot/core/agent/AgentControlCoordinator.kt core/src/test/kotlin/com/elymbot/core/agent/AgentControlCoordinatorTest.kt docs/work/T03-会话运行可靠性与诊断/feedback/W01-Core运行与上下文-feedback.md` | Git 工作树；Windows | 通过，无空白错误。 | 上述 4 个文件 |

### 2026-12-06 · T03.02 ReAct 同轮控制与 AskUser 投递接线

- `ReActAgentRuntime` 实现可选 `AgentRuntimeControl`，按完整 `AgentExecutionKey` 注册活动单写者。终态快照前先退休控制入口；外部 Flow 取消时清理控制映射并继续传播取消。不同会话共享 Runtime 时互不消费对方控制。
- 在模型请求和工具之间的安全边界消费 Pause、Resume、Stop、Steering 与 Answer。模型请求与控制信号竞争；已接受的控制可取消当前模型请求。普通工具执行中收到控制时等待该调用结束。Stop 覆盖排队 Steering；Steering 将尚未执行的旧工具调用按原 call ID 闭合为配对结果，再把控制消息加入同一轮。暂停后可在同批工具边界恢复。
- 仅当当前 `ReplySubmitter` 同时实现可选 `AskUserReplyDeliveryLookup` 时注册/广告 `AskUserQuestion`。Runtime 只读取 Registry 的可信 `AskUserSubmissionMetadata`，先登记精确 submission ID，再按完整执行键查询 durable delivery。只有 `DELIVERED && historyVisibilityGate` 的精确查询或后续宿主通知能进入 `WAITING_FOR_ANSWER`；submission Accepted 不代表送达。早到回调可能在 metadata 登记前被拒绝，登记后 exact lookup 会回补；查询为 false 时保持 RUNNING 并等待通知。W02 的 Room lookup/服务通知和 actor 授权尚未接线。
- `turnTimeoutMillis` 限制活动模型请求；用户暂停或 AskUser 等待不计入活动时间，工具继续由 `toolTimeoutMillis` 限制。工具超时的失败结果仍保留原 tool call ID 配对。
- 变更文件：`core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt`、`core/src/main/kotlin/com/elymbot/core/agent/AgentControlCoordinator.kt`、`core/src/main/kotlin/com/elymbot/core/contract/AgentRuntimeControl.kt`、`core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt`、`core/src/test/kotlin/com/elymbot/core/agent/AgentControlCoordinatorTest.kt`、本 Feedback。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| Core 同轮控制与 AskUser Runtime 集成 | `gradlew.bat :core:test --tests com.elymbot.core.agent.ReActAgentRuntimeTest --tests com.elymbot.core.agent.AgentControlCoordinatorTest --tests com.elymbot.core.tool.AskUserQuestionToolSourceTest --tests com.elymbot.core.tool.ToolRegistryTest --tests com.elymbot.core.tool.ReplyToolSourceTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；隔离 Core JVM worktree | 最终通过 79/79：ReActAgentRuntimeTest 43、AgentControlCoordinatorTest 7、AskUserQuestionToolSourceTest 5、ToolRegistryTest 13、ReplyToolSourceTest 11；0 失败、0 错误、0 跳过。覆盖精确 durable gate、未送达等待不进入 WAITING、早到通知回补一次、取消、Pause/Resume safe boundary、Steering 闭合未执行调用、Stop 优先、并行 execution 隔离、Reply/ToolQuery 与上下文超限恢复。首次集成运行发现旧夹具依赖整轮 timeout；按 active-step 语义调整为模型 active timeout、AskUser 挂起不计时及 tool timeout 配对后复验通过。 | `core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt`、`core/src/test/kotlin/com/elymbot/core/agent/AgentControlCoordinatorTest.kt`、`core/src/test/kotlin/com/elymbot/core/tool/AskUserQuestionToolSourceTest.kt`、`core/src/test/kotlin/com/elymbot/core/tool/ToolRegistryTest.kt`、`core/src/test/kotlin/com/elymbot/core/tool/ReplyToolSourceTest.kt` |
| Core 生产源码编译 | `gradlew.bat :core:compileKotlin --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；隔离 Core JVM worktree | BUILD SUCCESSFUL。只见既有 OpenAI gateway Kotlin 命名/冗余分支警告。 | `core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt`、`core/src/main/kotlin/com/elymbot/core/agent/AgentControlCoordinator.kt`、`core/src/main/kotlin/com/elymbot/core/contract/AgentRuntimeControl.kt` |
| 本阶段差异检查 | `git diff --check -- core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt core/src/main/kotlin/com/elymbot/core/agent/AgentControlCoordinator.kt core/src/main/kotlin/com/elymbot/core/contract/AgentRuntimeControl.kt core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt core/src/test/kotlin/com/elymbot/core/agent/AgentControlCoordinatorTest.kt docs/work/T03-会话运行可靠性与诊断/feedback/W01-Core运行与上下文-feedback.md` | 隔离工作树；Windows | 通过，无空白错误。 | 上述 W01 文件 |

### 2026-12-06 · Hydrogen 返审修复：控制竞态与视觉活动步骤

- AskUser 精确投递待确认期间，新的 Steer 在 `RUNNING` 或已暂停状态都返回受控 `REENTRANT`，不会被接受后又回到该问题的送达等待。暂停/恢复仍然有效；精确回执只会在宿主 durable 查询或送达通知确认后使单写者进入 `WAITING_FOR_ANSWER`。Stop 可以覆盖回执与排队动作的并发；控制 ID 账本满 128 项时仍接受 Stop。
- 工具批次出现可纠偏 Reply 拒绝且 AskUser 已成功提交时，先登记 AskUser exact ID、查询/等待送达并消费答案，再进入 Reply 纠偏。助手工具批次与 Reply、AskUser 结果都先按原 call ID 配对。精确 lookup、通知和 Stop 并发时 Stop 优先，未产生 `WAITING_FOR_ANSWER`。
- Stop 与所有终态在 Coordinator 锁内线性化：若 Stop 在结算前已接受，最终事件为 `INTERRUPTED`，不会被正常完成、主模型失败或上下文错误覆盖。工具执行过程中接受 Stop 时，已开始操作保留其实际结果，未开始的调用逐一闭合后停止。上下文超限恢复正在生成摘要时收到 Stop，会在恢复完成后的安全边界停止且不重试主模型；回复回退提交已启动时保留提交结果，再以 `INTERRUPTED` 结算。
- 视觉转述请求复用 Core 活动步骤的单次超时、取消竞争与控制唤醒。Pause/Stop 会取消正在进行的视觉请求；Resume 会重启未产生外部副作用的视觉请求后继续主模型。
- 完整 W01 文件清单仍为：`core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt`、`core/src/main/kotlin/com/elymbot/core/agent/AgentControlCoordinator.kt`、`core/src/main/kotlin/com/elymbot/core/contract/AgentRuntimeControl.kt`、`core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt`、`core/src/test/kotlin/com/elymbot/core/agent/AgentControlCoordinatorTest.kt`、本 Feedback。本次返审未改主工作树或 W02/W03/W04/W05/W06 所有者路径；隔离树中既有 W03 文件变更均保留。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| Hydrogen 返审定向回归 | `gradlew.bat :core:test --tests com.elymbot.core.agent.ReActAgentRuntimeTest --tests com.elymbot.core.agent.AgentControlCoordinatorTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；隔离 Windows Core JVM worktree | BUILD SUCCESSFUL，64/64：ReActAgentRuntimeTest 54、AgentControlCoordinatorTest 10；0 失败、0 错误、0 跳过。覆盖 AskUser pending 时 Steer 拒绝、Pause/Resume 与精确回执、同批次 Reply 纠偏和 AskUser 配对、送达/Stop 竞态、Stop 与终态结算/模型失败/最终 Reply 失败/回退提交/ContextLimit 压缩/工具上限、视觉活动请求 timeout/Pause retry/Stop cancel、AskUser 挂起不计活动超时、活动模型单步超时及工具超时结果配对。首次运行发现测试 helper 的 trailing lambda 绑定到新增 lookup callback，改为显式 `onSubmitted` 后复验通过。 | `core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt`、`core/src/test/kotlin/com/elymbot/core/agent/AgentControlCoordinatorTest.kt` |
| Core 编译与测试夹具编译 | `gradlew.bat :core:compileTestKotlin --offline --no-daemon --console=plain`；最终定向测试亦执行生产/测试编译 | Gradle Wrapper 9.9.1；隔离 Windows Core JVM worktree | 编译通过。首次夹具编译发现重复 `ReplySubmitter` import，删除重复项后编译与最终测试均通过。所有命令 `--offline`；未执行 App、AAR、ADB、模拟器或真机验证。 | 本节所列 W01 Core 源码和测试 |
| 返审批次差异检查 | `git diff --check` 对已跟踪 W01 文件；PowerShell 对完整六文件 allowlist 逐行检查尾随空格 | 隔离工作树；Windows | 通过。Feedback UTF-8 文本未发现替换字符。W01 允许变更范围为以上六个文件；构建输出位于忽略的本地 `build/` 目录。 | 上述 W01 文件 |

### 2026-12-06 · Hydrogen 复审窄项：Reply 批次结算与视觉恢复快照

- 保留 Stop 在批次结算首位；随后先处理当批 Reply 实际失败、工具调用上限、真实 Reply 接受及 AskUser 精确送达。只有这些事实结算后才消费 Steering。已接受 Reply 会清除先前可纠偏拒绝状态和纠偏指令；当前仍存在可纠偏拒绝时，在处理 Steering 前保留一次纠偏机会，并将 Steering 一并附入下一次同轮请求。不可重试的拒绝、Reply 执行失败和工具上限不会被 Steering 覆盖。
- AskUser submission 仍须按准确 execution key + submission ID 查/等 durable `DELIVERED && historyVisibilityGate`；同批次等待发生在 Steering 结算前，未以 submission Accepted 替代真实送达事实。
- 视觉请求在暂停状态被 Steering/Answer 恢复时，先发 `RUNNING` 快照，再把控制消息并入输入并重试视觉步骤。现有 Pause/Resume 及 Stop 行为继续通过同一活动步骤入口处理。
- 本轮新增两个 ReAct 回归：先发生可纠偏 Reply 拒绝、下一批真实 Reply 接受后在后续工具前收到 Steering，最终允许正常结束且保留工具 call ID 配对；真实 `STALE_ATTEMPT` 拒绝加 Steering 仍以协议失败收口，不会再调用模型掩盖拒绝。已有暂停视觉夹具现在断言 PAUSED 后紧接 RUNNING 快照以及转向文本仍进入主模型输入。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| Hydrogen 窄项 ReAct/Coordinator 定向回归 | `gradlew.bat :core:test --tests com.elymbot.core.agent.ReActAgentRuntimeTest --tests com.elymbot.core.agent.AgentControlCoordinatorTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；隔离 Windows Core JVM worktree | BUILD SUCCESSFUL，66/66：ReActAgentRuntimeTest 56、AgentControlCoordinatorTest 10；0 失败、0 错误、0 跳过。首次运行出现两处测试断言夹具误判（历史批次累计消息、分开的文本段），调整为按 call ID 定位批次并合并文本段后复验通过。未重跑 W03 专属测试类。 | `core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt`、`core/src/test/kotlin/com/elymbot/core/agent/AgentControlCoordinatorTest.kt` |
| 本轮工作区范围 | `git diff --check` 与既有六文件 allowlist 对照 | 隔离工作树；Windows | 未改变 W01 六文件 allowlist；未改主工作树或 W02/W03/W04/W05/W06 所有者路径。命令离线运行，未执行 App/AAR/APK 构建、ADB、模拟器或真机验证。 | 六个 W01 文件 |

## 限制与待验

- Checklist 的 A03/A07/A08/A10 及宿主侧 A04/A05 尚未完成。Core 已提供首批 continuation checkpoint 和 JVM 重建路径；W02 仍需接入持久 Store、控制输入先持久化、会话服务、AskUser exact delivery lookup、入站 actor 授权与会话队列。当前 checkpoint 只覆盖模型步骤间的已应用暂停，以及 AskUser 精确投递前/后的安全边界；开放工具批内暂停仍只支持同进程恢复，活动视觉请求暂停后的继续也没有跨进程 checkpoint。缺少与请求匹配的 checkpoint 时，宿主必须收敛为 INTERRUPTED，不能声称恢复成功或重放控制。
- App 需由 W02 在穷尽 `AgentEvent` 的分支中接收 `AgentEvent.Snapshot` 并聚合跨会话状态。此批未做 App 构建。
- 插件工具 ToolQuery 成功凭据与执行时权限复核已在 Core ReAct runtime 接通；脱敏工具进度未加入 `AgentEvent`，本批保留旧构造/消费 ABI。平台 source/scope 与 auto-login 能力只有 Core contract，W02/W04 的宿主、插件持久化和 UI 接线尚待交付。本阶段在隔离 worktree 做了 Core JVM 验证；没有对本批 Runtime 接线做 App 构建、插件 AAR 实际链接、模拟器或真机验证。

### 2026-12-06 · T03.03 Context 检视与显式压缩入口

- 新增窄宿主输入 `ContextOperationRequest`，包含会话、历史上界、可空实际模型引用、可选人格/当前输入和授权补充上下文；无模型时宿主可直接得到受控 `UNAVAILABLE`，无需构造 `AgentRequest`、执行身份或 ReplySubmitter。现有 AgentRequest 编译路径映射到同一 ContextOperationRequest 投影助手，旧 `compile`/超限恢复入口与调用方式保留。
- `inspectContext` 只读取历史投影和有效摘要，并用本地 `ContextTokenCounter` 估算所给输入、工具定义和有效窗口；返回输入上限、压缩触发线、回落目标、估算来源、历史/未答/受保护轮次数量及摘要覆盖范围，不返回正文或凭据，不请求模型、不提交摘要。模型、预算、上下文或本地估算不可用时返回 `UNAVAILABLE`。
- `compactHistory` 仅在显式调用时运行一次无工具独立摘要请求。未答、截断、稀疏边界前保护轮次和近期轮次沿用现有候选选择；只在同一估算投影严格下降后进行历史/摘要重读、确认候选前提未变化并检查协程取消，再委托 `HistorySummaryStore.commit` 做覆盖/重叠校验。手动路径中历史、候选、输入/输出摘要各计数阶段的异常或负值均归 `Unavailable(TOKEN_ESTIMATE_UNAVAILABLE)`，但不改变原 `compile` 的自动压缩失败/兜底行为。正常无候选/无下降/快照变化/Store 拒绝返回 `NoChange`；模型请求失败、持久读取/提交异常返回独立 `Failed`；模型或预算不可用返回 `Unavailable`。原始 HistoryRead 记录不被改写；取消照常传播。
- API：`inspectContext(ContextOperationRequest, toolDefinitions = emptyList())`；`compactHistory(ContextOperationRequest)`。结果 DTO 为 `ContextInspectionResult` 和 sealed `ContextCompactionResult`（`Compacted` / `NoChange` / `Unavailable` / `Failed`）。估算仅标为 `LOCAL_ESTIMATE`，不声称 provider exact；inspection 不做网络可用性探测。`compactHistory` 每次最多提交一个安全候选，宿主需继续负责 idle/所有者门禁、后台 Job、命令路由与 UI。
- 本批文件：`core/src/main/kotlin/com/elymbot/core/context/ContextCompiler.kt`、`core/src/test/kotlin/com/elymbot/core/context/ContextCompilerTest.kt`、本 Feedback。`ContextBudget.kt` 未改动，已有默认窗口/预留/触发/目标与小窗口行为继续复用。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| A07 上下文检视与显式压缩 Core JVM 定向回归 | `gradlew.bat :core:test --tests com.elymbot.core.context.ContextCompilerTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；隔离 Windows Core JVM worktree | BUILD SUCCESSFUL，33/33：0 失败、0 错误、0 跳过。覆盖检视只读/本地估算/摘要覆盖和未答保护、无模型/计数不可用、压缩严格下降且保留原始记录、无安全前缀/无下降、摘要请求失败、Store 读写失败/正常拒绝、候选前重读发现快照变化及调用者取消。另验证非空历史计数失败在模型调用前返回 Unavailable，摘要后估算异常或负值不提交。首次测试编译暴露 fake gateway 回调未声明为 suspend 的夹具问题，修正夹具；后续定向复跑通过。 | `core/src/test/kotlin/com/elymbot/core/context/ContextCompilerTest.kt` |
| 本批差异检查 | `git diff --check -- core/src/main/kotlin/com/elymbot/core/context/ContextCompiler.kt core/src/test/kotlin/com/elymbot/core/context/ContextCompilerTest.kt` | 隔离 Windows Core JVM worktree | 通过，无空白错误。只改以上 Core 源码/测试与 W01 Feedback；未改 ContextBudget、App、ReAct、命令枚举、其他 Worker 路径或主工作树。未运行 App/AAR/APK、ADB、模拟器或真机检查。 | 本节所列 Core 文件 |

### 2026-12-07 · T03.02 工具失败熔断与受限收尾

- 非 Reply 工具连续失败到 3 次时，Runtime 在安全边界发一次结构化纠偏指令，并为同批尚未开始的调用生成原 ID 配对结果；到 5 次停止继续调用并进入唯一收尾。有效的新成功结果、同轮 Steering 或 Answer 会重置失败/停滞计数；Pause/Resume 不重置。AskUser 的 exact delivery gate 与已提交请求语义保持原样。
- 短周期检测保留最近两步的模型工具调用指纹，比较工具名、规范化参数、结果状态与有界结果文本；周期 1 或 2 的重复批次在第 3 次重复后纠偏、第 5 次重复后熔断。成功但重复的输出不会被误认为新进展；不同的新成功结果重置计数，同时保留短窗口种子用于后续 ABAB 比较。指纹仅为执行期间的 SHA-256 摘要，不写日志或持久层。
- 对结构化 `UNKNOWN` 或 `APPLIED` 结果，Runtime 在当前执行轮内按工具名和规范化 JSON 参数阻止相同操作再次执行，避免模型重复提交可能已经生效的外部操作；不同的核实操作仍可继续。`SAFE_TO_RETRY && NO_EFFECT` 结果保留模型按纠偏指令作出的受控判断，Runtime 不自动重放任何工具调用。
- 当模型或工具预算触发收尾，且配置的模型/工具上限均至少为 2，最多保留一次模型请求与一次工具调用，仅广告和接受一个 `reply` 调用；其他收尾工具调用全部配对并拒绝。模型返回普通文本时沿用宿主 Reply fallback。默认总上限 8 次模型请求/16 次工具调用不变；上限不足以预留时仍允许至少一个普通操作步，并在硬上限处返回 `EXECUTION_LIMIT` 或 `TOOL_LIMIT`。Stop 在收尾前继续优先。
- 新增 7 个 ReAct 回归，覆盖未知/已生效副作用的等价 JSON 参数重试阻止、3/5 失败阈值及 ABAB 成功结果循环、有效进展和 Steering 复位、Stop 覆盖熔断收尾、未开始 tool call ID 配对、唯一 Reply 收尾，以及小预算仍可执行普通工作步。
- 本批变更文件：`core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt`、`core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt`、本 Feedback。未改 W03 工具注册/契约、App、其他 Worker 路径或主工作树。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| A07 Core Runtime 工具熔断与收尾定向回归 | `gradlew.bat :core:test --tests com.elymbot.core.agent.ReActAgentRuntimeTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；隔离 Windows Core JVM worktree | BUILD SUCCESSFUL，63/63：0 失败、0 错误、0 跳过。定向任务完成生产与测试 Kotlin 编译。首次生产编译发现成员扩展函数不能用函数引用，改为 lambda 后编译通过；首次回归中一个新用例错误要求最终请求继续携带已被上下文投影移出的旧结果，另两项旧测试仍假设预算内会继续调用普通工具；改为按相邻请求核对 ID 配对并验证末端只开放 Reply 后复跑通过。 | `core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt` |
| 本批差异检查 | `git diff --check -- core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt docs/work/T03-会话运行可靠性与诊断/feedback/W01-Core运行与上下文-feedback.md` | 隔离 Windows Core JVM worktree | 通过，无空白错误。未执行 App/AAR/APK 构建、ADB、模拟器或真机验证。 | 本节所列 3 个文件 |

### 2026-12-08 · Hydrogen 返审：熔断顺序与收尾边界

- 连续失败现在只按工具调用顺序记账：成功调用立即清掉此前失败 streak；后续失败继续累加。批次级停滞识别只维护短周期种子和停滞状态，不再因该批早先的成功结果清除后续发生的失败。新成功结果可以清停滞状态，最近两步指纹仍保留以识别后续 ABAB。
- 收尾模型请求在通过响应后的控制检查、并开始 Reply/最终文本提交后才标记为已使用。模型响应返回本身不代表送达；Steering 取消尚未开始提交的提前收尾后，控制会清除失败熔断，剩余硬预算仍可用于后续工作并保留至多一次 Reply 收尾。已接受的 Reply 不会重新提交，所有调用继续受原 maxModelCalls/maxToolCalls 限制。
- 收尾只允许的 Reply 约束被违反时，终态沿用收尾触发原因；工具预算触发仍报 `TOOL_LIMIT`，失败/停滞熔断报 `EXECUTION_LIMIT`。已有 Reply 后若新工具失败/副作用导致进入收尾，模型给出的非空纯文本仍通过同一 `ReplySubmitter` fallback 发送最终说明；此前已成功的 Reply 不被重发。
- 新增 4 个真实 ReAct 回归覆盖同批“成功后失败”顺序、Steering 取消未产出响应的早期收尾且后续只提交新的最终 Reply、预算触发收尾时错误工具维持 `TOOL_LIMIT`，以及已有 Reply 后纯文本收尾送达。既有 UNKNOWN/APPLIED 回归加强为 JSON 对象键顺序和空白变化等价的参数。
- 本次仍仅修改 `core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt`、`core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt` 与本 Feedback；没有修改主工作树或其他 Owner 路径。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| A07 Hydrogen 熔断返审定向回归 | `gradlew.bat :core:test --tests com.elymbot.core.agent.ReActAgentRuntimeTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；隔离 Windows Core JVM worktree | BUILD SUCCESSFUL，67/67：0 失败、0 错误、0 跳过；生产与测试 Kotlin 编译通过。初次新回归将 UNKNOWN 操作因等价参数被正确阻止后的拒绝误算为 source 执行次数，调整为断言原 call ID 已回配且 source 没有重执行后通过。 | `core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt` |
| 返审差异检查 | `git diff --check -- core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt docs/work/T03-会话运行可靠性与诊断/feedback/W01-Core运行与上下文-feedback.md` | 隔离 Windows Core JVM worktree | 通过，无空白错误。未执行 App/AAR/APK 构建、ADB、模拟器或真机验证。 | 本节所列 3 个文件 |

### 2026-12-08 · Hydrogen 二次返审：收尾安全点和最终说明

- `closeoutUsed` 不再在初始模型请求或上下文恢复请求返回时设置。执行者在每个安全边界先让出协程调度，再消费控制；Reply-only 收尾在预执行控制检查通过后才标记已开始，纯文本收尾在提交前控制检查通过后才标记并调用 Reply fallback。Steering/Pause→Steer 可以阻止尚未开始的收尾 Reply，失败触发器被复位后仍能使用硬预算内剩余的唯一收尾机会；模型和工具计数不回退、不突破上限。若收尾请求来自 ContextLimit 恢复，同样等待响应后的控制边界再执行，不提前消费标记；硬预算耗尽时不会额外发模型请求。
- `STOP` 文本结果先处理同轮控制，再判断是否可安全结束。若先前 Reply 仍处于安全尾部，则不重发其内容；若后续工具失败或副作用已使尾部不安全，则将非空最终文本通过原有 fallback 提交，即使这次模型响应不是 `closeoutOnly`。
- 新增 3 个实际 ReAct 回归：收尾模型已完成 Reply 响应后，Pause 再 Steering 阻止原 Reply 提交并使用剩余的一次 Reply 收尾；上下文超限恢复的收尾响应遵从 Pause/Steer 安全点且不突破模型硬预算；普通（非 closeoutOnly）STOP 文本在早先 Reply 后发生工具失败时被作为最终说明提交。已有收尾 Reply/纯文本安全检查及失败后最终说明路径均通过。
- 本批仍仅修改 Runtime、对应测试和本 Feedback 三个原授权文件；没有改主树或其他 owner 路径。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| A07 Hydrogen 二次返审 ReAct 定向回归 | `gradlew.bat :core:test --tests com.elymbot.core.agent.ReActAgentRuntimeTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；隔离 Windows Core JVM worktree | BUILD SUCCESSFUL，70/70：0 失败、0 错误、0 跳过；生产与测试 Kotlin 编译通过。覆盖初始与 ContextLimit 恢复收尾在模型返回后执行 Pause/Steer 检查、预算内唯一 Reply 收尾、先前已接受 Reply 的去重，以及普通模式下故障后的最终纯文本提交。 | `core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt` |
| 二次返审差异检查 | `git diff --check -- core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt docs/work/T03-会话运行可靠性与诊断/feedback/W01-Core运行与上下文-feedback.md` | 隔离 Windows Core JVM worktree | 通过，无空白错误。未执行 App/AAR/APK 构建、ADB、模拟器或真机验证。 | 本节所列 3 个文件 |

### 2026-12-09 · Hydrogen 三次返审：最后 Reply 工具额度

- Reply-only 收尾的控制检查现在位于最后工具额度与 `closeoutUsed` 记账之前。控制快照只报告已开始的工具调用数；只有进度快照返回且 Stop/Pause/Steer 安全检查通过后才增加工具计数、消耗收尾机会并进入 Reply 执行。进度快照发送期间遇到 Pause→Steer 时，未启动 Reply 仍按原 call ID 配对，最后一个工具额度保持可用；模型/工具硬上限仍按真实已开始请求/调用计数。
- 新增确定性 ReAct 回归把 `maxToolCalls=7` 配置为 6 个先前调用加 1 个收尾 Reply，并在第 7 个模型响应后的最后 Reply 进度快照处注入 Pause→Steer。验证未提交的 Reply 被配对为未开始、没有虚扣最后额度或重复先前已接受 Reply，随后唯一 Reply 收尾成功，累计工具调用不超过 7。
- 本批仍仅修改原授权 Runtime、ReAct 测试和 W01 Feedback 三文件；没有修改主树、其他 owner 路径或 Git 状态。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| A07 Hydrogen 最后工具额度边界回归 | `gradlew.bat :core:test --tests com.elymbot.core.agent.ReActAgentRuntimeTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；隔离 Windows Core JVM worktree | BUILD SUCCESSFUL，71/71：0 失败、0 错误、0 跳过；生产与测试 Kotlin 编译通过。覆盖最后 Reply 进度快照期间的 Pause→Steer、未开始调用配对及保留额度后唯一收尾。 | `core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt` |
| 三次返审差异检查 | `git diff --check -- core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt docs/work/T03-会话运行可靠性与诊断/feedback/W01-Core运行与上下文-feedback.md` | 隔离 Windows Core JVM worktree | 通过，无空白错误。未执行 App/AAR/APK 构建、ADB、模拟器或真机验证。 | 本节所列 3 个文件 |

### 2026-12-09 · T03.02 跨进程暂停与 AskUser 首批 Core continuation

- 新增可选 `AgentContinuationStore` 和 `AgentRuntimeContinuation`。宿主可将 `AgentContinuationCheckpoint` 原子提交、按 exact `AgentExecutionKey` 非消费读取、按 checkpoint ID 一次性 claim 或 discard。`ReActAgentRuntime` 的尾部 `continuationStore` 参数默认空，旧构造和 `run(request)` 不变；新宿主可调用 `resume(request)`。恢复前 Core 校验执行键、原始 `turnInitiator` 和原请求 fingerprint；不匹配或缺失 checkpoint 以受控失败结束，不消费 checkpoint、不调用模型或工具。
- checkpoint 只在安全边界包含已闭合的模型/工具消息和当前轮预算、已接受 Reply 去重信息、熔断/收尾状态、未知副作用指纹、AskUser exact submission 锚点及控制状态。恢复保留模型/工具调用计数和硬上限，旧的 opaque ToolQuery receipt 不持久化，恢复从空 receipt set 开始；插件工具需在当前 registry 下再次成功执行 ToolQuery 才会重新广告。当前 ToolRegistry 尚无将安全查询事实按活动安装身份和当前授权复校后签发新 receipt 的 capability。含消息正文的 closed batches 属会话私有数据，宿主存储必须沿用会话现有的私有保护；checkpoint 不携带模型凭据或授权回调。
- 对本批支持恢复的边界，配置 Store 后 Core 只有在 `commit(checkpoint)` 确认持久化成功才发对应 PAUSED/WAITING 快照；false 或异常不伪装成已持久挂起。无 Store 配置及上述范围外的进程内暂停仍保留既有快照行为，但不代表可跨进程恢复。`read` 不消费仍挂起的状态；实际 Resume/Answer/Steer 应用前，Core 对准确 checkpoint 执行一次性 `claim`。`acceptedControlIds` 只记录已在单写者安全边界应用的 control ID；仅排队获 Accepted 的输入不进 checkpoint。Stop 继续优先，未应用的持久控制应由宿主先写入 durable inbox，再调用 `AgentRuntimeControl.control`；无匹配 continuation 的进程重启不能重放。
- AskUser 工具批完成后先提交 `ASK_USER_DELIVERY_PENDING` checkpoint，再按 exact execution key + submission ID 查询宿主 durable `DELIVERED && historyVisibilityGate`。恢复 pending checkpoint 时只重新查该送达事实，不重新提交问题。只有事实成立后才提交 `WAITING_FOR_ANSWER` checkpoint 并报告等待状态；Accepted/排队回执不算送达。
- 暂不承诺开放工具批内 Pause 的跨进程恢复：它仍在当前进程按原语义保留未开始调用及原 call ID；该路径不写 checkpoint。活动视觉步骤的暂停也未接入 continuation Store。宿主尚未接入 `resume`/Store、控制 inbox 与 actor 认证；本批不包含 Android DB migration 或 App 构建，因此接口和 fake Store 路径已验证，端到端持久化仍待 W02。
- 本批变更文件：`core/src/main/kotlin/com/elymbot/core/contract/AgentContracts.kt`、`core/src/main/kotlin/com/elymbot/core/contract/AgentRuntimeControl.kt`、`core/src/main/kotlin/com/elymbot/core/agent/AgentControlCoordinator.kt`、`core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt`、`core/src/test/kotlin/com/elymbot/core/agent/AgentControlCoordinatorTest.kt`、`core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt` 和本 Feedback。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| A04/A05 Core continuation 编译 | `gradlew.bat :core:compileKotlin --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；隔离 Windows Core JVM worktree | BUILD SUCCESSFUL。验证本批 Core 合约、协调器及 Runtime 可编译；不代表 Android 宿主接线。 | `core/src/main/kotlin/com/elymbot/core/contract/AgentContracts.kt`、`core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt` |
| Core 控制与 Runtime 重建回归 | `gradlew.bat :core:test --tests com.elymbot.core.agent.ReActAgentRuntimeTest --tests com.elymbot.core.agent.AgentControlCoordinatorTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；隔离 Windows Core JVM worktree | BUILD SUCCESSFUL，87/87：ReActAgentRuntimeTest 75、AgentControlCoordinatorTest 12；0 失败、0 错误、0 跳过。报告确认时间为 2026-12-09。覆盖模型边界 Pause 后同一 execution 重建、预算/原 initiator/fingerprint 匹配、错 initiator 不消费 checkpoint、exact AskUser gate 送达前后恢复且不重复提交问题、已接受 Reply 文本去重、Store commit 失败不发挂起快照、恢复前已应用 control ID 幂等，以及批内 Pause 不写跨进程 checkpoint并保留同进程调用配对。 | `core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt`、`core/src/test/kotlin/com/elymbot/core/agent/AgentControlCoordinatorTest.kt` |
| 本批差异检查与文件范围 | `git diff --check`；对照本批七文件 allowlist | 隔离工作树；Windows | 通过，无空白错误。仅修改本节所列 Core 文件、对应 JVM 测试与 W01 Feedback；未改主工作树、W02/W03/W04/W05/W06 所有者路径、DB、App 或模型 ABI。未执行 App/AAR/APK 构建、ADB、模拟器或真机检查。 | 本节所列七个文件 |

### 2026-12-09 · Hydrogen 复审修复：挂起提交竞态与 AskUser 恢复

- STOP 文本响应在安全点之前将 `checkpointBoundaryAvailable` 恢复为 true；Steering 使 STOP 分支继续后，后续 Pause 能在下一条模型请求取消后提交 checkpoint，不会出现本地 PAUSED、Store 无可恢复记录的情况。
- `commitCheckpoint` 现在返回是否可发布该暂停/等待快照，并在 durable commit 后重读 Coordinator 状态。若 Pause/AskUser 转 WAITING 的 commit 期间收到 Stop 或其他控制，不发过时的 PAUSED/WAITING 快照，保留已提交 checkpoint 供单写者在下一安全点处理；Stop 路径再精确 discard。
- AskUser delivery pending 状态收到 Pause 后，Resume 不再 claim 并删除唯一 checkpoint；它提交新的 `ASK_USER_DELIVERY_PENDING` checkpoint，记入已应用的 Resume control ID，并保留同一个 AskUser submission ID。允许该中间 checkpoint 记录 delivery 已确认但尚未由 Coordinator 转为 WAITING，恢复时再推进到 WAITING。
- 当同一闭合工具批既有可纠偏 Reply rejection 又已提交 AskUser 时，checkpoint 记录待结算的 rejection 与是否允许纠偏。用户 Answer 在另一个 Runtime 实例恢复后仍会消费同一批工具结果并收到原 Reply 纠偏指令；不可纠偏拒绝仍按协议失败处理。没有持久化 `ToolQueryReceipt`：恢复后插件工具需重新查询；复校安全 claim 并签发当前 receipt 的 registry API 仍需 W03 独立提供。
- 新增或扩展 5 个 ReAct 回归：STOP 文本后的 Steering 再 Pause 仍能写 checkpoint；PAUSED 与 WAITING checkpoint 提交期间分别注入 Stop/Answer，验证不会发陈旧阶段快照且后续控制结算；AskUser pending 的 Pause→Resume 保留唯一 checkpoint 与 applied ID；可纠偏 Reply rejection + AskUser 后跨 Runtime 重建并 Answer，校验 call ID 配对和纠偏指令未丢。
- 本轮仍限原七文件 allowlist；没有改主工作树、Room/App、W03 工具契约/注册表、ADB 或 Git。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| Hydrogen continuation ReAct/Coordinator 定向回归 | `gradlew.bat :core:test --tests com.elymbot.core.agent.ReActAgentRuntimeTest --tests com.elymbot.core.agent.AgentControlCoordinatorTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；隔离 Windows Core JVM worktree | BUILD SUCCESSFUL，90/90：ReActAgentRuntimeTest 78、AgentControlCoordinatorTest 12；0 失败、0 错误、0 跳过。Core 与测试 Kotlin 编译通过。首次编译发现 `commitCheckpoint` 新 Boolean 函数漏显式 return，修正后复跑通过。 | `core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt`、`core/src/test/kotlin/com/elymbot/core/agent/AgentControlCoordinatorTest.kt` |
| 本轮差异与文档检查 | `git diff --check`；`python check_utf8_docs.py docs/work/T03-会话运行可靠性与诊断/feedback/W01-Core运行与上下文-feedback.md` | 隔离工作树；Windows | 通过；Feedback UTF-8、mojibake 与 Markdown fence 检查通过，无 whitespace 错误。未重跑 W03 专属 suite；未执行 App/AAR/APK、ADB、模拟器或真机验证。 | 本节所列七个文件 |

### 2026-12-09 · Hydrogen 窄复审：恢复作用域与降低预算

- Reply rejection 纠偏只在本次恢复 checkpoint 自带 AskUser rejection 状态时结算一次。恢复后的运行若进入新工具批次并遇到新的 Reply rejection + AskUser，Answer 仍由该批本地处理；不会受 `restoredCheckpoint` 非空这一历史事实影响而抢先消耗纠偏机会。
- 若恢复时宿主运行上限低于 checkpoint 已消费的模型或工具调用数，Core 在创建活动 Coordinator 和 claim checkpoint 前明确以 `EXECUTION_LIMIT` 或 `TOOL_LIMIT` 失败。原 durable checkpoint 保留，未发模型/工具请求，宿主可在预算恢复后再处理原 continuation。
- 新增 ReAct 回归覆盖：从无 rejection 的 AskUser checkpoint 恢复并回答后，当前 Runtime 的后续批次产生新的可纠偏 Reply rejection 和 AskUser；第二次 Answer 后模型恰好获得一次 Reply 纠偏指令并成功结束。另覆盖模型与工具预算降低时均在不 claim 原 checkpoint 的情况下失败。
- 本轮仍在原七文件 allowlist 内；没有改 W02/W03/W04/W05/W06 文件、主工作树、App、Git 或设备。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| Hydrogen 窄项 continuation ReAct/Coordinator 回归 | `gradlew.bat :core:test --tests com.elymbot.core.agent.ReActAgentRuntimeTest --tests com.elymbot.core.agent.AgentControlCoordinatorTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；隔离 Windows Core JVM worktree | BUILD SUCCESSFUL，92/92：ReActAgentRuntimeTest 80、AgentControlCoordinatorTest 12；0 失败、0 错误、0 跳过。生产与测试 Kotlin 编译通过。一个测试 fake 的 override 参数名产生 Kotlin 命名警告，不影响编译或测试结果。 | `core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt`、`core/src/test/kotlin/com/elymbot/core/agent/AgentControlCoordinatorTest.kt` |
| 本轮差异与文档检查 | `git diff --check`；`python check_utf8_docs.py docs/work/T03-会话运行可靠性与诊断/feedback/W01-Core运行与上下文-feedback.md` | 隔离工作树；Windows | 通过；未重跑 W03 专属 suite，未执行 App/AAR/APK、ADB、模拟器或真机验证。 | 本节所列七个文件 |

### 2026-12-12 · A07 长延迟进展与未知模型窗口回退

- W01 既有 `ReActAgentRuntimeTest` 已覆盖 3 次纠偏/5 次熔断、有效进展和转向清计数，以及活动模型单步超时；未覆盖多个仍在单步限时内的延迟请求累计超过限时后继续推进。本次新增 `longAggregateModelDelayWithProgressDoesNotTimeoutTheTurn`：每个模型请求延迟 40 ms、单步限时 50 ms，两个模型步各执行一个返回新状态的成功工具调用，随后接受一次 Reply 并完成终态；四个模型请求累计经过 160 ms，验证没有整轮固定时长误杀。
- `ContextCompiler` 默认使用 `DefaultModelContextBudgetProvider()`；该 provider 在没有模型专用窗口信息时返回 `ContextBudget()`。既有 `preservesHistoryBetweenCompactionTargetAndTrigger` 已通过默认 compiler 间接覆盖该回退。本次新增 `defaultModelBudgetUsesFallbackWhenWindowIsUnknown` 显式核对未知窗口模型使用 256,000 窗口、208,000 输入上限和 96,000 压缩目标；未改变生产预算逻辑。
- 首次用 Gradle `--tests Class#method` 过滤时未匹配任何测试；更正为 `Class.method` 后，首轮运行中预算回退 selector 通过，延迟进展 selector 因 fake 未响应 Reply 后的最终 STOP 模型请求而失败。补齐该 fake 响应后，两个目标 selector 均通过。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| A07 长延迟逐步进展与未知模型窗口回退 | `gradlew.bat :core:test --tests com.elymbot.core.agent.ReActAgentRuntimeTest.longAggregateModelDelayWithProgressDoesNotTimeoutTheTurn --tests com.elymbot.core.context.ContextCompilerTest.defaultModelBudgetUsesFallbackWhenWindowIsUnknown --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；Core JVM | `BUILD SUCCESSFUL`；2 tests、0 skipped、0 failures、0 errors。 | `core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt`、`core/src/test/kotlin/com/elymbot/core/context/ContextCompilerTest.kt` |

### 2026-12-12 · A04/A05 AskUser 送达故障与控制边界 Core 回归

- 新增 `askUserDeliveryLookupFailureFailsClosedAndKeepsPendingCheckpoint`：AskUser 已接受但 durable delivery lookup 抛异常时，Runtime 以 `FAILED/INTERNAL` 收敛，不进入 `WAITING_FOR_ANSWER`、不再次请求模型或重复提交问题，并保留未确认的 `ASK_USER_DELIVERY_PENDING` checkpoint，供宿主之后恢复核对。
- 复用既有 Core 回归：`AskUserQuestionToolSourceTest.rejectedUnknownOrMissingStableIdsNeverProduceWaitMetadata` 覆盖提交拒绝、失败、抛错/未知及缺稳定 ID 均不生成等待元数据（此前 79/79 Core suite 已包含该类）；`askUserDoesNotEnterWaitingUntilExactDeliveryCallbackAndThenContinuesSameTurn` 注入未确认（false）送达事实，直到精确 callback 才等待并继续同一轮；`modelBoundaryPauseCanBeRebuiltWithoutResettingTheModelBudget` 与 `pauseWaitsForActiveToolBoundaryAndResumeContinuesSameToolBatch` 覆盖模型/工具边界暂停及恢复；`steerIsRejectedUntilAskUserDeliveryAndPauseResumeDoNotChangeTheFactGate` 覆盖送达前暂停/恢复不打开问答门；`stopWinsExactAskUserBackfillAndCallbackRace`、`stopQueuedDuringPauseCheckpointCommitSuppressesTheStalePauseSnapshot` 覆盖 Stop 优先及不发布过期阶段快照；`cancellationWhileWaitingForAskUserPropagatesAndRetiresOnlyThatExecution` 覆盖取消传播；`stopOverridesQueuedSteerAtToolBoundaryAndClosesRemainingCalls` 覆盖活动工具完成后 Stop 覆盖 Steering，未开始工具不产生副作用。既有 `steeringClosesUnstartedCallsAndAppliesToTheSameTurn` 覆盖 Steering 下未开始调用按原 ID 配对。
- 本批仅新增一条测试，不改 Core 生产逻辑、App 或插件。下列定向回归在隔离 Windows Core JVM worktree 执行；基线 `597697899aec2a9c947e73084b493b188cb5d306`，当时工作树另含此前 A07 的测试编辑及其他 Worker 改动，均不纳入本条证据范围。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| A04/A05 AskUser 投递故障、暂停恢复与并发 Stop 定向回归 | `.gradlew.bat :core:test --tests com.elymbot.core.agent.ReActAgentRuntimeTest.askUserDeliveryLookupFailureFailsClosedAndKeepsPendingCheckpoint --tests com.elymbot.core.agent.ReActAgentRuntimeTest.askUserDoesNotEnterWaitingUntilExactDeliveryCallbackAndThenContinuesSameTurn --tests com.elymbot.core.agent.ReActAgentRuntimeTest.steerIsRejectedUntilAskUserDeliveryAndPauseResumeDoNotChangeTheFactGate --tests com.elymbot.core.agent.ReActAgentRuntimeTest.stopWinsExactAskUserBackfillAndCallbackRace --tests com.elymbot.core.agent.ReActAgentRuntimeTest.cancellationWhileWaitingForAskUserPropagatesAndRetiresOnlyThatExecution --tests com.elymbot.core.agent.ReActAgentRuntimeTest.modelBoundaryPauseCanBeRebuiltWithoutResettingTheModelBudget --tests com.elymbot.core.agent.ReActAgentRuntimeTest.pauseWaitsForActiveToolBoundaryAndResumeContinuesSameToolBatch --tests com.elymbot.core.agent.ReActAgentRuntimeTest.stopOverridesQueuedSteerAtToolBoundaryAndClosesRemainingCalls --tests com.elymbot.core.agent.ReActAgentRuntimeTest.stopQueuedDuringPauseCheckpointCommitSuppressesTheStalePauseSnapshot --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；隔离 Windows Core JVM | `BUILD SUCCESSFUL`，9/9：0 失败、0 错误、0 跳过；Core 测试编译通过。编译输出有既存 fake 的 override 参数名警告。 | `core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt` |
