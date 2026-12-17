# W02 A3 回退一致性

- 对应 T03.05 A02。新增 `OutboundRestartConsistencyTest`，经宿主平台投递入口调用合成 QQ 句柄，在发送回调内核对持久状态为 `SENDING`。第二个 Room 连接初始化后核对 `UNKNOWN` 不进入待发队列、失败重试或再次发送。另在确认送达且 JSONL 尚未追加时重开，核对消息只投影一次。
- 新增 `CheckpointRestartConsistencyTest`，在回退意图已持久化、JSONL 截断前或截断后分别重开数据库与历史存储。核对保留消息和轨迹、跨边界摘要移除、附件引用和工具结果回收，重复初始化后日志内容不变。
- 复用 `RoomReplySubmitterTest#lateDeliveryCallbackAfterCheckpointRollbackAndReopenCannotReviveRetiredReply` 的退休回执与迟到回调证据，`RoomReplySubmitterTest#reopenedRepositoryRestoresValidPendingAndLeavesFinishedDeliveriesOutOfTheQueue` 的待发和未知状态证据。`PlatformCommandReceiptStorageTest#interruptedCommandReceiptBecomesUnknownAndIsNotPendingAgain` 和 `ToolResultRestoreIntegrationTest#startupCompletesInterruptedRestoreUsingSurvivingHistory` 分别覆盖命令回执与工具产物恢复。
- 新增测试使用隔离数据库与历史目录，平台发送使用合成句柄。已完成静态调用链核对，构建及设备执行结果由总控统一记录。真实 QQ 网络发送和系统强制杀进程仍需独立验收。

## 集成复验

- 独立 Hydrogen 复审通过。魅族 Android 16 / API 36 隔离用户中，`OutboundRestartConsistencyTest` 2/2、`CheckpointRestartConsistencyTest` 1/1 通过。覆盖外部结果未知不重发、确认送达后恢复一次呈现，以及物理截断前后对话、轨迹、压缩和附件引用的一致边界。
- 使用隔离数据库、历史目录和合成 QQ 句柄验证重开恢复；未使用真实 QQ 网络发送，也未通过系统强制杀进程制造中断。临时用户及测试数据已清理。
- Debug SHA-256 为 `FD2D01A5A6B01CC6BB3C54DDE01AD8BE68F98EAA19D601AC2A2054FC97123368`，AndroidTest SHA-256 为 `469585A868FBA2597D58E4243110E3D5F3AF5F45305F252FCCC5EBDC2FB97228`。
