# W03 · 工具准入与定时任务 Feedback

## 实际结果

### 2026-12-05 · T03.07 Core ToolQuery 首批

- `ToolRegistry` 为有插件注册的实例保留宿主实现的 `ToolQuery`。模型可先发现该工具；查询会检查工具声明范围、当前 `authorize` 和 `canAdvertise`，区分可用、停用、未安装、来源拒绝、会话拒绝、安装替换及前置条件缺失等状态。未知目标返回 `unknown_or_uninstalled`。
- 成功查询返回 registry-owned `ToolQueryReceipt`，绑定 tool ID/name、安装身份、session、execution、attempt、turn 和 scope。插件定义只在当前上下文具有匹配 receipt 时广告；每次实际调用仍重新执行实时 `authorize`。拒绝或失败的查询不会授予 receipt。旧 `execute` / `executeMaterialized` 签名保留，但直接调用插件工具因没有 receipt 而拒绝。
- 新增内部结构化错误码、重试方式和副作用确定性。`ToolExecutionResult` 仍保留三参数构造器和原 `copy` 形状；宿主错误 metadata 放在 body 属性。Registry 在模型结果 materializer 可能执行 `copy` 后重新附着 metadata。插件失败文本先脱敏、规范化并最多保留 512 字符；超长原始失败文本使用通用提示。
- Schema 校验新增 `const`、`oneOf` 和有界正则 `pattern`；限制 schema 深度、属性数、输入大小及不安全正则结构。`onProgress` 现在经过 registry 观察桥接，每次工具调用最多 8 条、每条最多 240 字符，并拒绝凭据标记、链接、邮箱、控制字符及超长文本。
- `ReplyToolSource` 为无效请求、普通拒绝和结果未知返回不同结构化错误。INVALID_REQUEST 仍可按原行为修正后重试；拒绝不会被误判为结果未知，提交结果未知时仍阻止自动重复发送。
- 本批变更文件：`core/src/main/kotlin/com/elymbot/core/contract/ToolContracts.kt`、`core/src/main/kotlin/com/elymbot/core/tool/ToolRegistry.kt`、`core/src/main/kotlin/com/elymbot/core/tool/ToolQueryToolSource.kt`、`core/src/main/kotlin/com/elymbot/core/tool/ReplyToolSource.kt`、`core/src/test/kotlin/com/elymbot/core/tool/ToolRegistryTest.kt`、`core/src/test/kotlin/com/elymbot/core/tool/ReplyToolSourceTest.kt`。

## 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T03.07 Core ToolQuery、结构化拒绝和进度首批（未完成接线） | `gradlew.bat :core:test --tests com.elymbot.core.tool.ToolRegistryTest --tests com.elymbot.core.tool.ReplyToolSourceTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；Core JVM | 最终复跑通过。覆盖查询收据作用域与安装绑定、查后调用、查询后撤权、默认拒绝、策略异常/超时、Schema、进度脱敏/限量、Reply 纠偏行为，以及旧执行入口经过 materializer `copy` 后结构化错误仍保留和失败文本 512 字符上限。新增回归用例首次运行时缺少 Schema 必需的 `text` 输入；修正夹具后复跑通过。 | `core/src/test/kotlin/com/elymbot/core/tool/ToolRegistryTest.kt`、`core/src/test/kotlin/com/elymbot/core/tool/ReplyToolSourceTest.kt` |
| Core 插件构造器 ABI 形状 | `javap -classpath core/build/classes/kotlin/main -p -s` 检查 `ToolExecutionResult`、`ToolExecutionContext`、`ToolAccessContext` | 当前 Core 编译类；JVM descriptor | 原构造器与 data class `copy` descriptors 保留：结果为三参，执行上下文与访问上下文保留原字段参数。发起者只通过内部执行上下文 getter 传递，宿主策略访问上下文提供 getter。未用旧插件 AAR 做二进制链接验证。 | `core/src/main/kotlin/com/elymbot/core/contract/ToolContracts.kt` |
| 工作区差异格式 | `git diff --check` | Git 工作区 | 无空白错误；Git 对其他 Worker 的 W01 Feedback 显示既有换行风格提示。 | 本批六个 Core 文件 |

## 限制与待验

