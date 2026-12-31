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

## T04.14–15 补验（2026-12-17）

- `ToolPermissionSourceTest` 增加同一工具跨来源、账号和安装授权隔离，核对源目标变更与非私聊管理拒绝。公开范围及主会话平台其他来源禁止文件和旧结果读取，即使工具误入允许列表也拒绝。
- 主树 `:app:testDebugUnitTest --offline --console=plain` 通过，47 类 272 项，零失败、错误或跳过。此批为 JVM 策略证据。
- FileTool 仪器用例覆盖主会话工作区、长结果与重试。W01 Core 测试覆盖公开输入投影和权限修订收紧；签名 web 宿主用例覆盖配置与逐项撤权。W04 第八轮公开请求测试覆盖受限、确认完整、收紧三轮的模型输入与本地回复隔离。旧结果禁读由 Core 公开模式不提供结果存储及 W05 材料门禁共同约束。
- 共享账号明确委托、Bot 当前权限、换号退出及目标篡改的组合执行证据仍需补齐。宿主目标契约正在补充，T04.14–15 暂不勾选。未操作设备。

## 主动动作授权与组合验证

- W05 对接宿主主动动作回调。查询仅检查可见性，实际调用必须具有解析后的目标并通过宿主授权，随后重核安装、声明、配置与工具权限。通过后向 Registry 返回已授权动作。
- Bot 的其他来源动作需要独立账号级显式授权，默认拒绝。定时动作由宿主实时核对原任务授权与目标。普通来源不能借用其他来源的授权。
- `ToolPermissionSourceTest` 覆盖共享账号确认、Bot 原目标与变更目标、来源隔离、账号和安装变化、公开文件和旧结果拒绝。目标解析及调用绑定的测试由 Core 负责人记录。
- 设备合成建议使用隔离安装和可控平台句柄，先查询，再变更账号、退出、撤销单项授权或更换目标，核对无工具副作用；共享动作分别拒绝和确认，Bot 只允许已授权原目标。公开三轮请求检查私有标记与旧产物不可见。
- 上一批 App JVM 272 项通过。本批新增测试与宿主接线待统一构建复验，设备与真实账号未运行。T04.14–15 的最终勾选须结合宿主与 Core 证据。

## 统一构建与 T04.14 评估

- 主树 `:app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest --offline --console=plain` 成功，App JVM 48 类 274 项通过，零失败、错误或跳过。双 APK 构建成功。
- `PlatformActionPolicyChainTest` 用真实 ReAct、ToolQuery、Registry 和 App 策略连接模拟工具源。确认等待期间撤权、换号、安装失效或目标变更均零调用，确认有效时仅一次。共享与 Bot 的源及目标决策由 `ToolPermissionSourceTest` 调用宿主生产谓词验证。
- Core 的 `PlatformActionAuthorizationTest` 核对目标解析、授权动作绑定及篡改拒绝。`ToolRegistryTest` 核对跨账号、会话、执行与安装的旧查询凭证拒绝。签名 web 用例覆盖真实安装、逐项撤权、配置清空、停启与重装。
- W02 签名更新测试核对新实例替换旧实例；加载器从新句柄取得声明。组合证据覆盖 T04.14 的策略与注册表行为。真实平台退出后的专属工具调用与版本变更声明差异仍待相应平台制品验收。

## T04.14 声明更新复验

- 在 PlatformActionPolicyChainTest 增加同一工具更新实例与声明的场景。旧实例不再可见，新声明先按当前权限拒绝，授权后显示配置缺失，配置就绪后按新声明可用。
- :app:testDebugUnitTest --tests '*PlatformActionPolicyChainTest' --offline --console=plain 成功，2 项通过，零失败、错误或跳过。结合前述权限、目标绑定、撤销与生命周期证据，T04.14 已完成合成策略及注册表验收。真实平台专属工具仍随对应平台验收。

## 独立复审（2026-12-17）

复审核对旧 QQ 来源只保留内置工具的显式 DENY，不迁移旧插件授权或 ALLOW；新账号权限仍按当前来源与安装身份判断。合成及宿主联验以本文件已有证据为准，本次未运行测试。

## 独立复审补充（2026-12-17）

静态核对配置加载、更新、工具发现与执行复查：配置清除先关断，保存后按当前安装刷新字段；旧查询回执执行时仍重新经过授权与配置检查。新增仪器测试直接设置配置字段快照，覆盖实例和字段隔离，尚不证明实际配置页面、ToolQuery 旧回执及主动撤权的完整宿主链路。上述仍待设备联验；本次未运行构建或设备测试。

## R7 账号工具总开关与主人授权

