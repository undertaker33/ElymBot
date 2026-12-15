# W06 A3 状态卡

第 30 项中 App 聊天页的 `/status` 显示部分。可写会话的结构化本地回执默认显示卡片，按消息独立切换纯文字版和卡片版。切换只修改 Compose 状态，不重新发送命令。只读会话与其他本地回执沿用原文字入口。

卡片和可选取的纯文字使用同一份宿主快照。上下文用量缺失或窗口非正时不绘制进度条，保留宿主给出的状态和原因。

- 入口为 `ElymBotChat.kt` 的本地回执分支，组件为 `ChatStatusReceipt.kt`，双语资源为 `chat_status.xml`。
- `ChatStatusReceiptUiTest` 覆盖默认卡片、双向切换和预算缺失。交付时仅静态核对资源键和分支，编译、仪器测试与正式入口联验由总控集成安排。QQ 文字输出和历史隔离需按宿主证据验收。

## 宿主接线

- `ElymBotSessionService` 对 App 可写会话的 `/status` 读取一次现有状态报告，经 `AndroidStatusCommandTextProvider` 同时生成纯文字和结构化回执。仅本地回执携带 `ChatStatusReceipt`，其他命令保持原有文字投影。结构化字段直接来自报告，未解析格式化文本。
- 上下文检查为 AVAILABLE 时才投影 token 数值。不可用时保留原因并省略数值。QQ 的命令路径保持原有文字回执，App 专属状态命令仍按现有边界处理。
- 扩展 `AppStatusCommandIntegrationTest`，覆盖空闲、运行、暂停、等待状态的结构化字段与文字一致性，以及不可用检查的数值抑制。原测试继续核对无模型调用和历史不变。
- 已静态核对宿主、UI 类型与调用签名并检查差异。构建和仪器测试由总控集成安排。

## 魅族 API 36 隔离复验

- 总控报告 `ChatStatusReceiptUiTest` 2/2、`AppStatusCommandIntegrationTest` 2/2 通过。覆盖卡片与文字切换、预算缺失、宿主快照与文字一致及无模型调用和历史副作用。
- Debug SHA-256 为 `53C945223904F22613E0497D0DB3A4DB00F3C0BF600A23FAF02109662C50023A`，AndroidTest SHA-256 为 `24C07830988F3C50F43BE7B87A7C201F1F9355CF9F007123484B3994A964D574`。本批设备测试 23/24 通过，失败项为独立的 `QqGroupAskUserRestartIntegrationTest`。临时用户及测试副本已清理。
