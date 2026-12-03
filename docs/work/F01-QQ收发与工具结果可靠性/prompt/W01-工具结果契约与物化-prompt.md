# W01-工具结果契约与物化 · Prompt

必读 [任务书](../F01-QQ收发与工具结果可靠性.md)、[Spec](../F01-QQ收发与工具结果可靠性-spec.md)、[Tasks](../F01-QQ收发与工具结果可靠性-tasks.md)、[Checklist](../F01-QQ收发与工具结果可靠性-checklist.md) 和[项目规则](../../../../AGENTS.md)。

负责 F01.01。仅改 Core 的工具结果契约新增文件、Core tool 下 ToolRegistry、物化器、UTF-8 分页工具及对应测试。先给 W02/W04 发最小接口签名。ToolRegistry 独占；同步接入 reply 参数上限 131,072，保留其他工具的现有入参边界。保留已发布插件原有 ToolExecutionResult 等 JVM 入口，使用额外物化语义表达持久化状态。读取工具的有界结果走专用出口，避免再物化。

保留工作区已有改动。将实做文件、实际命令、结果及限制追加到对应 Feedback，按 [工作包规则](../../../rules/WorkPackageRules.md) 交接。总控统一 Git、构建集成和 ADB。
