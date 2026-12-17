# W02 A3 聊天分页 Feedback

## 实际结果

- `ElymBotSessionService.conversation()` 初次读取 JSONL 最近 50 条可见消息，并在 `Conversation.hasOlderMessages` 投影是否仍有更旧记录。App 可调用 `loadOlderMessages(sessionId)` 请求上一页。
- 宿主仅保留当前查看会话的首条稳定消息 ID 和 `hasOlderMessages`。上一页按首条消息 ID 之前的 JSONL 位置读取；订阅从该锚点开始的消息后缀，使新消息到达时已加载的旧消息保持连续。切换或关闭会话会清除窗口状态。
- JSONL 存储用有序位置索引读取尾页、锚点前页和锚点后缀，不复制完整历史到宿主。存储页保留可见的历史、反馈及其他记录，并在分页前排除不可见的定时触发用户消息；随后由已有计划任务过滤、投递门禁和命令合并处理。未改模型上下文读取、历史授权或凭据路径。
- 锚点因 checkpoint 回退等操作失效时，订阅返回最新尾页并标记锚点缺失，宿主将窗口恢复到当前尾页。向上加载时若锚点并发失效也回退到尾页。页间使用稳定消息 ID 与独占位置边界，不重复拼入相邻记录。
- 新增 `appConversationUsesJsonlTailPagesKeepsStableAnchorForNewMessagesAndRecoversAfterRollback` AndroidTest，使用真实 Room、`JsonlSessionHistoryStore`、`ElymBotSessionService` 及合成历史记录覆盖尾页、反馈记录保留、连续两页加载、新消息延续、去重、窗口关闭后复位和历史回退后的锚点恢复。各等待阶段分别核对稳定首末消息 ID 与消息数；超时时读取实际投影并报告首末 ID、数量和分页状态。

## 验证与限制

- 静态检查：核对宿主的 JSONL 尾页/锚点读取、唯一查看窗口状态、界面操作契约和目标 AndroidTest 断言；未运行 Gradle、ADB 或设备验证。
- AndroidTest 已添加，待总控按隔离设备规则执行定向选择器。该合成历史夹具不代表真实模型或外部渠道验收。
- 分页只约束宿主从 JSONL 发出的聊天投影范围；历史文件仍是全量权威数据。模型历史的分页、压缩与授权语义未改变。

## 2026-12-14 · 包级审核返工补充

- 查看会话 ID、分页代次与首条锚点现在在同一把锁下读写并构造成 `ViewedTranscriptState` 快照。重复设置同一会话不会清空已加载页；A→关闭→A 会产生新代次，旧异步分页结果无法写回。
- 失败、未知及取消的附属投递条目现在读取对应 Room 消息位置，只有不早于当前窗口首条消息的位置才进入 `pendingDeliveries`。旧页状态不会因消息 ID 不在当前 `displayedIds` 而泄漏。
- QQ 群公共消息按当前页正式消息的最早展示时间裁剪；命令输入和本地回执按页首 turn 及页首消息序号的下界裁剪，翻到较早页时重新出现对应旧回执。
- 定向宿主 AndroidTest 补入隐藏定时触发用户消息、较早失败/未知/取消投递、当前待发送投递及旧命令回执断言；同时核对同会话重复设为可见不会重置分页状态。返工后尚未运行构建或设备 selector。

## 2026-12-14 · 非连续 turn 的命令回执

- 移除命令回执的分页上界。保留按页首消息位置裁剪的下界；checkpoint 恢复或静默轮次推进后，命令 turn 可大于当前历史末轮，但仍属于当前会话。
- 定向宿主 AndroidTest 在保留 turn 11–60 的非空历史后，将 Room `nextTurnSequence` 推进到 120，再通过正式 `service.send("/help")` 入口发起命令。断言当前分页保留最新命令回执，同时较早页外回执仍被裁掉。
- 该增补已写入测试，尚未运行新增 selector；此前返工候选的 API 36 宿主及 UI selector 通过不代表此增补已复验。

## 2026-12-14 · 总控 Android 16 / API 36 分页复验

- **首次失败记录保留**：`RoomJsonlPositionLedgerTest#appConversationUsesJsonlTailPagesKeepsStableAnchorForNewMessagesAndRecoversAfterRollback` 首轮等待 15 秒超时，当时没有行号或分阶段观察值；该失败仍作为历史结果保留，后续候选的通过结果分开记录。

| 候选 | 方法 | 平台与结果 | 仓库证据 |
| --- | --- | --- | --- |
| `751528a` + 工作区 | 真实 `ElymBotSessionService → Room → JsonlSessionHistoryStore` 宿主 selector `RoomJsonlPositionLedgerTest#appConversationUsesJsonlTailPagesKeepsStableAnchorForNewMessagesAndRecoversAfterRollback`；`ChatHistoryPaginationTest` 3 个 selector | Android 16 / API 36 隔离临时用户。宿主 `OK (1 test)`，UI `OK (3 tests)`，instrumentation raw `STATUS_CODE 0` | [W06 A3 聊天历史分页 Feedback](W06-A3-聊天历史分页-feedback.md) |
| `c63b6f9` + 工作区 | 代次、群历史与回执边界修正后，重跑同一宿主和 UI selector 组 | Android 16 / API 36；宿主 `OK (1 test)`、UI `OK (3 tests)`，全部 raw `STATUS_CODE 0` | [W06 A3 聊天历史分页 Feedback](W06-A3-聊天历史分页-feedback.md) |
| `b590514` + 工作区 | 上界修正后运行 `:app:assembleDebug` 与 `:app:assembleDebugAndroidTest`；单独执行含 `/help` 非连续 turn 断言的真实宿主 selector | 两项组装通过；Android 16 / API 36 宿主 `OK (1 test)`，raw `STATUS_CODE 0` | `RoomJsonlPositionLedgerTest#appConversationUsesJsonlTailPagesKeepsStableAnchorForNewMessagesAndRecoversAfterRollback` |

- **验收范围**：真实宿主 selector 使用真实 Room/JSONL 服务入口与确定性 Agent Runtime，并程序化滚到顶部；`ChatHistoryPaginationTest` 的手势与合并边界来自受控 Compose 页面。复用既有 `ChatTimestampGroupingTest` 7 项时间分组证据，不将其并入 UI 3 项。以上不代表真实模型服务或真实 QQ 账号验收。
- **清理与审核**：各次 API 36 验证结束后卸载临时包、切回原用户、删除临时用户并确认清理。Gemini 页面实现经独立 Luna Max 审核通过，W02 宿主分页通过独立复审。
