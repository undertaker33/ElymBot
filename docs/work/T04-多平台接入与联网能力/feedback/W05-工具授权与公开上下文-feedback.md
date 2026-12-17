# W05 · 工具授权与公开上下文 Feedback

## 实际结果

- T04.14 将工具发现和执行接到当前安装声明、来源权限及实时宿主回调。平台私有读取和主动操作的授权按安装与账号隔离，默认拒绝，支持持久撤销。公开工具列表只投影当前可用的公开读取声明和允许的时间工具。
- T04.15 工作区只对经核验的主会话来源开放。公开投影和非本人主会话来源无法读取主会话工作区及旧工具产物。历史图片使用宿主定位符并重新匹配授权记录。
- 通过宿主回调核验实时来源、平台账号和目标。工具实际执行前复核声明和权限。账号切换撤销由宿主调用 `revokePlatformScope`。

## 验证

| Checklist 项 | 方法 | 实际结果与证据等级 |
| --- | --- | --- |
| T04.14 | `ToolPermissionSourceTest`、`AppToolPermissionStoreTest`、`ToolPermissionHostIntegrationTest` | 已补来源、账号隔离和撤销测试。App 编译曾因宿主装配仍使用旧回调与枚举而失败，App 测试待集成复验。 |
| T04.15 | `AppReadOnlyTextFileRootResolverTest`、`FileToolSessionServiceIntegrationTest`、`AuthorizedHistoryImagesTest` | 已补公开投影与会话范围拒绝测试，更新工作区回调测试。静态检查完成，App 测试和仪器测试待集成复验。 |

2026-12-17 执行 `:core:test :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin --offline --continue`。Core 14 个测试类共 258 项通过，无失败、错误或跳过。App 编译受在途宿主接线阻塞，未执行 App 测试或仪器测试编译。

## 限制与待验

- 公开上下文收紧、重试和历史产物的真实入口仍需设备集成验证。
- 本轮未运行设备、真实平台服务或用户验收。

## 2026-12-17 集成复验

- 修正非法权限存储测试的来源键、工作区测试的空值判断和定时任务仪器测试的宿主回调装配。
- `:app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug :app:assembleDebugAndroidTest --offline --continue --console=plain` 构建成功。App JVM 43 类共 254 项通过，零失败、错误或跳过。仪器测试编译和两个调试 APK 打包通过。
- 产物位于 `app/build/outputs/apk/debug/app-debug.apk` 和 `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`。仪器测试尚未在设备运行。

## 2026-12-17 审核返工

- 保留旧 App 内置工具显式拒绝项的限制效果。旧允许项和插件权限不转移，明确设置的新来源权限优先。补充存储测试。
- 修正工作区仪器测试对宿主标记方法的反射匹配。工具权限仪器测试使用真实宿主来源可见性回调。
- 静态差异检查通过，等待集成构建与设备复验。

## 2026-12-17 插件配置前置条件复验

- 宿主在加载和配置变更时仅保留已配置字段名。发现、公开工具投影及执行复核均检查当前安装的声明字段；缺失时返回 `PRECONDITION_MISSING`。配置修改开始时清空快照，失败时保持关闭。权限目录随配置变化刷新。
- `web_fetch` 无配置前置条件。搜索和提取依各自声明检查字段，旧安装身份不能更新当前快照。
- `:app:testDebugUnitTest :app:compileDebugAndroidTestKotlin --offline --console=plain` 成功。App JVM 47 类 266 项通过，零失败、错误或跳过。新增字段名与歧义检查测试，以及安装实例、配置增删和单项撤销的仪器测试。仪器测试已编译，尚未运行。
- 未读取真实密钥或调用真实服务。设备上的 ToolQuery、旧凭证撤销和设置页刷新仍待集成实测。

## 签名联网插件联验用例

- 新增 `T04WebHostIntegrationTest`，通过真实签名包、宿主配置入口和模拟模型驱动 ToolQuery，覆盖无配置、配置后发现、逐项撤权、清空后的旧调用、停启及重装隔离。测试输入在插件网络校验前被拒绝，避免外部请求。
- 用例仅在 `t04WebProbe=true` 且提供本地签名夹具时运行。尚未编译或执行，待总控安排联验。

2026-12-17 主树执行 `:app:assembleDebug :app:assembleDebugAndroidTest --offline --console=plain` 成功。App 和仪器测试 APK 已生成，设备联验仍待执行。

## 2026-12-17 联验返工

- 第六轮用例在默认模型调用上限处提前结束。测试实例将上限设为 16，覆盖 11 次预期调用，断言补充模型步骤和失败类别。
- 双 APK 使用同一命令重建成功。设备代理已收到复测交接，设备结果单独登记。

## 2026-12-17 通知断言返工

- 第六轮观察到一次正常 App 回复投影。用例现在等待并核对主会话的 `REPLY_DELIVERY`、`DELIVERED` 和预期正文，检查正文不含合成密钥，并拒绝重复或其他事件。
- 主树双 APK 离线构建成功，已交设备代理复验。设备结果待回传。

## 独立复审（2026-12-17）

复审核对旧 QQ 来源只保留内置工具的显式 DENY，不迁移旧插件授权或 ALLOW；新账号权限仍按当前来源与安装身份判断。合成及宿主联验以本文件已有证据为准，本次未运行测试。

## 独立复审补充（2026-12-17）

静态核对配置加载、更新、工具发现与执行复查：配置清除先关断，保存后按当前安装刷新字段；旧查询回执执行时仍重新经过授权与配置检查。新增仪器测试直接设置配置字段快照，覆盖实例和字段隔离，尚不证明实际配置页面、ToolQuery 旧回执及主动撤权的完整宿主链路。上述仍待设备联验；本次未运行构建或设备测试。
