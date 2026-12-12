# W06 · A2-03 聊天渲染与复制

## 改动

ChatMessages 的用户与助手正文共用 ChatMarkdown，应用模块通过版本目录接入 CommonMark 0.24.0。标题、列表、引用、粗斜体及代码渲染为可选文字，链接保留可见地址，图片按替代文字或地址呈现，不自动加载。保留原气泡、回执、任务卡及投递操作，长按可选字复制或从选区菜单复制整条原文。中英文操作名位于对应 strings.xml。未改动存储和模型输入。

## 验证

基线 `13a2259`，执行 `./gradlew :app:testDebugUnitTest --tests '*ChatMarkdownTest'`。首轮中文引号相邻粗体错配，调整解析前的标点边界并保留代码文字后，四项 JVM 测试均通过。覆盖中文粗体与标题、代码与转义、列表与引用及远程内容、未结束或深嵌套输入。

仪器测试 `ChatMarkdownUiTest#longPressCopiesOriginalMarkdownFromRenderedBubble` 使用实际气泡和长按手势，测试工具栏从真实选区动作中调用复制原文并检查剪贴板。厂商工具栏布局、深浅色视觉和正式聊天页的人工操作待设备验证。手测可发送含双星号、中文引号和行内代码的文本，长按局部复制，再复制原文并粘贴核对标记。

执行 `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -PelymbotReleaseChannel=alpha`，Alpha Debug 0.2.0-alpha.2-debug（3）与配套仪器 APK 构建通过，设备执行交总控。
