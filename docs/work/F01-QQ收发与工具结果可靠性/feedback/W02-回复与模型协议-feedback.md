# W02 回复与模型协议 Feedback

日期：2026-12-04
状态：实现已冻结，Core 定向回归通过。

## 实际改动

| 文件 | 改动 |
| --- | --- |
| core/src/main/kotlin/com/elymbot/core/tool/ReplyToolSource.kt | 将单条回复上限调至 32,000 字符、单次总上限调至 64,000、原始参数上限调至 131,072，并同步 JSON Schema。 |
| core/src/main/kotlin/com/elymbot/core/agent/ReActAgentRuntime.kt | 保留已接受回复和待处理拒绝的原有分支；一次纠偏后仍返回普通文本时经 ReplySubmitter 兜底提交，按单条上限切分并避开代理对；修正 arguments must be a JSON object. 的可纠偏判定；接入可选 toolResultStore 的默认结果物化器，并仅在宿主提供存储时注册 ToolResultRead。 |
| core/src/main/kotlin/com/elymbot/core/context/ContextCompiler.kt | 将宿主规则、人格、摘要和当轮宿主指令合并到首条 system 消息，避免在用户或工具消息之后追加 system 消息。 |
| core/src/main/kotlin/com/elymbot/core/contract/ModelContracts.kt | 增加仅供当轮工具调用历史使用的 reasoningContent；通过次构造器保留原数据类主构造器与既有 copy() 签名。 |
| core/src/main/kotlin/com/elymbot/core/model/OpenAiCompatibleResponseDecoder.kt、OpenAiCompatibleRequestEncoder.kt | 兼容 STOP 携带有效非空 tool_calls；允许显式 tool_calls: null 作为普通 STOP；拒绝非空且结构错误的调用形状；仅将字符串型 reasoning_content 透传到同轮工具调用请求。 |
| core/src/test/kotlin/com/elymbot/core/agent/ReActAgentRuntimeTest.kt、ReplyRuntimeMockWebServerTest.kt、core/src/test/kotlin/com/elymbot/core/context/ContextCompilerTest.kt、core/src/test/kotlin/com/elymbot/core/model/OpenAiCompatibleModelGatewayTest.kt、core/src/test/kotlin/com/elymbot/core/tool/ReplyToolSourceTest.kt | 覆盖长回复、兜底与代理对切分、空白分片、纠偏错误匹配、可选 ToolResultRead 注册、顶部 system 指令、同轮 reasoning 透传和响应解码兼容。 |

W01 负责的 AgentRequest.toolResultStore 契约以及 ToolRegistry / ToolResultRead 实现与本包运行时按已冻结接口集成；未修改其所有权文件。

## 关键实现决定

- reasoningContent 是 ModelMessage / ModelResponse 的类体属性，不参与数据类相等、解构或 copy()。当前运行时将携带 reasoning 的助手消息对象直接放入当轮工具批次，没有复制该对象的路径。ContextCompiler 压缩工具批次时只整理工具参数、助手可见文本和工具结果，不把 reasoning 写入摘要；历史记录也不保存此字段。普通 STOP 不进入工具批次。
- 若兜底文本切分得到纯空白单段，则不向 ReplySubmitter 发送不可投递的空消息；整体仍有可投递文本时继续提交非空分片。
- 运行时只使用 ToolRegistry 返回的有界模型结果，不把未受限原始工具结果放入事件或长生命周期状态。

## 验证

- Worker 未运行 Gradle、ADB 或设备操作。
- 总控执行 :core:test：编译成功，首次运行报告三个 W02 断言未随顶部 system / 普通文本兜底行为更新。已调整对应的空白分片、当地时间和 MockWebServer 断言；调整后定向复跑 ReActAgentRuntimeTest、ReplyRuntimeMockWebServerTest、ContextCompilerTest、OpenAiCompatibleModelGatewayTest 和 ReplyToolSourceTest，通过 88/88。
- 本轮只做静态检查；git diff --check 未报告空白错误，Git 提示现有工作文件行尾会在 Git 写入时规范化。

## 待验事项

- 总控复跑 :core:test 并记录最终结果；ToolResultStore 的持久化、分页和失败语义由 W01/W04 的测试覆盖。
- 包级 Checklist 与设备端长回复验收仍由总控按整包计划闭合。
