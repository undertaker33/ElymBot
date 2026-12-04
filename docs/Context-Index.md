# ElymBot 当前上下文

通过 [文档索引](README.md) 查找产品决定和架构约束，沿真实调用链核对当前实现。

| 关注范围 | 当前入口 |
| --- | --- |
| Android 入口与基础界面 | [MainActivity.kt](../app/src/main/kotlin/com/elymbot/android/MainActivity.kt) |
| App、Core 和插件的实际构建边界 | [模块注册](../settings.gradle.kts) · [App 依赖](../app/build.gradle.kts) · [Core 配置](../core/build.gradle.kts) |
| 工具链、构建和检查 | [版本目录](../gradle/libs.versions.toml) · [构建入口](../README.md#构建与测试) |
| App 打包、发布与签名索引 | [发布与签名规则](rules/发布与签名规则.md) · [签名索引生成器](../scripts/create-signed-release-index.ps1) |

## current-status

工作包状态以实际目录、Checklist 和 Feedback 为依据。新建、部分实施或验收项未闭合的包标为 `not_implemented`，已实施并具备完整验收证据的活跃包标为 `implemented_unarchived`，用户已归档的包标为 `archived`。创建、重拆、包级验收和归档后更新日期、路径与证据摘要。 [状态维护规则](rules/WorkPackageRules.md#8-实施冻结与状态)

| 编号 | 工作包 | 状态 | 更新日期与验收证据 |
| --- | --- | --- | --- |
| T01 | [Core 和基础 App 重构](work/T01-Core和基础app重构/T01-Core和基础app重构-spec.md) | `implemented_unarchived` | 2026-11-22 实体设备验收通过。T01.07、T01.08 的验收条目据此关闭；剩余补充核验未执行且按原证据等级保留，详见 W01/W04/W05 Feedback。见 [Checklist](work/T01-Core和基础app重构/T01-Core和基础app重构-checklist.md) 和 [T01 交付回顾](work/T01-Core和基础app重构/feedback/W01-总控与集成-feedback.md#2026-11-22-用户验收与包级关闭)。插件分发欠账已由 T02 部分回补，见 [能力欠账](OutstandingDebtList.md)。 |
| T02 | [ToolSystem 与节奏感 Reply、插件与平台接入、FAQ](work/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ-spec.md) | `not_implemented` | 2026-12-04：魅族真机验证公开签名 QQ 插件的市场选版门槛、升级、停用、卸载、重装与宿主恢复。公开 OTA 检测到 Alpha.3，系统授权与安装待验。[W07 正式制品复验](work/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/feedback/W07-集成与验收-feedback.md#alpha-3-release-qa-2026-12-04) · 2026-12-03：Alpha.3 已发布并完成双源索引同步，魅族直连通过 Gitee 索引检查、插件目录刷新及 QQ 首启到二维码。[Alpha.3 双源发布](work/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/feedback/W07-集成与验收-feedback.md#alpha-3-publication-2026-12-03) · 真机验证了主会话免确认创建定时任务、修改确认与拒绝、历史任务详情，以及官方目录推荐。修正后的「立即运行」实测两次完成、一次响应格式异常。QQ 新版插件联调、消息与权限、媒体链路、FAQ 与引导动效及整包用户验收待完成。插件发行版本门槛与市场按插件分组已接入。Alpha.3 已切换带插件门槛的签名索引，旧 Alpha.2 手动安装新版 APK。[T02 发布切换说明](work/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/feedback/W07-集成与验收-feedback.md#t02-alpha-host-version-cutover) · 系统后台自然唤醒归 T03。[W07 真机复验](work/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/feedback/W07-集成与验收-feedback.md#alpha-2-a10-a12-2026-12-03) |
| F01 | [QQ 收发与工具结果可靠性](work/F01-QQ收发与工具结果可靠性/F01-QQ收发与工具结果可靠性-spec.md) | `not_implemented` | 2026-12-04 六项修复已实施。Core 109/109、QQ 97/97、App 48/48，魅族定向仪器测试 8/8，主会话已核验插件管理帮助随启用状态切换，签名测试 QQ 冷启动到扫码页。真实 QQ 登录后私聊、群聊、媒体、回执及真实模型复现仍需联验。[Checklist](work/F01-QQ收发与工具结果可靠性/F01-QQ收发与工具结果可靠性-checklist.md) · [W05 验证](work/F01-QQ收发与工具结果可靠性/feedback/W05-集成与验收-feedback.md) |

## 当前发布

| 版本线 | 当前版本与状态 |
| --- | --- |
| Stable | [v0.1.0](../updates/stable/v0.1.0/CHANGELOG.md) 已公开发布。 |
| Alpha | [v0.2.0-alpha.3](../updates/alpha/v0.2.0-alpha.3/CHANGELOG.md) 已在 GitHub 与 Gitee 发布。两端 APK 和 QQ 插件与签名候选字节一致，双源 Raw 索引 8,801 字节一致并通过官方根签名验证。 |

早期 Alpha.1 试制包沿用旧包名。两套版本历史与安装关系见[发布与签名规则](rules/发布与签名规则.md)。
