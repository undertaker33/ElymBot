# ElymBot 能力欠账

只登记工作包中因后置能力尚未实现而明确暂缓的部分。拆包时从 Spec 同步，回补后删除对应条目。触发条件用于定位回补时机，实施范围以任务书为准。 [工作包规则](rules/WorkPackageRules.md)

| 来源工作包 | 待回补部分 | 前置依赖或触发条件 |
| --- | --- | --- |
| [T01](work/T01-Core和基础app重构/T01-Core和基础app重构-spec.md#能力欠账) | T02 已接入平台与插件页面、签名目录、安装、更新和卸载流程。已验证真实 Alpha 目录中的插件下载及续传，并用隔离签名目录在设备上验证新版定时任务插件安装升级。Alpha.2 已完成双源发布和索引核验。App 内更新、新版 QQ 联调和包级用户验收仍待完成。 | [T02](work/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ-spec.md#能力欠账) 完成真实发布制品的设备操作、插件生命周期验收并通过用户验收后关闭。当前证据见 [W07 Feedback](work/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/feedback/W07-集成与验收-feedback.md)；发布和签名要求见[发布与签名规则](rules/发布与签名规则.md)。 |
