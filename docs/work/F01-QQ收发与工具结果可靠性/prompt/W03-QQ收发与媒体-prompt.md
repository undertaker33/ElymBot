# W03-QQ收发与媒体 · Prompt

必读 [任务书](../F01-QQ收发与工具结果可靠性.md)、[Spec](../F01-QQ收发与工具结果可靠性-spec.md)、[Tasks](../F01-QQ收发与工具结果可靠性-tasks.md)、[Checklist](../F01-QQ收发与工具结果可靠性-checklist.md) 和[项目规则](../../../../AGENTS.md)。

负责 F01.03。仅改 Core 的 QqPlatformSettingsContracts、QqPlatformCommandSettingsContracts 以及 plugins/qq 源码、构建配置和测试。先处理默认值和有界按序事件，再做 get_image、本地路径与安全 HTTPS 回退、群聊带图及分片。超时和部分成功不得整批安全重试。App/Core 的其他文件由对应 Worker 负责。

保留工作区已有改动。将实做文件、实际命令、结果及限制追加到对应 Feedback，按 [工作包规则](../../../rules/WorkPackageRules.md) 交接。总控统一 Git、构建集成和 ADB。
