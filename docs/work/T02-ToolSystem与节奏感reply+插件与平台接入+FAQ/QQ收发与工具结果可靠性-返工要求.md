# T02 验收返工 · QQ 收发与工具结果可靠性

基于当前仓库实现，解决 QQ 消息收发验证与多字复杂图片复现阶段定位出的 6 项问题（含整个 Tool System 的大结果外置持久化与长回复/多字图片容错改造），并补齐对应单元测试与验证。

---

### 1. 调整 QQ 插件默认配置

**现状与原因：**
- `core/src/main/kotlin/com/elymbot/core/contract/QqPlatformSettingsContracts.kt`（L22–L51）当前默认开启 `privateChatRequiresWakeWord = true` 且 `wakeWords` / `triggerWords` 为空，导致用户刚绑定主会话私聊后，关联账号发的普通私聊消息在 `QqInboundPolicy.evaluate` 命中 `WAKE_WORD_REQUIRED` 并被静默丢弃（既不回复也不同步主会话）。
- 其余若干默认开关也与实际使用预期不一致。

**需要修改的默认值：**
1. `core/src/main/kotlin/com/elymbot/core/contract/QqPlatformSettingsContracts.kt`（`QqPlatformSettings`）：
   - `ignoreSelfMessageEnabled = false`（忽略自身消息：默认关）
   - `adminGroupBypassWhitelistEnabled = true`（群聊管理员跳过白名单：默认开）
   - `adminPrivateBypassWhitelistEnabled = true`（私聊管理员跳过白名单：默认开）
   - `privateChatRequiresWakeWord = false`（私聊需要唤醒词：默认关）
   - `replyOnAtOnlyEnabled = true`（回复仅 @ 机器人的群消息：默认开）
2. `core/src/main/kotlin/com/elymbot/core/contract/QqPlatformCommandSettingsContracts.kt`（`QqPlatformCommandSettings`）：
   - `pluginCommandsAdminOnlyEnabled = true`（仅管理员可用插件命令：默认开）
3. `plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqPlatformSettingsStore.kt`（L150–L154、L286–L289）：
   - 反序列化 `toCommandSettings()` 与旧结构回退读取时，不要硬编码 `false`，统一回退到 `QqPlatformCommandSettings` 的默认字段值，避免缺省字段落成旧默认值。
4. 核对并更新依赖旧默认值的单元测试（包括 `plugins/qq`、`app` 下关于 `QqPlatformSettings`、`QqPlatformCommandSettings`、`QqInboundPolicy`、`QqManagementCommandHandler` 的测试）。
   - 注意：`pluginCommandsAdminOnlyEnabled = true` 会拦截非 `adminUserIds` 用户在 QQ 侧执行所有 `/` 指令（含 `/help`、`/reset` 等）；核对相关测试预期，并确认现有权限逻辑符合 D07 约定。

---

### 2. 修复排查过程中发现的 WebSocket 读循环自阻塞与文案偏差

**问题 A（高优先级，同时是第 4 项 `get_image` 的前置条件）：**
- `plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqOneBotReverseWebSocketServer.kt`（L305–L311）：`handleText()` 在 `readLoop()` 协程内**同步**调用 `onEvent(text)`。
- 当 `onEvent` 内部直接调用 `sendAction(...)`（如 `sendPolicyNotice` 发拒绝提示、`/op`/`/wl` 管理命令回执，以及后续收图调用 `get_image`）时，虽然请求帧会写出，但 `response.await()` 等待 `echo` 回包期间会堵死负责读回包的 `readLoop()` 本身，固定卡满 `ACTION_TIMEOUT_MILLIS`（10 秒）超时并返回 `Unknown`，同时阻塞后续入站事件。
- **修复建议：** 将入站事件处理从 `readLoop()` 解耦（例如派发到有界/按序消费的独立事件协程，保持同连接事件处理顺序，且不阻塞 `readLoop()` 继续读取 `echo` 响应与心跳帧）；关闭连接时正确取消并清理。

**问题 B（文案核对）：**
- `app/src/main/res/values/strings.xml`（L156 `elym_help_cmd_deny`）说明「发送拒绝提示」仅提及受限命令被拦截，但 `QqOneBotInboundAdapter.kt`（L206、L281–L286）实际同时控制白名单拒绝（`NOT_ALLOWED`）、唤醒词缺失（`WAKE_WORD_REQUIRED`）、限频丢弃（`RATE_LIMIT`）及管理命令拒绝。请同步校准中英文帮助文案（遵守资源化与多语言分文件规则，不增加界面说明性小字）。

