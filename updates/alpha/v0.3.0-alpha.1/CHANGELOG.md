# ElymBot v0.3.0-alpha.1

Alpha 预览版，App `versionCode=6`。支持 Android 8.0（API 26）及以上版本。

## 本版更新

### 会话

- 在聊天中输入 `/status`，以纯文字查看当前会话阶段、模型、上下文占用和检查点状态。
- 会话空闲时输入 `/compact` 手动压缩上下文；压缩须有实际降幅，原始历史仍可回读。
- 模型缺失或请求失败时，已发送的内容保留在会话中。模型恢复后可重试积压输入；重新打开会话后也可继续处理。

### 设置与诊断

- 设置支持切换界面语言；聊天时间标签按消息发送时间显示。
- 从常见问题进入问题诊断，查看本地检查结果，并按需导出或分享诊断报告。
- 移除没有对应系统设置入口的后台选项。

### 插件市场

- 只有新目录通过签名验证并可替代旧目录时，才清理旧插件目录缓存。

## 验证范围

Android 16（API 36）隔离测试用户上，集成 Debug App 与 AndroidTest 单轮通过 17 项测试，覆盖会话重试与恢复、宿主层同轮控制、`/compact`、纯文字 `/status`、已验签插件目录替换和后台设置状态。语言、字号、主题和聊天时间显示另有对应的界面复核证据。正式签名 Alpha APK 的包名、版本、频道、签名和公开根证书均已核验。

多条失败输入重试已能合并处理；较早失败轮在后续上下文压缩中的状态仍待复验，Alpha.2 将覆盖这一边界，若复现再修正。

Alpha `versionCode=6` Release APK 尚未在设备完成安装或覆盖升级验证。17 项 Debug 仪器测试和既有界面复核不代表所有页面交互均已验收；宿主层控制未覆盖对应 App 页面操作，问题诊断和报告导出仍待页面验收。QQ 实际登录、登录后的消息收发及经 QQ 触发或接收的定时任务仍待验证。

## 升级说明

- 已安装本次旧 Alpha 候选 `versionCode=5` 的用户，可以覆盖升级到本版 `versionCode=6`。
- 从公开版 `v0.2.0-alpha.3`（`versionCode=4`）升级，会清除旧聊天历史、摘要、检查点和历史附件引用。App 没有聊天历史备份与恢复入口，请在升级前另行保存重要内容。模型服务与凭据、人格、平台绑定和插件业务数据会保留。
- Stable 使用独立包名和数据，不受此 Alpha 数据迁移影响。

## 发布文件

两个插件包面向 ARM64 设备。GitHub 与 Gitee 附件已完成全量下载核验。

- `ElymBot-v0.3.0-alpha.1.apk` · [GitHub 下载](https://github.com/undertaker33/ElymBot/releases/download/v0.3.0-alpha.1/ElymBot-v0.3.0-alpha.1.apk) · [Gitee 下载](https://gitee.com/untarz/elymbot-plugin-download/releases/download/v0.3.0-alpha.1/ElymBot-v0.3.0-alpha.1.apk)
- `qq-0.2.0-alpha.1.elymbot-plugin` · [GitHub 下载](https://github.com/undertaker33/ElymBot/releases/download/v0.3.0-alpha.1/qq-0.2.0-alpha.1.elymbot-plugin) · [Gitee 下载](https://gitee.com/untarz/elymbot-plugin-download/releases/download/v0.3.0-alpha.1/qq-0.2.0-alpha.1.elymbot-plugin)
- `scheduled-tasks-0.2.0-alpha.1.elymbot-plugin` · [GitHub 下载](https://github.com/undertaker33/ElymBot/releases/download/v0.3.0-alpha.1/scheduled-tasks-0.2.0-alpha.1.elymbot-plugin) · [Gitee 下载](https://gitee.com/untarz/elymbot-plugin-download/releases/download/v0.3.0-alpha.1/scheduled-tasks-0.2.0-alpha.1.elymbot-plugin)
