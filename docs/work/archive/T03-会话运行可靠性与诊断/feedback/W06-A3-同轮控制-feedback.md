# W06 · Alpha.3 聊天同轮控制与压缩输入 Feedback

## 范围与基线

- 对应任务：`T03.14`（Alpha.3 A04/A05/A07 聊天页五态输入控制与顶栏状态反馈）。
- 工作树基线：`f6cfcf8`（仅修改授权范围内的 `ChatComposer.kt`、`ElymBotChat.kt`、`res/values/strings.xml`、`res/values-en/strings.xml`、新增仪器测试 `ChatTurnControlUiTest.kt` 及本 Feedback；未触碰 `ElymBotUiService.kt`、`ElymBotSessionService.kt`、`ChatMessages.kt`、`ChatMarkdown.kt`、`ElymBotComponents.kt` 或 `res/drawable/`；按约束未执行 Git 写操作、Gradle、ADB 或凭据操作）。

## 实际实现

1. **聊天输入控制状态解析与操作组件（`app/src/main/kotlin/com/elymbot/android/ui/ChatComposer.kt`）**：
   - 新增纯状态模型 `ChatTurnMode`（`Idle / Running / Paused / WaitingAnswer / Compacting`）、`ChatComposerActionKind`、`ChatComposerAction`、`ChatComposerControlState` 及 `resolveChatComposerControlState(...)`，严格消费 `ElymBotUiService.Conversation` 既有真实能力与运行态字段（`readOnly`、`compacting`、`canStopCompaction`、`canAnswerAskUser`、`canResumeTurn`、`canPauseTurn`、`canSteerTurn`、`generating`、`pendingDeliveries`），不虚构任何宿主未声明的能力。
   - **五态输入胶囊按钮矩阵**：
     - **空闲（`Idle`）**：右侧「发送」（`elym_send`，主按钮；存在待投递队列时左侧保留既有「停止投递」`elym_stop_delivery`）。
     - **运行中（`Running`）**：左侧「停止生成」（`elym_stop`）；有 `canPauseTurn` 且草稿为空白时右侧显示「暂停」（`elym_pause_turn`，主按钮）；有 `canSteerTurn` 且输入非空白文字时右侧切换为「同轮转向」（`elym_steer_send`，主按钮）。当宿主未开放 `canPauseTurn`/`canSteerTurn`（如非 App 发起轮次或相位切换过渡期）时仅显示停止主按钮，不伪造暂停或转向按钮。
     - **已暂停（`Paused`，`canResumeTurn = true`）**：左侧「停止生成」（`elym_stop`）；草稿为空白时右侧显示「继续」（`elym_resume_turn`，主按钮，`elym_play`）；输入非空白文字且 `canSteerTurn = true` 时右侧切换为「恢复并同轮转向」（`elym_steer_resume_send`，主按钮，`elym_arrow_up`）。
     - **等待问答（`WaitingAnswer`，`canAnswerAskUser = true`）**：保留左「停止生成」+ 右「发送」（仅非空白文本可发）。
     - **压缩中（`Compacting`，`compacting = true`）**：仅右侧显示「取消压缩」（`elym_cancel_compaction`，`elym_close`，可用状态受 `canStopCompaction` 控制），不显示停止/发送/暂停/转向按钮，并拦截软键盘 IME 发送。
   - 新增 `ComposerTurnActionButton` 与 `PauseGlyph`（Compose `Canvas` 圆角双竖条，复用 `48.dp` 圆形触控热区、按压弹性缩放、边界内波纹与无障碍语义标签），无需新增 `res/drawable/` 文件或改动共享 `ElymBotComponents.kt`。
   - 新增 `isExactStatusSlashCommand(...)`：仅当 `commandNames[ChatCommand.Status]` 已激活且草稿精确匹配 `/<statusName>` 时，在运行/暂停态路由至只读 `service.send(id, trimmedText, null)`，避免将 `/status` 误提交为模型转向输入。

