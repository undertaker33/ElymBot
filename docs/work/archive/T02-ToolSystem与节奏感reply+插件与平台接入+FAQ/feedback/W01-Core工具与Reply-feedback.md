# W01 · Core 工具与 Reply Feedback

## 实际结果

- 2026-11-22 完成 T02.01 Core 入口接线。`AgentRequest` 以默认字段新增规范化消息、宿主注册工具、访问策略和 `ReplySubmitter`；保留 T01 的 `currentInput`、`toolSources` 与既有构造调用。
- 新增 `AgentMessage`、路由、引用和文本/图片/音频/视频/文件段契约；媒体使用 Core/JVM 可见的稳定资源引用。
- 新增宿主创建的 `ToolRegistration` 与插件安装实例身份。`ToolRegistry` 使用同一作用域规则筛选目录并执行；在可挂起的状态回调之后、调用工具之前重查宿主授权，授权和工具执行共用每工具超时。默认策略保留 Host 工具，未配置宿主策略的插件工具不显示且被拒绝。
- `ReActAgentRuntime` 将请求身份和来源传入授权与工具上下文，按模型工具批次和批内顺序赋予稳定序号；原 T01 文本和流式事件路径未切换。
- Reply 提交契约以会话、执行、尝试、轮次、宿主工具批次序号、批内调用序号及模型调用 ID 标识。`Accepted` 表示 App 已将整组有序消息持久入队，不表示渠道送达。
- 2026-11-22 完成 T02.02 Core Reply 运行路径。只有提供 `ReplySubmitter` 的请求注册内置 `reply` 工具并走完整非流式响应；每次工具调用按序提交并以模型调用 ID 回填受控状态，单次支持 1–8 条消息、单条最多 4,000 字符、合计最多 12,000 字符、建议间隔 0–30,000 ms。Core 不等待间隔或外部送达。
- Reply 已受理后 Agent 可继续调用普通工具或再次提交 Reply。opt-in 请求中的普通模型正文及原始工具失败反馈不发为用户事件；普通正文未伴随有效 Reply 时以 `FAILED/PROTOCOL` 结束。结构化工具能力未知或不支持时在调用模型前受控失败。
- opt-in 空白 STOP 且从未调用 `reply` 时以 `COMPLETED` 结束，并通过默认值为 false 的 `AgentEvent.Finished.successfulSilence` 明确标记。Reply 被拒绝或失败后空白 STOP 不记为静默成功。`HistoryRecord.successfulSilence` 默认 false；上下文只接纳明确标记的用户单行静默轮次，或者含用户和已完成助手消息的轮次，并逐行滤除未完成记录。
- 历史读取输出该静默标记。明确截断的已完成消息、因读取 token 边界截断的已完成消息，以及分页停止时可能不完整的最旧轮次仍整体排除，避免摘要覆盖该轮已提交但未完整读入的其他 Reply。
- 2026-11-23 为 T02.05 交付最小 Core 插件 ABI：签名制品提供 `PluginEntrypoint`，由已验证宿主传入 `PluginHostContext.installationIdentity`；同步 `prepare` 返回 `PluginHandle`，只贡献 `ToolSource` 并提供 `close()`。宿主加载器负责快照来源列表，再包装为带宿主安装身份的 `ToolRegistrationOwner.Plugin`；准备异常透传给加载器处理。
- 2026-11-23 修复结构化工具能力探测假阴性。`probeToolCalls()` 现在与正式 Reply 请求一样使用兼容服务自动选择工具；移除了 `requestCompletion()` 与请求编码器中的强制选择私有参数和序列化分支。只有终态 `TOOL_CALLS`、唯一工具名为 `capability_probe` 且参数值匹配探测请求时才返回 `SUPPORTED`。
- 已将现有配置模型 App 接受测试改为要求一次 `reply` 工具调用提交两条指定文本，间隔分别为 0 和 1,200 ms；验证两条消息按序到达 App，并从 Room 投递记录核对持久化的 `availableAtEpochMillis` 差值。尚未执行此 App 测试。
- 2026-11-24 针对总控提供的脱敏中英文真实模型对照，在 opt-in Reply 路径加入一次受限纠正请求：只有非空普通正文以 `STOP` 返回、此前无工具批次、无已受理 Reply、`reply` 当前已广告且模型调用预算尚有余量时，才在同一执行和尝试中将一条中英双语回复指引附到 persona 后重试。指引只进入紧接的一次模型请求，取得该响应后恢复基准请求；首次原始正文不进入下一请求上下文或用户事件。纠正后仍返回普通正文，或返回空白 `STOP` 且没有已受理 Reply，均继续按 `FAILED/PROTOCOL` 处理；首次合法空白 `STOP` 的静默语义不变。新增 runtime 回归用例覆盖中文正文后成功 Reply、连续普通正文、纠正后空白 `STOP`、预算耗尽及已受理 Reply。此轮由总控执行编译与 MuMu 复验，Worker 未运行 Gradle 或设备操作。

