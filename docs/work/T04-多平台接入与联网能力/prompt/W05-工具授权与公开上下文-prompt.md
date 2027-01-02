# W05 工具授权与公开上下文

你是 W05 的唯一负责人。只在实施获授权并由总控按依赖启动后执行。14 在 02、06、07 后，15 联用 03、10、14，交 W04、W07、W09。

## 必读与范围

- [原任务书](../T04-多平台接入与联网能力.md) 第 3、5、7、8 节。[交付边界](../T04-多平台接入与联网能力-spec.md)及[核验基线](../T04-多平台接入与联网能力-spec.md#基线核验)。
- [分组与共享文件](../T04-多平台接入与联网能力-tasks.md#共享文件与接线)和[验收取证](../T04-多平台接入与联网能力-checklist.md#共同取证条件)。本页任务号链接到具体要求。
- [仓库规则](../../../../AGENTS.md) · [工作包规则](../../../rules/WorkPackageRules.md) · [模型分工与审核](../../../rules/子代理协作规则.md#模型分工) · [源码入口](../../../Context-Index.md)。

`app/session/AppToolAccessPolicy.kt`、AuthorizedHistoryImages，`app/data` 的 AppToolPermissionMatrix、AppToolPermissionStore、AppMainWorkspaceAccess、只读根与 ToolResultFileStore。

对接 W01 的请求范围与 W04 的当前执行凭证，交付可见性、执行拒绝及授权投影。用户开关只能收窄上限。不要把平台名、会话归属或全文模式当作主人私聊凭证。

## 按序执行

### [T04.14](../T04-多平台接入与联网能力-tasks.md#t0414-发现与执行双重授权) 发现与执行双重授权

前置条件为 02、06、07。把 QQ 来源特判替换为宿主认证的来源、工具、动作、目标和账号约束。发现与执行复核，区分一般公开读取、账号私有读取和主动外发。

对照 ToolPermissionSourceTest、ToolPermissionHostIntegrationTest，按 [Checklist T04.14](../T04-多平台接入与联网能力-checklist.md#t0414-发现与执行双重授权) 核实 A01 A09 A15。

### [T04.15](../T04-多平台接入与联网能力-tasks.md#t0415-私有材料与工作区隔离) 私有材料与工作区隔离

前置条件为 03、10、14。联用 W04 的当轮核验限制工作区、附件、摘要、检查点、历史和旧产物读取，覆盖重试和收紧授权。

对照 FileToolSessionServiceIntegrationTest、ToolResultRestoreIntegrationTest，按 [Checklist T04.15](../T04-多平台接入与联网能力-checklist.md#t0415-私有材料与工作区隔离) 核实 A09。

## 验证与交接

动态工具声明与用户授权求交，发现后逐个调用复查。以代理实际发往模型的请求和被拒的工具执行为证据，覆盖放宽再收紧、等待恢复、跨会话材料和历史产物读取。

限上列范围及同职责测试。保留他人改动，跨范围变更交原负责人。禁止自行操作 Git、ADB、其他工作树、签名发布或修改原任务书和 Checklist。按风险用 Gradle Wrapper 做定向检查，设备方案交总控调度专职设备代理执行。

按 [Feedback 模板](../../../templates/Feedback模板.md) 建立 `docs/work/T04-多平台接入与联网能力/feedback/W05-工具授权与公开上下文-feedback.md`。按任务号记录证据、版本、限制和复验。区分自动化、合成、设备、真实服务和用户验收，不含凭据或设备标识。
