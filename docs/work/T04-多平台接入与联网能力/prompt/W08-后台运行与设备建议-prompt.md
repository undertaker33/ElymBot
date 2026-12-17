# W08 后台运行与设备建议

你是 W08 的唯一负责人。只在实施获授权并由总控按依赖启动后执行。21 依赖 02、06、10，22 使用运行状态，交给 W04、W09。

## 必读与范围

- [原任务书](../T04-多平台接入与联网能力.md) 第 3、9 节。[交付边界](../T04-多平台接入与联网能力-spec.md)及[核验基线](../T04-多平台接入与联网能力-spec.md#基线核验)。
- [分组与共享文件](../T04-多平台接入与联网能力-tasks.md#共享文件与接线)和[验收取证](../T04-多平台接入与联网能力-checklist.md#共同取证条件)。本页任务号链接到具体要求。
- [仓库规则](../../../../AGENTS.md) · [工作包规则](../../../rules/WorkPackageRules.md) · [模型分工与审核](../../../rules/子代理协作规则.md#模型分工) · [源码入口](../../../Context-Index.md)。

`app/runtime/background`、`app/diagnostics`、`app/session` 中 PlatformProcessRestart、PlatformBatchActions、PlatformLaunchSelection、AppPlatformNetworkRecoveryEvents，以及设备建议计算与偏好实现。

交付启停意图、平台状态、通知原会话目标、档位建议与用户覆盖。通知的 Activity 接线交 W09。区分系统恢复和显式退出，禁止把估计写成真机实测。

## 按序执行

### [T04.21](../T04-多平台接入与联网能力-tasks.md#t0421-前台通知与诊断隔离) 前台、通知与诊断隔离

前置条件为 02、06，联用 10。逐实例处理前台、网络恢复、显式退出和通知。异常、资源不足与失败可定位，敏感载荷不过诊断导出。

对照 PlatformProcessRestartTest、PlatformForegroundRuntimeTest、PlatformNotificationActivityRouteTest，按 [Checklist T04.21](../T04-多平台接入与联网能力-checklist.md#t0421-前台通知与诊断隔离) 核实 A01 A16 A17。

### [T04.22](../T04-多平台接入与联网能力-tasks.md#t0422-设备并发建议) 设备并发建议

前置条件为 02，联用 21 的状态。按处理器档位与可用内存评估，NapCat 单独加权。区分平台在线、会话运行、模型 API 并发，允许用户调整。

对照 PlatformLaunchSelectionTest、PlatformBatchActionsTest、设备记录，按 [Checklist T04.22](../T04-多平台接入与联网能力-checklist.md#t0422-设备并发建议) 核实 A17。

## 验证与交接

先用可重复输入验证建议分档和调整，再列设备矩阵交总控调度专职设备代理实测。画清启动意图、通知目标和失效条件。分开记录后台自然唤醒、前台主动启动以及不同设备档位。

限上列范围及同职责测试。保留他人改动，跨范围变更交原负责人。禁止自行操作 Git、ADB、其他工作树、签名发布或修改原任务书和 Checklist。按风险用 Gradle Wrapper 做定向检查，设备方案交总控调度专职设备代理执行。

按 [Feedback 模板](../../../templates/Feedback模板.md) 建立 `docs/work/T04-多平台接入与联网能力/feedback/W08-后台运行与设备建议-feedback.md`。按任务号记录证据、版本、限制和复验。区分自动化、合成、设备、真实服务和用户验收，不含凭据或设备标识。
