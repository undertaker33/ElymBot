# W06 · Alpha.3 聊天历史分页（A11）Feedback

## 范围与基线

- 对应任务：原始第 31 项 `T03.14`（A11 聊天页向上分页加载历史与跨页时间分组去重），承接 [W07 集成与验收 Feedback](W07-集成与验收-feedback.md#2026-12-14--原始-checklist-进度a11-与集成证据纠正) 中 `T03.14 A11` 撤勾依据。
- 工作树基线：`e0ad771`。仅修改授权范围内的 `app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt`、新增仪器测试 `app/src/androidTest/kotlin/com/elymbot/android/ChatHistoryPaginationTest.kt` 及本 Feedback；未修改 `ElymBotUiService.kt`、`ElymBotSessionService.kt`、`ChatMessages.kt`、`ChatTimestampGroupingTest.kt`、`app/src/main/res/` 或任何其他文件。按约束未执行 Gradle 构建、ADB、真机操作或 Git 写操作。

## 实际实现

1. **聊天页滚到顶部向前加载接线（`app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt`）**：
   - 按 W02 主树契约接入 `Conversation.hasOlderMessages: Boolean` 与 `ElymBotUiService.suspend fun loadOlderMessages(sessionId: String)`，不改动 DTO、服务接口或资源文件，不添加任何说明性小字或顶部固定占位条目（保持 `LazyColumn` 首条消息始终位于索引 `0`，避免破坏锚点索引映射）。
   - 新增纯状态机 `ChatPaginationObservation` 与 `ChatHistoryPaginationState`，结合 `NestedScrollConnection`（监听 `NestedScrollSource.UserInput` 且 `available.y > 0f` 的顶部下拉过滚信号）与 `LazyListState.layoutInfo.visibleItemsInfo.firstOrNull()?.index`（基于已布局可见首项而非预布局 `initialFirstVisibleItemIndex` / `requestScrollToItem` 瞬时目标索引），实现以下边界保护：
     - **避免首屏自动加载全量/上一页**：无论首屏满屏（位于底部）还是短列表（全部消息落在视口内），初始渲染均不触发 `loadOlderMessages`。
     - **避免重复并发与级联加载**：在 `LaunchedEffect(id, list, paginationState)` 中串行调用 `service.loadOlderMessages(id)` 并维护会话级 `loadingOlderMessages` 互斥；记录 `blockedOldestMessageId` 与已消费的到顶触发态，直到锚点恢复（`anchorRestorePending` 清零）且用户再次浏览至新页顶部，或用户显式再次顶部下拉过滚重试，才允许下一次请求。
     - **复用既有时间标签与浏览锚点**：沿用 `computeChatTimeGroupHeaders`、`ChatTimeGroupHeader`、`ChatScrollAnchorState` 与 `executeChatScrollAction`；在 `SideEffect`、`DragInteraction` 与 `executeChatScrollAction` 的 `finally` 中同步 `anchorRestorePending` 与 `userDragging`，保证拖动手势期间不与用户抢夺视口，前插完成且锚点恢复前不提前重触发分页，尾部新消息 `follow` / `pendingSendScroll` / `popInIds` 行为保持不变。
     - **生命周期与错误处理**：分页协程随 `ChatPage` 组合生命周期取消并按 `id` 隔离，切出页面（`current == false`）停止触发；`CancellationException` 正常传播，非取消异常捕获后保持空闲等待用户再次滚顶或下拉重试，不陷入自动重试死循环；只读外部会话同样支持向上浏览历史。

2. **聊天历史分页仪器测试（`app/src/androidTest/kotlin/com/elymbot/android/ChatHistoryPaginationTest.kt`）**：
   - 保留 `ChatTimestampGroupingTest.kt` 不变，继续复用其已有 7 项 Android 16 真机时间分组/边界/锚点/拖动证据（见 [W06 界面与交互 Feedback](W06-Android界面与交互-feedback.md)）。
   - 新增 3 项定向选择器覆盖真实宿主链路与合成边界控制：
     1. `realSessionServiceJsonlHistoryLoadsOlderPagesOnScrollToTopAndDeduplicatesCrossPageHeaders`（真实 `ElymBotDatabase` + `ElymBotDataRepository` + `JsonlSessionHistoryStore` + `ElymBotSessionService` + `ChatPage`，仅包一层透明观察计数）：写入 65 轮共 130 条真实 JSONL 历史（跨年较早 2 条、同年 14 天前较早 2 条、2 天前连续每分钟 1 条共 124 条近期消息、1 天前最新组 2 条）。验证首屏仅加载尾部一页且 `loadOlderMessages` 调用 0 次；滚到顶部触发真实 `loadOlderMessages` 加载上一页、原页首锚点留在屏内且不跳底/不级联全量、跨页衔接 1 分钟间隔使原边界时间标签收起为 0；逐页向上直至 `hasOlderMessages == false`，核对 130 条消息 ID/顺序/正文无重复且全量仅存 4 个精确时间组，依次核对跨年（`YearMonthDay`）、同年较早（`MonthDay`）与近期（`Weekday`）标签无重复，最后经正式输入框发送新消息并验证自动滚回底部呈现新回复；`finally` 卸载组合并彻底清理临时库与历史目录。
     2. `scrollToTopLoadsOnePageAtATimeWithoutFirstScreenAutoLoadOrDuplicateInFlightCalls`（三页受控 `CompletableDeferred` 门控 + 真实 `swipeDown` 手势）：验证首屏 0 次调用、在途挂起期间重复下拉不并发第二次请求、单次到达顶部仅加载一页不级联加载第一页、浏览锚点与跨页标签合并正确、`hasOlderMessages == false` 后不再调用。
     3. `shortFirstPageDoesNotAutoLoadAndManualTopPullLoadsOlderMessagesWhilePreservingBottomFollow`（仅 2 条消息的短首屏 + `hasOlderMessages == true`）：验证短首屏不自动加载、首次顶部下拉失败后静默停住不死循环、二次下拉加载旧页并合并边界标签，随后尾部流式新消息仍保持底部跟随。

## 与 W02 主树集成对齐说明

- **必需契约（本工作树尚未合入，待总控与 W02 主树集成编译）**：
  - `Conversation.hasOlderMessages: Boolean = false`（既有测试中未显式传参的 `Conversation(...)` 构造依赖默认值 `false`）。
  - `ElymBotUiService.suspend fun loadOlderMessages(sessionId: String)`。
- **真实 JSONL 多页测试前提**：
  - `realSessionServiceJsonlHistoryLoadsOlderPagesOnScrollToTopAndDeduplicatesCrossPageHeaders` 写入 130 条真实 JSONL 历史，并将第 `4..127` 条排布为连续 1 分钟间隔，因此在 W02 任意默认页大小 `3 <= pageSize <= 125` 下均能自然跨多页且命中跨页 5 分钟内合并边界。
  - 若 W02 主树默认页大小 `>= 126`，需由总控按实际页大小调大种子条数，或由 W02 在 `ElymBotSessionService` `internal` 构造函数提供带默认值的测试页大小参数；否则无需 W02 额外辅助。

## 改动文件与 SHA-256

| 仓库相对路径 | 变更类型 | 大小（字节） | SHA-256 |
| --- | --- | ---: | --- |
| `app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt` | 修改 | 54,669 | `D2607DD3DF9DE99EBB6265A24F6CC17E82C5F4EA7D6A7A2161A670F209023D7E` |
| `app/src/androidTest/kotlin/com/elymbot/android/ChatHistoryPaginationTest.kt` | 新增 | 35,443 | `ADF458E620743286FD53D3571BF3117650E6E9592CD6867933FBB5177199B2CD` |

## 静态核对与验证状态

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.14`（A11 静态边界与接口核对） | 只读执行 `git status --short`、`git diff --check`、SHA-256 核对，并逐行比对 `ElymBotChat.kt`、`ChatMessages.kt`、`ChatTimestampGroupingTest.kt`、`ElymBotSessionService.kt` 与 `JsonlSessionHistoryStore.kt` 构造签名及 Compose 导入 | Windows / PowerShell 5.1 | 通过：仅触及授权文件；`git diff --check` 零空白告警；时间标签/锚点/新消息逻辑未破坏；无硬编码说明文案与资源越界 | `app/src/main/kotlin/com/elymbot/android/ui/ElymBotChat.kt`、`app/src/androidTest/kotlin/com/elymbot/android/ChatHistoryPaginationTest.kt` |
| `T03.14`（A11 既有时间分组与锚点复验复用） | 复用既有 Android 16 真机 `ChatTimestampGroupingTest` 7 项与 JVM `ChatTimeGroupingTest` / `ChatScrollAnchorTest` 记录（本轮未修改这些文件） | 见既有记录 | 有效可复用，待总控合并 W02 后随新分页选择器共同闭合原第 31 项 | [W06 界面与交互 Feedback](W06-Android界面与交互-feedback.md)、`app/src/androidTest/kotlin/com/elymbot/android/ChatTimestampGroupingTest.kt` |
| `T03.14`（A11 编译与真实分页设备仪器验证） | 因本工作树暂缺 W02 `hasOlderMessages` / `loadOlderMessages` 且按分工禁止自行构建或 ADB，未执行 Gradle/设备测试 | — | 未执行（交总控与 W02 主树集成后编译并运行下方定向选择器） | `app/src/androidTest/kotlin/com/elymbot/android/ChatHistoryPaginationTest.kt` |

## 供总控执行的定向测试与最短复验步骤

### 1. 与 W02 集成后的构建与仪器测试（独立 Android 临时用户）

1. 在含 W02 `Conversation.hasOlderMessages` 与 `ElymBotUiService.loadOlderMessages(sessionId)` 的集成树执行：
   ```powershell
   .\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain
   ```
2. 在独立 Android 临时用户安装两份 Debug APK 后，通过 `androidx.test.runner.AndroidJUnitRunner` 定向执行：
   - 新增真实服务 + 分页边界选择器：`com.elymbot.android.ChatHistoryPaginationTest`
     - `realSessionServiceJsonlHistoryLoadsOlderPagesOnScrollToTopAndDeduplicatesCrossPageHeaders`
     - `scrollToTopLoadsOnePageAtATimeWithoutFirstScreenAutoLoadOrDuplicateInFlightCalls`
     - `shortFirstPageDoesNotAutoLoadAndManualTopPullLoadsOlderMessagesWhilePreservingBottomFollow`
   - 既有回归（若集成后需复跑）：`com.elymbot.android.ChatTimestampGroupingTest`（7 项）。
3. 测试结束后切回原用户并删除临时用户及测试数据。

### 2. 真机最短人工操作步骤（A11 多页历史向上加载）

1. 打开包含多页真实历史（涵盖跨日/较早与近期消息）的聊天页，确认首屏停留在最新消息底部、近期时间标签显示「星期＋时分」，且未自动加载全部旧历史。
2. 向上滑动至当前已加载列表顶部，确认向前加载上一页历史，当前阅读位置停留在原页首消息附近不跳回底部，跨页间隔在 5 分钟内时原页首不残留重复时间标签。
3. 继续逐页上滑至最早历史，确认较早消息显示日期与时分、无重复标签；再发送一条新消息，确认正常回到底部并显示最新消息。

## 限制与待验

- 本工作树 `e0ad771` 尚未包含 W02 提供的 `Conversation.hasOlderMessages` 与 `ElymBotUiService.loadOlderMessages(sessionId)`，因此本轮未运行 Gradle 编译、JVM 单测或 Android 仪器实测；编译与设备结果以总控与 W02 集成后的复验为准。
- `realSessionServiceJsonlHistoryLoadsOlderPagesOnScrollToTopAndDeduplicatesCrossPageHeaders` 使用真实 `ElymBotDatabase`、`ElymBotDataRepository`、`JsonlSessionHistoryStore` 与 `ElymBotSessionService` 及确定性合成 `AgentRuntime`，覆盖存储到页面全链路但不替代真实外部模型或真实 QQ 在线消息验收。

## 2026-12-14 · 测试补正（真实宿主 `setViewedConversation` 生命周期对齐）

- **原因**：主树 W02 `ElymBotSessionService.loadOlderMessages(sessionId)` 仅对当前查看中的会话生效；`ChatHistoryPaginationTest` 直接挂载 `ChatPage` 时未经过 `ElymBotApp.kt:435` 的 `LifecycleStartEffect` 生命周期调用，导致真实上拉触发被服务忽略。
- **修复**：仅在 `app/src/androidTest/kotlin/com/elymbot/android/ChatHistoryPaginationTest.kt` 的真实宿主用例 `realSessionServiceJsonlHistoryLoadsOlderPagesOnScrollToTopAndDeduplicatesCrossPageHeaders` 中：
  - 挂载 `ChatPage` 前通过 `runBlocking(Dispatchers.IO) { withTimeout(10_000L) { service.setViewedConversation(sessionId) } }` 标记当前查看会话；
  - 在 `finally` 中于卸载 `ChatPage` 后、`scope.cancel()` 与关闭数据库前，以 `runCatching` + `withTimeout(10_000L)` 调用 `activeService.setViewedConversation(null)` 按正常生命周期清空，同时对各项清理加 `runCatching` 避免前置异常阻断临时库与历史目录回收；其余断言与合成用例保持不变。
- **更新后文件指纹**：`app/src/androidTest/kotlin/com/elymbot/android/ChatHistoryPaginationTest.kt`（36,174 字节，SHA-256 `678428CAF6C18D3EDA675FA1843F88EC621662096A7656D768404336E7300BDD`）；静态 `git status --short` 与 `git diff --check` 核对通过，未执行构建、ADB 或 Git 写操作。
