# W02-A03 · 离线图片转述 Feedback

## 实际结果

- App 通过来源感知入站端口接收 QQ 补拉，使用当前安装、账号、绑定、白名单及公共群历史设置复核范围和策略版本。补拉只存语境与有界图片，不启动 Agent、命令或通知。
- 宿主按原消息的 segment 顺序逐张调用图片转述模型。模型语境含图片描述和不透明回读定位符；转述失败时保留定位符。聊天流继续使用原图，原图回读重新检查运行轮、来源、可见范围和授权，单图上限为 10 MiB。
- 新增宿主本地的语境来源 ID，恢复时核对当前授权候选的 ID、顺序、作者和时间，复用已保存的转述，避免再次请求模型导致请求指纹变化。旧格式纯文本仅在能唯一匹配当前授权原文时恢复。
- 同一账号和安装实例下，公共群与成员路由按群消息 ID 去重。已保存的语境遇到真实触发时由真实触发替换，历史输入自身不能触发执行。先限制宿主可见截面，再按消息时间和稳定顺序选取最多 50 条。
- 实现与测试位于 `AuthorizedHistoryImages.kt`、`ElymBotSessionService.kt`、`PlatformStorage.kt`、`SessionContinuationStorage.kt`、`ElymBotApplication.kt` 及对应测试。媒体淘汰与解绑清理由后续集成证据记录。

## 验证

| 范围 | 结果 |
| --- | --- |
| 前轮 JVM | `AuthorizedHistoryImagesTest` 3/3 通过，覆盖按段独立转述、失败保留定位、取消传播及定位符格式。 |
| 前轮设备 | Android 仪器定向用例 1/1 通过。使用合成数据，未进行真实 QQ 登录或真实模型调用。 |
| 当前返修 | 已新增恢复来源授权匹配及旧格式匹配用例。群与私聊重叠去重、排序截断、恢复指纹及媒体清理仍待本轮定向复编和复验。 |

## 限制

真实 QQ 历史回包与真实模型转述仍须按 T03 验收边界单独确认。前轮结果仅覆盖当时的代码。

## 魅族 API 36 隔离复验

- 总控报告 `QqOfflineImageIntegrationTest` 1/1、`InvalidContextMediaCleanupTest` 1/1 通过，分别覆盖有序补拉及原图重授权、上下文撤权后保留活动引用并清理无引用媒体。
- Debug SHA-256 为 `53C945223904F22613E0497D0DB3A4DB00F3C0BF600A23FAF02109662C50023A`，AndroidTest SHA-256 为 `24C07830988F3C50F43BE7B87A7C201F1F9355CF9F007123484B3994A964D574`。本批设备测试 23/24 通过，独立的 `QqGroupAskUserRestartIntegrationTest` 失败。临时用户及测试副本已清理。
- App JVM `AuthorizedHistoryImagesTest` 5/5、`QqHistoryRecoveryPolicyTest` 2/2 通过，Core 指定两类 130/130 通过。设备使用合成 QQ 输入和可控模型，真实 QQ 历史及模型转述仍待对应验收。
