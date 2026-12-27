# W21 资料检索与操作授权

负责 T04.65 → 66。仅在总控另行授权实施、W20 完成 63–64 并交接目录和归档接口后执行。先完成检索范围，再实现文件操作授权。W22 可在接口冻结后并行，服务共享文件由总控按顺序安排。

## 必读

- [任务书统一资料空间增补](../T04-多平台接入与联网能力.md#2026-12-21-用户增补--统一资料空间与应用内管理)、[Spec](../T04-多平台接入与联网能力-spec.md#统一资料空间增补)、[Tasks](../T04-多平台接入与联网能力-tasks.md#统一资料空间增补)、[Checklist](../T04-多平台接入与联网能力-checklist.md#统一资料空间增补)。
- [仓库规则](../../../../AGENTS.md)、[工作包规则](../../../rules/WorkPackageRules.md)、[协作规则](../../../rules/子代理协作规则.md#模型分工)。
- [目录解析](https://github.com/undertaker33/ElymBot/blob/61b1c234612df65eedea964f888b1b8679df68a3/app/src/main/kotlin/com/elymbot/android/data/AppReadOnlyTextFileRootResolver.kt)、[历史契约](../../../../core/src/main/kotlin/com/elymbot/core/contract/HistoryContracts.kt)、[历史工具](../../../../core/src/main/kotlin/com/elymbot/core/tool/HistoryReadToolSource.kt)、[文本访问](../../../../core/src/main/kotlin/com/elymbot/core/tool/ReadOnlyTextFileAccess.kt)、[工具授权](../../../../app/src/main/kotlin/com/elymbot/android/session/AppToolAccessPolicy.kt)、[权限目录](../../../../app/src/main/kotlin/com/elymbot/android/data/AppToolPermissionMatrix.kt)。

## 顺序与范围

### [T04.65 跨会话检索与资料可见范围](../T04-多平台接入与联网能力-checklist.md#t0465-跨会话检索与资料可见范围)

以来源身份和当前授权判定范围。App 主会话及明确关联主会话的本人平台入口可主动跨会话检索有效历史与附件。专属会话可检索本会话资料及授权目录中不属于其他会话的普通文件。群聊、其他人和定时任务不继承主会话权限。

复用历史读取与上下文编译，遵守重置、检查点、有效范围、公开范围和引用边界。目录普通文件可按需列出、查找与读取，历史和分类副本经历史检索读取。通用文件工具不得借目录、路径或别名绕过历史范围。撤权、切换目录及执行前再次核对；旧副本不能恢复为现行历史。跨会话检索不授予跨渠道回传权。

### [T04.66 Agent 文件操作与逐项授权](../T04-多平台接入与联网能力-checklist.md#t0466-agent-文件操作与逐项授权)

主人默认可浏览、搜索、读取和新建普通文件与目录。覆盖或修改、移动或重命名、删除分别默认询问。先确定操作及目标，再按当前授权询问，获准后复核并执行；拒绝、取消、目标变化或撤权时不执行，并将结果回填。按实际来源与现有权限上限执行，外发独立核验原目标与资源。复用 W20 的操作接口和身份校验，禁止把授权目录暴露为任意本地路径。

负责 Core 工具与历史契约、App 权限和检索适配、必要的工具注册与测试。接入已有权限中心的操作声明、询问请求与结果、执行前失效复核。涉及 ElymBotSessionService、ElymBotApplication 的共享接线须在 W20 交接后由总控指定时段修改。已有权限中心的展示与确认控件由 W22 负责，不修改其 UI 文件。不得修改 W22 页面或扩大公开工具权限。

## 验证与交接

按 Checklist 用隔离夹具覆盖本人跨会话、专属会话、群聊和定时任务、重置与检查点、撤权、通用工具绕过、逐项询问顺序、拒绝和外发隔离。区分 JVM 与平台证据。按 [Feedback 模板](../../../templates/Feedback模板.md) 写入 `feedback/W21-资料检索与操作授权-feedback.md`，记录命令、结果、接口和限制。不得自行执行 Git 写入、ADB 或真实外发，不勾选 Checklist。