## 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T02.01 A01` | `.\gradlew.bat :core:test`；合成 Core JVM 测试 | Gradle Wrapper 9.9.1、JDK 17 工具链、Kotlin 2.4.21 | 通过，61/61 测试。覆盖注册工具可见与执行作用域一致、来源授权、安装实例撤销、挂起状态回调间撤权、策略失败/超时、未知工具、非法参数、取消、批次重复调用 ID、跨批次重复模型 ID、逐调用结果及序号。 | `core/src/test/kotlin/com/elymbot/core/tool/ToolRegistryTest.kt`；`core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt` |
| `T02.01 A05` | `.\gradlew.bat :core:test`；合成 Core JVM 契约测试 | Core Kotlin/JVM；无 Android 或插件实现依赖 | 通过。规范化输入携带消息、来源、会话路由、目标、引用和五类内容段；Core 运行入口将来源与安装身份交给宿主策略和工具。 | `core/src/test/kotlin/com/elymbot/core/contract/CoreContractsTest.kt`；`core/src/main/kotlin/com/elymbot/core/contract/MessageContracts.kt` |
| `T02.02 A02–A03 · Core` | `.\gradlew.bat :core:test --offline --console=plain --tests '*ReplyRuntimeMockWebServerTest' --tests '*ReplyToolSourceTest' --tests '*ContextCompilerTest' --tests '*ToolRegistryTest' --tests '*ReActAgentRuntimeTest'` | OpenAI-compatible Core gateway、MockWebServer3、Core JVM | 通过。真实 HTTP 编解码及 Agent 路径验证 `stream=false`、多消息/重复 Reply、穿插普通工具、调用 ID 回填、入队后续跑、正文与失败反馈抑制、空白 STOP、拒绝、能力不足和投递取消。 | `core/src/test/kotlin/com/elymbot/core/agent/ReplyRuntimeMockWebServerTest.kt`；`core/src/test/kotlin/com/elymbot/core/tool/ReplyToolSourceTest.kt` |
| `T02.02 A05 · Core` | 上述定向测试；MockWebServer 请求体检查 | 合成五类 `AgentMessageSegment`、文本/图片 `ModelMessage` | 通过 Core 请求投影检查：请求包含文本与实际编码图片，不包含语音、视频和文件资源引用。App 正式适配入口的实际投影由 W02/W08 验证。 | `core/src/test/kotlin/com/elymbot/core/agent/ReplyRuntimeMockWebServerTest.kt` |
| `T02.02 A15 · Core` | `.\gradlew.bat :core:test --offline --console=plain` | Gradle Wrapper 9.9.1、JDK 17 工具链、Kotlin 2.4.21 | 通过，当前 Core 套件 73/73 测试。Opt-in 非流式路径覆盖视觉图片请求、工具批次上下文压缩和外部取消；历史测试区分明确静默、完成 Reply 与未完成行，并验证后续截断 Reply 不被部分摘要永久遮盖。 | `core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt`；`core/src/test/kotlin/com/elymbot/core/context/ContextCompilerTest.kt` |
| `T02.05 Core ABI handoff` | `.\gradlew.bat :core:test :core:jar --offline --console=plain` | Gradle Wrapper 9.9.1、JDK 17 工具链、Kotlin 2.4.21 | 总控协调运行成功；Core 测试 74/74 通过，契约消费方测试覆盖宿主身份传入、来源包装和 handle 关闭；Core JAR 构建通过。 | `core/src/main/kotlin/com/elymbot/core/contract/PluginContracts.kt`；`core/src/test/kotlin/com/elymbot/core/contract/PluginContractsTest.kt` |
| `T02.01 A01 · structured tool probe` | `:core:test --tests com.elymbot.core.model.OpenAiCompatibleModelGatewayTest` | JDK 17、Kotlin/JVM；总控辅助验证检出基线 `05dedcf` 并应用本次三个模型 adapter/test 文件 | 总控验证通过，23/23、0 跳过。正式能力探测请求体不含 `tool_choice`；探测仍按工具名、参数及终态校验。 | `core/src/test/kotlin/com/elymbot/core/model/OpenAiCompatibleModelGatewayTest.kt`；`core/src/main/kotlin/com/elymbot/core/model/OpenAiCompatibleRequestEncoder.kt` |
| `T02.01 A01 · configured model direct gateway` | 总控通过非流式生产网关发送相同探测工具 | MuMu；同一已配置模型与探测 schema | 1/1 通过。旧探测带 `tool_choice=required` 返回 HTTP 400；使用正式请求的自动工具选择得到 `capability_probe` 与 `TOOL_CALLS` 终态。 | `core/src/main/kotlin/com/elymbot/core/model/OpenAiCompatibleModelGateway.kt`；`core/src/test/kotlin/com/elymbot/core/model/OpenAiCompatibleModelGatewayTest.kt` |
| `T02.02 A02 · configured App Reply acceptance` | `ConfiguredModelAcceptanceTest#configuredTextModelListsProbesAndRepliesToATestPrompt` | MuMu Android 15 / x86_64，已配置真实模型 | 1/1 通过，0 跳过。模型探测识别结构化工具支持；App 同一 Reply 调用的两条消息均按序送达，Room 两个投递可用时间相差 1,200 ms。 | `app/src/androidTest/kotlin/com/elymbot/android/ConfiguredModelAcceptanceTest.kt` |
| `T02.02 · ordinary STOP correction` | `:core:test --tests '*ReActAgentRuntimeTest' --tests '*ReplyRuntimeMockWebServerTest' --offline` | Core Kotlin/JVM，JDK 17，基线 `f62fc5a` 与本轮变更 | 26/26 通过，0 跳过。覆盖一次纠正、恢复后移除临时指引、连续普通正文与纠正后空白 `STOP` 的受控失败、预算、既有 Reply 与首次合法静默。模拟 HTTP 校对第二请求不带首回包原文且没有第三条请求。 | [Core runtime 定向测试](../../../../../core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt) · [HTTP 定向测试](../../../../../core/src/test/kotlin/com/elymbot/core/agent/ReplyRuntimeMockWebServerTest.kt) |
| 源码检查 | `git diff --check -- core/src/main/kotlin/com/elymbot/core core/src/test/kotlin/com/elymbot/core` | 当前 Windows 工作区 | 通过；Git 提示工作文件的 LF 在后续写入时可能转换为 CRLF。 | `core/src/main/kotlin/com/elymbot/core/tool/ToolRegistry.kt` |

