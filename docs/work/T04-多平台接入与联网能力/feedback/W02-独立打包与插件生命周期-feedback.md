# W02 · 独立打包与插件生命周期 Feedback

## 实际结果

- T04.04 将 DEX 构建移至各插件的 `packagePluginDex`，通过 `gradle/plugin-dex.gradle.kts` 复用无插件分支的构建逻辑。移除根任务、全局选择参数和统一打包脚本。签名与归档由 `scripts/plugin-package-common.ps1` 处理。
- T04.05 定时任务和 QQ 分别使用模块内 `package-plugin.ps1`，固定入口、发布者、ABI 和构建任务。QQ 单独要求 rootfs 并核对固定摘要。
- T04.06 安装事实使用独立持久化 ID，停启和更新轮换运行身份。兼容更新前以当前发布者公钥及 Host API 重新核验旧包，核验通过后沿用安装 ID 和数据。重装及旧协议使用新安装 ID。活动身份可查询安装事实与工具声明，旧身份失效。宿主 API 升至 v2，旧协议在安装、恢复和加载入口拒绝。
- 调用方式见[发布与签名规则](../../../rules/发布与签名规则.md)。未修改发行索引或信任根。

## 验证

| Checklist 项 | 方法或命令 | 环境及版本 | 实际结果与证据等级 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T04.04 | 两模块独立脚本离线构建并检查任务输出 | Gradle 9.9.1、JDK 17、Build Tools 37.0.0 | 自动化构建通过。任务仅构建目标模块和 Core，宿主依赖从 DEX 排除 | `gradle/plugin-dex.gradle.kts`、两模块 `build.gradle.kts` |
| T04.05 | 分别执行模块脚本，独立 RSA 验签及解包核对 | PowerShell 7、一次性 RSA 2048 测试密钥 | 合成签名包通过。入口、v2、arm64-v8a、载荷长度与摘要匹配。定时包无 rootfs，QQ rootfs 摘要和启动脚本匹配。错误 rootfs 被拒绝且未生成新包。测试密钥及包已清理 | `plugins/scheduled-tasks/package-plugin.ps1`、`plugins/qq/package-plugin.ps1` |
| T04.06 | `PluginPackageStagerTest` 定向覆盖旧 API 拒绝、停启身份和重装数据隔离 | Android 仪器测试源码及签名 DEX 夹具 | 已更新测试与夹具。设备执行待总控安排 | `app/src/androidTest/kotlin/com/elymbot/android/runtime/pluginpackage/PluginPackageStagerTest.kt` |
| T04.04～06 | `:app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :plugins:qq:testDebugUnitTest :plugins:scheduled-tasks:testDebugUnitTest --offline --console=plain --continue` | Gradle 9.9.1、JDK 17 | App 242 项、定时插件 21 项通过，仪器测试编译通过。QQ 全量测试未完成，断言期望未连接可重试而实现返回不可重试，随后测试进程停在原生初始化测试，已终止本轮专属进程 | 测试结果 XML、`QqPlatformOutboundMediaTest`、`QqPlatformRuntimeMonitorTest` |

## 限制与待验

- 尚未进行设备安装、进程重启及真实平台登录验证。旧协议目录仍可解析，兼容性检查阻止安装和启用。未修改线上目录。
- QQ 与定时业务功能由后续工作包接管。当前签名为一次性测试签名，未执行发布。

## T04.06 复验

- 增补兼容更新失败回退、成功更新、冷恢复、卸载清理及旧 v1 签名包恢复和安装拒绝测试。损坏签名同时覆盖打包安装入口与原有暂存验签测试。
- `:app:compileDebugAndroidTestKotlin --offline --console=plain` 通过。仪器测试尚未在设备执行。
- Terra 复核后补充兼容更新保留安装 ID、失败回退和旧协议拒绝测试。组合构建中 Core 测试通过，App 编译因 W04 在途的 `ScopedHistorySummaryStore` 引用未完成而失败，本轮 APK 尚未生成。
- QQ 候选准备原先写入修订计数，现将写入移至显式激活。新增候选无写入与旧修订冲突测试，`:plugins:qq:testDebugUnitTest --tests '*QqAccountSettingsStoreTest' --offline --console=plain` 通过。公共架构文档已记录准备阶段约束。

### 2026-12-17 隔离设备复验

