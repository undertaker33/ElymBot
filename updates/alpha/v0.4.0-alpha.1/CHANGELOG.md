# ElymBot Alpha v0.4.0-alpha.1

新增联网搜索（Web Search）插件和 QQ 自动回复设置，支持手动暂停托管、按状态筛选定时任务和重新启用已完成的任务。

**napcatqq 风险提醒**　napcatqq 通过非官方协议接入 QQ，存在登录受限、被迫下线或封号风险。已有测试账号收到 QQ 安全中心的风险设备下线提醒，具体原因未确认。手机或电脑端手动发言不会自动暂停托管，自身消息的跨端识别与同步尚未验证。请评估账号风险后再登录。需要接管时可在托管设置中手动暂停。

**升级提醒**　请先卸载旧版 QQ、定时任务插件，再安装新版插件。QQ 需重新登录并配置账号、绑定和权限。新旧插件数据与绑定不迁移，无关 App 数据保留。升级前请记录需要保留的插件设置与任务。Alpha 可与 Stable 并存。

## What's Changed

### Features

- **联网搜索（Web Search）**插件可按需安装。设备端网页读取无需 Key，可查看来源和正文；遇到登录、访问限制、动态页面或正文不足时会显示相应结果。搜索和正文提取使用 Tavily，需要在插件配置中填写 Key。三个工具分别授权，公开网页内容无法改变已有权限。
- **napcatqq** 是 QQ 平台和插件入口的新展示名，技术标识仍为 `qq`。共享账号与 Bot 专属账号均可开启或关闭自动回复，开启后可选择始终回复、指定时段或等待后回复，设置即时生效。首次选择使用对应类型的默认配置，后续切换会确认并保留自设规则。切换类型时，完整主会话公开权限会回到受限模式。
- 在 QQ 托管设置中可暂停当前账号的自动回复，选择 15 分钟、30 分钟、1 小时或自定义时长，也可立即恢复。暂停期间不补答旧消息，恢复后仅处理符合规则的新消息。单会话接管仍可使用。
- 共享账号直接使用当前登录账号，无需另行绑定。仅 Bot 专属账号在线时，可在「我的账号」从当前账号已核实的私聊中选择本人 QQ 进行绑定。白名单与管理员候选会随已观察到的合规消息更新。工具开关按安装实例和账号管理，来源权限可分别收紧。公开回复默认只使用获准公开的材料，使用完整上下文前须确认风险。
- **定时任务**可按运行中、已暂停、依赖缺失和已完成筛选。任务详情显示已有的投递目标，运行记录中可查看已有的逐项操作回执。未指定外部目标时，结果只写入 App。已完成的任务可点「重新启用」设置新的执行时间。
- 平台页可批量启停，消息通知可返回原会话。右上角「性能建议」提供处理器、内存与建议同时开启的平台数静态参考。QQ 启动和重连时可查看启动进度并取消。

### Fixes

- 修正消息恢复、排队和回复目标的处理。人工代回复可针对选中的消息发送，发送前重新核对目标与权限。结果未知时需先核实，避免重复发送。
- 收紧工具发现、执行和重试时的来源与账号权限检查。切换账号或撤销权限后，旧任务和旧工具请求不能继续沿用原授权。

## 已知限制

- napcatqq 在真实 QQ 环境中的消息收发和断线恢复尚未充分验证。
- 息屏时的定时任务唤醒受系统省电策略影响。本版尚未验证息屏自动唤醒和跨端投递。
- napcatqq、定时任务和联网搜索（Web Search）均为独立插件，可按需安装。基础 APK 不预装插件。这三个插件均不提供条件监控来源，因此不会显示新建条件监控的入口。

## Downloads

[GitHub 发行页](https://github.com/undertaker33/ElymBot/releases/tag/v0.4.0-alpha.1) · [Gitee 发行页](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.4.0-alpha.1)

- `ElymBot-v0.4.0-alpha.1.apk` · [GitHub 下载](https://github.com/undertaker33/ElymBot/releases/download/v0.4.0-alpha.1/ElymBot-v0.4.0-alpha.1.apk) · [Gitee 下载](https://gitee.com/untarz/elymbot-plugin-download/releases/download/v0.4.0-alpha.1/ElymBot-v0.4.0-alpha.1.apk)
- `qq-0.3.0-alpha.1.elymbot-plugin` · [GitHub 下载](https://github.com/undertaker33/ElymBot/releases/download/v0.4.0-alpha.1/qq-0.3.0-alpha.1.elymbot-plugin) · [Gitee 下载](https://gitee.com/untarz/elymbot-plugin-download/releases/download/v0.4.0-alpha.1/qq-0.3.0-alpha.1.elymbot-plugin)
- `scheduled-tasks-0.3.0-alpha.1.elymbot-plugin` · [GitHub 下载](https://github.com/undertaker33/ElymBot/releases/download/v0.4.0-alpha.1/scheduled-tasks-0.3.0-alpha.1.elymbot-plugin) · [Gitee 下载](https://gitee.com/untarz/elymbot-plugin-download/releases/download/v0.4.0-alpha.1/scheduled-tasks-0.3.0-alpha.1.elymbot-plugin)
- `web-search-0.1.0-alpha.1.elymbot-plugin` · [GitHub 下载](https://github.com/undertaker33/ElymBot/releases/download/v0.4.0-alpha.1/web-search-0.1.0-alpha.1.elymbot-plugin) · [Gitee 下载](https://gitee.com/untarz/elymbot-plugin-download/releases/download/v0.4.0-alpha.1/web-search-0.1.0-alpha.1.elymbot-plugin)