---

### 3. 安装并启用 QQ 插件后，将 QQ 的四条管理命令追加进 `/help`

**需求：**
- 当 QQ 插件已安装（且处于可用/启用状态）时，`/help` 返回的帮助文本追加说明 QQ 插件提供的 4 条管理指令：`/op`、`/deop`、`/wl`、`/dwl`（注明仅 QQ 侧管理员可用及基本用法）。
- 未安装或卸载/禁用 QQ 插件时，`/help` 仅保留原有的 5 条基础会话指令，不出现这 4 条。

**实现边界（遵守 `AGENTS.md` 物理隔离）：**
- `app/` 与 `core/` 不直接依赖 `plugins/qq` 内部实现。
- 可通过公共插件契约（例如由 `PlatformPluginHandle` / 插件能力契约提供可选帮助条目，或由宿主在检测到已启用的 QQ 平台插件时通过标准契约/字符串资源拼接）向 `CommandTextProvider.help(...)`（`app/src/main/kotlin/com/elymbot/android/session/CommandTextProvider.kt`）与 `ElymBotSessionService.executeCommandInTransaction`（`app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt` L4362）提供附加指令说明；若在 QQ 渠道或 App 主会话调用 `/help`，行为需清晰一致（App 侧可标明仅 QQ 平台生效）。
- 同步维护默认与英文字符串资源（`res/values/` 与 `res/values-en/`），不得硬编码文案。

---

### 4. 修复 QQ 收图后无法正常读取并回复的问题

**现状与根因：**
1. `plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/OneBotMessageParser.kt`（L351–L357）已解析 `data.file`（`fileToken`）和 `data.url`（`downloadUrl`），但 `plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqRuntimeAssets.kt`（L126–L143）的 `copyMedia()`：
   - 完全忽略了 `source.downloadUrl`；
   - 显式拒绝 `http\://` / `https\://` 开头的 `fileToken`；
   - 未调用 NapCat OneBot `get_image` 接口获取本地落盘路径；
   - 仅尝试把 `fileToken` 直接拼到 Ubuntu rootfs 根目录下读文件。而真实 NapCat OneBot 11 图片事件的 `data.file` 通常是纯文件名（如 `xxxx.jpg`）、真实下载链接在 `data.url`，导致 `copyMedia()` 必然返回 `NotFound`。
2. `app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`（L2466–L2476、L2879–L2889）：图片导入失败后，`readyImages` 为空；纯图片消息（`item.text.isBlank()`）会被直接标记为 `INBOUND_STATUS_UNSUPPORTED_MEDIA` 并静默丢弃（不回复、不同步主会话）；图文混发消息则会静默丢图、只回文字。
3. `plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqInboundPolicy.kt`（L70）：群聊 `@机器人 + 纯图片` 时 `event.text` 为空，若用户手动关闭了 `replyOnAtOnlyEnabled`，也会被策略层拦截。

**修复要求：**
1. 在完成第 2 项 `readLoop` 解耦的前提下，补齐 QQ 插件的图片读取链路（`QqPluginEntrypoint.copyMedia` / `QqRuntimeAssets.copyMedia`）：
   - 优先支持已存在的 rootfs 合法本地路径（保留现有防路径穿越与符号链接校验）；
   - 当 `fileToken` 不是有效本地路径时，通过 NapCat OneBot `get_image` 换取本地缓存文件路径（校验路径仍在 rootfs 内）并读取，或在受控安全边界下（HTTPS、大小上限 `maxBytes`、超时控制、拒绝私有/非预期重定向等）回退下载 `source.downloadUrl` / `get_image` 返回的 `url`；
   - 确保最终字节流能通过 `PlatformInboundMediaReader` 的图片魔数检测（`detectPlatformImageMimeType`）写入 `AttachmentEntity`，并在主会话与视觉模型链路（`resolveVisionModels`）中正常呈现与回复。