2. **聊天页同轮控制联动、顶栏状态与边界保护（`app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt`）**：
   - **真实宿主动作绑定**：
     - 暂停调用 `service.pauseTurn(id)`；继续调用 `service.resumeTurn(id)`；运行态转向与暂停态「恢复并同轮转向」统一直接调用 `service.steerTurn(id, trimmedText)`（不经 `send` 新开 turn，也不拆分两次控制请求）；停止与取消压缩统一调用 `service.stop(id)`。
     - **取消优先**：`stopReply()` 仅受 `stopping` 互斥，不受 `submitting`（如 `/compact` 挂起）或 `controlling`（如 `pauseTurn` 在途）阻塞，确保运行、暂停、等待问答和压缩中随时可立即停止/取消并直接回到空闲。
     - **草稿与待发图片保护**：暂停、继续、停止与取消压缩不清空输入草稿或待发图片；`steerReply` 仅在 `service.steerTurn` 正常返回且 `text == draft.text.trim()` 匹配时清空文本草稿，失败抛出异常时不清空草稿、不自动重试；在途修改草稿不被误清；非空闲态隐藏待发图片预览与 `+` 菜单「添加图片」但不丢弃已选图片，返回空闲后自动恢复；转向成功后通过既有 `SentDraft` / `pendingSendScroll` 滚动回显新投影的用户气泡。
   - **顶栏状态反馈与门禁**：
     - 压缩中显示 `TypingDots` +「正在压缩上下文」（`elym_chat_compacting`）；已暂停显示暖色状态徽标「已暂停」（`elym_chat_paused`）并抑制「对方正在输入中」；等待问答显示暖色状态徽标「等待回答」（`elym_chat_waiting_answer`）并抑制「对方正在输入中」；无队列计数与说明性小字。
     - 挂起/压缩期间（`sessionBusy = controls.blocksSessionMutation`）统一禁用菜单「检查点」、传入 `CheckpointsSheet` 与 `ConfirmSessionDelete`，并收口错误块「重试」按钮。
     - 只读会话（`readOnly = true`）强制隐藏输入栏并忽略所有轮次/压缩控制标记；AskUser 独立气泡与 Markdown 渲染/长按选区逻辑保持原样未修改。

3. **双语字符串资源（`app/src/main/res/values/strings.xml`、`app/src/main/res/values-en/strings.xml`）**：
   - 对称新增 8 项中英文词条：`elym_pause_turn`、`elym_resume_turn`、`elym_steer_send`、`elym_steer_resume_send`、`elym_cancel_compaction`、`elym_chat_paused`、`elym_chat_waiting_answer`、`elym_chat_compacting`；其余复用既有双语词条（`elym_stop`、`elym_stop_delivery`、`elym_send`、`elym_type_message`、`elym_chat_typing`、`elym_qq_read_only`、`elym_checkpoints` 等）。

4. **定向聊天控制仪器测试（`app/src/androidTest/kotlin/com/elymbot/android/ChatTurnControlUiTest.kt`）**：
   - `fiveStateControlMatrixAndDynamicDraftSwitchingUseRealHostCapabilities`：端到端覆盖空闲、运行（空/有草稿）、暂停（空/有草稿）、等待问答（含 AskUser 独立气泡与 Markdown 加粗）与压缩中五态按钮几何位置、顶栏状态、检查点门禁、真实服务路由及停止/取消后直返空闲并保留草稿。
   - `steerFailurePreservesDraftAndPendingImageAndInFlightEditIsNotClobbered`：覆盖转向失败保留草稿且不自动重试、在途编辑草稿不被误清，以及跨运行/暂停保留并在回空闲后恢复待发图片草稿。
   - `permissionReadOnlyStatusRoutingAndStopPriorityBoundariesAreEnforced`：覆盖非 App 发起轮次无假暂停/转向按钮、暂停态 `/status` 走只读 `send`、`pauseTurn` 在途时停止优先可用，以及只读会话忽略全部控制标记。
   - `pausedSteerViaImeRevealsEchoAfterBrowsingHistory`：覆盖回翻历史后在暂停态通过 IME 发送转向并滚回显示新回显气泡，同时验证 Markdown 正文正常渲染。

## 改动文件与 SHA-256

