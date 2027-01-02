# W07 定时任务与监控

你是 W07 的唯一负责人。只在实施获授权并由总控按依赖启动后执行。18 在 02、05 后先交目标与运行事实，19、20 接入宿主、活跃实例与回执。

## 必读与范围

- [原任务书](../T04-多平台接入与联网能力.md) 第 3、5、8、9 节。[交付边界及增补 P01](../T04-多平台接入与联网能力-spec.md)及[核验基线](../T04-多平台接入与联网能力-spec.md#基线核验)。
- [分组与共享文件](../T04-多平台接入与联网能力-tasks.md#共享文件与接线)和[验收取证](../T04-多平台接入与联网能力-checklist.md#共同取证条件)。本页任务号链接到具体要求。
- [仓库规则](../../../../AGENTS.md) · [工作包规则](../../../rules/WorkPackageRules.md) · [模型分工与审核](../../../rules/子代理协作规则.md#模型分工) · [源码入口](../../../Context-Index.md) · [打包与签名](../../../rules/发布与签名规则.md) · [八款插件的独立脚本](../T04-多平台接入与联网能力-tasks.md#p01-独立打包)。

`plugins/scheduled-tasks/` 实现与构建，`app/session` 的 ScheduledTaskHost、ScheduledTaskSystemScheduler 和 `app/data/ScheduledTaskRunStorage.kt`。05 交接后接管模块构建和独立脚本。

向 W04 提供明确目标、动作是否已发、回执与入队约束。W04 装配和接入总库。向 W09 提供四态、最后运行、完成原因与操作。不得另设调度器、越权选账号或直接引用某平台实现。

## 按序执行

### [T04.18](../T04-多平台接入与联网能力-tasks.md#t0418-任务状态与明确目标) 任务状态与明确目标

前置条件为 02、05。存四态、完成时间与原因、运行结果、动作和显式外发目标。保留时间感知、原发起者、请求去重、修订冲突与确认规则。整理独立脚本调用。

对照 ScheduledTasksHandleTest、ScheduledTaskOwnerAuthorizationTest，按 [Checklist T04.18](../T04-多平台接入与联网能力-checklist.md#t0418-任务状态与明确目标) 核实 P01 A14 A15。

### [T04.19](../T04-多平台接入与联网能力-tasks.md#t0419-事件与轮询监控) 事件与轮询监控

前置条件为 06、12、14、18。建立初始游标，区分下次和每次，可靠事件与计划查询共享去重。限定作者与动态目标，逐内容、动作、运行和回执持久化。

对照 ScheduledTaskSchedulerTest、ScheduledTaskHostIntegrationTest、ScheduledTaskNaturalWakeTest，按 [Checklist T04.19](../T04-多平台接入与联网能力-checklist.md#t0419-事件与轮询监控) 核实 A12 A13 A15 A16。

### [T04.20](../T04-多平台接入与联网能力-tasks.md#t0420-终止复启与依赖恢复) 终止、复启与依赖恢复

前置条件为 18、19。落实第 8 节六类规则。依赖停用、撤权、换号或重装阻止动作，恢复逐项复查。运行结果与终止判据分别记录。

对照 ScheduleCalculatorTest、FileScheduledTaskRepositoryTest、ScheduledTaskRoutePolicyTest，按 [Checklist T04.20](../T04-多平台接入与联网能力-checklist.md#t0420-终止复启与依赖恢复) 核实 A14 A15。

## 验证与交接

保持原任务管理来源和手动确认行为。记录计划接纳计数、动作成功及最终完成判据。用同一内容触发事件和轮询、批内失败重放、依赖恢复与换号演练。打包用 `plugins/scheduled-tasks/package-plugin.ps1`，不要求其他插件在线。

限上列范围及同职责测试。保留他人改动，跨范围变更交原负责人。禁止自行操作 Git、ADB、其他工作树、签名发布或修改原任务书和 Checklist。按风险用 Gradle Wrapper 做定向检查，设备方案交总控调度专职设备代理执行。

按 [Feedback 模板](../../../templates/Feedback模板.md) 建立 `docs/work/T04-多平台接入与联网能力/feedback/W07-定时任务与监控-feedback.md`。按任务号记录证据、版本、限制和复验。区分自动化、合成、设备、真实服务和用户验收，不含凭据或设备标识。