2. 修复群聊 `@机器人 + 含媒体附件（如纯图片）` 在 `replyOnAtOnlyEnabled = false` 时无法触发的问题（`QqInboundPolicy.kt` L70 考虑 `inbound.mediaSources.isNotEmpty()`）。
3. 补充单元测试覆盖：本地路径、`get_image` 解析、URL 回退、超限/非图片拒绝、纯图入站触发与群聊 `@ + 纯图` 触发。

---

### 5. `/reset` 和 `/checkpoint` 回退后清掉「已送达」残留回执（`qq · private：已送达`）

**现状与根因：**
- `app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`（L4496–L4520）的 `restoreCheckpointStateInTransaction()` 在回退时，会把 `replySubmissionDao().externalEffectsAfter(...)` 查出的 `DELIVERED` / `UNKNOWN` / `SENDING` 外部投递记录转存进 `retired_reply_receipts` 表。
- `app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt`（L347–L350）把 `retired_reply_receipts` 中的每条记录都作为 `ReplyDeliveryStatusLine` 逐条渲染在聊天列表底部。
- 全仓库仅 `deleteSessions()` 会删除 `retired_reply_receipts`，而主会话无法删除，导致每次 QQ 聊天后执行 `/reset` 或 `/checkpoint`，主会话底部都会永久残留并持续累积 `qq · private：已送达`。

**修复要求（按已确认方案）：**
1. 执行 `/reset` 或 `/checkpoint` 回退时：
   - 不再将 `DELIVERED`（已送达）的外部投递记录转存为残留显示项（`externalEffectsAfter` 或转存逻辑排除 `DELIVERED`，仅保留仍需用户感知的未确认状态如 `UNKNOWN`/`SENDING`，或核对 `RetiredReplyReceiptEntity` 的清理边界）；
   - 同时清理该会话在 `retired_reply_receipts` 中已有的 `DELIVERED` 记录（例如新增按 `sessionId` 清理 `DELIVERED` 回执的 DAO 方法并在 `restoreCheckpointStateInTransaction` 中调用），确保已有残留也能通过一次 `/reset` 或回退清干净。
2. 核对并更新相关单测与仪器测试（回退后确认已送达回执不再残留于 `detachedDeliveryReceipts`，同时保留 `UNKNOWN` 等必要状态语义与防重复投递的 `RetiredReplyExecutionEntity` 机制不受影响）。

---

### 6. 升级整个 Tool System 大结果外置处理，并修复多字复杂图片及长回复易报「模型服务响应格式异常」

**真机复现证据与根因：**
- 使用 DeepSeek 官方视觉模型（`deepseek-flash`）真机对照复现：5 MB 简单图片可稳定正常回复；但几百 KB 的多字复杂图片（带字与纯图均复现）会在单轮内自动发出**两次**完整模型调用（间隔 \~9 秒，全程十几秒，重传整图），最终报 `AgentFailureKind.PROTOCOL`（「模型服务响应格式异常」，且 `retryable = false`）。
- 明确**不做图片压缩**（已排除图片体积原因，且压缩会损害多字图片可读性）。
- 当前 Tool System 存在双向瓶颈：
  1. **工具结果回传侧（Tool → Model）**：`core/src/main/kotlin/com/elymbot/core/tool/ToolRegistry.kt`（L109、L255–L266）对超过 `16_000` 字符的工具结果仅做破坏性截断（`bounded()` 直接丢弃尾部内容），缺少 Re-UthCode 那套「先原子落盘 → 返回有界预览与不透明 `ref` → 运行时分页读取」机制。
  2. **`reply` 工具与 `ReActAgentRuntime` 协议侧（Model → User）**：
     - `core/src/main/kotlin/com/elymbot/core/tool/ReplyToolSource.kt`（L155–L221）与 `ToolRegistry.kt`（L194）把单条回复死卡在 `4_000` 字（总字数 `12_000`、原始参数 `32_768`），多字图解析或代码讲解极易超限被拒重跑，最终在 `ReActAgentRuntime.kt`（L359–L366）抛 `protocolFailure()`；且 `canCorrectReply()`（L518）只匹配 `startsWith("arguments.")`（带点），漏匹配 `ReplyToolSource.kt` L157 的 `"arguments must be a JSON object."`。
     - `core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt`（L245–L254）：模型面对多字图/长文本直接以 `finish_reason = STOP` 输出普通 Markdown 文本时，宿主丢弃该有效文本，把纠偏提示通过 `ContextCompiler.kt`（L343）挂成一条**位于所有对话之后的尾部 `role: "system"` 消息**重试 1 次；第 2 次仍返回普通文本直接抛 `protocolFailure()`。
     - `OpenAiCompatibleResponseDecoder.kt`（L87–L89）在部分 OpenAI 兼容接口返回 `finish_reason = "stop"` 但携带完整有效 `tool_calls` 时直接抛 `Protocol`；同时未在同轮工具调用回传中保留 `reasoning_content`。

