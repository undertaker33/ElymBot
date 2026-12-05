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

- 本反馈只冻结 Core ToolQuery/registry 首批，不代表 T03.07 或 W03 完成。W01 仍需接入每次模型请求的定义广告、receipt 累积、结构化 Reply 纠偏和实际进度事件；该真实 ReAct 链路尚未验证。
- App `AppToolAccessPolicy` 尚未接入当前安装状态、host-attested owner scope 和实时策略，因此当前 Core 测试只验证策略端口和合成策略。未验证 Android 构建、插件组合、模拟器或真机。
- T03.08 的只读文件根、结果文件缓存及 W05 清理贡献者接口，以及 T03.09 的定时任务免确认、状态回执和宿主接入尚未实施；等待后续 W03 复派。
