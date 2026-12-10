# W06 · A05 聊天追问输入（AskUser）Feedback

## 范围与基线

- 对应任务：`T03.14`（A05 App 聊天页 `AskUser` 等待回答输入窄实现）。
- 隔离工作树基线：detached `58ddddd`（仅修改本批授权文件，未改动 `ElymBotSessionService.kt`、Core、`AppGraph`、`ElymBotApp.kt`、设置页或其他目录；未执行构建、ADB、Git 写入或联网）。

## 实际实现

1. **宿主状态契约（`app/src/main/kotlin/com/elymbot/android/ui/ElymBotUiService.kt`）**：
   - 在 `Conversation` 末尾追加单一默认宿主事实字段 `val canAnswerAskUser: Boolean = false`，保持既有位置参数与具名参数调用方完全兼容。
   - 该字段留给 W02 按当前精确执行实例、运行态 `WAITING_FOR_ANSWER`、原 App 发起者及可写/可用会话条件独立投影。

2. **输入栏附件开关兼容扩展（`app/src/main/kotlin/com/elymbot/android/ui/ChatComposer.kt`）**：
   - 在 `sendAction` 前新增向后兼容的可选参数 `attachmentsEnabled: Boolean = true`，不破坏既有调用方及尾随 lambda 语法。
   - 当 `attachmentsEnabled = false` 时：
     - 隐藏已选图片的预览卡片（`visibleImage = image.takeIf { attachmentsEnabled }`），但不改动或清空外部持有的待发图片草稿状态。
     - 在 `+` 菜单中隐藏「添加图片」（`elym_add_image`）入口，仅保留既有「指令」项并对齐菜单序号；`expanded` 以 `remember(enabled, attachmentsEnabled)` 自动收起已展开菜单。
   - 当 `attachmentsEnabled = true` 时，空闲草稿、键盘发送、附件预览/选取与指令补全行为保持不变。

3. **聊天页 AskUser 输入与运行态联动（`app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt`）**：
   - 以 `askUserWaiting = observedConversation?.readOnly == false && conversation.canAnswerAskUser` 与 `activeTurn = conversation.generating || askUserWaiting` 消费宿主事实，保持只读会话边界不受影响。
   - **输入胶囊操作矩阵**：
     - 普通运行态（`generating = true` 且 `!askUserWaiting`）：维持原停止单按钮（`primary = true`），为后续 Pause 预留空间。
     - 等待回答态（`askUserWaiting = true`）：固定展示左侧停止（`elym_stop`，次按钮）+ 右侧发送（`elym_send`，主按钮），不新增横幅、队列计数、虚构状态或加载点。
     - 空闲态及在途投递（`hasActiveDelivery`）行为保持原样。
   - **发送门禁、草稿保留与回显滚动**：
     - 等待回答态仅允许非空白文本发送（`draft.text.isNotBlank()`），通过既有 `service.send(id, draft.text.trim(), null)` 提交同轮回答；空白文本与仅含待发图片时同时禁用发送按钮并拦截软键盘 IME 发送。
     - `submit(text, attachment, clearAttachment = true)` 在 `clearAttachment = false`（AskUser 回答）成功返回时，仅在 `text == draft.text.trim()` 匹配时清空文本草稿，不静默丢弃既有待发图片草稿，待恢复空闲后用于下一轮普通发送；发送期间若用户已修改输入文本或发送失败，均保留当前草稿。
     - `SentDraft(text, attachment != null)` 在 AskUser 提交时固定以 `hasAttachment = false` 追踪文本回显，配合既有 `pendingSendScroll` 与 `ChatScrollAnchorState` 在回翻历史后将新提交的普通用户气泡滚回视口。
   - **全局 `generating` 与挂起门禁**：
     - `showTyping` 在 `askUserWaiting` 为真时抑制顶栏「对方正在输入中」动画（仍保留真实 `waitingForChatMessage` 投递中的提示），避免等待用户回答期间展示虚构输入中状态。
     - 菜单项「切换其他会话」「检查点」（禁用）、`CheckpointsSheet` 与 `ConfirmSessionDelete` 改用 `activeTurn`，防止 `Conversation(canAnswerAskUser = true)` 且 `generating = false` 时绕过挂起期检查点/删会话门禁。
   - **双语资源**：全部复用既有双语字符串（`elym_stop`、`elym_send`、`elym_type_message`、`elym_composer_add`、`elym_composer_commands`、`elym_add_image`、`elym_attachment`、`elym_remove_image`、`elym_chat_typing`、`elym_qq_read_only`），未新增冗余 `elymbot_ask_user_strings.xml`，不引入说明性小字。

