# ElymBot Alpha v0.4.0-alpha.5

本版新增独立的 QQ 官方机器人插件。

## What's Changed

### Features

- **接入 QQ 官方机器人。** 从「插件 → 发现」单独安装 QQ 官方机器人插件，再到「平台 → QQ 官方机器人」扫码登录。可从给机器人发过私信的人中选择主人和其他私聊的准入范围。启用群聊后，可按已在群里 @ 过机器人的成员设置范围。
- **区分两种 QQ 接入。** QQ 官方机器人使用独立的 `qq-official` 插件、登录和规则设置，`napcatqq` 保留现有 `qq` 插件和账号配置。
- **消息范围。** 绑定主人的 QQ 官方机器人私聊接入主会话，其他获准私聊和群聊分别使用各自会话。群聊固定按 @ 机器人消息触发，不接收频道消息或群内全部消息。回复及工具调用按当前来源和权限设置处理。

## Downloads

- `ElymBot-v0.4.0-alpha.5.apk` · [GitHub](https://github.com/undertaker33/ElymBot/releases/download/v0.4.0-alpha.5/ElymBot-v0.4.0-alpha.5.apk) · [Gitee](https://gitee.com/untarz/elymbot-plugin-download/releases/download/v0.4.0-alpha.5/ElymBot-v0.4.0-alpha.5.apk)
- `qq-official-0.4.0-alpha.5.elymbot-plugin` · [GitHub](https://github.com/undertaker33/ElymBot/releases/download/v0.4.0-alpha.5/qq-official-0.4.0-alpha.5.elymbot-plugin) · [Gitee](https://gitee.com/untarz/elymbot-plugin-download/releases/download/v0.4.0-alpha.5/qq-official-0.4.0-alpha.5.elymbot-plugin)

**从 Alpha.4 升级。** 可直接安装 Alpha.5，无需卸载。

**从 Alpha.3 或更早版本升级。** Alpha.4 首次引入统一资料空间，不支持旧版数据迁移。请先另存重要资料，再卸载旧 Alpha 并安装 Alpha.5。卸载会清除应用私有数据，自行选择的资料目录无需删除。Stable 不受影响。
