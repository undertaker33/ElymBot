# W01 A3 图片回读 Feedback

## 范围与实现

- 为现有 `HistoryRead` 增加可选 `imageLocator`。普通历史查询保持原输出。可选的 `AuthorizedHistoryImageReader` 接收执行键、历史排他上界和定位符，由 App 按当前执行重新授权。定位符只接受 1 至 256 位字母、数字、下划线或连字符。
- Core 在工具执行时检查可读性，模型请求交付前再次读取授权图片。工具结果仅含授权状态，工具批次闭合后将图片作为标明参考材料的 USER 消息交付。暂停恢复后同样经过交付前授权。读取失败或撤权时不交付图片。
- 每次请求选取最近 4 个图片定位请求，单图最多 10 MiB，合计最多 20 MiB。主模型视觉能力为支持或未知时发送图片，明确不支持时使用视觉模型独立转述。视觉模型缺失、拒绝或转述失败时交付不可用提示，取消继续传播。
- App 负责来源、当前账号与绑定、历史可见性及当前权限的复核。定位符本身不授予访问权。离线消息的有序转述与原图定位由 App 在现有 supplemental context 中提供，界面继续显示原消息和图片。

## 暂停与指纹静态核对

- `projectHistoryImages` 仅在构造模型请求时生成图片，未写入 `closedBatches`。该回读在批次中保留工具调用参数里的定位符和固定回执，不保存回读图片字节。恢复后从批次调用参数重新定位并向宿主复核。
- `requestFingerprint` 包含原请求执行坐标、模型与能力、当前输入及 supplemental context。当前输入图片按媒体类型和 SHA-256 内容摘要参与指纹，补充语境的文本也参与指纹。回读图片字节不参与原请求指纹，权限由交付时复核保证。
- App 的续跑编码器具备通用图片消息的 Base64 编解码能力，当前新增回读投影未进入该编码路径。原始当前输入由 App 的图片资源引用恢复。此判断来自调用链静态核对，尚未执行专门的序列化内容检查。

## 验证证据

总控执行 `.\gradlew.bat --offline :core:test --tests '*ReActAgentRuntimeTest' --tests '*ContextCompilerTest'`，通过 92 + 36 = 128 项，无跳过。`historyImageIsReauthorizedAndDeliveredAfterTheToolBatch` 验证两次授权读取、工具批次闭合后交付及工具消息无图片。`historyImageRevokedBeforeDeliveryIsNotSent` 验证交付前撤权时不发送图片。以上为 Core JVM 合成证据。

## 尚缺验证

- 图片转述成功、视觉模型缺失或失败、取消、格式和大小限制、超过 4 张时的选择及恢复后撤权尚缺专门自动化覆盖。
- App 对私聊与公共群来源的授权、历史可见性、原图存储和附件顺序仍需结合宿主测试核对。真实 QQ 补拉、重叠去重、界面显示及后续追问需要相应集成与设备证据。
- 原始 Checklist 第 5/12 项保持未勾选。Core 通过不足以独立关闭离线图片与授权链验收。

## 补拉条数修正

- T03 任务书允许每会话最多补 50 条。原 `ContextCompiler` 对每个 supplemental context 只取最近 20 条，会丢弃合法短消息。现取最近 50 条，并按原顺序投影。
- 每个来源的字符上限仍为 12,000，标题、作者和换行计入。超限时优先保留较新的消息，剩余空间容纳较早消息，输出恢复原顺序。现有上下文 Token 预算继续核算投影内容。
- 新增 50 条、51 条和字符超限测试，检查选择、顺序及字符上限。前述 128 项结果来自修正前，修正后的测试结果见下节。

## 停止与取消后的输入

- 扩展 `retainsUnansweredInputsButExcludesInterruptedAssistantText`，按宿主历史映射构造用户 COMPLETE、助手 STOPPED 或 INTERRUPTED 的记录，并保留既有失败与已回复情形。直接检查下一次编译请求中的 USER 内容、ASSISTANT 草稿排除及未答轮次集合。
- 总控授权独占运行 `.\gradlew.bat --offline :core:test --tests '*ContextCompilerTest' --console=plain`。38 项通过，0 失败、0 跳过。该结果同时覆盖补拉条数与字符预算测试。证据为 Core JVM 合成测试。

## 修正后离线复验

- 总控报告 Core `ReActAgentRuntimeTest` 92/92、`ContextCompilerTest` 38/38 通过，共 130/130。图片回读重授权、交付前撤权、转述及字符截断覆盖对应 JVM 路径。
- App `AuthorizedHistoryImagesTest` 5/5、`QqHistoryRecoveryPolicyTest` 2/2、`ScheduledTaskRoutePolicyTest` 3/3 通过。设备与来源限制见 [W02 离线图片转述](W02-A03-离线图片转述-feedback.md)。
