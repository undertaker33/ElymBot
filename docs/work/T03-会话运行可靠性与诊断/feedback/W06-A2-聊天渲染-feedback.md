# W06 · A2-03 聊天渲染与复制

## 改动

ChatMessages 的用户与助手正文共用 ChatMarkdown，应用模块通过版本目录接入 CommonMark 0.24.0。标题、列表、引用、粗斜体及代码渲染为可选文字，链接保留可见地址，图片按替代文字或地址呈现，不自动加载。保留原气泡、回执、任务卡及投递操作，长按可选字复制或从选区菜单复制整条原文。中英文操作名位于对应 strings.xml。未改动存储和模型输入。

## 验证

基线 `13a2259`，执行 `./gradlew :app:testDebugUnitTest --tests '*ChatMarkdownTest'`。首轮中文引号相邻粗体错配，调整解析前的标点边界并保留代码文字后，四项 JVM 测试均通过。覆盖中文粗体与标题、代码与转义、列表与引用及远程内容、未结束或深嵌套输入。

仪器测试 `ChatMarkdownUiTest#longPressCopiesOriginalMarkdownFromRenderedBubble` 使用实际气泡和长按手势，测试工具栏从真实选区动作中调用复制原文并检查剪贴板。厂商工具栏布局、深浅色视觉和正式聊天页的人工操作待设备验证。手测可发送含双星号、中文引号和行内代码的文本，长按局部复制，再复制原文并粘贴核对标记。

执行 `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -PelymbotReleaseChannel=alpha`，Alpha Debug 0.2.0-alpha.2-debug（3）与配套仪器 APK 构建通过，设备执行交总控。

## 2026-12-12 A2-03 部分选区复制仪器测试

新增 `ChatMarkdownUiTest#longPressCopiesOnlySelectedRenderedMarkdownWord`，使用生产 `MessageBubble` 渲染 `one **bold** two`，长按文本中心触发真实文字选区，并由 Compose 文本菜单提供器调用标准 `Copy`/`复制` 选项。测试核对选中词具有粗体样式、剪贴板内容精确为 `bold`（不含 Markdown 标记或左右词），并在结束时清理剪贴板。初始记录时该测试尚未运行；复验结果见下节。

## 2026-12-12 · 隔离设备复制复验

- Android 16 / API 36 隔离用户、普通 Debug App 候选 SHA-256：`747E97EC00AAFE837E9DA25CEF1777794F79C36C2369FEA7BFC352AEDFEA3546`。配套 AndroidTest APK SHA-256：`89B275F5655F017FEF7C4434F4181A5B575055881DEDE078DC4464DAE7F1B442`。
- `reply-int2.log` 中 `ChatMarkdownUiTest#longPressCopiesOriginalMarkdownFromRenderedBubble` 通过（和 AskUser/Room 共计 `OK (3 tests)`）：真实渲染气泡长按后，由测试 toolbar 触发复制原文。
- 使用 AndroidTest APK SHA-256 `71B425A7582B53B3BDC8B4A3DC43D3D98DB6EAFD7ECF79D6E4FBE3B5A69B4145` 的 `reply-int4.log`，`ChatMarkdownUiTest#longPressCopiesOnlySelectedRenderedMarkdownWord` 返回 `OK (1 test)`。真实选区经标准 Compose Copy 动作复制的仅为粗体选词 `bold`，不含 Markdown 标记或相邻文字。
- 证据为普通 Debug App 的脚本/仪器测试，覆盖原文复制与局部标准 Copy 选区；未验证厂商原生文本菜单，也未在正式聊天页完成全部 Markdown、视觉和人工交互验收。

## 2026-12-16 · Stable 聊天正文与输出格式增补

- 本轮仅面向 Stable。App 聊天正文按原文显示，移除 Markdown 渲染及 CommonMark 依赖，保留选区复制和复制全文。用户明确要求 Markdown 时，共享 system prompt 允许模型输出 Markdown 原文。历史消息存储与诊断导出保持原有行为。
- `gradlew.bat --offline :core:test --tests '*ContextCompilerTest'` 通过 39/39，覆盖格式规则在编译与恢复时保留。`gradlew.bat --offline :app:assembleDebug :app:assembleDebugAndroidTest` 组装成功，Debug APK SHA-256 为 `01EC387F33C2A8160E48E4298B1933E2A15DC6FB5A982348629A37ABDB319DB4`，测试 APK SHA-256 为 `A8DD2A6B965A7210268F9808CA16C9A5B16D13DBB1D18A0C1A2AB87EE0E6F494`。
- `ChatPlainTextUiTest` 覆盖原文标记、空白、全文与选区复制；本轮仅编译仪器测试，未在设备上运行，原生菜单和视觉交互仍待设备验证。