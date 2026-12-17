# W06 A3 工具轨迹

聊天列表用 ChatToolTraceCard 显示宿主提供的实时与历史轨迹。默认折叠，展开后按宿主顺序显示步骤、参数和结果摘要。四态标签和默认标题使用中英文资源。仅点击回读时按会话与引用读取预览，收起即移除预览，读取失败显示不可用。

静态核对了聊天分支与双语资源。新增 ChatToolTraceUiTest 覆盖四态、折叠、更新与按需回读。编译、仪器运行、历史重载与实际产物权限验证待集成。

## 集成复验

- 独立 Hydrogen 已通过轨迹页面审查。魅族 API 36 隔离用户中，`ChatToolTraceUiTest` 1/1、`ToolTraceHostIntegrationTest` 2/2 通过。设备临时用户与测试数据已清理。
- Debug SHA-256 为 `E2BA941914617B0133FD8A19B19BB36237066E168233B44895CB12ACEF1F01BA`，AndroidTest SHA-256 为 `964498B20C5BD3A11F70534821B944CC72408C622C024E087A9FF363A697F37F`。本批共 10/10 通过。