- 基于 `98ca236` 加本轮宿主和权限改动，执行 `./gradlew :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug :app:assembleDebugAndroidTest --offline --continue --console=plain`，App JVM 254 项通过，两个 Debug 包生成成功。
- 魅族 20 Pro，Flyme，Android 16，独立临时用户。安装应用及仪器包后执行 `adb shell am instrument --user <临时用户> -w -e class com.elymbot.android.runtime.pluginpackage.PluginPackageStagerTest <测试包>/androidx.test.runner.AndroidJUnitRunner`。[签名插件测试](../../../../app/src/androidTest/kotlin/com/elymbot/android/runtime/pluginpackage/PluginPackageStagerTest.kt) 11/11 通过，含旧协议拒绝、升级与恢复、停用和卸载重装。测试后已切回原用户并删除临时用户，核对两个 Debug 包均无残留，原有版本记录不变。
- 测试使用签名 DEX 夹具。当前插件按准备阶段只读的约定实现。宿主加载时仍提供可写数据目录，不能撤销任意违规插件在准备阶段自行产生的写入。真实 QQ 新版重装和在线收发另在首平台验收。

### T04.37 Telegram 构建登记

- 登记 `:plugins:telegram`，插件独立维护出包入口，App 无插件实现依赖。
- DEX 任务优先使用 JDK 17 Gradle 进程，否则核对 `JAVA_HOME` 的 JDK 17 并仅用其运行 D8。Wrapper 的 `-Dorg.gradle.java.home` 无法覆盖已配置的 daemon JVM 版本，保留原配置。签名、资源及宿主协议检查保持原流程。

### T04.37 普通候选与隔离核验

- 按 Alpha 频道构建 `0.4.0-alpha.2.local.4-debug`，版本代码 10。基础 APK 构建成功，签名校验通过，目录根与仓库资源一致。`debugRuntimeClasspath` 未发现 Telegram 依赖，APK 的 DEX 未发现插件实现包，资源中未发现 Telegram 插件专用界面资源。
- Telegram 独立脚本生成同版本签名包。核对发布者签名、清单、Host API v2、ABI、入口及 DEX 摘要。未更新发布索引，未发布制品。普通发现页仅支持已验签目录中的发布项，当前未覆盖线上发现与下载。
- 隔离 QA 仪器通过真实插件管理器验签安装预置包并刷新正式插件页。QA 专属模型与入站过滤仅用于该隔离候选，未进入普通 APK。设备真实服务验证由本轮联验记录单独记录。

- .5 复验使用 Alpha Debug 版本 `0.4.0-alpha.2.local.5-debug`，代码 10。普通 APK 构建与签名校验通过，DEX 和资源中均未发现 Telegram 插件实现与专用界面资源。独立签名包清单、发布者验签与载荷核对通过。未更新发布索引。

### T04.41 QQ Official 共享宿主接线与最终复核