## 限制与待验

- W02 负责 App/Room 的 `ReplySubmitter` 持久提交、幂等键及 `TurnEntity.successfulSilence` 写入，并将成功标记映射到用户历史行。Core 已交付对应事件与历史字段；App 持久层语义需由 W02/W07 集成复验。
- 本包不实现 Android 或渠道适配。五类消息段的正式 App/平台入口、私有媒体读取授权、HistoryRead 渠道可见性仍需 W02/W04/W08 端到端验证。Core 合成投影只将当前 `ModelMessage` 中的文本和已支持图片交给兼容模型。
- T02.02 普通正文无有效 Reply 与结构化工具能力不足统一使用 `FAILED/PROTOCOL` 受控状态。本轮真实模型 App 复验覆盖本地投递。平台插件或 QQ 投递由后续集成验证。
- T02.05 本次只交付 Core ABI；签名校验、DEX/ClassLoader 实现、候选准备/激活/回退和实例关闭顺序由 W03/W02 实现并验证，Core 契约不验证插件制品或 Android 生命周期。

本轮 App 与 AndroidTest 使用基线 `05dedcf` 和此次模型兼容修复构建。App APK SHA-256 `6946D5265E119A07BFBE2DF7178657C7B7A27AA793C2F416645EE37918F3FB38`，AndroidTest APK SHA-256 `B068F028E8DD8838DD3227CDD885C1AE8310DF820B0EC26CA3D2685B10A09F18`。

