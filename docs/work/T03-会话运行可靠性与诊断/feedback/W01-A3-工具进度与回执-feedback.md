# W01 A3 工具进度与回执 Feedback

## 范围与改动

- `AgentEvent.ToolProgress` 增加有界进度文本、工具调用标识、批次/调用序号及结构化完成回执。保留原三参数构造器与原摘要 `toString()`，回执复用 `ToolExecutionErrorCode`、`ToolRetryDisposition` 和 `ToolEffectCertainty`。
- `ReActAgentRuntime` 将 ToolRegistry 已限频并脱敏的进度桥接到事件流。调用完成后发带状态的回执；未知副作用的重复调用明确标记 `OPERATION_OUTCOME_UNKNOWN`、`DO_NOT_RETRY`、`UNKNOWN`。取消继续由原调用栈传播。
- ToolRegistry 仍把兼容 `sources` 输入和可信 `registrations` 合并后统一检查 ID/name，并只维护一个 `registrationsByName`。跨两种入口重名的构造拒绝有 Core 测试覆盖。兼容 `ToolSource` 输入按 Host owner 包装；插件运行时注册由 `ToolRegistrationOwner.Plugin` 保留安装身份。生产插件装配使用带安装身份的 `toolRegistrations`。
- 当工具结果持久化失败时，ToolRegistry 不把 Materializer 的 preview 回传给模型；成功的外部操作改用固定短提示，原操作失败则只回传既有有界脱敏错误。完成回执的错误文本最多 240 字符。

## 覆盖与验证

- `ToolRegistryTest#schemaValidatorEnforcesConstPatternAndOneOf` 复用既有静态 schema 覆盖；`ToolRegistryTest#rejectsDuplicateNamesAndOutOfScopeOrInvalidArguments` 同时核对旧 sources 和 registrations 被归一到唯一名称表。
- `ReActAgentRuntimeTest#runtimeBridgesBoundedProgressAndStructuredFailureReceipt` 覆盖真实 Runtime 到事件的有界进度、调用坐标、脱敏错误和重试/副作用回执。
- `ReActAgentRuntimeTest#runtimeCallsEnforceConstPatternAndOneOfSchemas` 经 ReAct 模型请求执行 const、pattern、oneOf 的接受/拒绝分支，并断言拒绝回填、无副作用及可安全重试。
- `ReActAgentRuntimeTest#unknownAndAppliedEffectsAreNotRetriedForEquivalentJsonArguments` 现断言未知操作的结构化不重试回执。
- `ReActAgentRuntimeTest#storageFailurePreviewIsRemovedFromModelErrorAndToolReceipt` 用超过内联阈值的合成结果触发持久化失败；确认敏感 marker 到达存储输入，但不进入下一次模型请求、工具回执或事件摘要。
- 较早一轮 Core 定向选择器为 126/126；随后恢复 Plugin owner/ToolQuery receipt 夹具并补齐调用级状态成对事件。以最终改动复验为准，见下方最新记录。

## 注册边界与限制

- 当前 `ToolRegistry` 构造参数仍保留 `sources` 与 `registrations` 两种兼容输入，但初始化会先合并成唯一注册集合，再做重复 ID/name 检查并建单一 `registrationsByName`；发现、广告和执行共用该 map。本次不移除已有调用形状。
- `toolSources` 兼容输入没有来源类型信息，因此被视为 Host-owned source；若调用方把插件 source 错传此旧字段，Core 无法恢复安装来源。生产 App 的动态插件入口使用带安装身份的 `toolRegistrations`，这项兼容边界需由宿主继续遵守。
- 本 Worker 未改 App/UI、SessionService 或插件装配，也未自行运行 App 编译、ADB、真机或端到端链路；总控完成的 App 组装证据见下方。跨模块消费者应按新增公开字段适配并由总控做集成验证。

### 2026-12-14 · 总控集成编译与复验补充

- 总控完成 App Debug 与 AndroidTest 组装。该结果证明当前 Core 契约和 App 源码/测试可编译，不证明设备或真实入口行为。
- `registryDoesNotTruncateLargeReaderPageOrTrustSpoofedReaderName` 保留 Plugin owner；测试经真实 `ToolQuery` 获取本轮 receipt 后执行仿冒 Reader 名称的插件工具，断言调用上下文仍含安装身份且执行结果经过 materializer。ToolQuery 与插件身份门禁未改。
- ReAct 事件先给每个已进入调用步骤的工具发 active；成功、拒绝和失败结果以匹配的 inactive 回执结束。异常时尽力发未知结果回执后原异常继续传播；调用方取消继续取消，已关闭的事件收集器不强制补发。
- 最终定向复验：`:core:test --tests *ToolRegistryTest --tests *ReActAgentRuntimeTest --tests *ReplyRuntimeMockWebServerTest --tests *ToolResultMaterializerTest --offline`；分别 15、89、17、6 项，共 127/127 通过，无失败、错误或跳过。App Debug 与 AndroidTest 组装通过。
- 最终独立审核通过。基于 Core/JVM 定向测试、App 组装和独立审核，原始第 16 项 T03.07 A07 勾选；此证据不等于设备或整包用户验收。

### 2026-12-14 · AskUser 回执调用修正

- `dc43645` 的测试后编辑把 `AskUserSubmissionMetadata` 误链到 `.coordinator`，导致 Core 编译失败。已改为局部 `submission` 校验后，单独调用当前执行的 `coordinator.expectAskUserReplyDelivery(submission.submissionMessageId)`；Hydrogen 独立复审通过，总控核对源码哈希未变。
- 总控复验 `:core:test --tests *ToolRegistryTest --tests *ReActAgentRuntimeTest --tests *ReplyRuntimeMockWebServerTest --tests *ToolResultMaterializerTest`，127/127 通过；App Debug 与 AndroidTest 正常组装。
- 同轮另一个独立 QQ monitor selector 有 1 项失败，不属于本 Worker 范围；以上结果仅报告 Core 定向测试与 App 组装，不代表整批通过。