- 本反馈只冻结 Core ToolQuery/registry 首批，不代表 T03.07 或 W03 完成。当前 ReAct 已按每次模型请求广告定义、累积成功查询 receipt，并按结构化错误码纠偏 Reply；其 Core 合成链路由 W01 验证。`onProgress` 仍未接到文本进度事件。
- App `AppToolAccessPolicy` 尚未接入当前安装状态、host-attested owner scope 和实时策略，因此当前 Core 测试只验证策略端口和合成策略。未验证 Android 构建、插件组合、模拟器或真机。
- T03.08 的只读文件根、结果文件缓存及 W05 清理贡献者接口，以及 T03.09 的定时任务免确认、状态回执和宿主接入尚未实施；等待后续 W03 复派。

### 2026-12-06 · T03.02 AskUserQuestion Core 工具端口

- 新增内部 `AskUserQuestionToolSource`，接受一个问题和可选的 0–3 个建议，按当前 `ToolExecutionContext` 构造一条普通 `ReplySubmission`，复用传入的宿主 `ReplySubmitter`、路由授权和幂等坐标。问题和选项合并为一条 reply；source 不直接等待、不另发消息、不改变既有送达门禁。
- 只有 `ReplySubmissionResult.Accepted` 返回唯一、非空 `submissionMessageId` 时，source 才附加 `AskUserSubmissionMetadata(executionKey, submissionMessageId)`。ID 只放在内部 Core metadata，不进入工具结果文本。无 ID、多 ID 或空 ID 返回带不确定副作用的失败；Rejected 与 Failed 沿用 Reply 的拒绝/未知结果区分，不产生等待 metadata。
- Registry 仅从 owner 为 Host 且 source 类型精确为 `AskUserQuestionToolSource` 的成功结果提取该 metadata，并放进 `ToolRegistryExecution.askUserSubmission`。提取先于 materializer，随后从模型可见结果中清除 body metadata，因此 `copy()` 不丢失可信 ID、模型结果也看不到 ID；普通 Reply 或插件即使附带相同内部字段也不会被 Registry 信任。
- 本批变更文件：`core/src/main/kotlin/com/elymbot/core/contract/ToolContracts.kt`、`core/src/main/kotlin/com/elymbot/core/tool/AskUserQuestionToolSource.kt`、`core/src/main/kotlin/com/elymbot/core/tool/ToolRegistry.kt`、`core/src/test/kotlin/com/elymbot/core/tool/AskUserQuestionToolSourceTest.kt`。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T03.02 AskUserQuestion Core port（未接 Runtime 等待） | `gradlew.bat :core:test --tests com.elymbot.core.tool.AskUserQuestionToolSourceTest --tests com.elymbot.core.tool.ToolRegistryTest --tests com.elymbot.core.tool.ReplyToolSourceTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；Core JVM | 最终复跑通过。合成测试覆盖无选项与三选项格式、超 3 项时不提交、Rejected/Failed/抛出异常/无唯一 ID 时不产生等待 metadata、稳定执行键与 submission ID、materializer copy 后保留可信 wrapper metadata 且不向 materializer/model 公开、旧 Reply 与插件伪造 metadata 均不被接受。首轮编译发现新文件导入不存在的 JSON 扩展，修正后最终运行通过。 | `core/src/test/kotlin/com/elymbot/core/tool/AskUserQuestionToolSourceTest.kt`、`core/src/test/kotlin/com/elymbot/core/tool/ToolRegistryTest.kt`、`core/src/test/kotlin/com/elymbot/core/tool/ReplyToolSourceTest.kt` |

### AskUser 等待接线

- W01 Runtime 尚未注册该 source 或消费 `ToolRegistryExecution.askUserSubmission`；该 Core port 不能单独实现等待。下一批由 W01 在单写者运行状态处理登记与等待，仅 W02 精确 `(executionKey, submissionMessageId)` 的持久投递事实 `DELIVERED && historyVisibilityGate` 可触发等待。
- W02 已确认会对真实 AskUser prompt 精确 ID 发通知，并将于后续批次提供登记后查询/回补 durable gate 的宿主接线。Accepted/排队状态不等于送达，也不会在本批触发暂停。
- App 实际路由、数据持久层及真实送达未在本批验证；未运行 Android 构建、仪器测试、模拟器或真机。

### 2026-12-06 · T03.08 Core 只读文件工具

- 新增 `ReadOnlyTextFileRootResolver.resolve(context): AuthorizedReadOnlyTextRoots` 窄宿主端口。提供器需按每次实际 `ToolExecutionContext` 解析当前会话获准的文本根和可选主会话 workspace；Core 再检查根声明的 `sessionId` 与执行上下文完全一致，并只在宿主给出的 `scope == MAIN_SESSION` 时允许 workspace。工具参数只能选择逻辑根 `session` / `workspace` 和相对路径，不接收宿主物理根路径。
- 新增 `ReadFileToolSource`、`GlobToolSource`、`GrepToolSource`。三者均实现 `ReadOnlyToolSource`，可由现有 `AgentRequest.toolSources` 注册，并沿用 Core `ToolRegistry` 的定义、Schema 和执行检查。ReadFile 返回 UTF-8 行号页及 `next_line` / `next_offset`；Glob 使用有界 `*`、`**`、`?` 路径模式并支持偏移分页；Grep 固定使用 RE2/J，拒绝不支持的正则语法，返回逻辑路径、行号和限长片段。
- 文件访问拒绝绝对路径、盘符/反斜杠、上级/当前路径段、符号链接、隐藏与内部目录及凭据命名/扩展名；只列出允许的文本扩展名或无扩展名普通文件。绝不向工具结果输出物理根路径。ReadFile 单行最多 4 KiB、单文件最多 64 MiB、每页最多 120 行且响应不超过 24 KiB；Glob 深度最多 9、目录项最多 4,000、每页最多 100 条；Grep 正则最多 512 UTF-8 字节、扫描最多 500 个文件、8 MiB、200,000 行、单行最多 4 KiB、每页最多 100 条，并每行检查 2 秒合作式扫描期限。阻塞文件读取放在 IO dispatcher，循环检查协程取消；RE2/J 避免不受控回溯。
- 变更文件：`gradle/libs.versions.toml`、`core/build.gradle.kts`、`core/src/main/kotlin/com/elymbot/core/tool/ReadOnlyTextFileRoots.kt`、`core/src/main/kotlin/com/elymbot/core/tool/ReadOnlyTextFileAccess.kt`、`core/src/main/kotlin/com/elymbot/core/tool/ReadFileToolSource.kt`、`core/src/main/kotlin/com/elymbot/core/tool/GlobToolSource.kt`、`core/src/main/kotlin/com/elymbot/core/tool/GrepToolSource.kt`、`core/src/test/kotlin/com/elymbot/core/tool/ReadOnlyTextFileToolsTest.kt`。正则依赖固定为 `com.google.re2j:re2j:1.8`，仅经 Core `implementation` 引入，不向公开 API 暴露依赖类型。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T03.08 Core 只读文件工具（宿主根适配未接入） | `gradlew.bat :core:test --tests com.elymbot.core.tool.ReadOnlyTextFileToolsTest` | Gradle Wrapper 9.9.1；Core JVM | 最终通过 7/7。使用测试临时文件实际调用三种 `ToolSource` 和 `ToolExecutionContext`，覆盖 UTF-8 行号/字节续读、绝对与上级路径、跨会话根拒绝、仅主会话 workspace、凭据/隐藏目录排除、符号链接拒绝、Glob/Grep 分页、RE2 不支持语法拒绝、取消传播；另经现有 `ToolRegistry` 验证三工具 Schema 注册、只读标记及 ReadFile 调用。构建通过既有 Gradle 仓库解析固定 RE2/J 坐标；没有改动仓库源配置。 | `core/src/test/kotlin/com/elymbot/core/tool/ReadOnlyTextFileToolsTest.kt`、`core/src/main/kotlin/com/elymbot/core/tool/ReadOnlyTextFileAccess.kt` |

### 限制与待验

- 本批只交付 Core 工具与宿主解析接口；App 仍需从持久化当前会话/主会话身份构造真实根，并将三种 source 加入 `AgentRequest.toolSources`。未连接附件解析器、`ToolResultFileStore` 逻辑路径、W05 缓存清理租约或正式 Android/QQ 入口；不代表 T03.08、W03 完成。
- 当前测试为 Core JVM 合成临时目录验证，没有 Android 构建、仪器测试、模拟器、真机或真实会话附件验收。Grep 使用 RE2/J 和单行/总量边界，扫描期限在每行之间检查，不宣称对任意正则执行提供硬实时抢占。

### 2026-12-06 · T03.08 Hydrogen 复审修正

- Grep 结果片段按 Unicode code point 截断，避免在 emoji 等代理对中间切开导致 Registry 判为无效 UTF-8。ReadFile、Glob、Grep 的成功 JSON 均按序列化后 UTF-8 字节数限制在 `ToolResultPolicy.DEFAULT_INLINE_THRESHOLD_BYTES`（8 KiB）；JSON 转义后单项或页面放不下时返回受控拒绝，不输出空的无进展页或超过上限的 `next_offset`。Grep/Glob 越界游标和扫描不完整的空结果也返回结构化拒绝。
- Grep 不再用候选文件总大小提前拒绝 8 MiB 预算内可读的文件；按行实际消费字节、文件数、行数和合作式期限计费。超过 64 MiB 的单文件标记 `incomplete` 后继续检查后续候选。Glob 遍历到深度上限时标记不完整，空页不会被报告为完整成功。
- ReadFile 在调用者只提供 `startLine` 时，于 8 MiB seek 上限内定位该行；CRLF 的 `\r\n` 仅在换行结尾时去除 `\r`，行长按 UTF-8 内容字节精确核算，允许 4 KiB 内容加 CRLF。文件打开前，ReadFile 与 Grep 共用授权根及每个中间路径段的 no-follow 复验；提供 `SecureDirectoryStream` 的文件系统使用目录相对 no-follow 打开。若提供器不支持该 API，路径式回退只做打开前复验，不能排除并发替换竞态，宿主必须提供不受不可信写入者控制的私有授权根。
- 本轮变更文件：`core/src/main/kotlin/com/elymbot/core/tool/ReadOnlyTextFileAccess.kt`、`core/src/test/kotlin/com/elymbot/core/tool/ReadOnlyTextFileToolsTest.kt`。没有改动版本目录或 Core 构建配置。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T03.08 Core 只读工具审查修正 | `gradlew.bat :core:test --tests com.elymbot.core.tool.ReadOnlyTextFileToolsTest` | Gradle Wrapper 9.9.1；Core JVM | 最终通过 14/14。除上一批覆盖外，新增覆盖 Unicode code point 片段经真实 ToolRegistry/materializer 保持有效且小于 8 KiB、JSON 转义后单行超限受控拒绝、超过 8 MiB 的文本候选按实际行扫描并返回早期命中及 incomplete、超过 64 MiB 文件跳过后继续命中后续文件、最大/越界结果游标、目录深度截断、4 KiB UTF-8 行加 CRLF 的精确偏移，以及独立 `startLine` 定位。 | `core/src/test/kotlin/com/elymbot/core/tool/ReadOnlyTextFileToolsTest.kt`、`core/src/main/kotlin/com/elymbot/core/tool/ReadOnlyTextFileAccess.kt` |

### 限制与待验

- 本轮仍是 Core JVM 临时目录验证；没有接 App 的真实授权根、附件/工具结果物化、W05 缓存租约或 Android/QQ 入口。目录相对 no-follow 能力取决于文件系统提供器；回退路径无法保证无 TOCTOU 竞态，必须依赖宿主根的私有写入边界。

### 2026-12-06 · T03.08 根契约与 EOF 边界复核

- `AuthorizedReadOnlyTextRoots` 与 `ReadOnlyTextFileRootResolver` 的 App-facing KDoc 明确要求宿主私有控制授权根及可替换父目录，禁止符号链接/联接和不可信并发重命名；提供器支持 `SecureDirectoryStream` 时逐级目录相对 no-follow 打开，否则仅重验路径并依赖稳定私有根。App 不应把用户可并发写入的共享或外部目录作为授权根。
- 修正 Grep 恰好读取完最后候选且总字节预算耗尽时的 EOF 判定：已读完文件不再标为扫描不完整。ReadFile 定位到无结尾 LF 文件的下一行时返回 `LINE_UNAVAILABLE`，不再把 EOF 偏移当成存在行。
- 新增两项回归：精确 8 MiB、8,192 行且到 EOF 的无命中扫描返回完整成功；`first\nsecond` 请求第 3 行返回 `LINE_UNAVAILABLE`。首次测试运行发现预算夹具实际写成 32 MiB，调整为每行 1 KiB 后，最终测试通过。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T03.08 根契约与 EOF 边界复核 | `gradlew.bat :core:test --tests com.elymbot.core.tool.ReadOnlyTextFileToolsTest` | 指定隔离 worktree；Gradle Wrapper 9.9.1；Core JVM | 最终通过 16/16。覆盖精确 8 MiB EOF 不误报 incomplete，以及无结尾换行时下一行不可用；既有 14 项访问、分页、限额、符号链接、深度和 Registry 覆盖继续通过。 | `core/src/main/kotlin/com/elymbot/core/tool/ReadOnlyTextFileRoots.kt`、`core/src/main/kotlin/com/elymbot/core/tool/ReadOnlyTextFileAccess.kt`、`core/src/test/kotlin/com/elymbot/core/tool/ReadOnlyTextFileToolsTest.kt` |

- 本批仍未接入 App 宿主根注册或正式 Android/QQ 入口。提供器不支持 `SecureDirectoryStream` 时仍存在路径打开竞态风险，安全边界依赖 App 实际提供受信且稳定的私有目录。
