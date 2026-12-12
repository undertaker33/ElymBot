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
| T02 | [ToolSystem 与节奏感 Reply、插件与平台接入、FAQ](work/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ-spec.md) | `implemented_unarchived` | 2026-12-05 结项。魅族验证真实 QQ 私聊、群聊 @、图片、长回复、回执和真实模型立即运行。MuMu 完成公开 Alpha.3 OTA 并拒绝异签覆盖。FAQ、首装、重装、减少动效、有配置覆盖升级及真实模型引导已复验。QQ JVM 98/98。用户已确认公开插件附件备源。Stable 同包迁移、两类插件清理后引导重置以及 Core 与插件的编译和制品隔离已补验。真实 QQ 加合成第二目标已在魅族前台完成同轮投递。五处界面调整已构建并覆盖安装到魅族验收用户。[Stable 候选](work/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/feedback/W07-集成与验收-feedback.md#t02-stable-ui-refresh-2026-12-04) PR #2 已合并，Stable v0.2.0 已双源发布，客户端固定索引均验签通过。 [Stable 发行记录](work/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/feedback/W07-集成与验收-feedback.md#t02-stable-publication-2026-12-05)用户已在正式版 ARM64 真机确认主动刷新登录二维码和退出登录均通过。QQ 创建任务并入 T03 工具准入，QQ 权限、熄屏收发边界及后台自然唤醒归 T03。[余项补验](work/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/feedback/W07-集成与验收-feedback.md#t02-closeout-2026-12-04) · [W07 真机与公开 OTA](work/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/feedback/W07-集成与验收-feedback.md#t02-live-acceptance-2026-12-04) · [W06 引导与动效](work/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/feedback/W06-Android页面与引导-feedback.md#t02-guide-motion-2026-12-04) · [W08 包级复核](work/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/feedback/W08-独立审核-feedback.md#t02-package-review-2026-12-04) · [Alpha.3 双源发布](work/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/feedback/W07-集成与验收-feedback.md#alpha-3-publication-2026-12-03) |
| T03 | [会话运行可靠性与诊断](work/T03-会话运行可靠性与诊断/T03-会话运行可靠性与诊断-spec.md) | `not_implemented` | 2026-12-12 内部实施中，Checklist 7/36。会话候选已合入 `7d83105`；集成 Debug APK 在 Android 16 / API 36 隔离用户单轮 17/17。Alpha.1 `versionCode=6` Release APK 已构建且签名核验通过，设备安装和覆盖升级仍待验；当前公开版本仍为 Alpha.3。见 [T03 当前进度](#t03-实施进度)、[Tasks](work/T03-会话运行可靠性与诊断/T03-会话运行可靠性与诊断-tasks.md)、[Checklist](work/T03-会话运行可靠性与诊断/T03-会话运行可靠性与诊断-checklist.md) 与 [W07 集成及阶段决定](work/T03-会话运行可靠性与诊断/feedback/W07-集成与验收-feedback.md)。 |

### T03 实施进度

T03 仍处于内部实施和验证阶段，Checklist 为 **7/36**。主树已集成会话候选，Android 16 / API 36 隔离用户对集成 Debug APK 单轮运行 17 项并全部通过；Alpha.1 `versionCode=6` Release APK 已构建并通过签名核验，但设备安装和覆盖升级尚未验收。以上证据不代表整包或所有页面交互已验收。用户已授权先整合已验证项、准备 Alpha `0.3.0-alpha.1`；GitHub Release 由用户本人发布，用户提供已发布链接后再同步 Gitee 制品与双源签名索引。当前公开版本仍见下表。

状态证据：[Checklist](work/T03-会话运行可靠性与诊断/T03-会话运行可靠性与诊断-checklist.md) · [W07 集成、阶段决定与候选复验](work/T03-会话运行可靠性与诊断/feedback/W07-集成与验收-feedback.md)

## 当前发布

| 版本线 | 当前版本与状态 |
| --- | --- |
| Stable | [v0.2.0](../updates/stable/v0.2.0/CHANGELOG.md) 于 2026-12-05 双源发布，签名索引已核验。 [GitHub 发行](https://github.com/undertaker33/ElymBot/releases/tag/v0.2.0-stable) · [Gitee 发行](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.2.0-stable) |
| Alpha | [v0.2.0-alpha.3](../updates/alpha/v0.2.0-alpha.3/CHANGELOG.md) 已在 GitHub 与 Gitee 发布。两端 APK 和 QQ 插件与签名候选字节一致，双源 Raw 索引 8,801 字节一致并通过官方根签名验证。 |

早期 Alpha.1 试制包沿用旧包名。两套版本历史与安装关系见[发布与签名规则](rules/发布与签名规则.md)。

T03 Alpha.1 的目标版本为 `0.3.0-alpha.1`（`versionCode=6`）；本页版本表只列已公开版本，阶段候选及验收进展见 W07。