## 2026-11-24 中文 Reply 实测复验

- 在 MuMu 的同一已配置模型复现。原英文请求收到结构化 `reply` 后完成；原中文请求收到有效 JSON，首个终态是普通正文 `STOP`，工具调用为零，Room 记录 `FAILED/PROTOCOL`。请求的媒体类型声明 UTF-8，脱敏形态检查未见替换字符。
- 用基线 `f62fc5a` 和本次变更运行 `:app:assembleDebug :app:assembleDebugAndroidTest --offline`，随后运行 `ConfiguredModelAcceptanceTest#equivalentChineseAndEnglishPromptsReceiveReplies`。MuMu 1/1 通过，0 跳过。两条等价提示均完成并收到 App 投递，中文回复含汉字。该用例只使用固定测试提示。[Android 定向测试](../../../../../app/src/androidTest/kotlin/com/elymbot/android/ConfiguredModelAcceptanceTest.kt)
- 本次实测 App APK SHA-256 `DF1D79134E86BD53F4D31E7E830054A374971CFB934272A59B755769E549976A`，AndroidTest APK SHA-256 `54AD84F374E5A270F772313EF3D81CFA90BEFF6823E6A442D2267CA6B4CBC91C`。

## 2026-11-24 · 回复节奏返工

- 宿主原先直接使用模型建议的毫秒数。现在简单回答请模型使用一条，分条按语义组织。首条通常立即交付，后续按汉字或词数计算 180–3,200 ms 的基础间隔，叠加按语境建议的停顿，单段上限 30 秒。同一轮的多次 Reply 共用持久化时间线，已花在工具上的时间可以抵扣间隔。
- `:core:test :app:assembleDebug :app:assembleDebugAndroidTest --offline` 通过，Core 81 项测试无失败或跳过。MuMu Android 15 / x86_64 执行 `ReplyHostIntegrationTest` 4 项、`RoomReplySubmitterTest` 9 项、`ConfiguredModelAcceptanceTest` 2 项，共 15 项通过。覆盖长短变化、语境建议、多目标计划、跨调用和幂等，以及真实模型的分条和中英文回复。真实模型分条测试用指定内容和建议值复验 App 交付。
- App 调试制品 SHA-256 `DDE1D490DFE4D4640CA554726F9AD9F4A0DD6E0162B4BB0D3908586D69BE2C86`；AndroidTest 制品 SHA-256 `1C144AF68A175AD8885933FDFB334637EE6FD1ABEC3DE158439BC6FB273311F0`。

## 2026-12-01 · 独立审查收敛与 Core Reply 修复

- 独立审查发现普通工具拒绝或失败会产生额外助手反馈泡；Reply 协议失败也会发出 Core 固定中文文案。现已移除这两类事件。普通工具的受控结果只回填模型工具消息；最终失败由现有 `AgentEvent.Finished` 状态和失败类型交给 App 处理。
- 修复指引不再拼接到 persona 提示词。`ContextCompiler.compile` 接收有界的宿主指令并将其作为独立 system 消息加入当前主模型请求；人格提示词不变，视觉转述与摘要请求不包含该指令。普通正文纠偏和字段校验纠偏最多占用同一执行的一次修正额度，不把首次正文作为输出或回填给后续请求。
- Reply 根级额外字段现在用稳定校验线索进入有界纠偏；缺少必填字段及其他参数问题保留字段路径。混合的已接受/已拒绝批次会把对应 Tool 结果交给模型，指令明确只修正未受理内容、不重提已入队内容。`ReplySubmissionResult.Failed` 仍立即终止，不重试提交，避免外部结果未知时重复投递。
- 本轮继续保留首次合法空白 `STOP` 的成功静默、Reply 入队后无需强制再提交一条、普通正文不直接作为回复，以及模型调用/工具执行的既有上限。
- 较早记录中的“将临时纠偏指引附加 persona”描述的是当时实现；当前实现以独立宿主 system 消息替代，不改变人格提示词。

