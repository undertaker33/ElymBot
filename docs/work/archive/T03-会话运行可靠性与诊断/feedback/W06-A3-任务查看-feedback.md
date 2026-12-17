# W06 · T03.14 · 第 19 项任务卡查看

主会话任务卡原来复用「任务详情」。ElymBotScheduledTasks.kt 的 ScheduledTaskChatEntry 改用 values/elymbot_ui_strings.xml 与 values-en/strings.xml 的 elym_task_card_view，分别显示「查看」和「View」。保留任务详情标题与确认入口文案。

静态核对 ElymBotChat.kt 中的 scheduledTaskDetailId 和 ScheduledTaskChatDetail。点击时保存消息携带的任务 ID，使用当前会话和该 ID 订阅任务状态，按 ID 从快照取详情，关闭底部弹层时清空选择。任务不存在时显示缺失状态。

新增 ScheduledTaskChatCardTest.viewOpensMatchingTaskAndBackRestoresMainChat，以合成双任务快照进入主会话，点击「查看」，核对第二条任务的内容，按系统返回键后核对原卡片。Windows 下 git diff --check 与两份资源 XML 解析通过。未构建、未运行仪器测试，真实任务创建与设备交互待集成验证。

## 魅族 API 36 隔离复验

- 总控报告 `ScheduledTaskChatCardTest#viewOpensMatchingTaskAndBackRestoresMainChat` 1/1 通过。正式聊天页的第二张任务卡打开对应详情，返回后原卡片仍显示。该用例使用合成双任务快照。
- Debug APK SHA-256 为 `982A5D8710A22E5006A98C0192041AECE834CBD1C1157593C7BEC21E40C2B5E9`，AndroidTest SHA-256 为 `0BB114A93C1F62FBF96E89CFBD9BF97B8E1B8238B725DC7B8ABF56E4086D3494`。设备已切回原用户并清理临时用户及测试数据。
- 实际任务创建与 QQ 回复的宿主行为见 [W03 本人 QQ 定时管理](W03-A3-本人QQ定时管理-feedback.md)。
