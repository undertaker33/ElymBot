# ElymBot 当前上下文

通过 [文档索引](README.md) 查找产品决定和架构约束，沿真实调用链核对当前实现。

| 关注范围 | 当前入口 |
| --- | --- |
| Android 入口与基础界面 | [MainActivity.kt](../app/src/main/kotlin/com/elymbot/android/MainActivity.kt) |
| App、Core 和插件的实际构建边界 | [模块注册](../settings.gradle.kts) · [App 依赖](../app/build.gradle.kts) · [Core 配置](../core/build.gradle.kts) |
| 工具链、构建和检查 | [版本目录](../gradle/libs.versions.toml) · [构建入口](../README.md#构建与测试) |
| App 与插件发布和签名索引 | [发布与签名规则](rules/发布与签名规则.md) · [签名索引生成器](../scripts/create-signed-release-index.ps1) |

## current-status

工作包状态以实际目录、Checklist 和 Feedback 为依据。新建、部分实施或验收项未闭合的包标为 `not_implemented`，已实施并具备完整验收证据的活跃包标为 `implemented_unarchived`，用户已归档的包标为 `archived`。创建、重拆、包级验收和归档后更新日期、路径与证据摘要。 [状态维护规则](rules/WorkPackageRules.md#8-实施冻结与状态)

| 编号 | 工作包 | 状态 | 更新日期与验收证据 |
| --- | --- | --- | --- |
| T01 | [Core 和基础 App 重构](work/T01-Core和基础app重构/T01-Core和基础app重构-spec.md) | `implemented_unarchived` | 2026-11-22 实体设备验收通过。T01.07、T01.08 的验收条目据此关闭；剩余补充核验未执行且按原证据等级保留，详见 W01/W04/W05 Feedback。见 [Checklist](work/T01-Core和基础app重构/T01-Core和基础app重构-checklist.md) 和 [T01 交付回顾](work/T01-Core和基础app重构/feedback/W01-总控与集成-feedback.md#2026-11-22-用户验收与包级关闭)。插件包下载、安装和加载仍是已登记的后续能力欠账，见 [能力欠账](OutstandingDebtList.md)。 |
| T02 | [ToolSystem 与节奏感 Reply、插件与平台接入、FAQ](work/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ-spec.md) | `not_implemented` | 2026-12-01 已发布 GitHub Alpha tag（commit 9c8c9ac）并同步 Gitee；匿名双源核验确认两源索引和三份制品可访问。App 内切换渠道与安装、定时任务实际操作及插件页用户问题仍待验收，T02 未通过用户验收。见 [W07 当前发布与待验记录](work/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/feedback/W07-集成与验收-feedback.md) 与 [T02 现行入口](work/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ/T02-ToolSystem与节奏感reply+插件与平台接入+FAQ-spec.md)。 |