### 验证

| 检查 | 命令或方法 | 实际结果 | 证据 |
| --- | --- | --- | --- |
| `T02.02` Core JVM/MockWebServer 回归 | `.\gradlew.bat :core:test` | 通过，76 个测试、9 个测试套件、0 失败。新增根级额外字段、缺必填字段后一次修正成功，混合接受/拒绝只补交未受理内容，以及提交 `FAILED` 后不重放。 | [Reply MockWebServer 测试](../../../../../core/src/test/kotlin/com/elymbot/core/agent/ReplyRuntimeMockWebServerTest.kt) · [ReAct 测试](../../../../../core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt) |
| 回复与纠偏边界静态检查 | `rg -n "AgentEvent\.AssistantFeedback|REPLY_FAILURE_FEEDBACK|emitReplyFailureFeedback" core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt` | 未检出运行时反馈事件发射或固定 Reply 失败文案。 | [ReActAgentRuntime.kt](../../../../../core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt) |
| 旧增量模型契约静态检查 | `rg -n "ModelStreamEvent|ModelRequestException\.StreamInterrupted|useNativeStreaming|nativeStreaming|NATIVE_STREAMING|AgentEvent\.TextDelta|OpenAiCompatibleSseDecoder" core` | 未检出已移除的增量模型请求、能力或事件契约。 | [模型契约](../../../../../core/src/main/kotlin/com/elymbot/core/contract/ModelContracts.kt) · [模型请求编码器](../../../../../core/src/main/kotlin/com/elymbot/core/model/OpenAiCompatibleRequestEncoder.kt) |

- 按本轮请求未运行真实 DeepSeek Flash 回归；该项仍待后续获准的真实模型验证。未运行 Android 构建或设备测试。

## 2026-12-01 · UNKNOWN 结构化工具能力的会话门控修复

- 总控报告 Meizu QA v3 的一次实际回合在 16ms 内以 FAILED/PROTOCOL 结束，没有 Reply 提交。Text 与 Vision 当前选择均为 deepseek-flash；对应服务/基址/模型组合没有能力探测缓存行，structuredToolCalls 为 UNKNOWN。源码此前对任何非 SUPPORTED 状态在发送模型请求前直接报协议失败，和这次零响应时间及零投递相符；该回合没有 DeepSeek HTTP 响应可供解码。用户已说明此前探测过，修复没有因缓存缺失再次自动探测。
- ReActAgentRuntime 现在只对明确 UNSUPPORTED 状态在请求前终止，复用现有 MODEL_REJECTED 类型；UNKNOWN 直接进入普通非流式会话请求，并暴露当前授权工具表及必需的 reply。未强制 tool_choice、未按服务商名称分支，也未放宽响应解码。普通正文仍只触发一次有界 host correction 且不会外发；合法空 STOP 仍是成功静默。
- MockWebServer 集成用例通过真实 OpenAI-compatible 网关验证 UNKNOWN 请求直接携带 reply，且没有 capability_probe 或 tool_choice；普通正文被抑制，一次纠偏提交 Reply（省略 delayMillis 时传给 ReplySubmitter 的值为 0），最后空 STOP 完成。另覆盖 UNKNOWN 的合法静默与已确认 UNSUPPORTED 的无请求受控失败。执行 .\gradlew.bat :core:test --offline --console=plain，78 项、9 个 suite，失败/错误/跳过均为 0。 [运行时](../../../../../core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt) · [MockWebServer 回归](../../../../../core/src/test/kotlin/com/elymbot/core/agent/ReplyRuntimeMockWebServerTest.kt)
- Meizu v4 实际 DeepSeek 回合待总控复测。本轮 JVM 夹具不证明真实 DeepSeek 工具调用及纠偏行为；未连设备、未重新探测，也未收到修复后真实服务的响应。

## 2026-12-01 · Meizu v4 DeepSeek 实际会话复验

