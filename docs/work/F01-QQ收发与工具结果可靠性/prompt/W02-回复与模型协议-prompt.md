# W02-回复与模型协议 · Prompt

必读 [任务书](../F01-QQ收发与工具结果可靠性.md)、[Spec](../F01-QQ收发与工具结果可靠性-spec.md)、[Tasks](../F01-QQ收发与工具结果可靠性-tasks.md)、[Checklist](../F01-QQ收发与工具结果可靠性-checklist.md) 和[项目规则](../../../../AGENTS.md)。

负责 F01.02。仅改 Core 的 ReplyToolSource、ReActAgentRuntime、ContextCompiler、模型契约与 OpenAI 兼容编解码及相关测试。无需等 W01 即可完成独立变更，运行时接入等 W01 契约，禁止同时编辑 ToolRegistry。默认使用现有 ReplySubmitter 做兜底，保留已接受或尚有拒绝待处理时的行为；大小上限依任务书，同轮 reasoning_content 不入历史。

保留工作区已有改动。将实做文件、实际命令、结果及限制追加到对应 Feedback，按 [工作包规则](../../../rules/WorkPackageRules.md) 交接。总控统一 Git、构建集成和 ADB。
