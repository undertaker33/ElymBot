# W01 A2-13/14/15 · 工具边界 Feedback

## A2-13 工具查询熔断

`ReActAgentRuntime` 已有非 `reply` 连续失败阈值、短周期重复结果检测、单次 `reply` closeout 预留和失败调用配对闭合。既有 `repeatedUnknownToolFailuresCorrectThenFuseToOneReplyOnlyCloseout` 与 `alternatingSuccessfulToolResultsFuseAfterThreeCorrectionsAndFiveRepeats` 分别验证通用失败、无进展分支，但没有实际执行 `ToolQuery` 的熔断回归。

在 `ReActAgentRuntimeTest` 增加两条 Runtime + 真实 `ToolRegistry` 的测试：

- 连续 `ToolQuery` Schema 拒绝达到失败阈值后，检查失败反馈、其余查询受控闭合、下一次模型请求只提供 `reply`，且最终只投递一次。
- 连续成功的空参 `ToolQuery` 返回相同目录结果时，检查短周期停滞指引和查询熔断；模型只能进行一次 `reply` closeout。

### 验证

| 对象 | 命令或方法 | 环境 | 结果 |
| --- | --- | --- | --- |
| A2-13 Runtime ToolQuery 连续失败与无进展 | `gradlew.bat :core:test --tests com.elymbot.core.agent.ReActAgentRuntimeTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；Core JVM；FakeGateway + 实际 Runtime/ToolRegistry | `BUILD SUCCESSFUL`，ReActAgentRuntimeTest 85/85 通过，0 失败、0 错误、0 跳过。新增连续 ToolQuery Schema 拒绝熔断与重复成功目录查询无进展两项均通过；各自验证只提供一次 `reply` closeout，失败测试还核对阈值后的查询已受控闭合。首次尝试方法级 `--tests Class#method` 未匹配测试；改用单测试类 selector 后完成验证。 |

## A2-14 只读文件与 A2-15 大结果缓存既有证据

仅复用现有层级证据，不据此标记正式 App/设备验收完成。

| 项 | 可复用证据 | 证据边界 |
| --- | --- | --- |
| A2-14 只读文件 | `ReadOnlyTextFileToolsTest` 覆盖路径逃逸、会话根错配、workspace 主会话门禁、敏感目录与凭据名、符号链接、分页、大小限制和取消；W03 Feedback 记录 Core 测试 17/17。`AppReadOnlyTextFileRootResolverTest` 使用真实 `ToolResultFileStore` 和 Core `ToolRegistry` 验证结果根、session/main 身份与缺失目录，W03 Feedback 记录 App JVM 3/3。当前 `ElymBotApplication` 将三种只读工具注册交给 `ElymBotSessionService`。 | Core/App JVM 合成目录与注册核对，不是 Android 正式会话读文件验收；A2-14 仍需从正式入口核对获准会话范围和关键拒绝路径。 |
| A2-15 大结果缓存 | `ToolResultMaterializerTest` 覆盖 UTF-8 大结果外置、引用与摘要、分页回读及越界拒绝；`ToolResultFileStoreTest` 覆盖磁盘持久化、配额、完整性、跨会话拒绝和读期间租约。W03 Feedback 记录 App store 测试 7/7；`AppReadOnlyTextFileRootResolverTest` 可经真实 store 生成引用并由只读工具回读。 | 缓存 owner 只回收临时目录和已删除会话的孤儿结果；现存会话的已发布结果因没有可靠引用索引而保留。没有证据证明闲置结果按 TTL/LRU 回收并返回失效结果，也没有挂起引用的恢复/保护验收；A2-15 不可据现有测试整体关闭。 |

相关既有记录：`feedback/W03-T03.08-App只读根适配-feedback.md`、`feedback/W03-A06-只读工具正式装配-feedback.md`、`feedback/W03-T03.08-工具结果缓存-复验-feedback.md`、`feedback/W07-集成与验收-feedback.md`。
