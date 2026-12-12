# ElymBot 功能简表

本表区分已公开发行能力、T03 在研范围与后续计划。详细旧版盘点及 D01–D16 原决定见[重构前功能盘点](ElymBot-重构前功能盘点.md)；当前包级状态见[工作包索引](../Context-Index.md#current-status)。

## 已公开发行

当前公开版本为 Stable `v0.2.0` 和 Alpha `v0.3.0-alpha.1`。两条版本线的具体差异以各自的[Stable v0.2.0 更新日志](../../updates/stable/v0.2.0/CHANGELOG.md)和[Alpha v0.3.0-alpha.1 更新日志](../../updates/alpha/v0.3.0-alpha.1/CHANGELOG.md)为准。Alpha.1 包含部分 T03 会话、状态和压缩能力，T03 整包仍在实施和验收中。

- App 支持人格管理、主会话与人格专属会话、检查点、图片对话、模型服务和模型用途配置，以及帮助、人格、检查点、重置和建点等可改名指令。
- Core 执行宿主 Agent 和顺序工具循环；支持上下文预算、摘要压缩、历史回读和时间查询。
- 回复支持分条投递、投递状态、停止剩余回复和失败重试。不同会话可并行运行。
- App 可浏览和管理官方插件。当前仓库提供 QQ 与定时任务两个插件；QQ 私聊绑定后可接续主会话，其他 QQ 会话在 App 中只读查看。任务在 App 主会话创建和管理。
- 设置包含主题、减少动效、常见问题、应用更新及双源插件下载。

## T03 在研及待验范围

T03「会话运行可靠性与诊断」仍处于内部实施和验证阶段，整包验收尚未完成。Alpha.1 已公开部分 T03 能力；已完成的单项实现或检查不等于整包验收通过，Checklist 尚有未闭合项，QQ 实际登录、消息收发和相关页面操作仍待验收。具体范围见 [Alpha.1 更新说明](../../updates/alpha/v0.3.0-alpha.1/CHANGELOG.md) 和 [T03 Checklist](../work/T03-会话运行可靠性与诊断/T03-会话运行可靠性与诊断-checklist.md)。

- Alpha.1 已公开 `/status` 状态查看、FAQ 中的问题诊断、设置中的语言选择和聊天时间分组等部分能力；页面交互及相关未验范围见 Alpha.1 更新说明，不能据此认定 T03 整包验收完成。
- JSONL 存储是当前分支的会话历史来源，支持尾部分页读取；Room 保存配置和会话状态。当前 App 会话投影仍收集完整消息列表，聊天界面尚未接入分页加载。见 [ElymBotSessionService](../../app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt) 与 [JsonlSessionHistoryStore](../../app/src/main/kotlin/com/elymbot/android/data/JsonlSessionHistoryStore.kt)。
- QQ 和定时任务插件源码包含在研改动；宿主接线、组合运行及用户验收尚未闭合，因此不将新增插件行为列为当前可用能力。

## 后续计划或待定

- 语音识别、语音合成、音色克隆和远端 MCP 尚无对应的可下载插件交付。
- Tavily 联网搜索尚未接入。
- 新版聊天数据备份与恢复范围仍待确定；当前没有聊天记录备份和恢复入口。
- 地理围栏、端侧语音模型及其他未明确的扩展范围按 D01–D16 原决定继续处理。
