# W04-App存储与宿主接入 · Prompt

必读 [任务书](../F01-QQ收发与工具结果可靠性.md)、[Spec](../F01-QQ收发与工具结果可靠性-spec.md)、[Tasks](../F01-QQ收发与工具结果可靠性-tasks.md)、[Checklist](../F01-QQ收发与工具结果可靠性-checklist.md) 和[项目规则](../../../../AGENTS.md)。

负责 F01.04。仅改 App 的结果文件存储、装配与 session 路径、回执 DAO、命令帮助、双语资源及对应测试。收到 W01 契约后接入工具结果持久化；与 W03 复用既有公开平台状态判断 QQ 可用，物理隔离。删会话和存储并发遵从同一授权和生命周期。旧残留的 DELIVERED 需实际清理，UNKNOWN/SENDING 保留。

保留工作区已有改动。将实做文件、实际命令、结果及限制追加到对应 Feedback，按 [工作包规则](../../../rules/WorkPackageRules.md) 交接。总控统一 Git、构建集成和 ADB。