- `settings.gradle.kts` 登记 `:plugins:qq-official`，App 与基础 APK 不依赖插件实现。宿主沿用通用账号策略、来源授权、会话路由、通知、暂停与停机态投影。主人私聊进入主会话，获准群消息进入群专属会话。模型被动回复使用同一授权入站的原始平台消息 ID；来源缺失、目标不符或上下文过期时拒绝发送，不降级为主动发送。已有权限的独立定时动作保留主动发送路径。通知在 runtime handle、route 和账号锁释放后构建与发送，stop/logout 复核当前安装与账号。
- 只有已通过宿主授权并核对同一个 QQ Official 群 inbox 的合成自提及会在模型视图中改写为可见机器人昵称，昵称缺失或等于 App ID 时使用不含 ID 的自身提及语义。原始 normalized message、结构化段和 route 完整保留，其他成员 Mention 不变。处理同时覆盖当前触发、被引用消息、获准进入历史的 CONTEXT_ONLY 和写入 USER history record 的文本，防止 ContextCompiler 在后续轮次回放原 App ID。Core 未增加平台分支。`QqOfficialModelMentionProjectionTest` 覆盖仅 @、带文字和其他成员、CONTEXT_ONLY 历史、非 QQ Official 与路由失配。`T04PlatformHostTest#qqOfficialAdmissionUsesObservedOwnerAndNeverSendsUnselectedBodiesToModel` 扩展为核对本轮模型输入及下一轮同群 USER history 不含 App ID、保留昵称/其他成员 Mention、仅 @ 输入非空且 raw inbox 仍保留原标记。
- `:app:testDebugUnitTest` 本轮 382/382 通过。`:plugins:qq-official:testDebugUnitTest` 65/65 通过，覆盖网络恢复状态门禁及故障处理。插件以完整 Alpha Debug 版本 `0.4.0-alpha.4.local.1-debug` 重签，固定发布者公钥 RSA/SHA-256 PKCS#1 验签通过。清单 publisher、plugin ID、Host API v2、ABI、入口、payload 大小与 SHA-256 均匹配。载荷含一个 DEX、QQ Official 入口及两份 `qqofficial/ui` 字符串资源，未发现其他插件命名空间实现。当前只声明 `qq_official_user_info` 的 `ACCOUNT_READ` 工具；群资料与群机器人状态工具已移除，`groupBotState` 仅保留内部主动资格核验。PRIVATE/GROUP 出站能力为 TEXT、IMAGE、AUDIO、VIDEO、FILE；真实 GROUP_AT 入站 Mention 保留，出站不声明 MENTION。自动化覆盖能力断言和出站 MENTION 拒绝。未更新线上目录或发布索引。
- normal App 和 AndroidTest 在 Alpha Debug 参数 `-PelymbotReleaseChannel=alpha -PelymbotAlphaVersionName=0.4.0-alpha.4.local.1 -PelymbotAlphaVersionCode=12` 下分别构建通过。normal 包名为 `com.elymbot.android.alpha.debug` 和 `.test`。qa41 使用 `-I app/src/androidTest/gradle/qq-official-qa.init.gradle` 构建到 `build/t04.41-qa41/app-build/`，包名为 `com.elymbot.android.alpha.debug.qa41` 和 `.qa41.test`。四包实际 versionName 为 `0.4.0-alpha.4.local.1-debug`，versionCode 为 12，均通过 APK 签名核对并匹配同一 Debug 证书。normal AndroidTest 首轮报告 3 处新增测试 nullable projection 读取，修为 `requireNotNull` 后重新编译和组装通过。当前对应的是隔离本地 Debug 候选，不能作为正式 Alpha.4 code 12 兼容证明。仪器测试未运行。
- W02 P01 任务图使用同组 Alpha 参数执行 `:plugins:qq-official:packagePluginDex --dry-run --offline --console=plain`，只列出 `:core` 和 `:plugins:qq-official` 的 Release AAR/DEX 依赖，没有 App 或其他插件任务。`plugins/qq-official/build.gradle.kts` 只使用 Core compile-only 加 OkHttp、ZXing 运行依赖，`gradle/plugin-dex.gradle.kts` 显式拒绝其他项目实现进入 runtime 或 compile 输入。DEX 输出局限在 QQ Official 模块 build 目录，签名脚本将归档放在本地 `build/outputs/elymbot-plugins/`。
- 已签离线插件包 manifest 核对 ID、publisher、version、Host API、ABI、入口和 payload 摘要，资源载荷含单一 DEX 和两份 QQ Official 字符串资源，固定发布者公钥验签成功。插件 manifest 不含 `minHostVersionCode` / `minHostVersionName`。正式目录的这两个值由单独签名的 release-index 插件条目提供。W10 本地受控夹具通过 `PluginPackageExpectation` 将候选交给实际 `PluginRuntimeManager`，不读取发行索引且不携带最低宿主字段。另在内存中用实际配对 App 与插件数据构造并比较了一份仅供本地离线核验的 Alpha Debug 候选记录，未生成或签署正式索引。

| 离线候选字段 | 实际核验值 |
| --- | --- |
| 候选性质 | 本地离线 QA 配对记录，不是发布索引 |
| 宿主频道 / 构建类型 | `alpha` / `debug` |
| 宿主包名 | `com.elymbot.android.alpha.debug.qa41` |
| 宿主版本名 / 版本代码 | `0.4.0-alpha.4.local.1-debug` / `12` |
| 插件 ID / 发布者 ID | `qq-official` / `elymbot` |
| 插件版本 / Host API | `0.4.0-alpha.4.local.1-debug` / `elymbot-plugin-api-v2` |
| ABI / 入口 | `arm64-v8a` / `com.elymbot.android.plugins.qqofficial.QqOfficialPluginEntrypoint` |
| 本地配对记录的 `minHostVersionName` / `minHostVersionCode` | `0.4.0-alpha.4.local.1-debug` / `12` |
| 签名插件包 SHA-256 | `60BAB4F8110AF3198CAA68AA9B64B52EAFDF08CB1C25960AAE0B2B8B77A6C6CA` |
| payload 大小 / SHA-256 | `2393947` bytes / `67642D015D95312B08F95FE648D7D05625A94C9DA13E86C7044DE7F8FE4329E6` |