**修复要求（对齐 Re-UthCode 的 Tool System 分层设计，并遵守 `AGENTS.md` Core/App 物理隔离）：**

#### A. 整个 Tool System 的大结果外置落盘与分页读取（参考 Re-UthCode `core/tool.py` + `tool_result_read.py`）
1. **Core 契约与物化边界（`core/` 保持纯 Kotlin/JVM，不依赖 Android）：**
   - 在 `core/src/main/kotlin/com/elymbot/core/contract/` 定义：
     - `ToolResultPolicy`（按 UTF-8 字节计量：默认 `inlineThresholdBytes = 8 * 1024`、`previewLimitBytes = 2 * 1024`、`singleResultHardCapBytes = 1 * 1024 * 1024`、`sessionQuotaBytes = 8 * 1024 * 1024`、`readPageLimitBytes = 64 * 1024`，所有切分均按 UTF-8 码点边界安全对齐）；
     - `ToolResultReference`（不透明 `ref`、`sessionId`、`sizeBytes`、`sha256`）、`ToolResultPage`（`ref`、`content`、`offset`、`nextOffset`、`totalBytes`、`sha256`、`eof`）；
     - `ToolResultPersistenceStatus`（`INLINE` / `EXTERNALIZED` / `FAILED`）、`ToolResultStore`（`persist` / `readPage`）与 `ToolResultMaterializer` 接口。
   - 改造 `ToolRegistry.execute()`（`core/src/main/kotlin/com/elymbot/core/tool/ToolRegistry.kt`）：
     - 工具执行先产出完整 `ToolExecutionResult`，再交给 `ToolResultMaterializer` 处理；
     - 字节数 ≤ `inlineThresholdBytes` 直接内联返回；超过阈值时通过 `ToolResultStore.persist()` 原子落盘，向模型返回带 `ref`、`size_bytes`、`sha256`、UTF-8 安全有界预览（`previewLimitBytes`）及 `ToolResultRead` 读取提示的结构化文本；
     - 严格区分“工具执行成功”与“结果落盘失败”：不得把已成功执行的副作用工具静默改写为未执行；超硬上限或会话配额时返回清晰受控的错误/降级结果。
   - 新增内置只读工具 **`ToolResultRead`**（`core/src/main/kotlin/com/elymbot/core/tool/ToolResultReadToolSource.kt`，实现 `ReadOnlyToolSource`，在 `ReActAgentRuntime` 注册）：
     - 仅接收不透明 `ref`（严格正则校验）和有界 `offset`/`limit`，**绝不接收文件路径**；
     - 强制绑定当前 `ToolExecutionContext.sessionId`，拒绝跨会话访问；
     - 采用二分收敛或精确预算校验确保返回 JSON 封包不超过单页输出上限，且始终在 UTF-8 合法码点处推进分页。
2. **App 私有存储实现与生命周期清理（`app/`）：**
   - 新增 `ToolResultFileStore`（位于 `app/src/main/kotlin/com/elymbot/android/data/`），在 App 私有目录按 `<sessionId>/tool-results/<ref>/content.bin` + `metadata.json` 临时目录原子替换落盘；读取时校验路径未越界、`sessionId` 归属、`sizeBytes` 和 `sha256` 完整性。
   - 注入到 `ElymBotSessionService` 的 `AgentRequest` / `ReActAgentRuntime` 装配链路中；在 `deleteSessions()` 时同步清理对应会话的 `tool-results` 目录（并核对会话清理与配额统计一致性）。

