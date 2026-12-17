# W03 · A2-02/03 聊天回放与渲染补验 Feedback

## 本轮补验

- 在 `app/src/androidTest/kotlin/com/elymbot/android/ReplyHostIntegrationTest.kt` 增加 `detailedMultiMessageReplyAndEmbeddedAskUserSurviveReopeningTheChat`。用例从正式 `MainActivity` 输入开始，经过应用真实 `ElymBotApplication.uiService`、`RoomReplySubmitter` 与 JSONL 历史；本地 OpenAI 兼容端点只为模型响应提供脚本。
- 正文以两个语义独立的 `reply` 消息展示 Markdown 标题、列表、链接和 Kotlin 代码块；随后由 `AskUserQuestion` 提交完整详细问题「选哪种安排？」及 A/B/C 选项，结构化选项分别为简短标签。完整保留 A 项「A. 出城短途（把路线和行程细节一起安排）」的详细写法。
- 用例检查正式聊天页显示的标题、列表、链接地址、代码、选项和顺序；Room 与 JSONL 均只含两段正文和一条 AskUser 问题。确认 A 项只出现一次、没有额外 `Suggested options` 或第二份编号列表，离开再打开同一会话后消息 ID、顺序、正文和等待回答状态保持一致。
- 所有样例数据由 Android 测试夹具生成；夹具负责删除该用例新增的会话和人格并恢复模型服务指派。没有更改生产代码。

## 既有复制证据

- [W06 聊天渲染与复制 Feedback](W06-A2-聊天渲染-feedback.md) 记录 `ChatMarkdownUiTest#longPressCopiesOriginalMarkdownFromRenderedBubble` 在 Android 16 / API 36 隔离用户通过，真实气泡长按后复制完整原始 Markdown。
- 同一 Feedback 记录 `ChatMarkdownUiTest#longPressCopiesOnlySelectedRenderedMarkdownWord` 通过，标准 Compose Copy 仅复制所选粗体词 `bold`，不含 Markdown 标记和相邻词。两项结果分别见 `reply-int2.log`、`reply-int4.log`；对应 AndroidTest APK 标识见 W06 Feedback。
- AskUser 问题与选项同一普通气泡的既有 UI 选择器在 `reply-int2.log` 通过。此证据不包含本轮新增的正式聊天入口组合回放。

## 本轮检查状态

| 范围 | 选择器或方法 | 结果 | 说明 |
| --- | --- | --- | --- |
| A2-02 多段回复、AskUser 与重开会话 | `com.elymbot.android.ReplyHostIntegrationTest#detailedMultiMessageReplyAndEmbeddedAskUserSurviveReopeningTheChat` | 初记待总控复验；结果见下文 Android 16 / API 36 复验 | 正式 App 入口、真实 SessionService/Room/JSONL；端点响应为脚本模型，不是真实 LLM。 |
| A2-03 聊天页 Markdown 展示 | 同上 | 正式页面 Markdown 回放见下文；选择复制结果复用 W06 已通过的真实 `MessageBubble` 选区证据 | 同一生产 `MessageBubble`/`ChatMessageBody` 展示 Markdown 并承载文字选区；选择器分别覆盖页面投影与标准 Copy。 |
| 工程检查 | 按任务约束静态检查本次测试和 Feedback | 未运行 Gradle、ADB 或 Git 写操作 | 新增选择器尚无本轮运行结果，不能据此关闭 Checklist。 |

## 待总控复验

统一构建后运行：

```text
com.elymbot.android.ReplyHostIntegrationTest#detailedMultiMessageReplyAndEmbeddedAskUserSurviveReopeningTheChat
```

本轮没有发现需要修改生产代码的问题。若仪器复验失败，应保留完整样例正文、独立回复气泡、实际 JSONL/Room 身份与数量断言，先定位正式投影或夹具时序，不以放宽断言收尾。

## 2026-12-13 · Android 16 / API 36 聊天回放复验

- App 与 AndroidTest 通过 `:app:assembleDebug :app:assembleDebugAndroidTest --offline` 组装；Android 16 / API 36 Flyme 隔离用户运行 `com.elymbot.android.ReplyHostIntegrationTest#detailedMultiMessageReplyAndEmbeddedAskUserSurviveReopeningTheChat`，AndroidJUnitRunner `OK (1 test)`，无跳过。测试使用本地脚本模型端点，不是真实 LLM；候选 APK 哈希未包含在本轮结果中。
- **A2-02**：从正式 `MainActivity` 输入开始，真实 App `uiService`、`RoomReplySubmitter` 与 JSONL 承载两段独立助手回复，随后送达包含详细 A/B/C 文本的单条 AskUser 问题。断言完整 A 项原文仅一份、没有 `Suggested options` 或重复编号列表；Room 和 JSONL 内容及消息 ID/顺序在离开并重开会话后保持一致，AskUser 仍可回答，重开没有触发第三次模型请求。结合 [W01 多段回复与 AskUser](W01-A2-多段回复-feedback.md)、[W02 追问状态投影](W02-A05-追问状态投影-feedback.md) 与此前 [W06 AskUser 聊天 UI 复验](W06-A2-聊天渲染-feedback.md)，A2-02 条件闭合。
- **A2-03**：本选择器从正式聊天入口检查标题、列表、链接地址、代码块及消息顺序。局部选区和剪贴板精确值由 W06 `ChatMarkdownUiTest#longPressCopiesOnlySelectedRenderedMarkdownWord` 真机选择器补足；长按实际渲染的粗体词后，标准 Copy 结果仅为 `bold`。同一 `MessageBubble`/`ChatMessageBody` 生产组件用于正式页面渲染和 W06 选区测试。未验证厂商原生菜单布局；此项按生产组件行为复用证据。
- 样例会话、人格与模型指派由测试规则清理或恢复；本用例未修改生产代码。测试粒度为正式 App 页面加本地脚本模型仪器联测，不代表真实 LLM。