- 后续 Meizu v4 复验在新建专用会话中通过正式 App 输入框发送一条简短诊断问候，使用官方 DeepSeek Flash。该服务/基址/模型组合的能力探测缓存行仍全部为 0，structuredToolCalls 保持 UNKNOWN；Core 未要求先探测或重新探测，实际非流式请求仍成功生成中文回复。
- Room 中该轮状态为 COMPLETED，耗时 4,403ms，共 4 次 Reply 提交，数据库中的 4 条 APP_TRANSCRIPT 均为 DELIVERED；App 界面未出现协议错误。这是 UNKNOWN 状态下真实 App 与模型服务完成会话的设备证据，补充并取代本节前述 v4 实测待复验状态，不推断能力缓存缺失的具体配置路径。
- 总控报告 v4 命令 :app:testDebugUnitTest :app:assembleDebug --offline --console=plain；App JVM 25 项、0 失败，Debug APK 组装通过。本轮未执行 AndroidTest APK 组装。以上结果不包含原始输入、账号或服务基址，也不据此推断其他会话的缓存状态。

## 2026-12-01 · V5/V6 Reply 与历史上下文复验

- V4 实际 Room 验收中，字节完全一致的 `[A,B]` 批次分别在模型步骤 0 和 2 被受理并成功投递；该复现发生在重复修复前。V5 是后续重复修复基线，关联检查点为 `c0f2890`。扩大修复前，Core JVM 共运行 84 项。
- V6 将同轮相邻的历史助手片段合并后再编入上下文；宿主纠正请求使用当前轮最近上下文，并配置独立且有界的尝试预算；只有此前已有 Reply 被受理后，空白尾部才作为无操作处理；Reply-only 容量上限在 Reply 结算后执行。
- `.\gradlew.bat :core:test` 通过，91 项测试、9 个 suite、0 失败。

## 2026-12-02 · 定时任务 Core 上下文与 Reply 触顶收尾

- `AgentRequest` 末尾新增可选 `localTimeZoneId: String? = null`。ReAct 在每轮开始仅从注入的 `Clock` 读取一次，以 `Locale.ROOT` 将时间格式化到分钟并附请求中的时区 ID；App 按默认开启的全局时钟配置逐轮提供时区。Core 不设置人工时区默认值；空值时不添加时间信息，也不依赖定时任务插件。
- 时间快照与 Reply 纠偏合并到当轮宿主说明，ContextCompiler 将该说明放在当前输入及全部保留的完整工具批次之后，并纳入输入预算估算。时间信息不进入 persona、历史或稳定提示前缀。
- 新增 `ReadOnlyToolSource.isReadOnly(call: ModelToolCall)` 标记与 `ToolRegistry.isReadOnly(call)` 查询。只有实际 accepted Reply 之后连续成功且被已注册 source 标记为只读的调用，才可在模型调用上限处安全收尾。失败、拒绝及成功的非 Reply 写操作使该后缀不可安全收尾；后续只读成功不会恢复。新一次实际 accepted Reply 才重置后缀安全状态；重复或空白 Reply 成功不重置。失败和未标记的旧工具保持原有上限保护。
- 新增 Core JVM 回归，覆盖纠偏尾部顺序及完整工具批次相邻关系、接受 Reply 后只读工具触顶、后续失败/写入后只读调用仍失败、同批 Reply 后写操作，以及固定区名下的一轮时钟快照一致性。

### 验证

| 检查 | 命令或方法 | 实际结果 | 证据 |
| --- | --- | --- | --- |
| Core JVM 回归 | `.\gradlew.bat :core:test --offline --console=plain` | 通过，96 项，0 失败、0 跳过。 | [ReAct 测试](../../../../../core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt) · [上下文编译器测试](../../../../../core/src/test/kotlin/com/elymbot/core/context/ContextCompilerTest.kt) |
| 源码与差异核对 | 检查 Core 改动及工作区状态 | 已完成静态审阅；未声称构建、测试或设备验证通过。 | [ReAct 运行时](../../../../../core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt) · [ToolRegistry](../../../../../core/src/main/kotlin/com/elymbot/core/tool/ToolRegistry.kt) |

<a id="t02-qq-tool-result-2026-12-04"></a>

## 2026-12-04 · 工具结果存储与分页

