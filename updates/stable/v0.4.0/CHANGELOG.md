# ElymBot Stable v0.4.0

**Stable v0.3.0 → v0.4.0**

本版新增微信 ClawBot、Telegram、QQ 官方机器人和联网搜索，支持在聊天中处理多种媒体，并把会话资料和授权目录集中到「资料空间」。

> [!WARNING]
> 升级须知：本版不支持旧版数据迁移。请先另存重要资料，再卸载旧版，重新下载并安装新版。卸载会清除应用私有数据。无需删除自行选择的资料目录。
>
> 从 Stable v0.3.0 或更早版本升级时，只需卸载要更换的 Stable 版本，Alpha 不受影响。外部文件和 JSONL 副本无法自动恢复原会话。
>
> 请先卸载旧版受影响插件，再安装新版插件，重新登录并配置账号、绑定和权限。
>
> 1. 在旧 App 中另存重要资料和需要重新创建的任务，卸载旧版 QQ 和定时任务插件，再卸载旧 App。
> 2. 安装新版 Stable，重新配置模型、人格和资料目录，再从「插件 → 发现」安装新版插件，登录并设置账号、绑定和权限。

## What's Changed

### Features

#### 平台与账号

- **微信 ClawBot** 支持本人扫码登录，微信消息接续主会话。你可以在微信中发送语音让助手处理，也可引用原消息追问。助手可按授权向原会话回传已有的图片、音频文件、视频和文档。微信端不提供人工代回复或手动选图入口。
- **Telegram** 支持连接 Bot、指定主人，按群组、成员和论坛话题设置触发规则。回复留在原群和原话题，频道帖子只读。
- **QQ 官方机器人** 使用独立的 `qq-official` 插件。扫码后可从已联系过机器人的私聊用户中选择主人。主人的私聊接入主会话，其他获准私聊和群聊分别使用独立会话。群聊仅在 @ 机器人时触发，不接收频道消息。
- **原 QQ 插件** 更名为 napcatqq，插件标识仍为 `qq`。共享账号沿用登录身份，Bot 专属账号可在「我的账号」绑定主人。自动回复支持始终回复、指定时段或等待后回复，也可临时暂停托管。napcatqq 接入存在账号风险。
- 「平台」页支持批量启动和停止账号，可查看各项操作结果及设备性能建议。

#### 资料空间

- 在「设置 → 资料空间」按目录、会话或类型查找聊天记录、摘要、检查点、工具结果和附件，可从附件返回原消息。不选外部目录也能查看和导出应用内的会话资料。
- 可授权一个专用文件夹，浏览、搜索、编辑、移动和分享普通文件。Markdown 支持排版预览和原文编辑。目录中已有和以后加入的普通文件都在授权范围内。

#### 会话与消息

- App 聊天可按顺序组合文字、多图、音频、视频和文件。引用可显示原作者、摘要或缩略图，原件失效时保留关联消息。助手可按模型能力使用已有转写、字幕、视频抽帧或文档内容，并按授权向原目标回传已有媒体。
- 在支持**人工代回复**的平台会话中，可选中原消息，核对目标和消息摘要后发送。明确失败的记录可以移除，符合重试条件时可单独重试。发送结果未知时需先核实。

#### 权限与工具

- 「工具权限」升级为「权限中心」。可按主会话、专属会话、平台账号及定时执行来源授权。读取资料和向外发送分别授权。主会话和已绑定的本人平台入口可按权限跨会话检索，专属会话只能读取自己的历史和获准的普通文件。
- 资料工具替代原有的 `ReadFile`、`Glob`、`Grep` 私有工作区入口。助手修改、移动、重命名或删除普通文件时默认逐次询问。工具结果仍可通过 `ToolResultRead` 分页读取。
- 安装**联网搜索**插件后，设备端读取网页无需密钥。搜索和正文提取需要 Tavily Key，可在插件配置中检测服务和查看额度。

#### 定时任务

- 从「平台」页直达任务列表，按运行中、已暂停和已完成筛选。已完成的任务可重新启用。缺少依赖时停止执行，恢复前复核目标与授权。没有可用监控来源时隐藏新建条件监控入口。
- 可从已授权的微信本人私聊管理任务。未指定外部投递目标的提醒只在 App 内返回，任务详情和运行记录可查看已有目标和逐项操作回执。

### Fixes

- 修复执行 `/reset` 或回退到检查点后，部分只作为上下文保存的平台来信仍留在当前会话中的问题。回退不会撤回已发到外部平台的消息。

## Downloads

日常使用请选择 Release。Debug 可单独安装，与 Release 分开保存数据。两个版本使用同一 Stable 插件目录，插件要求 ARM64 设备。

- `ElymBot-v0.4.0-release.apk` · [GitHub](https://github.com/undertaker33/ElymBot/releases/download/v0.4.0-stable/ElymBot-v0.4.0-release.apk) · [Gitee](https://gitee.com/untarz/elymbot-plugin-download/releases/download/v0.4.0-stable/ElymBot-v0.4.0-release.apk)
- `ElymBot-v0.4.0-debug.apk` · [GitHub](https://github.com/undertaker33/ElymBot/releases/download/v0.4.0-stable/ElymBot-v0.4.0-debug.apk) · [Gitee](https://gitee.com/untarz/elymbot-plugin-download/releases/download/v0.4.0-stable/ElymBot-v0.4.0-debug.apk)
- `qq-0.4.0.elymbot-plugin` · [GitHub](https://github.com/undertaker33/ElymBot/releases/download/v0.4.0-stable/qq-0.4.0.elymbot-plugin) · [Gitee](https://gitee.com/untarz/elymbot-plugin-download/releases/download/v0.4.0-stable/qq-0.4.0.elymbot-plugin)
- `scheduled-tasks-0.4.0.elymbot-plugin` · [GitHub](https://github.com/undertaker33/ElymBot/releases/download/v0.4.0-stable/scheduled-tasks-0.4.0.elymbot-plugin) · [Gitee](https://gitee.com/untarz/elymbot-plugin-download/releases/download/v0.4.0-stable/scheduled-tasks-0.4.0.elymbot-plugin)
- `web-search-0.4.0.elymbot-plugin` · [GitHub](https://github.com/undertaker33/ElymBot/releases/download/v0.4.0-stable/web-search-0.4.0.elymbot-plugin) · [Gitee](https://gitee.com/untarz/elymbot-plugin-download/releases/download/v0.4.0-stable/web-search-0.4.0.elymbot-plugin)
- `wechat-0.4.0.elymbot-plugin` · [GitHub](https://github.com/undertaker33/ElymBot/releases/download/v0.4.0-stable/wechat-0.4.0.elymbot-plugin) · [Gitee](https://gitee.com/untarz/elymbot-plugin-download/releases/download/v0.4.0-stable/wechat-0.4.0.elymbot-plugin)
- `telegram-0.4.0.elymbot-plugin` · [GitHub](https://github.com/undertaker33/ElymBot/releases/download/v0.4.0-stable/telegram-0.4.0.elymbot-plugin) · [Gitee](https://gitee.com/untarz/elymbot-plugin-download/releases/download/v0.4.0-stable/telegram-0.4.0.elymbot-plugin)
- `qq-official-0.4.0.elymbot-plugin` · [GitHub](https://github.com/undertaker33/ElymBot/releases/download/v0.4.0-stable/qq-official-0.4.0.elymbot-plugin) · [Gitee](https://gitee.com/untarz/elymbot-plugin-download/releases/download/v0.4.0-stable/qq-official-0.4.0.elymbot-plugin)