4. **定向 UI 假宿主测试（`app/src/androidTest/kotlin/com/elymbot/android/AskUserChatUiTest.kt`）**：
   - `normalRunningStaysStopOnlyWhileAskUserShowsLeftStopRightSendAndBlankGuard`：验证普通运行态仅停止、进入 `Conversation(generating = true, canAnswerAskUser = true)` 后普通气泡无虚构输入态、左停止右发送几何顺序、`+` 菜单无添加图片入口、空白输入拦截按钮与 IME 发送、提交非空文本捕获 `ElymBotUiService.send(sessionId, "Option 1", null)` 并清空匹配草稿及左侧停止路由。
   - `waitingAskUserPreservesPendingDraftImageAndClearsOnlyMatchingAnswerText`：验证空闲已选图片进入 AskUser 后隐藏预览且不可凭图绕过空白门禁、成功发送 `attachment = null` 时仅清匹配文本、在途修改草稿不被误清、回到空闲后恢复待发图片并正常随下一轮发送。
   - `readOnlyConversationIgnoresCanAnswerAskUserAndKeepsComposerHidden`：验证 `readOnly = true` 即使携带 `canAnswerAskUser = true` 仍保持只读无输入栏且零发送/停止调用。
   - `realConversationCanAnswerAskUserTrueRevealsEchoAfterBrowsingHistoryAndBlocksCheckpoints`：传入真实 `Conversation(messages = ..., canAnswerAskUser = true)`（默认 `generating = false`），验证左停右发、禁用检查点菜单项，以及上滑浏览历史后经 IME 发送回答捕获 `(text, null)` 并滚回显示新回显气泡。

## 与 W02 联调边界

- W02 仅需在 `ElymBotSessionService.conversation(sessionId)` 构造 `Conversation(...)` 时按真实执行与运行态条件传入 `canAnswerAskUser = ...`，并在 App 回答被接受后投影普通用户消息且清掉 `canAnswerAskUser`。
- UI 复用既有 `ElymBotUiService.send(sessionId, text, null)` 与 `ElymBotUiService.stop(sessionId)`，无需新增服务接口、指令、Pause 或 Steering 入口。

## 改动文件与 SHA-256

| 仓库相对路径 | 变更类型 | 大小（字节） | SHA-256 |
| --- | --- | ---: | --- |
| `app/src/main/kotlin/com/elymbot/android/ui/ElymBotUiService.kt` | 修改 | 20,653 | `2A51CA69C6136D8650F6B130901D6CF8B86B96254C428A844D04F416681265DE` |
| `app/src/main/kotlin/com/elymbot/android/ui/ChatComposer.kt` | 修改 | 10,719 | `8387500C671FDBAB84F0A6AA9F77C185D9F17F13FBF84258FB6B49EE7A3494CD` |
| `app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt` | 修改 | 43,634 | `9A143BA3FE724F2F5275254F48E904BB1E414B6C4351E60901B6E4D5A926AFC8` |
| `app/src/androidTest/kotlin/com/elymbot/android/AskUserChatUiTest.kt` | 新增 | 19,895 | `051782091C17EF8C4094A232962F45BEDDA6DA3D7368764DBBA40B9084126834` |

## 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.14`（A05 范围、调用链与双语资源静态核对） | 静态核对 `git status --short`、`git diff`、全仓 `ChatComposer` / `Conversation` / `generating` / 测试选择器引用及双语资源键 | Windows / PowerShell 5.1 | 通过：仅改动授权的 3 个 UI 源码文件与 1 个新增仪器测试及本 Feedback；未触碰范围外文件；全部复用既有中英文资源；`ChatComposer` 新增参数带默认值向后兼容 | `app/src/main/kotlin/com/elymbot/android/ui/ElymBotUiService.kt`、`app/src/main/kotlin/com/elymbot/android/ui/ChatComposer.kt`、`app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt`、`app/src/androidTest/kotlin/com/elymbot/android/AskUserChatUiTest.kt` |
| `T03.14`（编译与 Android 仪器测试） | 按本批约束未执行 Gradle、ADB、真机或联网操作 | — | 未执行（留待总控配对 W02 生产端后统一编译并在独立临时用户执行 `com.elymbot.android.AskUserChatUiTest` 与既有聊天回归测试） | `app/src/androidTest/kotlin/com/elymbot/android/AskUserChatUiTest.kt` |

## 限制与待验

- 本批次未运行 Gradle 编译或 Android 仪器测试；需总控合入 W02 `canAnswerAskUser` 投影后，执行 `:app:assembleDebug :app:assembleDebugAndroidTest` 并在独立 Android 临时用户中运行 `com.elymbot.android.AskUserChatUiTest`、`ComposerAddMenuTest`、`ReplyHostIntegrationTest`、`QqPlatformUiTest` 与真机 A05 端到端链路核验。
- 普通运行态仍维持原停止单按钮；Pause、Steering 与新指令入口不在本批范围内。