- 平台工具新增按安装、登录账号和工具 ID 保存的独立总开关，缺省启用。开关状态由工具目录订阅，保存失败不更新已发布状态。来源设置及其显式拒绝继续生效。
- 工具发现、执行前复核、主动动作确认和定时授权复核均检查总开关。普通入站回复继续使用原回复链路。
- 首次绑定和重复绑定同一人保留来源设置。换绑及解绑撤回原平台主人来源授权，保留 App 主会话授权、其他来源拒绝和工具总开关。原主人在途轮次按当前绑定重新核对。
- AppToolPermissionStoreTest 与 PlatformActionPolicyChainTest 新增账号隔离、持久化失败、来源保留、四类来源阻断和确认期间关闭开关的检查。T04PlatformHostTest 新增首次及重复绑定、换绑、解绑和原主人在途复核场景。
- :app:testDebugUnitTest 定向执行 AppToolPermissionStoreTest、PlatformActionPolicyChainTest、ToolPermissionSourceTest，共 17 项通过，失败、错误及跳过均为 0。:app:assembleDebug 与 :app:assembleDebugAndroidTest 离线构建成功，总耗时 61 秒。APK 位于 app/build/outputs/apk/debug/app-debug.apk 与 app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk。
- 新增 T04PlatformHostTest 换绑、解绑及旧主人在途复核已随仪器包编译，设备结果由设备负责人追加。真实平台账号与外发未参与此轮验证。
- 账号来源设置在活跃平台句柄内复核账号与声明后保存。主人来源写入同时核对请求入口记录的已核实主人和绑定行，换绑或解绑导致变化时拒绝写入。未绑定时可预设来源权限。

### R7 权限写入修正后真机复验（2026-12-18）

在 W09 所述魅族独立临时用户中覆盖安装最终普通 Debug 与仪器包，SHA-256 前缀分别为 2ABDD35430E6、D761732C10C1。按 W10 分用户仪器命令执行 com.elymbot.android 下 session.T04PlatformHostTest 20/20、ToolPermissionsPageTest 5/5、RuleAndToolPagesTest 2/2。27 项均通过，无跳过。明确执行 ownerRebindingRevokesOnlyOwnerGrantsAndRejectsTheOldRunningTurn，验证换绑后仅撤回主人授权并拒绝原主人在途请求。合成页面覆盖来源权限与独立开关、连续反向操作和失败重试。未登录真实平台或对外发送。

已清除并卸载本轮两个临时包，切回原用户并等待删除临时用户完成。用户数恢复为 2，临时用户、所属进程及 Debug 包记录均消失。原用户未安装 ElymBot，系统仅保留原有 Stable 4、Alpha 8 记录。

## 2026-12-20 · 平台来源隔离

- 权限键增加平台来源维度，账号私有工具继续核对安装与账号。发现和执行均使用真实输入来源，定时授权复核原始来源及当前权限。
- 旧拒绝与仅会话限制保留，QQ 专有允许仅适用于 QQ。换账号或主人时撤回相应权限，保留其他来源与工具总开关。
- `AppToolPermissionStoreTest` 新增平台隔离、旧限制和撤销回归。构建与测试结果由总控统一记录。

### 平台权限写入快照（2026-12-20）

- 平台权限提交携带页面渲染时的安装、账号、主人及修订快照。身份切换、撤销与权限写入串行，写入前后核对当前身份，过期请求拒绝。离线或身份未就绪时禁用对应来源控件。
- QQ 连接状态使用实际运行阶段，账号总开关与来源授权保持独立。新增权限快照和存储失败回归测试，覆盖 QQ、微信及敏感与非敏感工具。构建与测试待总控统一验证。

### 2026-12-20 授权复验

- GPT-6.1 Terra High 指出无账号工具的授权落库原本跳过对操作来源的复核，切换微信本人后可能收到上一页面的保存。修复后复查平台身份、账号、绑定和修订。仅在可信快照有效时写入，断开或更换身份时旧操作失效。
- `AppToolPermissionStoreTest` 11 项和 `PlatformActionPolicyChainTest` 3 项通过。覆盖平台隔离、旧限制、同账号不同来源、账号总开关、敏感与普通工具过期快照以及执行复核。模拟器 `ToolPermissionsPageTest` 7 项通过，微信换人后的旧授权写入拒绝和新授权写入成功均通过宿主合成测试。详见 [W04](W04-会话与投递-feedback.md) 与 [W09](W09-通用界面与交互-feedback.md)。

## T04.45 工具图片授权

- App 只为有权限的读取工具提供图片绑定。依赖账号的工具核对来源、当前安装、账号和权限修订，缺少已授权账号时拒绝。切回原账号或退出后重新登录不能复用先前调用的图片。普通回复、写入和任务管理不因此取得读图权限。
- 独审后补齐同账号不同授权修订和复查期间换号的测试。首次仪器测试编译发现新增参数改变了时间感知开关的尾随函数绑定，现保留原有参数位置和调用方式，补充工具发现回归用例。
