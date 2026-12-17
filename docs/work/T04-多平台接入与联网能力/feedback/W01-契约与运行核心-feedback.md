# W01 · 契约与运行核心 Feedback

## 实际结果

- T04.01 扩展路由、引用、资源作用域和结构化消息段。发送能力检查区分场景、子回复、真实提及和其他不支持的段。
- T04.02 声明平台场景能力、账号类型、入站人工与回传来源、监控检查、插件工具与配置、任务状态、目标、授权和动作回执。工具查询回执绑定来源路由和消息 ID。回复继续使用现有宿主按执行身份固定的目标快照。
- T04.03 公开轮由宿主提供当前授权和安全输入。历史、摘要、补充上下文按作用域过滤，公开图片须通过专用授权读取。工具输入使用安全文本投影，发现和执行同时检查允许列表，公开轮不开放旧工具产物回读。模型请求、工具执行与恢复复核权限，授权变化时停止旧轮。
- 公开摘要携带作用域。宿主可实现 `ScopedHistorySummaryStore` 隔离读写、替换和重叠检查。未实现时自动压缩仅保留在本轮内存，显式压缩拒绝写入。

## 验证

| Checklist 项 | 方法或命令 | 环境及版本 | 实际结果与证据等级 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T04.01 | `:core:test` | 2026-12-17，T04 工作区 | JVM 合成测试通过，覆盖段顺序、身份、资源范围、根评与父评及能力拒绝 | [CoreContractsTest](../../../../core/src/test/kotlin/com/elymbot/core/contract/CoreContractsTest.kt) |
| T04.02 | `:core:test` | 同上 | JVM 插件契约和工具注册回归通过，覆盖安装身份、授权及拒绝 | [PluginContractsTest](../../../../core/src/test/kotlin/com/elymbot/core/contract/PluginContractsTest.kt) · [ToolRegistryTest](../../../../core/src/test/kotlin/com/elymbot/core/tool/ToolRegistryTest.kt) |
| T04.03 | `:core:test` | 同上 | JVM 合成测试通过，覆盖公开与私有材料隔离、历史补读、工具拒绝和授权收紧 | [ContextCompilerTest](../../../../core/src/test/kotlin/com/elymbot/core/context/ContextCompilerTest.kt) · [ReActAgentRuntimeTest](../../../../core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt) |

在已安装 Android SDK 的 Windows 开发环境执行 `.\gradlew.bat :core:test --offline --console=plain`，14 个测试类共 255 项通过，失败、错误、跳过均为 0。结果对应当前未提交工作区。

复验覆盖同消息号跨账号与安装身份、不同场景能力、旧安装查询回执和公开工具输入。首轮新增来源绑定后，原测试正例缺少来源参数，补齐后完整回归通过。

2026-12-17 审核修复后，`.\gradlew.bat :core:test :app:testDebugUnitTest --tests '*AgentMessageJsonTest' --offline --console=plain` 通过。Core 14 类 257 项，App `AgentMessageJsonTest` 2 项，XML 均为零失败、零错误、零跳过。App 覆盖结构化消息与路由往返及旧续接格式读取，见 [AgentMessageJsonTest](../../../../app/src/test/kotlin/com/elymbot/android/data/AgentMessageJsonTest.kt)。Core 新增公开摘要的隔离存储和内存压缩测试。

上述命令后补充两处保护，显式公开压缩在缺少隔离存储时提前拒绝，提交结果的作用域不符时报告拒绝。独立复审确认摘要作用域修正。再次执行 `:core:test --offline`，14 类 257 项通过，无失败、错误或跳过。此处只计 Core 合成证据，宿主完整模型请求取证归 T04.15。

## 限制与待验

W05 本轮复用已有 `ToolAccessContext.turnInitiator` 只读身份。补充 Core 测试验证宿主标记随安装投影保留，普通复制清空标记。未新增公开身份写入接口。2026-12-17 再次执行 `:core:test --offline`，14 类 258 项通过，零失败、零错误、零跳过。

- 本次仅为纯 JVM 与合成宿主验证。公开范围标签、实时权限、实际平台能力及投递回执须由对应宿主与插件完成接线并联验。未进行设备、真实服务或用户验收。

## 主动动作目标契约（2026-12-17）

- 工具注册表解析调用中的结构化目标与正文，以注册安装身份绑定，宿主批准后向插件提供本次动作。确认等待与工具执行超时分别处理，取消继续传播。
- 新增 `PlatformActionAuthorizationTest` 覆盖额外目标字段、缺失账号、无效场景、批准动作传递和参数篡改拒绝。`.\gradlew.bat :core:test --offline --console=plain` 通过，22 秒。平台实际发送仍需对应插件遵守授权上下文并完成联验。