日期：2026-12-04
状态：实现冻结，Core JVM 测试通过。

### 实际改动

| 文件 | 改动 |
| --- | --- |
| core/src/main/kotlin/com/elymbot/core/contract/AgentContracts.kt | 在 `AgentRequest` 末尾增加可选 `toolResultStore`，不改变既有必填参数顺序。 |
| core/src/main/kotlin/com/elymbot/core/contract/ToolResultContracts.kt | 新增结果预算、存储、引用、分页、物化及带错误码的存储失败契约；公开 32 位小写十六进制引用校验。 |
| core/src/main/kotlin/com/elymbot/core/tool/ToolRegistry.kt | 增加 `executeMaterialized`；既有 `execute` 仍返回 `ToolExecutionResult` 并直接交付模型结果，不按字符截断；只让宿主注册的精确 `ToolResultReadToolSource` 走分页专用出口。 |
| core/src/main/kotlin/com/elymbot/core/tool/DefaultToolResultMaterializer.kt | 按 UTF-8 字节数内联或持久化结果；外置结果只向模型返回引用、摘要、摘要预览和读取提示；超限或存储失败时保留工具执行状态并返回受控提示。 |
| core/src/main/kotlin/com/elymbot/core/tool/ToolResultUtf8.kt | 新增严格 UTF-8 编码、字节长度、完整码点预览与分页切片工具。 |
| core/src/main/kotlin/com/elymbot/core/tool/ToolResultReadToolSource.kt | 新增当前会话引用读取工具；校验参数、偏移、摘要格式和分页进度，并将完整 JSON 响应控制在页面字节预算内。调用者指定的字节上限不能容纳下一个码点时返回受控拒绝。 |
| core/src/test/kotlin/com/elymbot/core/tool/ToolRegistryTest.kt | 更新超时与旧字符截断断言，确认直接调用返回完整 `ToolExecutionResult` 内容。 |
| core/src/test/kotlin/com/elymbot/core/tool/ToolResultMaterializerTest.kt | 覆盖 UTF-8 阈值、预览与摘要、硬上限、成功副作用后的配额/存储失败、取消、分页拼接、无效引用/偏移/跨会话、窄预算下的四字节码点、超 16 KiB Registry 分页及伪造读取器名称。 |

### 实现边界

