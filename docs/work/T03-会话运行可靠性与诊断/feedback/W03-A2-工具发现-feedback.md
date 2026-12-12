# W03 A2-06 · 工具发现与调用 Feedback

## 实际结果

### 2026-12-12 · Core 工具目录、查询与调用门禁

- Core 新增 `PluginToolDiscovery` / `PluginToolAvailability` 描述已核验的插件工具目录。`ToolAccessPolicy` 增加默认空目录能力；旧策略无需修改。宿主可在没有本轮活动工具注册时仍启用 `ToolQuery`，并返回当前可发现工具的定义、安装身份、状态和前提。
- `ToolRegistry` 合并宿主目录与本轮实际注册。宿主描述项不提供调用权：只有名称、定义和安装身份与本轮 `ToolSource` 完全匹配，且实时 `authorize` 与 `canAdvertise` 均通过时，Core 才签发绑定会话、Turn、Attempt、执行与安装身份的查询收据。查询后模型请求才带入该注册工具的完整描述和 Schema；每次执行继续实时校验权限。
- 当前来源授权通过后，`AVAILABLE` 但没有本轮活动 source 的目录项返回 `precondition_missing`，不签收据、不提供可调用 Schema。目录状态可明确返回 `disabled`、`uninstalled`、`denied`、`installation_unavailable` 或 `precondition_missing`。范围外工具不出现在 Runtime 动态摘要中，拒绝状态不会使其变成可调用工具。未知名称继续兼容 `unknown_or_uninstalled`，并返回使用 `ToolQuery` `{}` 枚举当前准确名称的恢复提示。
- Runtime 每次模型请求通过既有 `hostInstruction` 注入有界的当前插件工具摘要，包含准确名称、描述、可见状态和宿主给出的前提。固定指引要求只使用准确名称；无参工具以 `ToolQuery` `{}` 枚举；插件元数据以 JSON 数据呈现并明确标注为不可信内容。工具摘要不携带完整 Schema；仅成功查询后才把实际活动 source 的 Schema 加入下一模型请求。基础内建工具不增加查询门槛。
- `ToolQuery` 固定描述补充无参数枚举和精确名称用法。查询结果保留既有 `toolName` / `status` 字段，新增可选 description、preconditions 与恢复提示；完整结果限制在 7,680 UTF-8 字节内。
- Core 变更文件：`core/src/main/kotlin/com/elymbot/core/contract/ToolContracts.kt`、`core/src/main/kotlin/com/elymbot/core/tool/ToolRegistry.kt`、`core/src/main/kotlin/com/elymbot/core/tool/ToolQueryToolSource.kt`、`core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt`、`core/src/test/kotlin/com/elymbot/core/tool/ToolRegistryTest.kt`、`core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt`。
- App 交接接口已提供给 App 负责人：由 `AppToolAccessPolicy` 实现 `supportsPluginToolDiscovery()` 与 `discoverPluginTools(context)`，从宿主插件目录提供当前会话范围的状态、身份和前提；应保留插件管理器中的目录快照，以便补足被本轮注册过滤的工具。时间感知关闭时，插件工具若仍在当前目录但没有进入 `AgentRequest.toolRegistrations`，Core 会将其报告为 `precondition_missing`，不能执行。装卸、启停及当前路由授权需由 App policy 在新请求和实际执行时读取权威状态。

## 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| A2-06 Core 动态目录、ToolQuery 与查后调用 | `gradlew.bat :core:test --tests com.elymbot.core.tool.ToolRegistryTest --tests com.elymbot.core.agent.ReActAgentRuntimeTest --tests com.elymbot.core.tool.ReplyToolSourceTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；Core JVM | BUILD SUCCESSFUL，108 项通过：ToolRegistryTest 14、ReActAgentRuntimeTest 83、ReplyToolSourceTest 11；无失败、错误或跳过。覆盖空注册仍可查询目录、无参枚举、目录定义缺少活动 source 时不签收据、停用/未安装/拒绝状态、错误名称恢复、精确元数据摘要、查询成功后才下发 Schema、权限撤销复核与内建 reply 不受插件门槛影响。 | `core/src/test/kotlin/com/elymbot/core/tool/ToolRegistryTest.kt`、`core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt` |
| 工作区差异格式 | `git diff --check` | Git 工作区 | 无空白错误。Git 报告 `ToolQueryToolSource.kt` 的换行将在下次写入时转换；不是内容错误。 | 本 Feedback 与上述 Core 文件 |

## 限制与待验

- App 目录提供器及插件管理器状态接线由 App 负责人并行实施；本次 Core JVM 合成测试没有验证 App 插件真实装卸/停启、路由拒绝、时间开关过滤或 Android 构建。
- ToolQuery 结果仍作为当前 Agent 请求中的 Tool-role 消息供模型续跑；本次没有新增用户可见 Reply，也没有修改持久化聊天投影。A2-06 的“发现与拒绝结果不进入聊天历史”需由 W01/W02 在实际 App transcript 与工具轨迹投影中确认，本 Feedback 不将其标记为已验收。
- 上游行为对照参考 `src/uthcode/core/tool.py` 的有序注册、契约校验和未知工具拒绝，以及 `src/uthcode/application/tools.py` 的工具服务定义入口；本次保持 ElymBot 的 Kotlin/Core 权限边界与每轮 ToolQuery 收据模型。

### 2026-12-12 · 查询准入复审修正

- 修正无本轮 active source 的目录查询路径：Core 现在先以目录项的 `definition`、安装身份和当前 `ToolAccessContext` 调用同一 `ToolAccessPolicy.authorize`；非 `PRECONDITION_MISSING` 的拒绝只返回状态，不附 description 或 prerequisites。活动注册与无 source 目录项共用该授权入口。
- `PRECONDITION_MISSING` 的契约明确为：宿主已确认安装、会话范围和来源授权，仅某项声明的运行前提缺失。因此收到该拒绝后可说明工具用途和前提；路由拒绝优先返回 `source_denied`，不泄露描述或前提。身份已替换、显式停用及未安装分别保留对应状态，均不附描述。
- 新增组合回归覆盖：存在 active source 的路由拒绝、无 active source 且仅缺前提、无 active source 的路由拒绝，以及停用和旧 installation identity 被替换。路由拒绝组合中的目录状态即使报告前提缺失，Core 仍先采用授权拒绝，不返回前提详情。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| A2-06 ToolQuery 目录项授权与前提详情保护 | `gradlew.bat :core:test --tests com.elymbot.core.tool.ToolRegistryTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；Core JVM | BUILD SUCCESSFUL，15/15 通过，无失败、错误或跳过。覆盖 active 与无 source 路由拒绝均不泄露前提、合法缺前提返回详情但不签 receipt、停用和旧 identity 替换返回准确状态且无 description。 | `core/src/test/kotlin/com/elymbot/core/tool/ToolRegistryTest.kt` |
| 本次差异格式 | `git diff --check` | Git 工作区 | 无空白错误；Git 对其他 Core 文件报告既有 LF/CRLF 转换提示。 | 本 Feedback 与本次 Core 文件 |
