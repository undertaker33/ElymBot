# W04 会话与投递

你是 W04 的唯一负责人。只在实施获授权并由总控按依赖启动后执行。10 在 02、06、07 后先交存储和 UI 操作定义，11–13 按条目接入上游规则与任务目标。

## 必读与范围

- [原任务书](../T04-多平台接入与联网能力.md) 第 2–5、8、9 节。[交付边界](../T04-多平台接入与联网能力-spec.md)及[核验基线](../T04-多平台接入与联网能力-spec.md#基线核验)。
- [分组与共享文件](../T04-多平台接入与联网能力-tasks.md#共享文件与接线)和[验收取证](../T04-多平台接入与联网能力-checklist.md#共同取证条件)。本页任务号链接到具体要求。
- [仓库规则](../../../../AGENTS.md) · [工作包规则](../../../rules/WorkPackageRules.md) · [模型分工与审核](../../../rules/子代理协作规则.md#模型分工) · [源码入口](../../../Context-Index.md)。

`app/session` 的 ElymBotSessionService、AppPlatformRuntimeHost、AppReplyTargetSnapshotProvider、RoomReplySubmitter、ExternalConversationTimeline、平台队列及媒体桥，`app/data` 的会话、平台、历史、投递、Room 总库与仓储，ElymBotApplication、ElymBotUiService。

负责 ElymBotApplication 的宿主装配，独占会话服务、UI 服务契约及数据库版本。接收 W03 规则、W05 授权、W07 任务和 W08 通知，提供真实回执与可观察状态。先交边界，再集成，不改各方实现。不得通过开放普通输入绕过平台只读。

## 按序执行

### [T04.10](../T04-多平台接入与联网能力-tasks.md#t0410-安装身份与会话归属) 安装身份与会话归属

前置条件为 02、07，接 06 的安装事实。先交接存储和操作契约，再替换仅 QQ 的准入。核对绑定、去重键、专属人格初值和历史作用域。只调整必要 App 结构，隔离旧绑定。

对照 AppSessionIntegrationTest、ElymBotStorageTest，按 [Checklist T04.10](../T04-多平台接入与联网能力-checklist.md#t0410-安装身份与会话归属) 核实 A04 A05 A18。

### [T04.11](../T04-多平台接入与联网能力-tasks.md#t0411-排队与发起者控制) 排队与发起者控制

前置条件为 08–10。接入等候、问答、取消、转向、限流和接管。明确公开与私人批次、历史补拉和已送达片段。重启保持暂停与去重。

对照 AppTurnControlIntegrationTest、QqGroupQueueHostIntegrationTest，按 [Checklist T04.11](../T04-多平台接入与联网能力-checklist.md#t0411-排队与发起者控制) 核实 A04 A05 A07 A08 A10。

### [T04.12](../T04-多平台接入与联网能力-tasks.md#t0412-回复目标与外发恢复) 回复目标与外发恢复

前置条件为 10、11、14、18 的显式目标。移除定时默认追加 QQ。固定原账号、位置和讨论串，复查多段、重试和恢复目标。主动动作与 reply 区分，外发结果未知先查证。

对照 ReplyHostIntegrationTest、OutboundRestartConsistencyTest，按 [Checklist T04.12](../T04-多平台接入与联网能力-checklist.md#t0412-回复目标与外发恢复) 核实 A04 A13 A16。

### [T04.13](../T04-多平台接入与联网能力-tasks.md#t0413-人工代回复闭环) 人工代回复闭环

前置条件为 09、12。专属会话只开放有目标的人工发送。主会话从具体消息带出一次性目标，人工接管影响未发片段。核对平台送达与回传，其他只读限制不变。

对照 ExternalConversationTimelineTest、RoomReplySubmitterTest，按 [Checklist T04.13](../T04-多平台接入与联网能力-checklist.md#t0413-人工代回复闭环) 核实 A06 A10 A16。

## 验证与交接

核对绑定键、去重索引、重试与恢复时的真实账号。保留 JSONL 历史、问答与检查点隔离，处理回传先于发送确认的竞态。确认无目标提醒和已用工具完成的动作都不会追加 QQ 或其他外发。

限上列范围及同职责测试。保留他人改动，跨范围变更交原负责人。禁止自行操作 Git、ADB、其他工作树、签名发布或修改原任务书和 Checklist。按风险用 Gradle Wrapper 做定向检查，设备方案交总控调度专职设备代理执行。

按 [Feedback 模板](../../../templates/Feedback模板.md) 建立 `docs/work/T04-多平台接入与联网能力/feedback/W04-会话与投递-feedback.md`。按任务号记录证据、版本、限制和复验。区分自动化、合成、设备、真实服务和用户验收，不含凭据或设备标识。
