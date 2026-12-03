# W01 工具结果契约与物化 Feedback

日期：2026-12-04
状态：实现冻结，Core JVM 测试通过。

## 实际改动

| 文件 | 改动 |
| --- | --- |
| core/src/main/kotlin/com/elymbot/core/contract/AgentContracts.kt | 在 `AgentRequest` 末尾增加可选 `toolResultStore`，不改变既有必填参数顺序。 |
| core/src/main/kotlin/com/elymbot/core/contract/ToolResultContracts.kt | 新增结果预算、存储、引用、分页、物化及带错误码的存储失败契约；公开 32 位小写十六进制引用校验。 |
| core/src/main/kotlin/com/elymbot/core/tool/ToolRegistry.kt | 增加 `executeMaterialized`；既有 `execute` 仍返回 `ToolExecutionResult` 并直接交付模型结果，不按字符截断；只让宿主注册的精确 `ToolResultReadToolSource` 走分页专用出口。 |
| core/src/main/kotlin/com/elymbot/core/tool/DefaultToolResultMaterializer.kt | 按 UTF-8 字节数内联或持久化结果；外置结果只向模型返回引用、摘要、摘要预览和读取提示；超限或存储失败时保留工具执行状态并返回受控提示。 |
| core/src/main/kotlin/com/elymbot/core/tool/ToolResultUtf8.kt | 新增严格 UTF-8 编码、字节长度、完整码点预览与分页切片工具。 |
| core/src/main/kotlin/com/elymbot/core/tool/ToolResultReadToolSource.kt | 新增当前会话引用读取工具；校验参数、偏移、摘要格式和分页进度，并将完整 JSON 响应控制在页面字节预算内。调用者指定的字节上限不能容纳下一个码点时返回受控拒绝。 |
| core/src/test/kotlin/com/elymbot/core/tool/ToolRegistryTest.kt | 更新超时与旧字符截断断言，确认直接调用返回完整 `ToolExecutionResult` 内容。 |
| core/src/test/kotlin/com/elymbot/core/tool/ToolResultMaterializerTest.kt | 覆盖 UTF-8 阈值、预览与摘要、硬上限、成功副作用后的配额/存储失败、取消、分页拼接、无效引用/偏移/跨会话、窄预算下的四字节码点、超 16 KiB Registry 分页及伪造读取器名称。 |

## 实现边界

- 默认预算为 8 KiB 内联、2 KiB 预览、单结果 1 MiB、单会话 8 MiB、分页 JSON 响应 64 KiB。App 实现 `ToolResultStore` 并负责实际持久化和会话配额。
- 物化器仅在结果超过内联预算且不超过单结果上限时调用存储；超过硬上限不会尝试写入。存储层配额错误通过 `SESSION_QUOTA_EXCEEDED` 表达；任意未分类 I/O 统一映射为 `STORAGE_UNAVAILABLE`。
- 持久化失败不会把已成功执行的工具改标为失败；结果提示用户检查实际状态后再决定是否重试。取消在持久化中继续向调用方传播。
- `ToolResultRead` 固定使用 `ToolExecutionContext.sessionId` 读取，拒绝路径型引用；只有宿主拥有的精确 Core 读取器绕过再次物化。页面收缩在已校验分页内容的 UTF-8 前缀上完成，不重复读取存储。
- 已发布 `ToolExecutionResult` 构造器与字段保持不变；直接 `ToolRegistry.execute` 继续返回该类型。新存储实现和 App 到设备的完整结果读取验收由 W04/总控后续完成。

## 验证

- 总控在包含本包及 W02 当前实现的工作区执行 `.\gradlew.bat :core:test --offline --console=plain`：10 个套件、109 个测试，0 失败、0 跳过。
- 本 Worker 执行 `git diff --check`：未发现空白错误。Git 对部分修改文件提示工作区 LF 行尾将在 Git 写入时规范化。
- 本 Worker 未运行 Gradle、ADB 或设备操作。设备端大结果冷启动、读回和配额恢复路径仍待总控/W04 按包级 Checklist 验收。

UTF-8 guard：
- 检查文件：本 Feedback。
- 结果：通过。
- 编码问题修复：无。
