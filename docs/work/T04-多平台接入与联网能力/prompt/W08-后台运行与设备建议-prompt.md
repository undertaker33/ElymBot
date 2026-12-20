# W08 后台运行与设备建议

你是 W08 的唯一负责人。只在实施获授权并由总控按依赖启动后执行。21 依赖 02、06、10，22 使用运行状态，交给 W04、W09。

## 必读与范围

- [原任务书](../T04-多平台接入与联网能力.md) 第 3、9 节。[交付边界](../T04-多平台接入与联网能力-spec.md)及[核验基线](../T04-多平台接入与联网能力-spec.md#基线核验)。
- [分组与共享文件](../T04-多平台接入与联网能力-tasks.md#共享文件与接线)和[验收取证](../T04-多平台接入与联网能力-checklist.md#共同取证条件)。本页任务号链接到具体要求。
- [仓库规则](../../../../AGENTS.md) · [工作包规则](../../../rules/WorkPackageRules.md) · [模型分工与审核](../../../rules/子代理协作规则.md#模型分工) · [源码入口](../../../Context-Index.md)。

`app/runtime/background`、`app/diagnostics`、`app/session` 中 PlatformProcessRestart、PlatformBatchActions、PlatformLaunchSelection、AppPlatformNetworkRecoveryEvents，以及旧设备估算与偏好实现的清理。

交付启停意图、平台状态和通知原会话目标。通知的 Activity 接线与性能建议表入口交 W09。区分系统恢复和显式退出。

## 按序执行

### [T04.21](../T04-多平台接入与联网能力-tasks.md#t0421-前台通知与诊断隔离) 前台、通知与诊断隔离

前置条件为 02、06，联用 10。逐实例处理前台、网络恢复、显式退出和通知。异常、资源不足与失败可定位，敏感载荷不过诊断导出。

微信断网自动恢复已由用户确认。原 QQ 与微信同时在线项仅改由 W13 在 T04.38 以微信与 Telegram 补验本人入口主队列、授权、原目标、前台服务、通知、诊断隔离和独立停止，回填 T04.21。NapCat QQ 真实测试继续暂停。

对照 PlatformProcessRestartTest、PlatformForegroundRuntimeTest、PlatformNotificationActivityRouteTest，按 [Checklist T04.21](../T04-多平台接入与联网能力-checklist.md#t0421-前台通知与诊断隔离) 核实 A01 A16 A17。

### [T04.22](../T04-多平台接入与联网能力-tasks.md#t0422-设备并发建议) 设备并发建议

前置条件为 02，联用 21 的状态。按 2026-12-17 增补清理设备估算、权重、预算偏好和相关不可达状态、测试。性能建议表使用处理器型号、内存容量、建议同时开启的平台数三列静态内容，不读取、估算、调节或限制实际性能。保留平台启停意图及状态。

对照 PlatformLaunchSelectionTest、PlatformBatchActionsTest 与旧实现引用，按 [Checklist T04.22](../T04-多平台接入与联网能力-checklist.md#t0422-设备并发建议) 核实 A17。旧估算测试不作为增补验收证据。

## 验证与交接

核对旧估算调用链已清理，平台启停和状态回归通过。画清启动意图、通知目标和失效条件。分开记录后台自然唤醒与前台主动启动，需设备验证的项目交总控调度专职设备代理。

限上列范围及同职责测试。保留他人改动，跨范围变更交原负责人。禁止自行操作 Git、ADB、其他工作树、签名发布或修改原任务书和 Checklist。按风险用 Gradle Wrapper 做定向检查，设备方案交总控调度专职设备代理执行。

按 [Feedback 模板](../../../templates/Feedback模板.md) 建立 `docs/work/T04-多平台接入与联网能力/feedback/W08-后台运行与设备建议-feedback.md`。按任务号记录证据、版本、限制和复验。区分自动化、合成、设备、真实服务和用户验收，不含凭据或设备标识。
