# ElymBot 文档

| 目录 | 内容 |
| --- | --- |
| [product/](product/) | 产品范围、功能盘点与用户决策 |
| [architecture/](architecture/) | Minimal Core、插件边界与代码组织 |
| [任务书模板](templates/任务书模板.md) | 用户确认目标、范围、行为和验收条件 |
| [更新日志模板](templates/更新日志模板.md) | Alpha 与 Stable 各自维护按版本分开的用户更新日志 |
| [PR 说明模板](templates/PR说明模板.md) | 改动摘要、验证结果与兼容性 |
| [Feedback 模板](templates/Feedback模板.md) | 工作包实际结果与验收证据 |
| `docs/work/` | 工作包目录。每项任务单独建目录，存放原任务书、Spec、Tasks、Checklist、Worker Prompt 和 Feedback。待归档的工作包仍放在这里，已归档的工作包放在 `docs/work/archive/`。 |
| [工作包规则](rules/WorkPackageRules.md) | 拆包、实施、验证和归档规则 |
| [子代理协作规则](rules/子代理协作规则.md) | 分派、模型选择、审核与 Gemini 调用 |
| [发布与签名规则](rules/发布与签名规则.md) | Alpha / Stable 交付、插件版本与签名目录、GitHub 发布交接及 Gitee 镜像 |
| [当前上下文与工作包状态](Context-Index.md) | 当前源码入口、工作包状态和验收证据 |
| [界面约束](rules/界面约束.md) | 页面、导航、动效、交互与文案 |
| [能力欠账](OutstandingDebtList.md) | 工作包因后置依赖而明确暂缓的事项 |
| [重构待办清单](重构待办清单.md) | F001–F059 的新版状态、新旧行为差异及微信 ClawBot、Browser Use 后续待办 |
| [工作记录](records/工作记录.md) | 项目文件改动记录与工作包起止时间 |
| [当前发布](Context-Index.md#当前发布) | Stable 与 Alpha 的发布记录、安装包、插件版本与升级限制 |

## 产品与架构

- [下载与安装](../README.md#下载与安装)按频道列出已发布安装包。Stable v0.3.0 和 Alpha.5 仍为已发布版本，Stable v0.4.0 为本次候选。统一资料空间首次引入时须先另存重要资料、卸载旧版并重新安装。Alpha.4 用户可直接更新 Alpha.5。详见[升级须知](product/ElymBot-功能简表.md#升级须知)。
- [功能简表](product/ElymBot-功能简表.md)分别说明 [Stable v0.4.0 候选](product/ElymBot-功能简表.md#stable-v040-候选)、[Stable v0.3.0](product/ElymBot-功能简表.md#t03-交付范围)和 [Alpha v0.4.0-alpha.5](product/ElymBot-功能简表.md#alpha-v040-alpha5) 的功能。可直接查阅[资料空间使用](product/ElymBot-功能简表.md#资料空间使用)、[助手可访问的资料](product/ElymBot-功能简表.md#助手可访问的资料)、[聊天媒体与引用](product/ElymBot-功能简表.md#聊天媒体与引用)和[插件配置](../README.md#平台与插件上手)。
- [重构前功能盘点](product/ElymBot-重构前功能盘点.md)第五节记录 D01–D16。
- [Minimal Core 设计](architecture/ElymBot-Minimal-Core设计.md)说明 Agent、会话、上下文和插件的运行边界。
- [代码组织](architecture/ElymBot-代码组织.md)说明 App、Core 和插件如何划分源码与构建依赖。

## 按场景读取

从[源码入口](Context-Index.md)定位改动，按需对照相关决定与当前工作包条目。工具权限查 D01、D04 和宿主准入，平台接入查 D05–D07 与插件契约，会话与历史查 D02、D08，定时任务查 D11 及后续增补。页面改动结合界面约束与对应页面 Spec。

- **探索** · 按[工作包流程](../AGENTS.md#工作包流程)沿实际调用链核对关键前提。
- **拆包** · 读取用户交付的任务书、探索证据、[工作包规则](rules/WorkPackageRules.md)、[状态索引](Context-Index.md#current-status) 和 [能力欠账](OutstandingDebtList.md)。
- **实施和验收** · 按 Worker Prompt 读取对应任务书、Spec、Tasks、Checklist 和源码。包级验收同时核对 Feedback，并按改动同步 README、产品决定、架构文档和当前上下文中受影响的内容。