#### B. `reply` 工具上限放宽、渠道边界分片与 `ReActAgentRuntime` 纠偏/兜底加固
1. **放宽 `ReplyToolSource` 接收上限（先完整落盘，再由外部渠道按需分片）：**
   - 调大 `ReplyToolSource` 上限（例如 `MAX_MESSAGE_CHARACTERS` 提升至 `32_000`、`MAX_TOTAL_CHARACTERS_PER_CALL` 提升至 `64_000`、`MAX_ARGUMENT_CHARACTERS` 提升至 `131_072`，同步更新 `PARAMETERS_SCHEMA` 的 `maxLength`），让代码讲解、多字图片解析等长回复在 App 内可直接完整落盘 Room `messages.text` 并完整展示，避免因 4000 字限制拒收重跑。
   - 在 QQ 插件投递边界（`QqPlatformPluginHandleImpl.send()`）对超出 QQ 单条安全长度阈值（如 \~3500 字）的文本按段落/换行自动拆分顺序发送，由外部平台插件消化渠道自身长度限制。
2. **加固 `ReActAgentRuntime` 与 `ContextCompiler`：**
   - `ContextCompiler.kt`（L306–L344）：将 `localTimeInstruction` 并入顶部 `system` 消息，不再把 `role: "system"` 挂在 `user` 之后；`UNSENT_REPLY_CORRECTION` / `REJECTED_REPLY_CORRECTION` 采用合规的上下文位置传递；修复 `ReActAgentRuntime.kt` L518 `canCorrectReply()` 补全 `"arguments must be a JSON object."` 匹配。
   - 当 `finishReason == STOP`、模型已产出有效非空 `text` 且 `acceptedReplies == 0`、`!unresolvedReplyRejection`，在纠偏 1 次后仍返回普通文本时：**不再丢弃文本抛「模型服务响应格式异常」**，而是由宿主将 `modelAttempt.text` 按单条上限切分后经 `replySubmitter` 兜底落盘交付，正常结束本轮。
3. **补齐响应解码与协议兼容（参考 Re-UthCode `openai_compat.py`）：**
   - `OpenAiCompatibleResponseDecoder.kt`（L87–L89）：当 `finish_reason == "stop"` 但 `toolCalls` 非空且全部结构合法时，兼容归类为 `ModelFinishReason.TOOL_CALLS` 执行工具批次。
   - 若响应 `message` 包含 `reasoning_content`，在同轮工具调用的助手消息回传中予以保留（不影响跨轮历史与普通不含该字段的模型）。

---

### 验证要求

1. 运行受影响的 JVM 单元测试（`:core:test`、`:plugins:qq:test...`、`:app:test...`）并确认全部通过，新增测试需覆盖：
   - **Tool System 外置落盘与分页读取**：≤ 内联阈值直接返回；> 内联阈值原子落盘并生成 `ref`/预览/`sha256`；`ToolResultRead` 多页 UTF-8（含中文/Emoji）无乱码续读、防跨会话与路径穿越、篡改校验失败、单条硬上限与会话配额拒绝、副作用工具执行成功与落盘失败状态分离、删会话同步清理；
   - **`reply` 与 `ReActAgentRuntime`**：超 4000 字长文本 `reply` 落盘、QQ 插件超长回复自动分片发送、`UNSENT_REPLY_CORRECTION` 纠偏失败后纯文本兜底交付、`canCorrectReply()` 匹配 `"arguments must be a JSON object."`、`finish_reason = "stop"` + 合法 `tool_calls` 兼容、`reasoning_content` 同轮透传、`hostInstruction` 不追加尾部 `system`。
2. 核查模块隔离（`app/`、`core/` 不直接依赖 `plugins/qq` 实现，`core/` 不引入 Android 依赖）和字符串资源完整性（中英文同步、无硬编码文案）。
3. 真机验证关键路径：
   - 全新默认配置下绑定主会话私聊，关联账号直接发普通文本即可回复并同步主会话；
   - 群聊仅 `@机器人` 可触发回复；
   - 安装/启用 QQ 插件后 `/help` 包含 `/op`、`/deop`、`/wl`、`/dwl`，禁用/未安装时不显示；
   - QQ 发送纯图片与图文消息均可正常看图回复并同步主会话；
   - QQ 聊天送达后执行 `/reset` 与 `/checkpoint`，主会话不再永久残留 `qq · private：已送达`；
   - 使用 `deepseek-flash` 发送之前稳定复现报错的多字复杂图片（带字与纯图）以及超 4000 字长回复，均能正常回复，不再报「模型服务响应格式异常」，QQ 端收到超长回复时可正常分段送达。
4. 按仓库规范将实际改动与验证结果同步到 `docs/records/工作记录.md`。