| 仓库相对路径 | 变更类型 | 大小（字节） | SHA-256 |
| --- | --- | ---: | --- |
| `app/src/main/kotlin/com/elymbot/android/ui/ChatComposer.kt` | 修改 | 22,276 | `349BFF319965FFDABFD76190AC4E4FA25F96B1EAA24586CF34E8D2AAA059061E` |
| `app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt` | 修改 | 47,284 | `505B315EB6DB1A5C241A93B836C055D66B302998D1255E2761CB262E78061984` |
| `app/src/main/res/values/strings.xml` | 修改 | 24,533 | `DC77F1CEE26ACACED2086FD0EDCDCE5E933B5C82A586C859F5B891C5A7E8F244` |
| `app/src/main/res/values-en/strings.xml` | 修改 | 35,780 | `A612E197BAC44148428AD0C805E1A6D897FF07222D51FD7E9B7AE6E94DDDE7D8` |
| `app/src/androidTest/kotlin/com/elymbot/android/ChatTurnControlUiTest.kt` | 新增 | 31,451 | `E1F7FEFDA8006C99D772EFE5949D62FC262E11211E212CFC12103F5257E9297D` |

## 静态核对与验证状态

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.14`（A04/A05/A07 静态核对、XML 解析与边界检查） | PowerShell UTF-8 XML 解析核对 `strings.xml` 双语键集（零重复、英文无中文残留）；只读核查 `git status --short` 与 `git diff --check`；逐行核对 `ElymBotUiService`、`ElymBotSessionService` 与 `AskUserChatUiTest` 兼容性 | Windows / PowerShell 5.1 | 通过：仅触及授权文件；XML 格式合法，8 组新双语键一一对应；`git diff --check` 零空白告警；`AskUserChatUiTest`、`ComposerAddMenuTest`、`ReplyHostIntegrationTest` 选择器与行为兼容 | `app/src/main/kotlin/com/elymbot/android/ui/ChatComposer.kt`、`app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt`、`app/src/main/res/values/strings.xml`、`app/src/main/res/values-en/strings.xml`、`app/src/androidTest/kotlin/com/elymbot/android/ChatTurnControlUiTest.kt` |
| `T03.14`（Gradle 构建与 Android 仪器测试） | 按本批分工约束未执行 Gradle、ADB 或设备操作 | — | 未执行（交总控编译并在独立 Android 临时用户中执行定向复验） | `app/src/androidTest/kotlin/com/elymbot/android/ChatTurnControlUiTest.kt` |

## 供总控执行的定向测试与最短复验步骤

### 1. 构建与定向仪器测试（独立 Android 临时用户）

1. 构建 Debug App 与 AndroidTest APK：
   ```powershell
   .\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain
   ```
2. 在独立 Android 临时用户安装两份 Debug APK 后，通过 `androidx.test.runner.AndroidJUnitRunner` 定向执行以下测试类：
   - 新增五态控制与边界测试：`com.elymbot.android.ChatTurnControlUiTest`
     - `fiveStateControlMatrixAndDynamicDraftSwitchingUseRealHostCapabilities`
     - `steerFailurePreservesDraftAndPendingImageAndInFlightEditIsNotClobbered`
     - `permissionReadOnlyStatusRoutingAndStopPriorityBoundariesAreEnforced`
     - `pausedSteerViaImeRevealsEchoAfterBrowsingHistory`
   - 既有聊天相关回归：`com.elymbot.android.AskUserChatUiTest`、`com.elymbot.android.ChatMarkdownUiTest`、`com.elymbot.android.ComposerAddMenuTest`、`com.elymbot.android.ReplyHostIntegrationTest`、`com.elymbot.android.session.AppTurnControlIntegrationTest`、`com.elymbot.android.session.AppCompactCommandIntegrationTest`。
3. 测试结束后切回原用户并删除临时用户及测试数据。

### 2. 真机最短人工操作步骤（A04/A05/A07 聊天控制）

1. **空闲态**：打开任意可写聊天页，确认输入胶囊仅右侧显示「发送」按钮（空白禁用、输入文字或选图后启用），无多余说明小字或队列计数。
2. **运行态暂停与同轮转向**：发送一条会触发长回复或工具调用的消息，确认顶栏显示「对方正在输入中」、输入胶囊显示左「停止生成」+ 右「暂停」；输入非空文字后确认右侧切换为「同轮转向」，清空文字后切回「暂停」；点击「同轮转向」确认转向文本以同轮普通用户气泡进入对话且草稿清空。
3. **暂停态继续与恢复并同轮转向**：运行中点击「暂停」，确认顶栏切换为「已暂停」（无输入动画）、右上角菜单「检查点」禁用、输入胶囊显示左「停止生成」+ 右「继续」；点击「继续」确认恢复运行；再次暂停后输入文字，确认右侧切换为「恢复并同轮转向」，点击后确认直接恢复并按新要求继续同轮。
4. **等待问答与停止直返空闲**：触发 `AskUser` 追问，确认问题与选项按独立普通气泡及 Markdown 展示、顶栏显示「等待回答」、输入胶囊显示左「停止生成」+ 右「发送」；在运行、暂停或等待问答任一态点击左「停止生成」，确认直接返回空闲（仅右「发送」，草稿保留）。
5. **手动压缩取消**：在空闲可压缩会话发送 `/compact`，压缩进行中确认顶栏显示「正在压缩上下文」、输入胶囊仅右侧显示「取消压缩」（无停止/发送按钮），点击「取消压缩」后确认中止压缩并直接返回空闲。
6. **只读会话边界**：打开只读外部会话（如未绑定 QQ 群/私聊），确认底部仅显示「只读会话」胶囊，不出现任何输入或轮次控制按钮。

## 限制与待验

- 本批次未运行 Gradle 编译、JVM 单测、Android 仪器测试或真机验证；编译通过与 Android 设备实测以总控集成复验结果为准。
- `ChatTurnControlUiTest` 使用合成 `ElymBotUiService` 驱动 UI 全部状态组合与边界；真实 `ReActAgentRuntime` + Room + JSONL 链路需与既有 `AppTurnControlIntegrationTest`、`AppCompactCommandIntegrationTest` 及真机人工操作组合闭环。


## 总控构建与 Android 16 隔离复验追加（2026-12-13）

本轮仅追加总控复验记录，未改动任何代码或资源文件。

| Checklist 项 | 方法或命令 | 平台或产物版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.14`（A04/A05/A07 离线编译与打包） | Gradle Wrapper `--offline` 执行 `:app:compileDebugKotlin` 及 `:app:assembleDebug :app:assembleDebugAndroidTest --no-daemon` | Gradle Wrapper（离线构建） / `0.2.0-debug` | 通过：编译与 Debug App / AndroidTest APK 构建均成功 | `app/src/main/kotlin/com/elymbot/android/ui/ChatComposer.kt`、`app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt`、`app/src/androidTest/kotlin/com/elymbot/android/ChatTurnControlUiTest.kt` |
| `T03.14`（A04/A05/A07 合成 UI 仪器复验 · 首轮） | Android 16 / API 36 长期隔离用户执行 `am instrument -w -e class com.elymbot.android.ChatTurnControlUiTest`（合成 `ElymBotUiService`） | Android 16 / API 36 / `0.2.0-debug` | 4 项中 3 项通过；`fiveStateControlMatrixAndDynamicDraftSwitchingUseRealHostCapabilities` 在第一处 Idle 断言报 `No compose hierarchies found`；测后已卸载隔离用户测试包并恢复原用户核验 | `app/src/androidTest/kotlin/com/elymbot/android/ChatTurnControlUiTest.kt` |
| `T03.14`（A04/A05/A07 合成 UI 仪器复验 · 定向重跑） | 重新安装测试包并为隔离用户授予 `POST_NOTIFICATIONS` 后等待 2 秒，仅重跑 `com.elymbot.android.ChatTurnControlUiTest#fiveStateControlMatrixAndDynamicDraftSwitchingUseRealHostCapabilities`（合成 `ElymBotUiService`） | Android 16 / API 36 / `0.2.0-debug` | `OK (1 test)`；不认定首轮失败根因；测后已卸载隔离用户测试包并恢复原用户核验 | `app/src/androidTest/kotlin/com/elymbot/android/ChatTurnControlUiTest.kt` |

### 复验边界与未覆盖项

- 上述两轮仪器测试均属于基于合成 `ElymBotUiService` 的 UI 行为验证，已按要求在两轮结束后卸载隔离用户测试包并恢复原用户核验。
- 首轮 `fiveStateControlMatrixAndDynamicDraftSwitchingUseRealHostCapabilities` 出现 `No compose hierarchies found` 后，经重新安装、授予隔离用户 `POST_NOTIFICATIONS` 并等待 2 秒后定向重跑通过，但本记录不认定首轮失败根因。
- 真实宿主链路、真实模型及跨进程暂停/恢复行为不在本合成 UI 复验覆盖范围内，另行验证。
