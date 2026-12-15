# ElymBot 功能简表

本表区分已公开发行能力、T03 在研范围与后续计划。详细旧版盘点及 D01–D16 原决定见[重构前功能盘点](ElymBot-重构前功能盘点.md)；当前包级状态见[工作包索引](../Context-Index.md#current-status)。

## 已公开发行

[当前发布](../Context-Index.md#当前发布)列出 Stable 和 Alpha 各自的版本、更新日志与下载入口。

- App 支持人格管理、主会话与人格专属会话、检查点、图片对话、模型服务和模型用途配置，以及帮助、人格、检查点、重置和建点等可改名指令。
- Core 执行宿主 Agent 和顺序工具循环；支持上下文预算、摘要压缩、历史回读和时间查询。
- 回复支持分条投递、投递状态、停止剩余回复和失败重试。不同会话可并行运行。
- App 可浏览和管理官方插件。当前仓库提供 QQ 与定时任务两个插件；QQ 私聊绑定后可接续主会话，其他 QQ 会话在 App 中只读查看。任务在 App 主会话创建和管理。
- 设置包含主题、减少动效、常见问题、应用更新及双源插件下载。

## T03 在研及待验范围

[T03 实施进度](../Context-Index.md#t03-实施进度)区分原范围与各批增量。下列能力按实际交付范围说明。

- `v0.3.0-alpha.3` 提供聊天暂停与继续、工具进度、历史分页和来源权限设置，支持纯文本选字与全文复制。设置中可切换语言，问题诊断支持本地预检和导出。见[更新说明](../../updates/alpha/v0.3.0-alpha.3/CHANGELOG.md)。
- JSONL 存储是当前分支的会话历史来源，Room 保存配置和会话状态。聊天从近期消息开始，向上翻看可加载更早记录。见 [ElymBotSessionService](../../app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt) 与 [JsonlSessionHistoryStore](../../app/src/main/kotlin/com/elymbot/android/data/JsonlSessionHistoryStore.kt)。
- App 主会话和已绑定的本人 QQ 私聊可在获得授权后直接管理定时任务。Stable 计划整合这些改进，真实 QQ 登录、在线收发与后台恢复仍须完成验收。

## 后续计划或待定

- 语音识别、语音合成、音色克隆和远端 MCP 尚无对应的可下载插件交付。
- Tavily 联网搜索尚未接入。
- 新版聊天数据备份与恢复范围仍待确定；当前没有聊天记录备份和恢复入口。
- 地理围栏、端侧语音模型及其他未明确的扩展范围按 D01–D16 原决定继续处理。
