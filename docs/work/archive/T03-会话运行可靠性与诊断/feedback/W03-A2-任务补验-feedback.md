# W03 A2 · 定时任务补验 Feedback

## 改动

- `ScheduledTaskHostIntegrationTest#runNowPersistsOnceAndWaitsForTheBusyMainSession` 现在由集成测试的 `ModelGateway` 在正式 App 主会话 `ReActAgentRuntime` 中依次请求 `ToolQuery`、调用 `ScheduledTasks` 创建任务并调用 `run_now`。生产工具包装在成功 `run_now` 后收集插件 pending runs 并写入 Room inbox；测试从真实工具结果取 `runId`，核对只排入一条手动运行、主会话忙时保持排队、释放后产生定时任务 Turn，并检查 App 投影、投递、运行状态和回执。创建与 `run_now` 各触发一次 `REPLACE`；收集 pending 时使用 `KEEP`，实际排队阶段仍检查 `APPEND`。收集后沿用 `insertIfAbsent(runId)`，主会话 Turn 运行中 drain 会保留 inbox 项，Turn 完成后的现有 drain hook 再启动执行。
- `LiveTaskDiscoveryTest#asksForMissingTimeBeforeCreatingReminderWithLiveModel` 是独立 opt-in 真实模型选择器，只发送一条缺少日期和时间的自然语言提醒请求。通过共享 live fixture 复用签名测试插件、生产 `AppToolAccessPolicy`、`ElymBotSessionService`、`ReActAgentRuntime`、`OpenAiCompatibleModelGateway` 和本机转发器。验收要求 AskUser 等待或已完成回复明确询问提醒时间，且没有任何 ScheduledTasks 修改调用，也没有任务持久化。
- 既有自然语言创建/修改选择器的两轮输入和断言未变；本次没有再次运行该真实模型选择器。来源拒绝的授权顺序和详情不泄漏沿用 [插件发现宿主 Feedback](W03-A2-插件发现宿主-feedback.md) 中 Core、App policy 与宿主分层证据，本次未增加重复用例。

## 验证

| Checklist 项 | 选择器或方法 | 当前结果 |
| --- | --- | --- |
| A2-04 App 主会话立即运行及回执 | `ScheduledTaskHostIntegrationTest#runNowPersistsOnceAndWaitsForTheBusyMainSession`；签名测试插件参数 `t02ScheduleProbe=true` | `agentRunNow3` 发现 ReAct `run_now` 只刷新 WorkManager schedule，没有把插件 pending run 转入 Room inbox，因此在 `get(runId)` 处失败。生产工具包装现于成功 `run_now` 后收集并 enqueue 插件 pending run；测试精确核对两次 `REPLACE`、一次 `KEEP`，并保留主会话忙时等待、最终回执和投影断言。总控真机 `agentRunNow4`：`OK (1 test)`；run_id 从工具结果入 Room inbox，单次执行后达到 `SUCCEEDED`，App 投影及回执断言通过。 |
| A2-05 缺少时间时只追问 | `LiveTaskDiscoveryTest#asksForMissingTimeBeforeCreatingReminderWithLiveModel`；参数 `t03A2Live=true`、`t02ScheduleProbe=true` | 独立 opt-in selector 复用共享签名插件宿主 fixture。`liveMissing5` 的 4 次 HTTP 200 后，旧等待未在 5 秒内从 history store 读到匹配提问。现改为等待正式 `Conversation` 投影中的助手追问，同时核对可见 JSONL 消息、没有 ScheduledTasks mutation、没有任务落库；失败时只输出 AskUser/生成状态、任务数、mutation/tool 名、JSONL 与 Conversation 可见消息数量和角色、时间词/问句词布尔值，不输出消息正文。总控 `liveMissing6` 使用真实 DeepSeek：`OK (1 test)`、2 次上游 HTTP 200；缺时追问投影和零 mutation/零任务断言通过，本轮没有触发提醒运行或外部投递。运行结果没有记录是 AskUser 等待还是普通完成回复分支。既有创建/修改 live4 结果见 [真实模型 Feedback](W03-A2-真实模型-feedback.md)。 |
| A2-06 来源拒绝不泄漏 | 沿用 [插件发现宿主 Feedback](W03-A2-插件发现宿主-feedback.md) 的 Core ToolQuery/ToolRegistry 与 App policy/宿主证据 | 本次未修改策略或 ToolQuery 拒绝实现，不重跑既有用例。 |

## 复验范围

- 本轮只重跑了 A2-04 RunNow 签名宿主 selector 和 A2-05 缺时真实模型 selector；没有重跑已通过的 `LiveTaskDiscoveryTest#createsAndUpdatesReminderWithLiveModel` 两轮交互。
- A2-06 的来源拒绝不泄漏继续复用 [插件发现宿主 Feedback](W03-A2-插件发现宿主-feedback.md) 中的 Core、App policy 与宿主分层证据，本轮未改变策略或 ToolQuery 拒绝实现。