- 该表是将同次实际 QA App 与实际签名插件配对产生的最低版本核验值，不代表或签署正式最低门槛。W10 插件直接装载构造仍由 package expectation 核验签名包字段。线上 Alpha.4 同为 versionCode 12，但没有本次 QQ Official 宿主接线，不适用这个本地 Debug 配对记录。
- 登录提示由宿主私有 `platform_runtime` preference 保存一个仅按 `qq-official` 与稳定安装 ID 键控的布尔值。真实 CONNECTED 状态通过当前账号/安装授权核验后才写入；手动 stop 保留；成功本地 logout 在 STOPPED、无账号及同安装检查通过后清除；仅成功卸载结果清理该插件的历史位。没有新增 Room 表、账号字段或凭据。`PlatformAccountUiState.hasPreviousLogin` 为只读提示，默认 false，不参与认证、权限或自动启动。自动化新增 `T04PlatformHostTest#qqOfficialPreviousLoginHintIsVerifiedScopedAndDoesNotChangePermissions`，覆盖未登录 false、同安装 service 重建/手动停止保留、新安装不继承、失败卸载保留、成功卸载清除及独立权限不变。`qqOfficialExplicitLogoutRetiresOwnerPermissionsAndAccountPause` 增加退出前后提示断言。新测试已随 normal/qa41 AndroidTest 编译和组装。此前隔离本地测试登录已正式退出，原测试候选重启前没有此成功登录位；没有为旧测试残留做迁移或从历史绑定推断。
- 最新已签插件对应的一次设备生命周期验证由设备代理完成：正式冷启动时页面仍显示“扫码登录”，点击后使用已有认证直接 CONNECTED，没有重新扫码；手动停止后显示“启动”，再次连接、停止和本地退出均通过。随后新宿主提示在 QA 配对构建上的合成冷启动回归由设备代理执行 2/2，通过，测试插件与隔离 App/Test 已卸载清理。真实账号未因文案变化重新扫码或操作，真实账号的新增提示行为未验证。两项来源上下文失效测试实测 `FAILED / INTERNAL / retryable=false`，投递、上下文调用与发送均为 0。未在本轮操作设备或执行 ADB。
- 本职责未操作设备或重启 App。未发布制品、未改索引、未创建 PR。

## T04.45 小黑盒模块登记与读取脚本

- 在 [settings.gradle.kts](../../../../settings.gradle.kts) 登记独立模块 `:plugins:heybox`，沿用现有 DEX 打包约定。模块登记和首批解析代码已独审。App 的 debug 运行依赖检查未匹配该模块，release 依赖报告也未列出该插件项目。
- `.\gradlew.bat --offline --no-daemon :plugins:heybox:testDebugUnitTest :plugins:heybox:packagePluginDex` 对应任务通过。插件 JVM 测试 15 项全部通过。独立归档包含有效 DEX 文件头，`heybox/read.js` 与模块源码摘要一致。此处只验证读取模块的构建及资源归档，完整独立签名、安装和平台入口另验。
- [插件管理器](../../../../app/src/main/kotlin/com/elymbot/android/runtime/pluginpackage/PluginRuntimeManager.kt)允许宿主在恢复完成后核对已安装插件的稳定身份，禁用时仍可定位应清理的网页目录，不授予执行权。`PluginInstalledInstallationIdTest` 通过恢复前、禁用、卸载和重开检查。新增 [独立安装仪器用例](../../../../app/src/androidTest/kotlin/com/elymbot/android/runtime/pluginpackage/SignedPluginIntegrationTest.kt) 使用设备实际支持的 ABI，核对测试签名、四个只读工具、双语页面名称、未登录拒绝和插件生命周期。独审后移除发送探测，`:app:compileDebugAndroidTestKotlin` 复编通过，设备执行另记。

### 2027-01-01 已启用平台的识别

- [插件管理状态](../../../../app/src/main/kotlin/com/elymbot/android/runtime/pluginpackage/AppHostManagementUiService.kt) 按当前安装身份核对活跃实例是否提供平台接口，将结果随已安装插件摘要传给界面。恢复中、失活及普通工具插件不会被动态标记。目录、安装记录和会话授权不变。
- 独审通过。`PluginUpdateAvailabilityTest` 6 项通过，覆盖普通插件的默认值及带有更新提示时平台标记的保留。配套入口判定见 [W09](W09-通用界面与交互-feedback.md)，设备现象见 [W15](W15-小黑盒接入-feedback.md)。