- 默认预算为 8 KiB 内联、2 KiB 预览、单结果 1 MiB、单会话 8 MiB、分页 JSON 响应 64 KiB。App 实现 `ToolResultStore` 并负责实际持久化和会话配额。
- 物化器仅在结果超过内联预算且不超过单结果上限时调用存储；超过硬上限不会尝试写入。存储层配额错误通过 `SESSION_QUOTA_EXCEEDED` 表达；任意未分类 I/O 统一映射为 `STORAGE_UNAVAILABLE`。
- 持久化失败不会把已成功执行的工具改标为失败；结果提示用户检查实际状态后再决定是否重试。取消在持久化中继续向调用方传播。
- `ToolResultRead` 固定使用 `ToolExecutionContext.sessionId` 读取，拒绝路径型引用；只有宿主拥有的精确 Core 读取器绕过再次物化。页面收缩在已校验分页内容的 UTF-8 前缀上完成，不重复读取存储。
- 已发布 `ToolExecutionResult` 构造器与字段保持不变；直接 `ToolRegistry.execute` 继续返回该类型。新存储实现和 App 到设备的完整结果读取验收见 [W02 App 接入](W02-Android会话与投递-feedback.md#t02-qq-host-storage-2026-12-04)。

### 验证

- 总控在包含工具结果和模型协议返工实现的工作区执行 `.\gradlew.bat :core:test --offline --console=plain`：10 个套件、109 个测试，0 失败、0 跳过。
- 本 Worker 执行 `git diff --check`：未发现空白错误。Git 对部分修改文件提示工作区 LF 行尾将在 Git 写入时规范化。
- 本 Worker 未运行 Gradle、ADB 或设备操作。设备端大结果冷启动、读回和配额恢复路径仍待总控和 App 验收 按包级 Checklist 验收。

UTF-8 guard：
- 检查文件：本 Feedback。
- 结果：通过。
- 编码问题修复：无。

<a id="t02-long-reply-protocol-2026-12-04"></a>

## 2026-12-04 · 长回复与同轮模型协议

日期：2026-12-04
状态：实现已冻结，Core 定向回归通过。

### 实际改动

| 文件 | 改动 |
| --- | --- |
| core/src/main/kotlin/com/elymbot/core/tool/ReplyToolSource.kt | 将单条回复上限调至 32,000 字符、单次总上限调至 64,000、原始参数上限调至 131,072，并同步 JSON Schema。 |
| core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt | 保留已接受回复和待处理拒绝的原有分支；一次纠偏后仍返回普通文本时经 ReplySubmitter 兜底提交，按单条上限切分并避开代理对；修正 arguments must be a JSON object. 的可纠偏判定；接入可选 toolResultStore 的默认结果物化器，并仅在宿主提供存储时注册 ToolResultRead。 |
| core/src/main/kotlin/com/elymbot/core/context/ContextCompiler.kt | 将宿主规则、人格、摘要和当轮宿主指令合并到首条 system 消息，避免在用户或工具消息之后追加 system 消息。 |
| core/src/main/kotlin/com/elymbot/core/contract/ModelContracts.kt | 增加仅供当轮工具调用历史使用的 reasoningContent；通过次构造器保留原数据类主构造器与既有 copy() 签名。 |
| core/src/main/kotlin/com/elymbot/core/model/OpenAiCompatibleResponseDecoder.kt、OpenAiCompatibleRequestEncoder.kt | 兼容 STOP 携带有效非空 tool_calls；允许显式 tool_calls: null 作为普通 STOP；拒绝非空且结构错误的调用形状；仅将字符串型 reasoning_content 透传到同轮工具调用请求。 |
| core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt、ReplyRuntimeMockWebServerTest.kt、core/src/test/kotlin/com/elymbot/core/context/ContextCompilerTest.kt、core/src/test/kotlin/com/elymbot/core/model/OpenAiCompatibleModelGatewayTest.kt、core/src/test/kotlin/com/elymbot/core/tool/ReplyToolSourceTest.kt | 覆盖长回复、兜底与代理对切分、空白分片、纠偏错误匹配、可选 ToolResultRead 注册、顶部 system 指令、同轮 reasoning 透传和响应解码兼容。 |

W01 负责的 AgentRequest.toolResultStore 契约以及 ToolRegistry / ToolResultRead 实现与当前运行时按已冻结接口集成；未修改其所有权文件。

### 关键实现决定

- reasoningContent 是 ModelMessage / ModelResponse 的类体属性，不参与数据类相等、解构或 copy()。当前运行时将携带 reasoning 的助手消息对象直接放入当轮工具批次，没有复制该对象的路径。ContextCompiler 压缩工具批次时只整理工具参数、助手可见文本和工具结果，不把 reasoning 写入摘要；历史记录也不保存此字段。普通 STOP 不进入工具批次。
- 若兜底文本切分得到纯空白单段，则不向 ReplySubmitter 发送不可投递的空消息；整体仍有可投递文本时继续提交非空分片。
- 运行时只使用 ToolRegistry 返回的有界模型结果，不把未受限原始工具结果放入事件或长生命周期状态。

### 验证

- Worker 未运行 Gradle、ADB 或设备操作。
- 总控执行 :core:test：编译成功，首次运行报告三个回复与上下文断言未随顶部 system / 普通文本兜底行为更新。已调整对应的空白分片、当地时间和 MockWebServer 断言；调整后定向复跑 ReActAgentRuntimeTest、ReplyRuntimeMockWebServerTest、ContextCompilerTest、OpenAiCompatibleModelGatewayTest 和 ReplyToolSourceTest，通过 88/88。
- 本轮只做静态检查；git diff --check 未报告空白错误，Git 提示现有工作文件行尾会在 Git 写入时规范化。

### 待验事项

- 最终 Core 全套复跑通过 109/109。文件落盘与会话清理见 [W02 App 接入](W02-Android会话与投递-feedback.md#t02-qq-host-storage-2026-12-04)。
- 包级 Checklist 与设备端长回复验收仍由总控按整包计划闭合。
