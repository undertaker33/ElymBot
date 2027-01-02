# W10 · 集成与交付 Feedback

## 实际结果

2026-12-17，专职设备验证代理在魅族 20 Pro、Flyme、Android 16（API 36，arm64-v8a）上完成两轮隔离验证。每轮使用新建的完整次用户。两轮均为本地 Debug 0.3.0-debug（9），第二轮使用重新构建的应用与仪器包。未修改实现。

## 验证

使用 ADB 36.0.2。先记录原用户、用户数及应用版本，再执行以下命令。将 U 替换为新建用户的实际编号，CLASS 替换为表中的完整类名。测试根包为 `com.elymbot.android`，表中仅写相对类名。第二轮在测试前单独授予临时用户的应用通知权限，从启动器入口冷启动。

```text
adb shell pm create-user T04-Instrument
adb shell am switch-user -w U
adb install --user U -t app/build/outputs/apk/debug/app-debug.apk
adb install --user U -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant --user U com.elymbot.android.debug android.permission.POST_NOTIFICATIONS
adb shell am start --user U -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n com.elymbot.android.debug/com.elymbot.android.MainActivity
adb shell am instrument --user U -w -r -e class CLASS com.elymbot.android.debug.test/androidx.test.runner.AndroidJUnitRunner
```

| Checklist 项 | 方法或命令 | 环境及版本 | 实际结果与证据等级 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T04.26 | runtime.pluginpackage.PluginPackageStagerTest | 首轮 Debug 9 | 真机仪器 11/11，含兼容升级、旧签名数据隔离、真实 Dex 加载与恢复、停止失败保护。第二轮复用首轮结果 | app/src/androidTest/kotlin/com/elymbot/android/runtime/pluginpackage/PluginPackageStagerTest.kt |
| T04.27 | ToolPermissionsPageTest | 两轮 Debug 9 | 真机首轮 2/4，重跑 3/4，第 173 行未找到 Compose 层级未再出现。第二轮 3/4，settingsOpensToolsAndReturns 从旧版第 42 行超时变为第 44 行等待返回描述 10 秒超时 | app/src/androidTest/kotlin/com/elymbot/android/ToolPermissionsPageTest.kt |
| T04.27 | session.ToolPermissionHostIntegrationTest、session.FileToolSessionServiceIntegrationTest | 两轮 Debug 9 | 真机首轮 1/1、2/3，workspaceRechecksRealRoomBindingsAndOriginalTurn 第 125 行多个匹配项，重跑复现。第二轮 1/1、3/3 | app/src/androidTest/kotlin/com/elymbot/android/session/ |
| T04.27 | ScheduledTaskChatCardTest | 第二轮 Debug 9 | 真机 1/1，查看任务后返回主聊天 | app/src/androidTest/kotlin/com/elymbot/android/ScheduledTaskChatCardTest.kt |
| T04.27 | runtime.background.PlatformForegroundRejectionTest、runtime.background.PlatformForegroundServiceLifecycleTest、runtime.background.PlatformNotificationActivityRouteTest | 第二轮 Debug 9 | 真机 8/8，含启动被拒、前台服务生命周期、通知冷暖启动与无效路由 | app/src/androidTest/kotlin/com/elymbot/android/runtime/background/ |

第二轮合计 16/17。额外通过正式入口手动核对横屏语义，设置首屏的工具权限文字仅露出纵坐标 873–884 像素。上滑约 345 像素后点击进入，页面有「返回」和「基础内建工具」，点击返回回到设置。未观察到首次引导遮挡。自动点击是否受底栏裁剪影响仍待复验。

两轮均对两个临时包执行 `pm clear --user U` 和 `pm uninstall --user U`，切回并核对原用户后执行 `pm remove-user --wait U`。复查 `pm list users` 和 `pm list packages -u --show-versioncode com.elymbot`，用户数恢复为 2，临时用户及两个 Debug 包记录消失，原用户仍未安装应用，系统仅保留原有 Stable 4 和 Alpha 8 记录。

## T04.27 合成宿主测试构建

2026-12-17，新增 [T04PlatformHostTest](../../../../app/src/androidTest/kotlin/com/elymbot/android/session/T04PlatformHostTest.kt)，使用内存 Room、隔离历史目录、可观测模型网关和可控平台句柄，调用真实宿主入站、回复、设置与人工操作。覆盖身份与消息去重、主队列与独立会话、原路回复与回传、公开上下文切换、人工回复和失败重试及未知结果、暂停恢复、社区续问与群历史。平台句柄和模型响应为合成输入。

设置当前构建进程的 `ANDROID_HOME` 后，执行以下离线命令均成功。首次未设置 SDK 路径的构建未启动编译，设置后重跑成功。

```text
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest --offline
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline
```

第二次构建包含完整的六项仪器测试及正式回复目标授权回调。以上结果证明构建和 JVM 测试完成。六项仪器测试的实际运行结果由设备验证执行人另行记录，暂不勾选 Checklist。

## 限制与待验

设备证据仅覆盖上述受控场景。未使用真实账号或对外发送，未验证整套独立插件装卸及平台端到端联验。权限页自动测试仍有一项失败。T04.26、T04.27 均未据此勾选。

## 独立审查（2026-12-17）

对照 262c182 后的身份注入改动：正式 Application 未注入测试访问实现，当前生产路径仍由 PluginRuntimeManager 核验；测试直接经过宿主入站、Room 与 Agent，身份和模型响应使用合成对象，不能证明签名插件装配或真实平台。当前测试 fixture 未注入正式回复目标提供者，而默认目标仅为 App，平台发送断言须修正装配并执行后才能计证据。本次未运行构建或设备测试。

01–07 已有分项证据与勾选；08–15 仍需完成宿主级身份、触发、队列、回执及公开权限联验。16–20 需正式插件加载、授权与任务监控故障恢复证据；21–25 需完成设备、诊断和界面操作证据；26–27 需整套制品隔离装卸及端到端通过。上述为基座未完成项，真实平台账号、网络、登录与用户结论留各平台轮记录；A13 完整跨平台场景留 50。不得以当前测试源码或设备部分通过替代通过结果。

## 基座临时 Alpha Debug 制品核验

- 源码基线为 `262c182359cafb4924abaf55af31832e905fd18e`，独立验收树处于分离 HEAD。工作区含临时目录接线、插件目录资产与验收脚本。未修改正式信任根。此记录仅覆盖该基座候选。
- 定时和联网分别通过各自的 `package-plugin.ps1 -Offline` 构建签名包，版本均为 `0.3.0-t04.1`。宿主版本比较支持该语义版本，版本高于线上定时历史版本；线上联网尚无条目。
- App 使用 `:app:assembleDebug -PelymbotReleaseChannel=alpha -PelymbotAlphaBaseVersionName=0.4.0 -PelymbotAlphaSequence=1 -PelymbotAlphaVersionCode=9 --offline --console=plain` 构建成功。首次未引用 Gradle 属性参数导致版本校验失败，按 PowerShell 命令约定加引号后通过。
- `aapt` 实测包名 `com.elymbot.android.alpha.debug`，版本 `0.4.0-alpha.1-debug`，代码 `9`。APK SHA-256 为 `FE3DAF97682F871742257C95D39320DD855066A918A38202DCDC8A06DB699C3D`。`apksigner verify` 通过，Android Debug 证书 SHA-256 为 `77D9E4AD129D8792D44B30CCB1D06A534633D8E568F6E99537230E44B6ACDC52`。
- Manifest 频道为 `alpha`。APK 根 DER 与仓库基线逐字节一致，SHA-256 为 `CE097AC1F107E93D5D2F899376171C70F29A59AB60500924278B0358B1A871A2`。GitHub 公开索引根签名通过，Alpha App 为 `0.3.0-alpha.3`，代码 `8`，目录仅含 QQ 与定时历史版本，均为 API v1。未更新线上索引。
- 扫描 APK 中全部 DEX 的定义类，共 23,181 个，插件实现命名空间和 jsoup 定义类均为零。Debug 资产内只有本次预置目录及两份独立签名插件包。通用宿主原有 PRoot 原生库仍在 App 中。
- 两包均为 `elymbot` 发布者、`elymbot-plugin-api-v2`、`arm64-v8a`。RSA 签名与载荷 SHA-256 复核通过。定时入口 `com.elymbot.android.plugins.tasks.ScheduledTasksPluginEntrypoint`，269,699 字节，包 SHA-256 `D918393910A7FF76ED389333074A50045C9DC70E166C1BED48EA10C7454DA442`。联网入口 `com.elymbot.android.plugins.web.WebPluginEntrypoint`，1,863,009 字节，包 SHA-256 `2E7CC1DE999B3C0DBB9974955CBD4EB4572ADEAE438240A1EF72260DDE8A3895`。

## 限制与后续验证

- 预置目录仅在 Alpha Debug 读取。插件由用户在插件页安装，使用现有宿主安装、验签、启停与卸载流程。停用和卸载后的重启行为、设备安装与真实服务效果仍需设备验收。
- 本次仅完成构建与静态核验。设备临时用户隔离和清理由设备负责人执行。临时密钥与预置接线须在验收结束后清理，制品不得公开发布。

## 第三轮 · T04.26、T04.27 隔离设备验证

2026-12-17，沿用前述魅族、ADB 和命令，在全新完整次用户验证。用户本轮要求每次新建魅族临时用户后先关闭自动旋转并确认竖屏。本轮收到要求时首组仪器已结束，立即核实临时用户名称和实际编号 U，仅对该用户执行 `settings --user U put system accelerometer_rotation 0` 和 `settings --user U put system user_rotation 0`，读回均为 0，窗口为 ROTATION_0。未改原用户及全局设置。

- 主树 Debug 9，`session.T04PlatformHostTest` 5/6，communityContinuationAndGroupHistoryStayInsideTheirScope 第 239 行收到 UNAUTHORIZED_ROUTE。ToolPermissionsPageTest、ManualReplySheetTest、ScheduledTaskChatCardTest 合计 6/6，第二轮设置入口超时本轮未复现。
- 仅用 `run-as com.elymbot.android.debug --user U` 写入该用户应用私有 cache/t04-scheduled-probe 下的 scheduled-tasks-probe.elymbot-plugin 和 probe-publisher-public.der，分别来自上述定时签名包及其发布公钥。写入后逐一核对 SHA-256 与源文件一致。前述仪器命令增加 `-e t04ScheduleProbe true`，运行 `session.T04ScheduleMonitorIntegrationTest` 3/3，覆盖轮询与部分失败、手动提醒与定时唤醒分离、显式目标及手动完成后恢复历史。随后清除 Debug 数据。
- 预置 Alpha Debug 的 APK 摘要与上节一致。仅为该临时用户安装，从 MAIN/LAUNCHER 冷启成功。在插件发现页分别进入定时任务和 web 详情并安装，版本均为 0.3.0-t04.1，均自动启用。设置 → 工具权限显示 ScheduledTasks、web_fetch、web_search、web_extract 均为插件可用、默认允许。web 详情显示 tavily key 未配置。未验证真实联网、搜索与提取调用。
- 新建临时人格，打开空白主聊天，从聊天菜单进入定时任务页，依次点击运行中、已暂停、依赖缺失、已完成筛选，均为空列表。未验证四类真实记录及历史操作。平台页显示暂无平台，后台运行与权限显示无活动平台，可见后台唤醒锁开关。无平台组合，未验证设备并发建议与手动覆盖。
- 两插件分别停用，按临时用户强停并重新冷启，已安装列表仍显示两者停用，工具权限中四项同步显示插件已停用。逐一卸载后再次冷启，已安装列表显示暂无插件，原人格聊天仍能打开，菜单不再有定时任务。未使用真实账号、密钥或对外发送。未验证两插件原位升级、带历史的聊天保留及真实平台，不能据此关闭 T04.26 或 T04.27。

## 第四轮 · T04.27 宿主回归

同一临时用户清除并卸载第三轮全部三个包，重新安装更新后的主树 Debug 9 及测试包。按上述仪器命令跑 `session.T04PlatformHostTest`，首次及清空应用数据后重跑均为 5/7。第三轮第 239 行拒绝未复现，communityContinuationAndGroupHistoryStayInsideTheirScope 在第 276 行断言共享群历史未进入触发请求。manualTakeoverCancelsOnlyUnsentSegments 两次等待 15000 毫秒超时，异常未输出业务行号。证据对应 app/src/androidTest/kotlin/com/elymbot/android/session/T04PlatformHostTest.kt。保留失败结论，等待修复复验。

第三、四轮结束已清除测试应用数据并卸载临时包，切回原用户，等待删除本次临时用户成功。用户总数恢复为 2，临时用户、两个 Debug 包及 Alpha Debug 记录均消失。原用户仍未安装 ElymBot，系统仅保留原有 Stable 4、Alpha 8 记录。没有完整满足的新 Checklist 项。

## 第五轮 · T04.27 宿主、工具配置与空平台页复验

2026-12-17，魅族 20 Pro、Flyme Android 16。新建完整次用户后先核对其身份，仅对临时用户执行第三轮的两条旋转设置命令。切换后两项读回均为 0，窗口 ROTATION_0，再安装主树 Debug 9 与仪器包（SHA-256 前 12 位分别为 A620CB71AC00、CE01CC888827）。沿用首节分用户仪器命令，以下类相对 com.elymbot.android。

- `session.T04PlatformHostTest` 真机合成平台 7/7，第四轮群历史断言和人工接管超时均未复现。覆盖身份去重、公开请求隔离及本地回复、人工代回复、按会话暂停与恢复、社区续问和群历史、主会话排队、多段回复接管。
- `runtime.pluginpackage.PluginPackageStagerTest#configurationReadinessIsScopedToTheActiveInstanceAndEachDeclaration` 和 `QqPlatformUiTest#emptyPlatformListAllowsPerformanceChangesWithoutLaunchControls` 合计 2/2，确认配置按活动实例和声明区分、空平台列表可调性能且不显示启动控件。未使用真实账号、真实 Key 或外部收发。该仪器包未包含联网探针。
- 对照 T04.08，已验证伪 @、同人续问、重复通知、他人接楼拒绝、独立触发和群历史隔离与共享。该轮未直接断言未触发群消息的 CONTEXT_ONLY 持久化和旁观、补拉均不触发。T04.09–15 仍缺完整计时与重连、换号和重装、跨来源控制、外发中断与回退、回传时序、同名工具授权和三轮材料收紧组合证据。本轮不单独勾选这些项目。
- 两包均清除数据及卸载成功，已切回原用户并等待删除临时用户完成。核对用户数恢复为 2，测试用户和 Debug 包记录消失，原用户无 ElymBot，系统仍仅保留 Stable 4 与 Alpha 8 记录。

## 基座清单独立验收（2026-12-17）

- T04.08：W03 的 PlatformAdmissionPolicyTest JVM 已覆盖获准未触发群消息 CONTEXT_ONLY、伪 @、补拉与旁观拒绝；第五轮 T04PlatformHostTest 7/7 覆盖真实 @、同人续问、第三人接楼拒绝及独立触发、重复通知与群历史隔离。合并证据满足本项，已勾选。
- T04.09：W03 时钟合成测试覆盖首条计时、并行、跨午夜、Bot 和独立任务；第五轮覆盖人工截断及恢复。自定义暂停、重启和重连的完整宿主链证据未定位，保持未勾。
- T04.10–13：第五轮提供主会话、公开隔离、队列、人工接管及未知/失败的部分宿主证据；换号重装、并发控制及续接、发送前后中断与回执时序仍需按各项补验。
- T04.14–15：W05 的来源、存储、工作区与设备测试提供部分证据；同名工具替换与撤权、受限→完整→收紧三轮真实模型请求和旧结果回读仍待联验。
- T04.16–17：W06 的签名实包、无 Key 公开读取和真实 Tavily 搜索提取与受控错误覆盖部分要求；正式宿主加载、配置及逐项撤权联验待执行。新 T04WebHostIntegrationTest 静态检查覆盖这些关键路径并防真实网络调用，尚无执行结果。
- T04.18–20：W07 29 项 JVM 与第三轮签名定时插件 3/3 合成宿主设备证据覆盖部分状态、去重、回执和授权；面板/对话重启、自然唤醒及故障恢复等原文组合未全覆盖。
- T04.21–22：W08 JVM 和 W10 前台/通知设备测试为部分证据；多实例故障隔离与设备不同组合的后台存活、响应和异常尚无对应实测。
- T04.23–25：W09 双语静态检查、第三轮及第五轮页面设备测试覆盖部分入口；账号设置、人工失败/未知及四态数据与无障碍等原文组合未完整覆盖。
- T04.26–27：W10 已验证签名安装、停用卸载与部分宿主链，但两插件原位升级、带历史保留、整合链故障恢复仍待完成。

T04.27 放行前最小验证：以已构建制品和合成源补齐 08–25 中与基座相关的缺口，尤其来源/授权三轮、人工与自动回执及恢复、正式插件配置撤权、监控故障与自然唤醒，并完成 26 的两插件升级及保留数据、清理及独立审核。真实 QQ 登录、收发、回传和平台自身约束属于 W11 的 28–31；其他平台与跨平台 A13 在对应轮次，不以缺少这些真实账号证据替代基座合成验收。以上为证据核对，未运行测试或操作设备。

## W10 本轮补充 · 基座插件升级候选

- 基座源码为 `32fe06bc155edf5359577d12a0eac4ce35d10af2`，独立验收树含临时预置接线。旧版插件来自 `262c182` 的独立签名包，新版从本轮基座提交通过各自 `package-plugin.ps1 -Offline` 构建。两版均使用同一临时发布者公钥。
- `:app:assembleDebug -PelymbotReleaseChannel=alpha -PelymbotAlphaBaseVersionName=0.4.0 -PelymbotAlphaSequence=1 -PelymbotAlphaVersionCode=9 --offline --console=plain` 构建成功。`aapt` 核对 `com.elymbot.android.alpha.debug`、`0.4.0-alpha.1-debug`、代码 `9`。`apksigner verify` 通过，Debug 证书 SHA-256 `77D9E4AD129D8792D44B30CCB1D06A534633D8E568F6E99537230E44B6ACDC52`。APK SHA-256 `6095BA750B89E3C46796D7ED3AC7788CD204D0B9CD31D60D3D1FA895CCB01B6A`。
- Manifest 频道为 `alpha`，根 DER 与源码一致，SHA-256 `CE097AC1F107E93D5D2F899376171C70F29A59AB60500924278B0358B1A871A2`。APK 内四份签名包与原文件逐字节一致。DEX 共 23,188 个定义类，插件命名空间和 jsoup 定义类均为零。
- 两款插件的 `0.3.0-t04.1` 与 `0.3.0-t04.2` 均核对发布者 `elymbot`、Host API `elymbot-plugin-api-v2`、ABI `arm64-v8a` 和入口，四份 RSA 签名及载荷摘要全部通过。定时旧版 SHA-256 `D918393910A7FF76ED389333074A50045C9DC70E166C1BED48EA10C7454DA442`，新版 `C38D04ED4369538397F95E06AED752DE91394D4E554CB9709CBFBF04FD5943E8`。联网旧版 `2E7CC1DE999B3C0DBB9974955CBD4EB4572ADEAE438240A1EF72260DDE8A3895`，新版 `8054195981C25B42BCF480EA62ACBA0C81B53368F08EB33B3C5AD2AD6A8D3C4D`。
- 本轮仅完成构建和静态核验。设备需在临时用户中选择旧版安装、写入数据，再选择新版更新并核对数据保留。真实启停、更新及数据保留结果由设备负责人补录。

## 第六轮 · T04.16、T04.17、T04.26 真机联验

2026-12-17，沿用第五轮设备与隔离流程。创建临时用户后仅为该用户关闭自动旋转并指定竖屏，两项回读均为 0，窗口 ROTATION_0。测试未访问真实账号、凭据或发送真实外部消息。

### 联网工具

- 主树 Debug 9 摘要前缀 A620CB71AC00。用第三轮的分用户 run-as 方法仅将 web 0.3.0-t04.1 签名包和发布公钥写入目标应用私有 cache/t04-web-probe 下的 web-probe.elymbot-plugin、probe-publisher-public.der，逐项比对 SHA-256。前述分用户仪器命令使用 `-e t04WebProbe true -e class com.elymbot.android.runtime.pluginpackage.T04WebHostIntegrationTest`，仅用夹具配置和模型。
- 首次仪器包摘要前缀 5218C0D20E6B，1 项运行、1 项失败、未跳过。第 188 行期望 COMPLETED，实际 FAILED。清除测试数据并用 16C69604712D 复验，仍为 1 项运行、1 项失败、未跳过。已通过前面的无配置、模拟配置、按项撤权、清除配置及重新安装断言，末尾第 207 行通知次数期望 0，实际 1。保留失败，待修正复验。
- 对照 W06 的无 Key 公开 HTTPS 读取、受控响应及服务实查证据，本轮补足签名包设备安装、无 Key 界面和部分宿主查询证据。未直接验证设备公开网页正文定位和读取超时，宿主联验仍失败，T04.16 和 T04.17 暂不勾选。

### 插件升级与数据隔离

- 安装上文旧版预置 Alpha Debug，从 MAIN/LAUNCHER 冷启，此时尚未安装插件。新建临时人格并打开主聊天，在无模型配置下保存一条本地测试消息及缺少模型的失败回执。通过插件页分别安装定时和 web 0.3.0-t04.1，已安装页两者均启用。正式任务页创建单次任务，显示运行中，手动暂停。
- 核对上述升级候选 APK 摘要一致，使用 `adb install --user U -t -r` 覆盖宿主。冷启后两个插件各自显示可更新，在各自详情点更新，已安装列表均为 0.3.0-t04.2 且已启用。原任务仍为已暂停，提示词、计划均保留。点击标记完成显示已完成及用户已结束。重新启用并保存后显示运行中和新的下次执行时间，随即再次暂停。没有实际触发外发或自然唤醒。
- 未配置联网 Key 时，工具权限页 web_fetch 显示插件可用与默认允许，web_search、web_extract 显示前置条件未满足。ScheduledTasks 也显示前置条件未满足。总控复核定位为缺少 v2 工具声明导致配置就绪检查拒绝。时间感知是额外调用条件。任务管理页可操作，不能据此认定模型能调用定时工具。
- 空平台页可进入性能建议，首次估算中档、8 核、可用 3838 MiB，在线权重、并行会话及模型请求建议分别为 3、3、2。将权重改为 4 保存，重开仍为 4。未验证多平台组合与真实负载。
- 逐一停用并卸载新版 web 与定时插件，原聊天仍保留本地消息及失败回执，工具权限页四项均显示插件未安装。依赖图及定时工具声明修正仍待核验，T04.26 保持待验。
- 已分别清除三包数据并卸载，切回原用户、等待删除临时用户成功。复查用户总数 2，无测试用户和临时包，原用户未安装 ElymBot，系统仅保留 Stable 4、Alpha 8 记录。

### 纯净依赖与第三版定时声明核验

- 在 `a2ac872` 独立树执行 `:app:dependencies --configuration debugRuntimeClasspath :core:dependencies --configuration runtimeClasspath --offline --console=plain` 成功。App 图仅引用 Core，Core 图无插件项目。两图均无 `:plugins:`、jsoup、commons-compress、xz、ZXing 或未解析依赖。App、Core 和版本目录等构建配置与主树一致。
- 只读核对主树未预置 Debug APK，包名 `com.elymbot.android.debug`，版本 `0.3.0-debug`，代码 `9`，Debug 签名通过，SHA-256 `A620CB71AC00EE9E9C0D5D2A1D33175BA8C95A9F528B24445FA3626C0BF083D5`。APK 无验收目录和签名插件包，23,182 个 DEX 定义类中插件命名空间与 jsoup 均为零。根 DER 摘要 `CE097AC1F107E93D5D2F899376171C70F29A59AB60500924278B0358B1A871A2` 与源码一致。基础聊天无需插件类的静态边界通过，实际聊天另见设备记录。
- 定时与联网 `0.3.0-t04.3` 分别离线签名构建，均为 `elymbot`、Host API v2、`arm64-v8a`，RSA 签名和载荷摘要通过。定时包 SHA-256 `58C3FC5AB440DEB26C6F2C70610B9C7A4B915055E12BDAD8AD85129BB2B7B200`，联网包 `5A20FB0B880679FE3D3857D02DE39C78607F02EED8605783447124DE4D01CF62`。定时包实际 DEX 的 `ScheduledTasksPluginHandleImpl` 存在 `getToolDeclarations`，并含 `elymbot.scheduled-tasks` 与 `PluginToolDeclaration`。运行时就绪与工具权限仍待设备验证。
- Alpha Debug 预置候选 `0.4.0-alpha.1-debug`、代码 `9`、包名 `com.elymbot.android.alpha.debug` 构建成功，SHA-256 `6394665A044D1A30612DC2A27F42F55DF4C7076DC1FB3950A6F2D91BD7C1F320`。APK 签名通过，根 DER 未变，内置 .2/.3 四包与原件一致。DEX 插件命名空间与 jsoup 定义为零。相同参数的仪器 APK 签名一致，SHA-256 `E1642ABE50B0490DE119B0F4605BD003B1833FBC8B89283D515D0ED114A6E58C`，包含 `ScheduledTaskNaturalWakeTest`。
- T04.26 保持待验，需用定时 .3 实包核对工具就绪及自然唤醒，设备验证由设备负责人记录。

## 第七轮 · T04.16、T04.17、T04.26、T04.27 真机复验

2026-12-17，魅族 20 Pro、Android 16，按第五轮方式创建临时用户，先关闭该用户的自动旋转，两项均回读 0，切换后核实 ROTATION_0。主树 Debug 9 与仪器 APK 摘要前缀分别为 A620CB71AC00、2CD55E456577。沿用首节分用户仪器命令，类名相对 com.elymbot.android。

- `session.T04PlatformHostTest` 首次 8/10，新增换号重装、重启补拉、早到回传与未知投递场景通过。communityContinuationAndGroupHistoryStayInsideTheirScope 和 publicRequestsExcludePrivateHistoryAndAppRepliesStayLocal 在 Fixture.awaitStage 第 585 行等待超时。清空应用数据后单独重跑这两项 2/2。保留整组首次超时，未证明连续稳定。
- `T04PlatformUiTest` 6/6，含公开确认、账号类型切换、代回复拒绝和未知结果、四态及重新启用保留失败历史、中英文估算。session 下 OutboundRestartConsistencyTest、PlatformDeliveryLockOrderTest、ScheduledTaskOwnerAuthorizationTest 合计 6/6。均为隔离夹具，未登录真实平台或对外发送。
- 按第六轮相同方式注入 web 0.3.0-t04.1 签名包和发布公钥，逐件核对摘要。相同 t04WebProbe 命令执行 1/1，未跳过。测试调整为等待核实回复投递事件的来源、状态、会话和正文，检查假配置未进入通知。含 11 步合成模型请求、按工具撤权和旧安装隔离。上轮第 207 行通知断言已复验。本轮未调用真实搜索、提取服务，受控超时及 W06 综合结论另记。
- 按第三轮方式在临时用户私有缓存注入定时 0.3.0-t04.3 和相同公钥，比对摘要。使用 `-e t04ScheduleVersion 0.3.0-t04.3 -e t04ScheduleProbe true` 跑 `session.T04ScheduleMonitorIntegrationTest`，3/3 未跳过。NoChange 合成结果下待运行请求为空，覆盖信号、轮询、部分失败及手动恢复，不等同于系统自然唤醒。之后清除主树 Debug 数据。

### T04.26 安装与升级复核

核对本节前述第三版预置候选 SHA-256 一致。在新用户仅安装宿主，MAIN/LAUNCHER 冷启，创建临时人格并打开主聊天。未配置模型，保存本地消息及未配置模型的失败回执。分别从插件详情选择定时与联网 0.3.0-t04.2 安装，再各自选择 0.3.0-t04.3 更新。定时旧版创建并暂停的单次任务在升级后保留名称、提示词、计划和暂停状态。工具权限页中 ScheduledTasks 和 web_fetch 均为插件可用、默认允许，web_search 与 web_extract 因未配置 Key 显示前置条件未满足。第六轮定时声明缺失现象已消失。两插件逐一停用并卸载，四项工具全部显示插件未安装。原人格、聊天文本及失败回执保留。结合前述纯净依赖图、基础 APK 和签名制品核验，T04.26 安装集成项通过。实际调度及模型运行单列。

### 普通单次计划的自然调度与手动对照

- 使用定时 0.3.0-t04.3 正式入口创建仅限本地主会话、无外发目标的一次性任务，设备时区 Asia/Shanghai，计划 16:40。按 Home 退后台，系统 JobScheduler 可见 WorkManager 任务且最短延迟约 53 秒。通过 `adb shell cmd jobscheduler get-job-state -u U com.elymbot.android.alpha.debug JOB_ID` 只读观察该任务。到 16:51:14 仍为 ready，dumpsys 显示未进入 pending 或 active，未观察到自然执行。观察期间未强制触发、未拉起应用。
- 观察结束后将应用恢复前台，才看到 16:51 的已排队记录，计划时间为 16:40。另在原暂停任务点击立即运行，记录为手动触发、已排队。两者均未取得最终模型结果或明确的缺少模型失败状态。未使用真实模型或回环模型，不将回前台或手动操作计作自然唤醒。自然唤醒未通过。

### T04.27 宿主整组增补与清理

- 清除主树 Debug 数据，更新至应用摘要前缀 1BF42603426B、仪器包 578061F353BA。整组 `session.T04PlatformHostTest` 11/13，原 10 项及新增 backfillCannotAnswerPrivateQuestionAndRetriesKeepTheirOriginalTargets 通过。
- privateQuestionRejectsOtherSourcesAsAnswers 第 514 行进入，Fixture.awaitStage 第 729 行抛出 AssertionError，阶段为 `Timed out waiting for private question waiting`。sameMessageIdInTwoThreadsKeepsSeparateTargetsAndLateEchoes 第 474 行进入，第 506 行断言预期 3、实际 4。两项均为仪器失败，未跳过。未满足整包自测放行条件，T04.27 保持待验。
- 已清除三个临时包数据并逐一卸载，切回原用户，等待删除本轮临时用户完成。复核用户数恢复为 2，临时用户和临时包记录均消失，原用户未安装 ElymBot，系统仅保留原有 Stable 4 和 Alpha 8 包记录。

## 第八轮 · T04.09–13 宿主与界面定向复验

2026-12-17，魅族 20 Pro、Flyme Android 16。新建完整次用户，先核实身份并仅在该用户关闭自动旋转、指定竖屏，切入后两项读回 0、窗口 ROTATION_0。主树 Debug 及仪器包 SHA-256 前缀分别为 836A6F4EEFEE、CBDCF006A0EE。沿用首节带用户参数的安装与仪器命令，以下类名相对 com.elymbot.android。仅使用合成平台、模型和本地测试数据。

- `session.T04PlatformHostTest` 整组 13/13。第七轮 privateQuestionRejectsOtherSourcesAsAnswers 及 sameMessageIdInTwoThreadsKeepsSeparateTargetsAndLateEchoes 两项失败均通过整组复验。
- `session.RoomJsonlPositionLedgerTest#askUserDeliveryCapabilityIsScopedToTheExactInitiator` 1/1。该方法覆盖 askUserScopedReplySubmitter 的发起者能力范围，未运行该类其他方法。
- `T04EntryFlowUiTest` 3/4。平台选择与插件详情策略回读、主聊天取消后普通文本仍本地发送、英文重开任务与失败记录通过。externalChatAllowsManualDeliveryWithoutOrdinaryComposer 第 101 行调用 chat，第 157 行 assertExists 期望唯一「人工代回复」节点，实际匹配两个。已通过前一行草稿检查，未执行后续普通输入框、菜单和回调次数断言。设备 Awake、ROTATION_0，清除应用数据并单独复测该方法仍复现，证据定位为语义匹配歧义，不能推断发生了重复投递。

### 验收映射

| 项目 | 本轮与已有证据 | 尚需区分的范围 |
| --- | --- | --- |
| T04.09 | W03 计时及跨午夜 JVM 测试，宿主验证暂停跨服务重启、恢复不补答、人工接管取消未发段及补拉不触发 | 本轮没有真实平台重连 |
| T04.10 | 安装与账号切换、人格绑定、同号双讨论串和目标隔离均通过，晚到回传与重放未增加模型请求和发送 | 使用合成身份 |
| T04.11 | 主队列等待期间其他会话可推进，第三人、公开积压及群补拉不能回答私人问题，原本人回答恢复请求，定向用例核实精确发起者能力 | 本人回答与显式继续指令分别取证 |
| T04.12 | 两个目标重试保持原目标，未知结果禁止重发，普通 App 回复留在本地。第七轮另验外发重启、送达只投影一次及锁顺序 | 未执行真实平台网络中断 |
| T04.13 | 宿主覆盖人工代回复不调用模型、确认失败才可重试、早到与未知回传。主聊天取消后发送本地文本通过 | 双讨论串晚到去重不能单独证明所有人工回传时序，外部聊天入口断言待修复 |

测试结束已分别清除和卸载两个包，切回原用户，等待删除临时用户成功。复查用户数为 2，测试用户及 Debug 包记录消失，原用户未安装 ElymBot，系统仍仅保留 Stable 4 与 Alpha 8 记录。

## 第九轮 · 宿主与正式界面入口复验

2026-12-17，魅族 20 Pro、Flyme Android 16。新建完整次用户，先仅在该用户关闭自动旋转并指定竖屏，切入核实两项读回 0、窗口 ROTATION_0。主树 Debug 包 SHA-256 前缀 836A6F4EEFEE，仪器包 3927E8BB4B05。按首节分用户命令安装一次，逐类运行，以下类相对 com.elymbot.android。合计 28/28，无失败或跳过。

| 验收映射 | 仪器类 | 实测结果 |
| --- | --- | --- |
| T04.13、23–25 | T04EntryFlowUiTest | 4/4。按不可点击的作者标签定位人工代回复，第八轮双节点歧义消除。外部聊天手动发送、无普通输入框和编辑菜单、主聊天取消后普通输入留在本地、平台选择及详情策略回读、英文重新打开任务保留原失败记录通过。 |
| T04.22–25 | T04PlatformUiTest | 6/6。公开身份确认、账号类型与名单、拒绝保留草稿及未知结果禁止重发、四态与完成任务重新启用、中英文估算通过。 |
| T04.13、24 | ManualReplySheetTest | 1/1。切换目标阻止发送，被拒草稿仍绑定原目标。 |
| T04.14、23 | ToolPermissionsPageTest | 4/4。设置正式入口进入工具权限并返回、文件来源限制、账号隔离、插件只读及保存失败状态通过。 |
| T04.09–13 | session.T04PlatformHostTest | 13/13。连续第八、九轮在两个新建临时用户中整组通过。第七轮的私人问答等待超时和同号双讨论串晚到回传计数异常均未再现。 |

以上为真机隔离仪器证据，使用合成身份与受控回调，未接入真实账号、模型或外部投递。不能据此推断真实平台长期稳定性。清除两包数据并分别卸载，切回原用户并等待临时用户删除成功。复核用户数恢复为 2，无临时用户及 Debug 包记录，原用户未安装 ElymBot，系统仅保留原有 Stable 4、Alpha 8 记录。

## 基座放行独立复审补充（2026-12-17）

- 静态核对主动外发：ToolRuntimeAccess 为只读运行事实接口，生产仍使用 PluginRuntimeManager；目标与正文经 Core 解析并交宿主核验，确认后复查来源、安装、账号、能力和权限。确认项按唯一 ID 单次完成，界面取消与到期拒绝。此前调用参数不匹配已修正。本次未执行测试。
- 新增 PlatformActionPolicyChainTest 使用真实 Core 和 App policy、合成运行事实及确认回调覆盖发现后撤权、换号、替换和目标变化；它不等同 ElymBotSessionService 真实确认闭环。新增 UI 测试覆盖取消、过期及会话隔离，仍需执行。T04.14 的同名工具来源冲突与执行前授权、T04.15 的三轮实际模型输入及旧结果隔离，须结合有效测试结果再判。
- W11 前须完成当前范围的构建与定向回归，补验上述基座授权闭环、现有未完成的宿主/任务/界面故障路径及 T04.27 集成清理；不得把测试源码计为通过。此前自然唤醒在该设备未成功，应保留真实结果和主动触发对照，不以另一 ROM 成功作为额外条件。
- W08 基座可用固定资源和合成实例验证推荐、并发隔离及诊断，真实 NapCat 在线后的存活与响应留 W11；多个真实平台并行负载留相应平台接入轮，不作为开始 W11 的前提。真实账号收发与用户结论同样按对应平台轮记录。

## 第十轮 · T04.09、11、13 补充验收

2026-12-17，魅族 20 Pro、Flyme Android 16。新建完整次用户，先仅对该用户关闭自动旋转并指定竖屏，切入后核实两项为 0、窗口 ROTATION_0。主树 Debug 应用及仪器包 SHA-256 前缀分别为 28CB7F9D05D4、AE6262A83673。沿用首节分用户仪器命令，类相对 com.elymbot.android。仅用合成账号、模型和平台回调，无真实登录和外发。

- `session.T04PlatformHostTest` 14/15，`T04PlatformActionUiTest` 2/2，`ToolPermissionsPageTest` 4/4。合计 20/21。审批与可见会话及内容绑定，取消或过期未批准下一项操作。
- T04.15 关联的 historyToolCannotReadPrivateMaterialFromPublicOrOtherActor 第 655 行进入，第 688 行断言失败，受限历史调用结果未匹配测试期望的两种英文拒绝文本。清空应用数据后仅重跑该方法，仍失败。后续材料标记及再收紧断言未执行，不能据此判断材料是否泄露。未记录实际工具返回正文。
- **T04.09 通过。** 合并 W03 的 PlatformHostingPolicyTest 时钟及策略证据，12:00 首条、12:08 追加沿用 12:10 截止，另一会话独立，覆盖跨午夜、Bot 默认继续及独立委托。本轮 pauseSurvivesServiceRestartAndBackfillDoesNotTrigger 使用自定义 120 秒暂停，模拟断开时拒绝输入，恢复连接并重启服务后暂停持续，补拉及恢复不补答，新消息可推进。manualTakeoverCancelsOnlyUnsentSegments 等验证共享人工接管只取消待发段，其他会话独立。
- **T04.11 通过。** 合并第八、九轮队列和精确发起者能力证据。本轮 onlyBoundOwnerCanContinuePausedAppTurn 验证旁人不能继续、已绑定本人私聊发送「继续」可恢复、重复控制不另起轮次。主会话串行，其他会话继续推进。privateQuestionRejectsOtherSourcesAsAnswers 和 backfillCannotAnswerPrivateQuestionAndRetriesKeepTheirOriginalTargets 核对公开积压、第三人及群补拉不能代答或混入私人问答。
- **T04.13 保持待验。** manualReplyHasNoModelAndOnlyConfirmedFailureCanBeRetried 覆盖零模型、已知失败按原目标重试、未知不可重试、错误或失效目标不外发。第九轮验证取消后普通输入留在本地。本轮早到及双讨论串迟到、重复回传来自自动回复。尚缺人工回复直接注入早到、迟到及重复回传，确认后仅记一次并核实发送后普通输入目标的组合证据。

已清除两个临时包数据并卸载，切回原用户、等待删除临时用户成功。复核用户数恢复为 2，临时用户与 Debug 包记录消失，原用户未安装 ElymBot，系统仅保留原有 Stable 4、Alpha 8 记录。

## 第十一轮 · T04.13、T04.15 宿主验收

2026-12-17，魅族 20 Pro、Flyme Android 16。新建完整次用户，先仅对其关闭自动旋转并指定竖屏，切入后核实两项为 0、窗口 ROTATION_0。主树 Debug 应用与仪器 APK 摘要前缀分别为 77C02E11281A、544E614FE370。按首节分用户仪器命令运行 `com.elymbot.android.session.T04PlatformHostTest` 17/17、`com.elymbot.android.T04PlatformActionUiTest` 2/2，合计 19/19，零跳过。使用真实宿主、权限存储和隔离数据库，平台及模型为合成实现。未使用真实账号或外发。

- **T04.13 通过。** manualEchoBeforeAndAfterReceiptProjectsOnlyOnce 从人工回复入口发起，确认前的回传被拒绝，确认后两次回传均去重。不同会话、账号和安装实例的回传被拒，模型请求为零，平台发送一次，数据库仅一条人工记录。撤销来源准入后原目标不可再发送。communityFollowUpRequiresBotReplyNotManualReply 验证人工回复不能作为社区自动续问依据。合并既有失败与未知投递、原目标重试证据，第九轮覆盖取消代回后普通输入只发本地，本轮另验普通 App 回复未沿用平台目标。取消后输入与人工成功回传分别取证。
- **T04.15 通过。** publicRequestsExcludePrivateHistoryAndAppRepliesStayLocal 截取宿主交给合成模型的请求，受限、核验本人明确确认完整、重新收紧三阶段的允许材料按范围变化。historyToolCannotReadPrivateMaterialFromPublicOrOtherActor 按结构化记录和实际读取结果核对，受限时历史范围内无对应记录，确认完整也不授予任意私有历史或旧产物读取权限。收紧后及第三人请求不含私有材料，同一公开范围内允许的记录仍可读。第十轮英文拒绝文案断言已由实际范围验证替代。合并第二轮文件工具 3/3、W01 公开上下文与 W05 来源和执行授权测试，核对 AppToolAccessPolicy 的公开发现只纳入时间及无需账号的公开只读声明，执行再查公开允许集，工作区、任务管理和跨平台动作未获开放。未连接真实平台。
- 清除并卸载两个临时包，切回原用户并等待删除临时用户成功。用户数恢复为 2，临时用户和 Debug 包记录消失，原用户未安装 ElymBot，系统仍仅保留 Stable 4 和 Alpha 8 记录。第七轮自然唤醒未通过的结论未被本轮替代。

## T04.27 基座独立验收与放行（2026-12-17）

独立核对 01–20、23–26 的分项记录和基座源码，以及 W10 的隔离设备证据。第十一轮 T04PlatformHostTest 17/17 与 T04PlatformActionUiTest 2/2 使用真实宿主、隔离数据库与权限存储，平台和模型为合成实现；覆盖入站、历史范围、模型请求、问答、人工与回传。W05 的 Core/策略授权回归和签名联网插件宿主测试、第七轮签名定时插件监控 3/3、故障恢复回归，分别补足授权、监控与中断处理；第六、七轮核对独立插件安装升级停卸及数据保留。以上合并为基座自测，不代表真实平台联机。第十一轮记录了清除数据、卸载、恢复原用户及删除临时用户。基座阶段独立审核通过，T04.27 勾选；下一步仅放行 NapCat QQ（W11）。

W08 的并发、失败隔离、资源建议和诊断有 JVM 合成验证，前台及通知有隔离设备验证；21、22 的真实在线组合、后台存活与负载仍留待 W11 及后续平台实际接入后记录，不在本次勾选。魅族 Android 16 的普通单次任务自然唤醒尝试未观察到执行；恢复前台与手动触发仅观察到排队，未取得最终模型结果。签名插件合成测试中的 Worker 回调也不能视为自然唤醒成功。保留该限制并在平台轮继续核查；真实 QQ 登录、收发、回传、断网、授权及用户结论按 28–31 取证。完整 A13 跨平台场景留 50。

本次为独立证据与源码审核，未自行运行构建、设备或网络测试；不构成 W17 全包审核、用户验收、发行或合并。

### W11 集成独立静态复核

复核当前主树 QQ 账号准入、白名单与类型、群来源及共享作用域、限频持久配置和释放时重验、旧平台续执行阻断，以及 QQ 出站账号复核、未知结果和工具作用域。上述已检查路径未确认新的生产阻断；命令处理及 UI 仍须结合最终版本和自动化结果验收。默认白名单不等于首轮指定对象限制，独立 Debug 验收装配须另行验证。此结论仅为源码静态审查，未运行构建、网络或设备，不代替真实平台及用户验收。

## 第十二轮 · W11 登录前合成回归

2026-12-17，主树 `338fa75`，魅族 20 Pro、Flyme Android 16。确认 ADB 在线及原有应用基线，创建独立完整次用户，先仅对其关闭自动旋转并指定竖屏，切换后核实两项回读 0、窗口 ROTATION_0。主树 Debug 应用和仪器包 SHA-256 前缀 F59719BB397A、06541806FA46。Debug 应用不含预置插件包。按首节分用户仪器命令执行，以下类名相对 com.elymbot.android。

- QqPlatformUiTest 18/18，session.PlatformHostSafetyTest 16/16。仅合成界面及宿主安全检查，未启动真实 QQ、登录、读取聊天或对外投递。
- session.T04PlatformHostTest 15/17。pauseSurvivesServiceRestartAndBackfillDoesNotTrigger 第 438 行、backfillCannotAnswerPrivateQuestionAndRetriesKeepTheirOriginalTargets 第 622 行均在 acceptBackfill 期望 Accepted，实际为 UNAUTHORIZED_ROUTE。清除数据后按方法复跑，0/2，相同断言复现。当前提交的补拉授权及测试输入仍需核实，不沿用第十一轮通过结论。
- 已对两个 Debug 包清除数据并卸载，复查测试用户无 ElymBot，系统仅保留原有 Stable 4、Alpha 8 记录。
- 已切回原用户，等待临时用户删除成功。复查用户数恢复为 2，临时用户及 Debug 包记录均消失，原用户未安装 ElymBot，系统包记录与初始一致。本轮未安装受限候选。

### W11 临时验收候选与回环模型核验

- 从 `338fa75` 独立验收树分别签出定时与联网 `0.3.0-t04.4`、QQ `0.3.0-t04.1`。三包身份均为 `elymbot`、Host API v2、`arm64-v8a`，RSA 签名与载荷摘要通过。包 SHA-256 分别为 `38E02F324580D44C8DB2F97808CCDA1796DBA79D1DE822B708EFE2B4EFF08495`、`ECB45A722B134B2A4D00D65464AFF685EEFCD9C5D085BECE3C9161C2CDE9FB75`、`A4C9BA5C41C9D5410C68993F42964108C2646996F672D4CB9A080B7C0E03F8BA`。QQ 包内 rootfs 为 64,133,552 字节，SHA-256 与源码固定值一致。
- 两份 Alpha Debug 均为 `com.elymbot.android.alpha.debug`、`0.4.0-alpha.1-debug`、代码 `9`，Debug 证书 SHA-256 `77D9E4AD129D8792D44B30CCB1D06A534633D8E568F6E99537230E44B6ACDC52`。受限候选 APK SHA-256 `A244C4733F58A24AE68721F16314B704236675CE2C6E8D388D902FA2AC6BDA83`，正常候选 `EAF3654195A484FF09BBD23B7075BDBF4E82DAA14016845EF66F75CCF47536B9`。两者均预置三份签名包供本地安装，根 DER 与源码一致，DEX 无插件实现类。
- DEX 反汇编核对受限候选有 18 处门控调用，覆盖实时入站、执行复查、投递、命令回执、工具、定时和手动发送。正常候选无门控调用，保留原有宿主行为。受限候选禁手动发送，仅允许显式白名单且实际触发的短时消息发送单条固定正文。授权和目标仍由宿主复核。
- 回环服务仅监听 `127.0.0.1:18765`。合成模型列表、Reply 工具调用与完成后 STOP 探针通过。服务不记录请求内容、不访问外网。实机扫码、授权与收发结果待设备负责人记录。临时接线已撤销，两份候选均未公开发布。

### W11 r2 与 r3 制品复核

- r2 基线 `04b1c70`，受限 APK SHA-256 `3B65C905E57D37C0885E979DCB41B84FD9BC38F58FE3856C930489E92C50E93C`，正常 APK `74F1434FE7A074D1506FF2AF18E58822686A17BA8DC0A47C8171EB13C7357740`。受限 DEX 有 18 处门控调用，正常 DEX 无门控引用。r2 启动问题由后续宿主修复处理。
- r3 基线 `9f9accc`，受限 APK SHA-256 `781293356BC1333FC0BB7361F9C28E05230F3FE11EDD04C1BC84E28C4FAA6C31`，正常 APK `B603BB5B82E20FD128B206E48F17A77E196DED027C1B4FF2D543DA3A85D515E3`。两包均核对 `com.elymbot.android.alpha.debug`、`0.4.0-alpha.1-debug`、代码 `9` 和 Debug 签名。受限 DEX 有 18 处门控调用，含 `admit`、`allows`，正常 DEX 无门控引用。正式根未变，三份内置签名包与原件逐字节一致。
- 两轮复用相同三份已签插件。r3 正常 APK 与三份签名包复制到独立验收目录，逐项核对摘要。已核对 r2 四份旧交付副本的原摘要并清理，保留其他文件。设备负责人报告 r3 已进入扫码页，后续登录与收发证据由设备负责人记录。

### W11 r4 正常验收包与临时清理

- 从 `21ca1c3e181d5ff5e67a1b52c14817fe8d9a8561` 使用 Alpha Debug、`0.4.0-alpha.1`、代码 `9` 离线构建。`aapt` 核对包名 `com.elymbot.android.alpha.debug`、版本 `0.4.0-alpha.1-debug`。Debug 签名验证通过，APK SHA-256 `A18F41EE503A70862CEE56FAAAE11276F00BA4475875BC70742DA2179DCA56F3`。
- APK 不含临时门控 DEX 引用，正式根 DER 与源码一致。定时与联网 `0.3.0-t04.4`、QQ `0.3.0-t04.1` 沿用原签名包，内置资产逐字节核对通过。三包 SHA-256 分别为 `38E02F324580D44C8DB2F97808CCDA1796DBA79D1DE822B708EFE2B4EFF08495`、`ECB45A722B134B2A4D00D65464AFF685EEFCD9C5D085BECE3C9161C2CDE9FB75`、`A4C9BA5C41C9D5410C68993F42964108C2646996F672D4CB9A080B7C0E03F8BA`。
- 正常 APK 与三包已复制到独立桌面验收目录并复核摘要。r3 旧交付副本核对原摘要后清理，临时密钥、门控接线、预置源码、验收脚本和已核实的受限临时包已清理。回环端口无监听。用户独立文件保留。此为本地验收候选，未公开发布。

### W11 r5 正常本地验收包

- 从独立验收基线 `d87eea09134506885e210af6ae57c4a9015c2a78` 离线构建一份正常 Alpha Debug。APK 为 `com.elymbot.android.alpha.debug`、`0.4.0-alpha.1-debug`、代码 `9`。`apksigner` 验签通过，证书 SHA-256 `77D9E4AD129D8792D44B30CCB1D06A534633D8E568F6E99537230E44B6ACDC52`。APK SHA-256 `3E5142C17660C3D781E4146778A14D12B19647EC21FD07A8C2BA8D5AD15EF4A2`。
- APK 内正式目录根 DER 与源码逐字节一致，SHA-256 `CE097AC1F107E93D5D2F899376171C70F29A59AB60500924278B0358B1A871A2`。DEX 23,303 个定义类中，插件实现和临时门控类均为零。
- 沿用 r4 已签定时 `0.3.0-t04.4`、联网 `0.3.0-t04.4`、QQ `0.3.0-t04.1`。使用 r4 APK catalog 中的发布者公钥在本地内存验签，未读取任何私钥。三包 RSA 签名与载荷 SHA-256 均通过，制品摘要分别为 `38E02F324580D44C8DB2F97808CCDA1796DBA79D1DE822B708EFE2B4EFF08495`、`ECB45A722B134B2A4D00D65464AFF685EEFCD9C5D085BECE3C9161C2CDE9FB75`、`A4C9BA5C41C9D5410C68993F42964108C2646996F672D4CB9A080B7C0E03F8BA`。三包仅从 r4 正常验收包复制，APK 内预置字节与桌面源文件一致。
- 正常 APK 与三包保存在独立桌面验收目录，复制后逐项复核 SHA-256。r4 原目录及其他用户文件保留。宿主临时接线、目录资产和恢复备份均已清除，独立树无已跟踪改动。未进行设备测试、公开发布或签名插件改动。

### W11 r6 正常本地验收包

- 从 `7d3c4be659fb431f0526229db914d2ac8bdc8016` 离线构建正常 Alpha Debug。首次编译因临时适配类名不一致失败，修正模板后构建成功；脚本随后恢复了所有临时源文件和资产。
- APK 身份为 `com.elymbot.android.alpha.debug`、`0.4.0-alpha.1-debug`、代码 `9`。`apksigner` 验证通过，Debug 证书 SHA-256 `77D9E4AD129D8792D44B30CCB1D06A534633D8E568F6E99537230E44B6ACDC52`。APK SHA-256 `1AA3421594ED15A1B0804D467789D3B094872188FC3D3D07C977C80C63E148F6`。
- APK 的正式目录根与源码一致，SHA-256 `CE097AC1F107E93D5D2F899376171C70F29A59AB60500924278B0358B1A871A2`。DEX 未发现临时门控类或插件实现类。目录内定时 `0.3.0-t04.4`、联网 `0.3.0-t04.4`、QQ `0.3.0-t04.1` 三份原签名包逐字节匹配 R5/R4 来源；使用已有公开发布者公钥验证三份 RSA 签名和载荷摘要均通过，未使用私钥或重签。
- 正常 APK 与三份插件已复制到独立桌面 R6 验收目录并逐项核对 SHA-256。设备行为另由设备验收记录覆盖。

### W11 R7 正常本地验收包

- 从 `b66031aaa26598c6c8a964aeba9a7383779ad9a5` 离线构建正常 Alpha Debug，Gradle `:app:assembleDebug` 成功。包名 `com.elymbot.android.alpha.debug`，版本 `0.4.0-alpha.1-debug`，代码 `9`。APK 签名验证通过，Debug 证书 SHA-256 `77D9E4AD129D8792D44B30CCB1D06A534633D8E568F6E99537230E44B6ACDC52`。APK SHA-256 `41F339E506F5D4872ADEBB9EBCB1DDF338E9E76EECD0DBD1FD4F3E7946EBF01A`。
- 正式目录根 DER 与源码一致。DEX 中无临时门控类或插件实现类。沿用 R6 三份已签插件，使用 R6 APK 中的公开 catalog 公钥完成 RSA/SHA-256 验签，并核对载荷摘要和内置资产字节。定时 `0.3.0-t04.4`、联网 `0.3.0-t04.4`、QQ `0.3.0-t04.1` 的 SHA-256 分别为 `38E02F324580D44C8DB2F97808CCDA1796DBA79D1DE822B708EFE2B4EFF08495`、`ECB45A722B134B2A4D00D65464AFF685EEFCD9C5D085BECE3C9161C2CDE9FB75`、`A4C9BA5C41C9D5410C68993F42964108C2646996F672D4CB9A080B7C0E03F8BA`。
- APK 与三包已复制到独立 R7 桌面验收目录，复制后逐项核对摘要。未操作设备或公开发布。

### QQ 接管与绑定正常本地验收包

- 从 `aba7a7879c264d77e8193df89f65dd9c8c6292f7` 离线构建正常 Alpha Debug。APK 包名 `com.elymbot.android.alpha.debug`、版本 `0.4.0-alpha.1-debug`、代码 `9`，Debug 证书 SHA-256 `77D9E4AD129D8792D44B30CCB1D06A534633D8E568F6E99537230E44B6ACDC52`。APK SHA-256 `4820E253CE4F49937AD5AB4BA89ADB89740F2515D37AD25B5AFE66D84D8F6586`。
- 正式目录根 DER 与源码一致，SHA-256 `CE097AC1F107E93D5D2F899376171C70F29A59AB60500924278B0358B1A871A2`。DEX 共 23,374 个定义类，受限门控类和插件实现类为零。预置目录辅助类仅用于本次本地插件安装。
- 复用上轮定时 `0.3.0-t04.4`、联网 `0.3.0-t04.4`、QQ `0.3.0-t04.1` 三包，公开目录公钥 RSA 验签与载荷摘要通过。APK 内签名包与原文件一致，SHA-256 分别为 `38E02F324580D44C8DB2F97808CCDA1796DBA79D1DE822B708EFE2B4EFF08495`、`ECB45A722B134B2A4D00D65464AFF685EEFCD9C5D085BECE3C9161C2CDE9FB75`、`A4C9BA5C41C9D5410C68993F42964108C2646996F672D4CB9A080B7C0E03F8BA`。
- 正常 APK 与三份原包复制至独立桌面验收目录并逐项核对摘要。临时源码接线和资产已恢复，构建工具脚本与本地 APK 副本已清理。未操作设备、账号或公开发布。

### QQ 自动回复与账号类型正常本地验收包

- 从 `c07b8bceb762e9f3acdb7294b7820b58d3b08265` 离线执行 `:app:assembleDebug`，Gradle 构建成功。APK 包名 `com.elymbot.android.alpha.debug`、版本 `0.4.0-alpha.1-debug`、代码 `9`。签名验证通过，Debug 证书 SHA-256 为 `77D9E4AD129D8792D44B30CCB1D06A534633D8E568F6E99537230E44B6ACDC52`，APK SHA-256 为 `FAA74BC2DED71BC704550E7A7AFB0C45AF25B597E6A55B6A4BB69E2267DF37DE`。
- 正式目录根与源码一致，SHA-256 为 `CE097AC1F107E93D5D2F899376171C70F29A59AB60500924278B0358B1A871A2`。DEX 检查发现本地目录适配类，未发现受限门控或插件实现类。
- 复用定时 `0.3.0-t04.4`、联网 `0.3.0-t04.4`、QQ `0.3.0-t04.1` 三份独立签名包，使用原公开目录公钥通过 RSA/SHA-256 验签及载荷摘要核对。三包 SHA-256 依次为 `38E02F324580D44C8DB2F97808CCDA1796DBA79D1DE822B708EFE2B4EFF08495`、`ECB45A722B134B2A4D00D65464AFF685EEFCD9C5D085BECE3C9161C2CDE9FB75`、`A4C9BA5C41C9D5410C68993F42964108C2646996F672D4CB9A080B7C0E03F8BA`。APK 内置三包与原文件逐字节一致。
- 正常 APK 和三包已复制至独立本地验收目录并核对摘要。临时源码接线和资产已撤销，受跟踪文件状态干净。未操作设备、账号或公开发布，跨端行为由设备验收另行记录。

### T04 Alpha.1 正式本地候选

- 基线 `4447da5`，构建输入无未提交改动。使用 Alpha Release、`0.4.0-alpha.1`、代码 `9` 离线构建成功，Release lint 通过。工作区并行文档改动保留。
- `aapt` 核对 `com.elymbot.android.alpha`、版本与代码，正式证书 SHA-256 `FD4EF592C4DDB82BB26411F977180F689313E8138F1795BA18064B301CF1928F` 通过。APK SHA-256 `DCA3BB1CE36634D6481957D67C82BDBDBEABB1AE8718DDC81612F8F5446E4709`，频道 alpha，目录根与仓库一致。Sidecar 校验通过。
- QQ 和定时任务 `0.3.0-alpha.1`、联网 `0.1.0-alpha.1` 独立离线打包成功。三包发布者验签、载荷长度与摘要通过，均含 DEX，声明 API v2 和 arm64-v8a。QQ 内置 rootfs 摘要匹配固定值。候选目录根验签通过，保留历史记录并新增三条，最低宿主代码均为 9。
- 独立复核正式 APK 全部 DEX 的类定义：classes.dex 8,748 个、classes2.dex 8,278 个、classes3.dex 5,565 个，共 22,591 个不同定义。插件实现命名空间 `com.elymbot.android.plugins.*` 与 `org.jsoup.*` 均为零，未发现历史本地预置目录适配类或临时验收门控类。
- 四件附件已逐项核对 SHA-256。候选目录中的新增双源地址尚未发布和下载核验。未操作设备或账号，未修改线上索引，未公开发布。设备安装、覆盖更新和插件运行不在本次静态核验范围。

### 联网搜索更名后发行复核（2026-12-19）

- 从已推送产品基线 `78cc0ea1c9c0290dbf616816c543bf769f43a69d` 使用 PowerShell 7.7.0 执行 Alpha Release 离线构建：`:app:assembleRelease -PelymbotReleaseChannel=alpha -PelymbotAlphaBaseVersionName=0.4.0 -PelymbotAlphaSequence=1 -PelymbotAlphaVersionCode=9 --offline`。Gradle 构建及 Release lint 成功。
- `aapt` 核对包名 `com.elymbot.android.alpha`、版本 `0.4.0-alpha.1`、代码 `9`；`apksigner` 正式证书 SHA-256 `FD4EF592C4DDB82BB26411F977180F689313E8138F1795BA18064B301CF1928F` 通过。APK 大小 15,045,354 字节，SHA-256 `063b295e609f329688f14ce01daeae8e31e95d60946b74b127bd9e68e918d196`；sidecar 校验通过。独立静态复核确认 DEX 定义共 22,591 类，插件实现与 jsoup 类均为零。
- 本地替换前后，APK 摘要由 `DCA3BB1CE36634D6481957D67C82BDBDBEABB1AE8718DDC81612F8F5446E4709` 改为上述新摘要；QQ 与定时任务仍为原字节。旧 `web-0.1.0-alpha.1`（1,864,063 字节，`9849287cfa1956053d2d73689136723c635e725fbc7ecf0161fbd6092ed8ddb4`）已移除，换为 `web-search-0.1.0-alpha.1`（1,864,078 字节，`c11e6d9113fc603dc3e3b2528748f4232b49c637f510f4bb259b75bebe5ed99b`）。W06 核验其 manifest、载荷摘要、DEX 和发布者签名；离线定向测试为 App 14 项通过、插件 14 项通过及 1 项联网条件跳过，未发起网络请求。
- 使用官方目录脚本从 Alpha.3 已验签历史目录及本版三个签名插件生成最终目录。共 11 条，旧 ID `web` 为零，`web-search` 为一；本版三项 `minHostVersionCode=9`、`minHostVersionName=0.4.0-alpha.1`，双源链接指向本版计划资产。目录 SHA-256 `f2ff199470a6b42a69903aed339b37358218d6d772c1ce95daaafe3cfefd6dcd`，RSA/SHA-256 根签名验证通过。Sidecar SHA-256 `56d975cdcca46577427c9ab1a9d93740fc0aa9a26843eeef4feb880270a54185`。
- 总控本轮从 GitHub 与 Gitee Raw 读取线上索引并以 App 公开根验签，两端均为 Alpha `0.3.0-alpha.3`，目录无 `web`。本地 `release-assets/` 现仅有 APK、QQ、定时任务和 web-search 四件，SHA256SUMS 逐项匹配；CHANGELOG 的下载清单已同步四件文件名。独立复核确认四件制品与签名目录有效。App 代码仍为 `9`，从原候选不能自动升级到新候选。未修改远端 Release、tag 或索引，也未进行设备安装、覆盖升级或插件运行验收。

### T04 Alpha.1 双源镜像与签名索引

#### 双源镜像

- 镜像执行者确认 GitHub 和 Gitee 的 `v0.4.0-alpha.1` 均为预发布，正文一致。Gitee Release ID 为 `1477313`。两端四件标准直链均匿名完整下载 HTTP 200，大小与 SHA-256 与本地制品及 `SHA256SUMS.txt` 逐项一致。
- GitHub Release 使用新版 APK 和 `web-search`。总控核对远端标签仍指向 `e7f761b`，本次未修改 GitHub 标签。已安装同为代码 `9` 的旧候选无法通过应用内更新自动覆盖。
- `ElymBot-v0.4.0-alpha.1.apk`，15,045,354 字节，`063b295e609f329688f14ce01daeae8e31e95d60946b74b127bd9e68e918d196`。
- `qq-0.3.0-alpha.1.elymbot-plugin`，65,898,805 字节，`0f756d97cb1bee7dc9cb97b5c4cdd2a9d6d1871726a0b422ab29f7cf1269567a`。
- `scheduled-tasks-0.3.0-alpha.1.elymbot-plugin`，270,031 字节，`3481d99bffdccc3535878b430fa317093882224bcbbd5dcc92ade151eea18516`。
- `web-search-0.1.0-alpha.1.elymbot-plugin`，1,864,078 字节，`c11e6d9113fc603dc3e3b2528748f4232b49c637f510f4bb259b75bebe5ed99b`。

#### 签名索引

- 使用现有签名脚本从已验签的现行索引生成新版。旧索引 SHA-256 为 `55366616eb877a6a60e33a013ab379d484c19d96c954bcf916602c24367a7b34`。新版 24,981 字节，SHA-256 为 `732b7d3002de47bd3b737d7f6e6e20ce00135c00971a404f94388723b830551a`。公开根验签通过，Stable 记录保持一致，Alpha 为 `0.4.0-alpha.1`、代码 `9`，原有 8 条插件记录逐项保留。共 11 条，含 `web-search`，无 `web`。
- GitHub `release-index` 已快进至 `6847aa56f58ffd4474648e6f85ce15a6b4920914`，Gitee `main` 已快进至 `08a8a55c0e7d2d65bcda38192c27bb5ac23a155d`。远端重新读取的提交均以预检 HEAD 为父提交，且仅根 `release-index.json` 变更。
- 两端固定 Raw 地址匿名回读均为 HTTP 200，大小和 SHA-256 均与新版一致，公开根验签通过，Stable 保持一致，Alpha 版本和插件数核对通过。重新获取的 Git blob 均为 `a72ed59e1ede747cd06c569b0eafaf1dc5dfef40`，与各 Raw 原始字节一致。
- 本次完成双源镜像与索引同步。设备上的应用内升级、插件安装和运行未在本次验收，T04 整包仍待用户验收。

## 2026-12-20 T04.56 三插件与微信集成

### 源码与构建

本批从 T04 分支 `b6b64a1` 开始。增补基线 `d2e6474`、联网用量 `7e6e04d`、微信插件 `6e587f0`、定时插件 `01453d7`，App 及权限中心集成在 `672b1df`。下列模拟器制品使用该批提交前的同版源码和新增的签名集成测试。微信后续图片修复为 `bdb9e3b`，仅重新构建微信插件和隔离真机测试包。

```powershell
./gradlew :core:test :plugins:wechat:testDebugUnitTest :plugins:scheduled-tasks:testDebugUnitTest :plugins:web-search:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest `
  --offline --no-parallel --max-workers=4 --console=plain `
  "-PelymbotReleaseChannel=alpha" "-PelymbotAlphaBaseVersionName=0.4.0" `
  "-PelymbotAlphaSequence=2" "-PelymbotAlphaVersionCode=10" --continue
```

- 首版和后续修复分别复验。最终 Core 260 项、App 295 项、定时 33 项、微信 8 项通过。联网搜索 18 项通过，2 项需联网的测试未启用。QQ 仅对 `QqPlatformToolsTest`、`QqInboundPolicyTest`、`QqPlatformSettingsStoreTest`、`QqAccountSettingsStoreTest` 做离线定向检查，26 项通过。累计 640 项通过，2 项跳过。未启动真实 QQ，未使用私密 Tavily Key。
- 模拟器最终基础包为 `com.elymbot.android.alpha.debug`，版本 `0.4.0-alpha.2-debug`，代码 10。APK SHA-256 为 `1e453f49b929cd915a18a7bbc7954f0e31ab7bed6dcd9e5063b51b89feb93233`，仪器包为 `527214ac39f4df24e1c8f88f9e4dd125e9808aabc289473f0913d4594dd9e8d4`。使用 Build Tools 37.0.0 的 aapt 和 apksigner 核对，Debug 证书 SHA-256 为 `77d9e4ad129d8792d44b30ccb1d06a534633d8e568f6e99537230e44b6acdc52`。
- `debugRuntimeClasspath` 中唯一项目依赖为 Core。基础 APK 的 DEX 未见四款插件实现包的类引用，assets 无插件归档或运行包，未包含临时真实联验入口。BuildConfig 频道为 alpha，APK 内目录根 DER 的 SHA-256 为 `ce097ac1f107e93d5d2f899376171c70f29a59ab60500924278b0358b1a871a2`，与仓库一致。
- 经固定地址只读回查 GitHub 与 Gitee 签名索引，两端均通过公开根验签。Alpha 仍为 `0.4.0-alpha.1`、代码 9，最新 QQ 和定时任务为 `0.3.0-alpha.1`，联网搜索为 `0.1.0-alpha.1`。未上架微信及本次更新插件，未移动发行标签或更换索引。

### 独立签名和模拟器

用各自的 `package-plugin.ps1` 在 JDK 17 下离线单独打包。使用临时发布者密钥，插件 API 为 `elymbot-plugin-api-v2`，声明 `arm64-v8a`。每个包均包含清单、签名和 DEX 载荷。

| 模拟器插件 | 归档字节 | SHA-256 |
| --- | ---: | --- |
| `wechat@0.1.0-dev.t04.2` | 2087314 | `91b40792f2752fae91e88f86d3240c60e6dc4b6b7c6456e5cc1bbe33898dab4e` |
| `web-search@0.1.0-dev.t04.3` | 1869372 | `59f8c08ba429b95c3fb90c6fc1ef2ba0c0447022471cb37a96324cb25f118ae2` |
| `scheduled-tasks@0.3.0-dev.t04.2` | 272481 | `7455e797bb4695a8f540b0e355da6ff2b8b82c554f531b34ef187001110310b2` |

Android 15 模拟器用当前用户。将公钥和三份包放入测试应用私有缓存后，带 `signedPluginFixtures=true` 运行 `SignedPluginIntegrationTest`。真实运行时验证签名、单装、混装、停用、恢复、卸载和能力隔离。微信无工具也能激活，联网缺 Key 时保留网页读取，定时没有监控源。未走线上市场。QQ 使用既有签名包的清单和摘要，未在此轮装入运行。

各轮去重后 63 项定向仪器用例通过，包括装卸 4 项、页面 26 项、平台宿主 26 项、定时宿主无参 4 项、定时主人授权 1 项、宿主工具权限 1 项、缺图队首 1 项。修复过程、初次失败与复验见 [W04](W04-会话与投递-feedback.md)、[W05](W05-工具授权与公开上下文-feedback.md)、[W09](W09-通用界面与交互-feedback.md)。最终构建复跑 11 项，全部通过。模拟器临时数据、签名测试输入与双包已清除，原有 Alpha 未变，模拟器已恢复原运行状态。

### 2026-12-20 微信隔离真机准备

用户指定真机，授权范围只包括扫码本人的单聊测试，外发固定文字与本机生成图。魅族 Android 16 建立独立临时用户，在创建后立即关闭自动旋转并锁定竖屏。调试包仅安装在临时用户中，原用户的 Stable 和 Alpha 版本保留。调试 APK 在独立工作树以相同频道、版本参数和 `:app:assembleDebug` 构建，构建时包含临时接线。

- `com.elymbot.android.alpha.debug`，`0.4.0-alpha.2-debug`，代码 10，22,958,264 字节。SHA-256 为 `2dc2825c75b72065d1836e0c6ce3c2da39fa2553285f8f676e8b23f537b5f637`。aapt、apksigner 与 BuildConfig 核对通过，频道、调试证书及目录根与上节一致。只读核验双源签名索引，线上 Alpha 不含本次微信。
- 本地预置的 `wechat@0.1.0-dev.t04.3` 使用 [W12](W12-微信接入-feedback.md) 所记的独立签名包，核对 APK 内归档和单独生成的包摘要相同。仅在该临时包中给出固定的测试公钥和包版本。仍由正式插件管理器验签安装。无 QQ、其他可选插件和外部模型。属于受限联验，不计线上市场实测。
- 临时接线使用本人入站消息和人工回复入口，分别记录一次性发送意图与正式投递状态，最终发送前校验稳定身份、活动实例和原会话，测试图逐字节比对摘要。GPT-6.1 Terra High 在静态审查中发现并复核运行标识比对和本地图验证，二维码、原始消息及凭据不纳入记录。

### 真机结果与最短验证步骤

微信本人原会话图文与引用已按[本轮授权](../T04-多平台接入与联网能力.md#2026-12-20-用户增补--微信原会话验收)验证。用户手机截图和四次正式投递回执相符，回图下方显示正确的原图缩略图。停止、冷启后手动恢复无需重扫，随后移除本机连接并确认回到扫码入口。未在微信端解绑。具体能力和未验项见 [W12](W12-微信接入-feedback.md#2026-12-20-android-本人单聊真机联验)。

复验以下入口需使用含本轮更新的宿主及对应签名插件。当前公开 Alpha 索引没有这些新包。

1. 从「设置」进入「权限中心」。检查已安装来源，分别从 QQ 或微信的权限入口返回对应配置。停用、卸载或切换本人后，旧权限操作不得生效。QQ 操作仅使用合成测试，真实联验仍暂停。
2. 单装联网搜索，确认无 Key 时网页读取可用。配置服务后点击「探测」和「剩余额度」，分别查看套餐、Key 与基础搜索估算。联网失败或额度未知时不沿用旧估算。本轮用量接口使用合成响应。
3. 单装定时任务，打开任务列表，检查运行中、已暂停、已完成。撤销必要权限后执行应被阻止，重新授权不自动恢复暂停或完成任务。当前没有可选监控来源。
4. 在另行获准的微信测试中，从「平台」扫码连接微信 ClawBot，向本人原会话依次发文字、图片和两条引用，分开核对回执与手机显示。停止并冷启后手动恢复，再移除本机连接。本轮没有接入真实模型，未验证模型读图。此前 Windows 文字原生出站未显示，Android 本轮只发普通文字。
5. 仍待真实断网恢复、QQ 与微信并行运行、完整安装组合和用户验收。T04.31、T04.34 和 T04.35 未关闭。本批不启动后续平台，不改变发行状态。

### T04.56 回归、清理与结论

- 联验结束后移除微信测试包和私有数据。使用主工作区无预置的 Alpha Debug 复查微信与 QQ 的状态显示和批量失败提示。按上节相同版本参数执行 `:app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest`，295 项 App 单元测试通过。aapt、apksigner、BuildConfig 和目录根复核与模拟器基础包一致。最终 APK 的 SHA-256 为 `b01e6e21be78f2951a463305571a47c3dd4760b7e06f40ab5b56428603825ecc`，仪器包为 `224d661362c75184d771881a15267b53db598a3d5b85353e682ae650a8c30690`。不含测试门控和预置插件。
- 真机三项合成页面用例均有通过记录，其中批量失败提示在首次 Compose 初始化失败后同版复跑通过。含模拟器既有一项，跨设备去重后共 65 项定向仪器用例通过。真实微信图文试验单独记在 [W12](W12-微信接入-feedback.md)。
- 专职设备代理核实调试包、仪器包及私有数据已清除，切回原用户并删除本轮临时用户。原有两名用户保留，旋转设置未变。移除用户后先前整段包管理输出因临时用户记录消失而有差异，分用户复查确认原有 Stable 和 Alpha 版本、安装状态和最近更新时间未被测试替换。
- T04.56 完成本批集成核对。[W18](W18-权限中心与三插件配置-feedback.md) 的权限与配置验收、T04.32 和 T04.33 的接口与插件验收通过。原任务未完项仍按 [Checklist](../T04-多平台接入与联网能力-checklist.md) 保留。用户对测试结果的确认不替代整轮验收。

真机最终普通调试包使用 `133fc5f` 对应的界面实现。总控复核独立工作树与主项目的差异后，已移除临时工作树、联验程序、预置测试包副本、临时签名密钥和构建日志。主项目保留需显式启用的离线装卸仪器用例，未保留本轮专用密钥和个人消息。

## 2026-12-20 Alpha v0.4.0-alpha.2 发行产物

源码基线为 T04 分支 `c479079`。构建前无已跟踪改动，保留原有未跟踪的 Gradle 守护进程配置。主工程执行 `./gradlew :app:assembleRelease --offline --no-parallel --max-workers=4 --console=plain -PelymbotReleaseChannel=alpha -PelymbotAlphaBaseVersionName=0.4.0 -PelymbotAlphaSequence=2 -PelymbotAlphaVersionCode=10`。插件在同提交的独立 JDK 17 工作树用各模块的 `package-plugin.ps1` 离线打包，使用正式发布者签名。已清理临时工作树。

- aapt、apksigner 与 sidecar 复核通过。APK 为 `com.elymbot.android.alpha`，版本 `0.4.0-alpha.2`，代码 10。正式证书 SHA-256 为 `fd4ef592c4ddb82bb26411f977180f689313e8138f1795ba18064b301cf1928f`。BuildConfig 频道为 alpha，包内目录根与源码一致，未预置插件或联验程序。
- 四件上传文件为 APK、`wechat@0.1.0-alpha.1`、`scheduled-tasks@0.3.0-alpha.2`、`web-search@0.1.0-alpha.2`。QQ 插件源码未变，沿用 `qq@0.3.0-alpha.1` 原地址。详见[发行说明](../../../../updates/alpha/v0.4.0-alpha.2/CHANGELOG.md)。
- 两端线上索引均验签通过，字节与 Alpha.1 留档一致，当前 Alpha 代码 9。本地新目录保留原有 11 条，新增 3 条要求宿主代码 10。已核对目录、索引签名、Stable 不变和四件附件的名称、大小、摘要与目标地址。尚未发布和同步，远端附件和实际升级待核验。此前真机验证使用隔离调试包，此次未安装发行包。

### Alpha.2 插件版本统一

按用户要求，本次最终上传清单以[发行说明](../../../../updates/alpha/v0.4.0-alpha.2/CHANGELOG.md)为准。使用 `45aef8e` 的独立工作树重新打包并签名微信、定时任务、联网搜索，三个插件版本统一为 `0.4.0-alpha.2`，取代上节的三个本地旧编号包。应用与插件源码未变，APK 保持一致。QQ 沿用既有签名包。重新生成并验签插件目录与本地索引，14 条记录中保留原 11 条，新增 3 条的宿主门槛为 10。四件附件的文件名、大小、摘要和索引地址均已核对，Stable 未变。

### 2026-12-20 ClawBot 精简后的 Alpha.2

基于 `d0dcfe7` 重建正式签名的 Alpha APK 和微信插件，版本 `0.4.0-alpha.2`，宿主代码 10。定时任务与联网搜索沿用上节同版制品。核对 APK 频道、证书、目录根和插件隔离，更新本地四件附件、插件目录、索引和摘要。目录与索引验签通过，Stable 与原 11 条插件记录不变。未发布或同步线上索引。

MuMu API 35 使用同源码的调试宿主和上述三个正式签名插件，`SignedPluginIntegrationTest` 单装三项和共存一项全部通过。另有 [28 项界面和宿主回归](W09-通用界面与交互-feedback.md)通过。已清除测试夹具、双包与数据，原有 Alpha 不变。发行 APK 未在真机安装。此前[真实模型读图](W12-微信接入-feedback.md)使用受限调试包。

### T04.62 消息与媒体分项集成

2026-12-20 以 T04 任务分支的消息契约和主模型音频接口完成离线集成，测试明细见 [W19](W19-消息协议与媒体-feedback.md)。使用 JDK 17 打包独立插件，App 由 Gradle Wrapper 构建，未预置插件。使用测试签名在隔离环境验证微信、定时任务和联网搜索的单装及共存。QQ 仅做协议、模拟服务和独立签名包检查，未真实启动平台。

| 项目 | 离线证据 | 实际平台验证范围 |
| --- | --- | --- |
| App 与资料空间 | 从正式设置入口授权、冷启动恢复、解除授权。仿真提供器验证原位登记、会话归档、原件失效、同名替换与回滚 | 微信收件归档与 App 内的引用展示在真机核对 |
| 图文与引用 | 实际宿主验证顺序、原目标、本轮、引用、同源历史、原件失效、撤权、未知结果和重开 | 微信按新授权验证，旧版图文联验不抵扣本次 |
| 音频与语音 | 已有转写、受限音轨、选定主模型的原生请求结构和失败回退 | 普通音频文件与原生语音分开核对，平台或模型无对应能力时记录实际缺口 |
| 视频与文档 | 合成视频的字幕、区间、音轨与实际画面，文本、DOCX 和 PDF 的提取上限 | 微信验证可收到和发回的现有视频与文件。B 站来源、评论和专用动作归 B 站轮次 |
| 其他场景 | 模拟句柄验证身份、会话、目标与权限隔离 | 微信无法覆盖的群聊、提及与社区目标留到可验证的平台。QQ 真实登录与收发继续暂停，不改变任何平台放行条件 |

不启动真实微信，直至离线收尾并取得本轮扫码、媒体、模型访问和外发授权。不使用真实账号数据制作离线夹具。

#### 离线配套构建与最短验收步骤

从 `T04-多平台接入与联网能力` 的 `3def751` 加本轮 W19 集成改动构建，代码已提交为 `a7a5da6`。采用 `:app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest`，参数为 `--offline --no-parallel --max-workers=4 --console=plain -PelymbotReleaseChannel=alpha -PelymbotAlphaBaseVersionName=0.4.0 -PelymbotAlphaSequence=2 -PelymbotAlphaVersionCode=10`。本次未改动发行版本和标签。

- 离线调试应用为 `com.elymbot.android.alpha.debug`，版本 `0.4.0-alpha.2-debug`，代码 10。aapt 与 apksigner 核对通过。APK SHA-256 为 `0145c5eacda0a6dee1d5b321c5d7d7ec1f7b7d0fecb456daa620ff778d2d773a`，调试证书 SHA-256 为 `77d9e4ad129d8792d44b30ccb1d06a534633d8e568f6e99537230e44b6acdc52`。BuildConfig 为 alpha，包内目录根与仓库公开 DER 一致，16 个 DEX 中未发现四种可选插件的实现。
- 只读核对 GitHub、Gitee 索引，签名有效且两端内容一致。线上 Alpha 为 `0.4.0-alpha.2`，代码 10。微信、联网搜索、定时任务的当前条目均为 `0.4.0-alpha.2`，QQ 为 `0.3.0-alpha.1`。此次媒体增补未发布。调试包从市场取得的旧插件不能用于证明新版媒体能力。
- Core 280 项、App 329 项、微信 15 项 JVM 测试通过。QQ 的 26 项媒体与传输定向测试通过，完整运行 197 项中 196 项首次通过，心跳恢复的严格计数断言在同版本单项复跑通过。两端媒体插件分别生成独立签名制品。微信与工具插件在模拟器完成独立及组合装载，微信逐段授权修正后另做单装复验。QQ 未在真实账号运行。
- 从「设置 → 资料空间」选择目录。在聊天中选择已有图片、音视频和文档，发出带时间范围的请求。用系统文件管理器核对会话目录，移动原件后重开会话核对失效状态。再以当前附件、引用和明确的历史附件分别请求回传，检查没有改变目标，也没有用其他文件替代失效原件。
- 微信真实联验还须使用本轮配套插件。取得授权后由用户扫码，仅在该 ClawBot 会话发送新的测试材料，逐项记录用户收件、App 展示和未覆盖范围。

#### 包级复验结果

新增超限与微信语音降级处理后，模拟器复验宿主 2 项、正文与引用展示 4 项、微信最新测试签名包单装 1 项。7 项均有通过记录。首次界面测试有一项未取得 Compose 层级，同包单项复跑通过。首次宿主运行的命令参数被终端拒绝，未产生测试结果，更正后两项实际执行通过。已清理双包、测试应用私有数据和临时文件，模拟器恢复原关闭状态。另补「收到的图片发给我」和「转发图片给其他人」的输入意图回归，前者允许，后者拒绝。

截至离线集成提交，T04.57–61 已在相应范围完成自测，T04.62 保留真实联验与用户验收，不据此宣告整个 T04 通过。

#### 本轮微信真机联验准备

用户另行批准使用魅族独立临时用户，允许预置本轮微信插件并导入指定模型配置。只处理本轮新测试问题及材料，只在扫码者的 ClawBot 原会话回复，按明确要求回传获准的现有原件。用户自行扫码。未操作 realme 或接入真实 QQ。

在 `e7e2d31` 独立工作树以相同 Alpha 参数和 `:app:assembleDebug` 构建，临时接线不并入正式分支。APK 版本 `0.4.0-alpha.2-debug`、代码 10，SHA-256 为 `fb79696f8d6551e5296e401b76cf4a50dcb8e20f751370a2ceac860602f33f6d`。包名、调试签名证书、频道和目录根与本节离线应用一致。仅加入微信独立签名包及其验签公钥，插件 SHA-256 为 `3ac0fe06ed96abbea8efd193dfb7e9f68c08aeca3242a20d2b711b2fa59c8a86`。该测试包不能作为线上市场或发行包的验收依据。

设备代理创建临时用户后立即关闭自动旋转、锁定竖屏。应用通过私有通道一次性导入用户指定的 `deepseek-flash` 配置，使用正常加密存储。已确认主会话与插件完成初始化、一次性明文删除。仅临时进程复用此前确认的视觉和工具能力，不发起额外探测。只接收连接后扫码者的实时私聊，观测仅记录分段类型、引用标记和收发结果，不记录消息内容或凭据。

#### 首轮真实图片投递与修正

用户完成扫码后，新图片的入站结果为 `ACCEPTED`，回复投递为 `FAILED`。通过隔离应用的只读检查取得该笔失败分类 `INVALID_TARGET`，没有读取对话正文、导出数据库或重新提交失败的消息。诊断文件已从设备移除。

原始插件事件将私聊目标的发送者留空，正式宿主准入后使用已认证的扫码者身份重建私聊目标。此前插件单测使用原始目标，宿主测试使用合成句柄，未覆盖两者组合。插件改为仅接受发送者为空或精确等于该扫码者的目标。账号、会话、安装身份和场景仍须一致，媒体读取仍使用宿主发给该次投递的原引用。另修正组合请求中的回传意图，只用实际回传分句选择本轮、引用或历史附件。

修正后 App JVM 330 项、微信插件 JVM 15 项通过。补充同一扫码者两种目标表示的文字及媒体成功用例，以及第三方、错误账号、会话、渠道、安装实例和场景拒绝用例。该轮失败不计为真实送达。

#### 真机复验包

使用同一隔离工作树和频道参数加入上述两项修正，重新构建并验证微信插件和临时包。微信包 SHA-256 为 `0e1f6138d1bf779a4d57b99fdf0dc1bcc6e2f67c0a0e360478fc53a9e557d826`，调试 APK SHA-256 为 `1576ea61b202d4bff29063e2537ce8718dacdae18ac46e0c51e2418a7ab45423`。包名、版本、调试证书、Alpha 频道及目录根与本轮首次真机包一致。使用新的一次性测试发布者签名，原临时插件身份不沿用。原位覆盖后确认模型配置仍可用，未再次导入密钥，未重试上次失败的投递。

扫码连接修正包后，设备记录分别为新图片和带引用的文字，两次入站均为 `ACCEPTED`，两次投递均为 `DELIVERED`。用户在微信确认收到识图回复及所引用的图片。该结论覆盖本轮真实模型与插件的图片输入、文字回复、入站引用识别和已有图片回传，不推及其他媒体或整包验收。

#### 微信语音、视频、文档和音频文件

沿用上节复验包与本轮授权。用户在同一 ClawBot 会话发出新的测试材料和指令，助手只向原会话回复。设备上的 `ACCEPTED` 表示接收入站，`DELIVERED` 表示插件报告送达。回复内容和原件是否出现在微信以用户确认为准。未采集聊天正文、文件内容或账号信息。

| 分项 | 观察与用户反馈 | 验收边界 |
| --- | --- | --- |
| 微信语音 | 用户确认直接发语音要求复述成功。观察开始前的语音未留独立分段记录。 | 确认本次语音问答可用，不能据此判定使用了哪条转写路径，也不覆盖语音合成。 |
| 短视频 | 设备记录视频和带引用的文字均已接收，观察到成功投递。用户确认按第 2 至第 4 秒提问及视频回传成功。 | 真实收件与回复由用户确认，精确取帧范围另有 W19 合成视频验证。 |
| 文本文档 | 设备记录文件和带引用的文字均已接收，观察到成功投递。用户确认概括及原文件回传成功。 | 覆盖本次文本文档。其他格式和提取上限见 W19。 |
| 普通音频文件 | 首次音频入站为 `AUDIO`。随后文字未携带引用，未回传。用户在微信明确引用同一文件后，入站为 `TEXT/PRESENT/ACCEPTED`，最新投递为 `DELIVERED`，用户确认收到原文件。 | 覆盖普通音频文件的引用回传。未证明当前模型能直接听懂该录音，也未把普通音频文件作为微信原生语音发送。 |

首次音频回传请求的文字提到引用，微信截图未见引用卡片，入站也未携带引用。宿主按既定规则拒绝用其他历史附件替代。模型把转写不可用解释成无法取得原件，表述不准确。补上引用后原件可直接回传，未重发录音，未改变取材权限。明确请求同来源历史附件的路径由 W19 的隔离宿主测试覆盖。

#### 设备、展示与后续平台

- 魅族临时用户的正式设置页可见「资料空间」，状态为「未选择」。本次覆盖未选目录下微信收件与取回，没有将其计作所选目录的归档验证。在不读取私人内容的观察范围内，未能在这台设备单独确认主会话引用卡片。正式目录选择、会话归档、原件失效、外部引用与正文分开展示的证据见 [W19 的 Android 测试](W19-消息协议与媒体-feedback.md)。
- 本轮微信测试结束后停止临时应用，清除其数据、卸载测试包、切回原用户并移除本轮临时用户。设备代理确认无临时包、一次性明文、诊断文件或联验进程残留，原用户旋转状态及既有应用版本、安装和启用状态不变。电脑已移除临时接线工作树、一次性测试签名密钥、预置插件副本、探针和合成媒体。
- 群聊与真实提及在后续支持群聊的平台验证，核对发送者身份、授权和原群目标。社区公开上下文、评论串与真实提及待相应社区平台核对。B 站来源定位、字幕或音轨、时间段问答、评论及原位回复在 B 站轮次验证。QQ 的设备端转码、上传和接收效果须等用户明确恢复真实联验。以上均不计为微信实测。
- 当前普通音频内容识别受平台转写和所选模型能力限制。后续引入独立 STT 时按[待办](../../../重构待办清单.md)更新相关插件并补验。微信普通文字回复仍不能算作原生文字引用出站。本轮不改变各平台放行顺序、原有用户验收结论或发行状态。

#### 缺少引用时的反馈与结论

针对上述真实误答，宿主仅在用户明确要求发回引用原件、当轮没有实际引用或附件且请求未指向历史时，给模型补充缺引用的事实和重新引用的建议。转写不可用不能据以判断下载失败。已有引用、内联引用、未知引用、普通询问和同源历史请求不受此提示影响。未改动插件、取材授权、投递或重试逻辑。

首次命令的 Gradle 属性被终端拆分，未运行用例。更正后使用 `./gradlew :app:testDebugUnitTest :app:assembleDebug --offline --no-parallel --no-daemon "-Pkotlin.compiler.execution.strategy=in-process" -PelymbotReleaseChannel=alpha -PelymbotAlphaBaseVersionName=0.4.0 -PelymbotAlphaSequence=2 -PelymbotAlphaVersionCode=10`。App JVM 331 项全部通过，包含 `ReplyMediaIntentTest` 的缺引用及不触发条件。独立审核提出的历史指向负例已补充并复核通过。普通调试 APK 的代码为 10，版本为 `0.4.0-alpha.2-debug`，SHA-256 为 `1e040ad1ac7fa312774dd960bd0885cb9ca806a80b935729e1dabdd4ae3625df`，无联验预置插件或临时验签公钥。此项提示在真机回传成功后补入，未再次向微信发送消息，实际模型措辞未复验。

T04.62 的集成和微信适用分项已完成。T04.57–62 的结果不替代整包用户验收。

## 2026-12-20 T04.36 Telegram接口核实

### 独立审核

对照任务书 Telegram 行、W13 Prompt 和 Checklist A02，独立审核确认 [W13 接口实测记录](W13-Telegram接入-feedback.md#t0436-telegram接口核实)满足本项。已核对专用 Bot 身份及事件轮询、本人私聊引文和文件回传、管理员群的实际提及和定向命令及原位回传、私有频道收帖、两个论坛话题各自原位回复，以及本人私聊主动发送原生图片和视频组成的媒体组、音频及语音的服务端回执。审核依据为脱敏记录及执行者回报。历史读取边界和频率约束按官方资料记录，频率上限未压测。

### 本轮集成验收

- 按 [Checklist T04.36](../T04-多平台接入与联网能力-checklist.md#t0436-telegram接口核实)通过 A02 接口核实，工作包进度为 43/65。历史上下文限已授权接收并保存的消息。群提及实测条件为 Bot 具有管理员权限。非管理员群提及、Bot 频道发帖和主动媒体端侧已读未验。本轮仅在获准范围内收发，频道仅收帖，全程未调用模型。
- Android 16 设备在默认 Wi-Fi 的 shell HTTPS 对照中，Telegram DNS 成功，连接超时。另一台 Android 17 设备的 shell DNS、TCP 和 TLS 校验通过并收到 HTTP 302，官方 Telegram 客户端完成联网实测。ElymBot App 的网络路由及重连待正式入口验证。
- 正式插件装配、工具授权、停止、显式退出、跨平台联验和用户验收分别由 T04.37–39 按其条目验证。Telegram 配置原型单独交用户确认。

## 2026-12-21 T04.37 Telegram接入与独立打包

### 独立审核

对照 T04.37 的 P01、A01、A02、A03，独立审核通过。普通 Alpha Debug APK 与独立签名 Telegram 包版本均为 `0.4.0-alpha.2.local.5-debug`，宿主版本码为 10。核对独立脚本产物、目录及发布者验签、清单、入口、宿主要求、ABI 和载荷摘要。普通 APK 的检查确认 Telegram 实现、专用资源和隔离联验接线均独立于基础包。[构建与隔离核验](W02-独立打包与插件生命周期-feedback.md#t0437-普通候选与隔离核验)

Telegram JVM 14/14 通过。不支持的频道发送、跨账号、跨群和跨话题目标，以及不支持的提及，均由实际插件发送和工具入口的合成测试覆盖，记录拒绝且零出站请求。Core 工具注册定向测试 1/1 使用合成授权策略，另有 App 账户读取授权单测 2/2。两组分别覆盖注册身份与宿主授权判断。[Telegram 实施与证据](W13-Telegram接入-feedback.md#t0437-telegram接入与独立打包) · [宿主接线与测试](W04-会话与投递-feedback.md#t0437-telegram-宿主接线)

### 本轮集成验收

- MuMu Android 15 的隔离候选从仪器夹具取得独立签名包，由正式插件管理器验签、装载和启用。在正式平台页连接专用 Bot 并绑定主人。realme 官方 Telegram 发送一条合成联验文字后，App 记录主会话入站、`ToolQuery`、`telegram_chat` 成功、`Reply` 及原私聊已送达各一次，realme 可见该次唯一回复。合成模型负责工具计划和固定回复，插件经真实 Bot API 完成读取和投递。隔离用例 1/1 通过，临时代理和设备测试数据按 W13 记录清理。[设备复验](W13-Telegram接入-feedback.md#5-设备复验2026-12-21)
- T04.37 通过，进度为 44/65。线上目录发现与下载、权限中心操作、`telegram_send` 主动工具、群组及话题、频道读取、媒体、断网恢复、停止再启动、显式退出和跨平台联验待验。用户验收按 T04.39 单独记录。[Checklist T04.37](../T04-多平台接入与联网能力-checklist.md#t0437-telegram接入与独立打包)

### Alpha.3 正式签名候选

- 按授权源码基线 `5139816` 构建 `0.4.0-alpha.3`，版本码 11，使用 Alpha Release 变体。GitHub 与 Gitee 的现行签名索引均验签通过，内容一致，当前为 `0.4.0-alpha.2`、代码 10。本次未发布或更新线上索引。
- `ElymBot-v0.4.0-alpha.3.apk` 的包名为 `com.elymbot.android.alpha`，证书 SHA-256 为 `fd4ef592c4ddb82bb26411f977180f689313e8138f1795ba18064b301cf1928f`，与已发版一致。APK SHA-256 为 `34d486854cfdd047a2890ffb42811fd290c97f58eb8cc5950025632e504263d9`，Release sidecar 核验通过。
- APK 包含 `arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64`。目录根与源码一致，DEX 和资源核对未发现插件实现、内嵌插件包或隔离联验接线。该产物为未发布的正式签名候选，设备安装及用户验收结果另行记录。
- 定向 JVM 测试通过，App 权限存储 12/12、平台账户读取授权 2/2、Core 工具注册 17/17。Release 运行时依赖未发现插件实现项目。测试结果不替代真实设备验收。
- 版本目录已归档 APK、Telegram、微信、定时任务和联网搜索五件附件。四个插件的发布者签名、清单版本、Host API v2、ABI 与载荷摘要核对通过，归档前后摘要一致。APK sidecar 位于版本目录根部，QQ 沿用原签名版本。归档时尚未生成新索引或执行发布。

### 2026-12-21 Alpha.3 双源发行核验

- 用户发布 [GitHub Release](https://github.com/undertaker33/ElymBot/releases/tag/v0.4.0-alpha.3)。[Gitee Release](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.4.0-alpha.3) 使用相同 tag、预发布类型和正文。APK 与四个签名插件共五件附件双端匿名完整下载均返回 HTTP 200，长度及 SHA-256 与归档文件一致。双源附件核验通过后同步签名索引。
- GitHub `release-index` 的 `84f3305` 与 Gitee `main` 的 `9bb809f` 已核对。两端正式 Raw 与指定提交 Raw 共四次匿名读取均为 35669 字节，SHA-256 为 `42fe8e05375d92b0658867b109ef5804b0cd327eac7b34268603e496a414d4eb`，与本地逐字节一致，公开根验签通过。Alpha 为 `0.4.0-alpha.3`、代码 11，插件目录保留原 14 条并新增 4 条，Stable 未变化。

## 2026-12-26 T04.38 与 T04.21 主机侧补验

- Gradle 9.9.1 离线串行验证，未保留 Gradle Daemon。基础定向测试分为以下用例，总计 28 项通过。

| 验证范围 | 结果 |
| --- | --- |
| `AppToolPermissionStoreTest` | 12/12 通过 |
| `PlatformAccountReadAuthorizationTest` | 2/2 通过 |
| `PlatformActionPolicyChainTest` | 3/3 通过 |
| `ToolPermissionSourceTest` | 6/6 通过 |
| `TelegramDeliveryTest` | 2/2 通过 |
| `TelegramToolsIdentityTest` | 3/3 通过 |

- 另跑 `PlatformAdmissionPolicyTest` 6/6，补充覆盖关闭整群后拒绝原成员与话题，同时保留另一群及本人私聊入口。基础定向测试 28 项、该策略类 6 项和 `TelegramConfigurationTest` 三项（新增一项）共 37/37 通过。真实平台跨来源拒绝的设备证据见 W13。
- 独立代码复核确认新增用例覆盖候选 B 在合成传输的 `getMe` 中返回 `TelegramFailure(401)` 后被拒绝、失效候选不能提交、原合成账号及凭据保留，以及关闭旧实例并重建存储后 A 再次验证并提交。测试用 `TestApi` 在传输层模拟 401，配置更新和保存经生产 `TelegramPlatformHandle` 与 `TelegramAccountStore` 执行；存储重建使用 JUnit `TemporaryFolder` 和测试用 `TestCipher`。未覆盖真实 HTTP 401 或 Android 密钥库。
- 普通 Debug App 包名 `com.elymbot.android.alpha.debug`，显示版本 `0.4.0-alpha.3-debug`，版本码 11。`apksigner verify` 通过，APK SHA-256 为 `683f7792b90cbfd14b482a55a611f9266515ea864756f2699cf0a0fb49f83a3b`。该 Debug 宿主用于 W13 设备联验，基线仪器包只做构建验签。编译提示两处已有 Compose 测试 API 弃用警告。
- 复跑全部 37 项定向用例的命令如下。Android SDK 环境变量仅在当前 PowerShell 会话中设置。

```powershell
$env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
.\gradlew.bat :app:testDebugUnitTest --tests '*AppToolPermissionStoreTest' --tests '*PlatformAccountReadAuthorizationTest' --tests '*PlatformActionPolicyChainTest' --tests '*ToolPermissionSourceTest' --tests '*PlatformAdmissionPolicyTest' :plugins:telegram:testDebugUnitTest --tests '*TelegramToolsIdentityTest' --tests '*TelegramDeliveryTest' --tests '*TelegramConfigurationTest' :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-parallel --no-daemon --console=plain "-Pkotlin.compiler.execution.strategy=in-process" "-PelymbotReleaseChannel=alpha" "-PelymbotAlphaBaseVersionName=0.4.0" "-PelymbotAlphaSequence=3" "-PelymbotAlphaVersionCode=11"
```

- 正式签名 Telegram 插件的设备安装与验签结果见 [W13](W13-Telegram接入-feedback.md)，前台服务、通知冷暖路由、诊断隔离与恢复见 [W08](W08-后台运行与设备建议-feedback.md)。Checklist 按本轮实际设备证据更新，用户验收仍由 T04.39 单独记录。

## T04.68 统一资料空间集成验收与交付

### 交付范围与证据

- [W20](W20-资料目录与会话归档-feedback.md#t0463-统一资料目录与文件操作)记录目录授权、普通文件操作及[会话归档](W20-资料目录与会话归档-feedback.md#t0464-会话资料归档与引用一致性)。其返工后 Gemini Helium 独立审核和差异复核通过，MuMu Android 15 的合成文档与媒体测试 16/16 通过。系统选择器和页面交互的实测见下文。
- [W21](W21-资料检索与操作授权-feedback.md#t0465-跨会话检索与资料可见范围)记录跨会话范围与附件读取，[逐项授权](W21-资料检索与操作授权-feedback.md#t0466-agent-文件操作与逐项授权)记录修改、移动、删除的确认与撤权。Core 定向测试 7/7、App 合成授权测试 26/26 通过，Gemini Helium 已复核文档流、权限重核和原会话定位接线。真实平台与系统目录结果按各自证据判断。
- [W22](W22-资料空间界面-feedback.md#实际结果)记录设置入口、目录与会话及类型视图、预览、原消息定位、文件管理、分享导出和确认控件。[集成构建与 JVM 结果](W22-资料空间界面-feedback.md#验证与修正)为 Alpha.3 Debug、版本码 11，宿主与 AndroidTest 同批编译打包验签通过，资料逻辑 6/6、导航转换 5/5 通过。
- [统一资料空间使用](../../../product/ElymBot-功能简表.md#资料空间使用)、[升级须知](../../../product/ElymBot-功能简表.md#升级须知)、[Minimal Core 设计](../../../architecture/ElymBot-Minimal-Core设计.md#会话与上下文)、[代码组织](../../../architecture/ElymBot-代码组织.md#t04-消息与资料空间)及[主页入口](../../../../README.md#统一资料空间)已同步。升级原文用于首次引入统一资料空间的版本，已发行 Alpha.3 的日志保留原状。

### 集成用例与修正

- [MaterialOperationChatIntegrationTest](../../../../app/src/androidTest/kotlin/com/elymbot/android/session/MaterialOperationChatIntegrationTest.kt)从 ChatPage 文件操作弹层依次拒绝和确认修改、移动、重命名、删除。用实际会话服务、ReAct、权限策略及文档接口核对结果、路径与字节。
- [MaterialOperationInvalidationTest](../../../../app/src/androidTest/kotlin/com/elymbot/android/session/MaterialOperationInvalidationTest.kt)覆盖等待确认时原件变化、工具撤权、切换目录及停止后过期确认，检查原件、目标和确认项。
- [MaterialHistoryAccessIntegrationTest](../../../../app/src/androidTest/kotlin/com/elymbot/android/session/MaterialHistoryAccessIntegrationTest.kt)覆盖主会话跨读、不同原消息附件及错配拒绝、专属会话拒绝跨读。[平台宿主测试](../../../../app/src/androidTest/kotlin/com/elymbot/android/session/T04PlatformHostTest.kt)增加本人、其他私聊与群来源的历史及附件访问断言，并在恢复检查点后重查。定时来源使用[实时绑定复核](../../../../app/src/androidTest/kotlin/com/elymbot/android/session/ScheduledTaskOwnerAuthorizationTest.kt)和权限矩阵断言，定时来源经 AppHistoryMaterialReader 尝试跨会话读取的设备补验见下文。
- [MaterialSpaceSeededPageTest](../../../../app/src/androidTest/kotlin/com/elymbot/android/session/MaterialSpaceSeededPageTest.kt)以 260 条消息和两条不同原消息附件覆盖视图、JSONL 和原消息定位。首轮定位后改为检查并点击固定头部入口，保留远距附件断言。[MaterialConversationSeed](../../../../app/src/androidTest/kotlin/com/elymbot/android/session/MaterialConversationSeed.kt)提供隔离数据。
- [MaterialOrdinaryFileIntegrationTest](../../../../app/src/androidTest/kotlin/com/elymbot/android/session/MaterialOrdinaryFileIntegrationTest.kt)覆盖 Agent 列表、搜索、读取、新建、同名不覆盖、受管目录拒绝、连续修改逐次确认、切树后无写入及 `/reset` 后旧附件不可检索。[会话装配](../../../../app/src/androidTest/kotlin/com/elymbot/android/session/MaterialSessionHarness.kt)使用合成模型和内存数据库，[文档夹具](../../../../app/src/androidTest/kotlin/com/elymbot/android/session/MaterialIntegrationDocuments.kt)提供本地 DocumentsProvider 与模拟持久授权。
- [FileToolSessionServiceIntegrationTest](../../../../app/src/androidTest/kotlin/com/elymbot/android/session/FileToolSessionServiceIntegrationTest.kt)首轮两项终态断言均得到 FAILED。测试补齐生产仓储使用的可信应用数据目录，避免 Android 数据目录祖先链接导致误判，原 COMPLETED 断言保留。平台宿主新增资料测试已通过仓储取得同一目录参数。修正后两个入口均达到 COMPLETED。

### MuMu 设备联验

- Android 15 使用 Alpha.3 Debug（版本码 11）和同批 AndroidTest，验签后只更新隔离调试包。首轮界面与集成 25/34，失败包括目录设置的测试装配、权限与视图断言、多附件夹具、原会话入口等待，以及文件工具首次请求和重试的终态。首轮真实系统选根与文件操作另见 [W22](W22-资料空间界面-feedback.md#设备与用户验收)。
- 首轮独立通过项包括 ConversationAnchorNavigationTest 1/1（有界窗口、精确锚点、上下翻页及回到最新）、MaterialDocumentProjectionTest 1/1（文档投影和临时文件清理）、MaterialOperationChatIntegrationTest 1/1（ChatPage 逐项同意与拒绝），以及 MaterialOperationInvalidationTest 2/2（确认前重核原件、权限和目录，停止后拒绝旧确认）。这些场景没有受到后续测试装配修正的影响，保留首轮证据。
- 第二批受影响用例 24/28。MaterialSpaceUiTest 8/9，包含撤权取消扫描及缩略图、文本片段的缓存代次隔离。MaterialSpaceSeededPageTest 1/1，两条远距附件分别定位到原消息。FileToolSessionServiceIntegrationTest 2/2，首次请求与重试均完成。MaterialHistoryAccessIntegrationTest 和 MaterialOrdinaryFileIntegrationTest 各 2/2，T04PlatformHostTest 的 boundOwnerReadsExactMaterialWhileOtherAndPublicSourcesCannotCross 1/1，补跑的 MaterialDocumentStoreTest 8/8。
- 第二批剩余一项正式页面缺陷为旧成功提示与新错误同时显示，另三项是目录选择器测试在重组完成前读取启动记录。末批 MaterialSpaceUiTest 的 createDuplicateConflictUncertainAndThreeViewConsistency 及 MediaSpaceSettingsTest 三项通过。MaterialDocumentStoreTest 的 retiredCopiesSurviveDeleteFailuresAndReauthorization、cleanupPreservesExternallyChangedReplacedAndAttachmentDocuments、archiveRetriesFailedCleanupAfterRollbackAndSessionDeletion，以及 archiveRecoversAfterRevocationRollbackAndExternalSameSizeEdit 均通过，末批 8/8。批次之间有重叠，分别保留结果。
- 定时来源补验沿用同一 Alpha.3 Debug 宿主，仅更换同签名 AndroidTest。MaterialHistoryAccessIntegrationTest 全类 3/3，新增 scheduledTurnReadsOnlyCurrentHistoryWithoutAttachments 使用已授权的合成定时 AgentRequest，经 ReAct、权限存储与来源策略运行 HistoryRead 和 AppHistoryMaterialReader。定时来源不能枚举会话，只读到当前会话的历史正文，不返回附件清单，读取其他会话及读取当前或其他会话的附件均被拒绝。同一批数据的 App 主会话能读取其他会话历史与两边的附件。该用例不涉及签名插件领取、宿主定时调度或真实外发，普通文件工具单独由权限矩阵覆盖。
- 实际系统选择器和合成文件覆盖授权、持久性、切换及撤权。确认与拒绝走 ChatPage、宿主 Agent、正式权限和文档接口，受控夹具核对文件内容与路径。结束后撤销系统授权，清理合成文件和 AndroidTest，保留干净 Debug 宿主停在「设置 → 资料空间」。

### 最短验收路径与限制

1. 从「设置 → 资料空间」选择独立目录，核对已有及后来放入的普通文件，切换目录、取消选择并确认撤权。检查内部会话资料可查看，失效附件保留消息。切换目录和撤权均核对旧引用的访问范围。
2. 在目录、会话和类型视图搜索并打开资料，从两条不同消息的附件定位并高亮原消息，切换对话与 JSONL。检查缩略图、预览、分享选择器和导出取消。检查系统分享只读授权，并在系统选择器取消以结束。
3. 从权限中心核对来源及默认询问，从正式聊天入口依次修改、移动或重命名、删除。分别拒绝、确认和在等待期间撤权，核对原件内容与路径、结果顺序。主会话跨查与专属、公共及定时来源的限制分别核对。真实外发须另行授权，本轮未执行。

系统目录交互使用 Android DocumentsUI 和独立合成资料根。Agent 联验使用合成模型、隔离数据库和测试 DocumentsProvider，未使用真实账号或执行外发。用户验收仍待确认。

T04.68 记录资料空间集成验证及交 [W17](../prompt/W17-独立包级审核-prompt.md) 的证据。定时来源跨会话读取负例已通过，T04.63–68 集成验证已完成。T04.52 独立审核及资料空间用户确认另记，T04.39 仍待用户验收。本轮停在 QQ 官方机器人之前。

### 2026-12-26 用户试用与受影响项

用户在 MuMu 试用已交验提交 `5594654` 后提出 Markdown 渲染、视频系统打开、各页过渡及打开和返回时的闪烁卡顿，见[用户反馈](../T04-多平台接入与联网能力.md#2026-12-26-统一资料空间用户试用反馈)。[W22](W22-资料空间界面-feedback.md#t0467-用户试用反馈与待复验)负责页面修正。

T04.67 与 T04.68 的返工已完成工程及设备复验，原有未受影响的证据继续使用。详见 [W22 的返工设备复验](W22-资料空间界面-feedback.md#2026-12-26-不透明过渡与-pdf-翻页的设备复验)。Markdown 默认渲染，编辑保留源文；视频经只读 ACTION_VIEW 交系统选择器，本机播放器显示合成短片并返回原位置。稳定导航及不透明过渡的定向界面仪器 16/16，标准及减少动效均走过正式入口并恢复原设置。少量帧样本仍有尾部慢帧，未作全场景保证。末次只改 PDF 页码和位图发布，单独通过多页与快速翻页复验。设备保留干净宿主、原授权和示例。

当时资料空间本人确认及 T04.39 用户验收仍须另记，相关资料交 W17 纳入 T04.52 独立审核。当时停在 QQ 官方机器人之前，计划在资料空间验收后按授权准备 Alpha.4 产物。

### 2026-12-26 Alpha.4 打包决定

用户要求先打包 Alpha.4，随后接续下一阶段。资料空间与 Telegram 的用户验收均留待本人确认。本次打包不代替平台验收。

### Alpha.4 签名包核验

- 任务分支为 `T04-多平台接入与联网能力`，基线 `30be349`，工作区仅有原未跟踪的 Gradle 配置。按发布规则执行 `.\gradlew.bat :app:assembleRelease '-PelymbotReleaseChannel=alpha' '-PelymbotAlphaBaseVersionName=0.4.0' '-PelymbotAlphaSequence=4' '-PelymbotAlphaVersionCode=12' --offline --no-daemon --max-workers=1 '-Pkotlin.compiler.execution.strategy=in-process' --console=plain`。
- `ElymBot-v0.4.0-alpha.4.apk` 实测包名 `com.elymbot.android.alpha`、版本 `0.4.0-alpha.4`、版本码 12、大小 16190513 字节。SHA-256 为 `d5ca25008d598ae82ad244e71ed81291f6dbfbf792d93c242d3762d8724ec1d6`。签名证书与官方 Release 一致，侧车 `ValidateOnly`、渠道和内置公开信任根校验通过。
- 双源索引均为 `0.4.0-alpha.3`、代码 11。Telegram、微信、定时任务、联网搜索沿用 `0.4.0-alpha.3`，napcatqq 沿用 `0.3.0-alpha.1`。本次仅准备 App 签名包，未上传或更新索引。
- 本次完成构建与静态核验，正式 APK 未安装，发布与 OTA 未执行。指定模拟器已有其他用户使用的同包旧版，保留其应用数据。资料空间和 Telegram 的用户验收仍待本人确认，后续阶段顺序另行记录。

### 2026-12-26 用户决定 · 接续与集中验收

用户明确「之前不是定了在stable版发布前我会体验吗，后面再用户验收」「后面一块验收」。按[任务书最新决定](../T04-多平台接入与联网能力.md#2026-12-26-用户决定--接续与-stable-前集中验收)，资料空间和 Telegram 用户结论仍待本人确认。Alpha.4 打包后接续 W14 的 T04.40 探索，用户登录 QQ 开放平台后授权代为创建一只专用测试机器人，创建结果另记。未授权真实收发、外发、模型调用或真实 NapCat 操作。后续按原依赖逐平台推进，原型经用户确认并获实施授权后开发，B 站最后。未结用户验收留至 Stable 发布前集中处理，T04.52、T04.53 仍按完整验收条件关闭。

微信已确认通过，NapCat 真实测试继续暂停。未取得的用户结论不勾选，不以工程交付替代用户验收。

### 2026-12-27 Alpha.4 双源发行核验

- [GitHub 预发布](https://github.com/undertaker33/ElymBot/releases/tag/v0.4.0-alpha.4) 与 [Gitee 预发布](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.4.0-alpha.4) 的标签、标题、正文及发行类型一致。本次仅上传 APK。两端匿名完整下载均返回 HTTP 200，大小和 SHA-256 与上方签名包核验记录一致。
- GitHub `release-index` 提交 `7d8a9b4`，Gitee `main` 提交 `17a57e7`。GitHub 缓存刷新后，两个客户端固定地址和两个指定提交地址均匿名返回 HTTP 200。四份索引均为 35669 字节，SHA-256 为 `9d8334f1f421546da4b5dfadd1ee4bb11da1fd736c92714eeca31227855e41ee`，均通过 App 内置公开根验签。
- 仅 Alpha 应用更新为 `0.4.0-alpha.4`、版本码 12。Alpha 的 18 条插件记录与 Stable 频道保持不变。本次未进行设备安装或 OTA 实测。

## 2026-12-27 T04.41 受控集成当前结果

### 最新候选验收

- 宿主 JVM 382/382、QQ Official 插件 JVM 65/65 通过。最新 `0.4.0-alpha.4.local.1-debug` 签名 QA 插件的独立安装与启用、同版签名替换、完整 lifecycle instrument 分别 1/1 通过。更新保留主人绑定；正式 UI Stop、Start/Reconnect 无需重扫、Stop、本地 `退出登录` 完成。退出后隔离 App 的 QQ 登录、owner 绑定和本地账号资料授权已清除，无待发送消息。
- 更早候选上的真实私聊与群实测单独保留。私聊资料读取成功、错误参数拒绝、原主人私聊目标 Delivered，手机收一条并回一条。群只在当时设定的单一启用群和一个获准成员下测试，真实原生 @ 一次入站、进入专属会话，`ACCOUNT_READ` 来源拒绝，独立回合和原群 Delivered 各一次，手机挑战与回执各一次，group instrument 1/1。MuMu 网络可用、连续 6 次不可用、连续 6 次恢复后自动在线，无手动重启或扫码，主人和群成员策略保留，网络与调试开关恢复。
- 更早候选的原图私聊没有同条附言，QQ 改变了显示名。`IMAGE_READY` 原图段关联唯一 JSONL 附件，导入字节与重建样图一致。旧 current-media 阶段只接收来图，没有外发。后续 history-image QA 以无附件、无引用的主人私聊文本请求回传既有图片，instrument 1/1、原目标 Delivered，魅族收到唯一图像。颜色四项匹配 4/4，64 个图案匹配通过；QQ 图片附言表现未确认。此设备结果属于较早 QA 候选，不代表最新签名候选重跑了该场景。
- 各轮临时合成服务、模型分配和图片缓存均已清理。NapCat QQ 真实测试未获授权，不勾选。

### 从仓库复现 QA 构建

正常 Alpha Debug App 和对应 AndroidTest 使用仓库现有构建配置，版本名覆盖为 `0.4.0-alpha.4.local.1-debug`，版本码 12。

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest '-PelymbotReleaseChannel=alpha' '-PelymbotAlphaVersionName=0.4.0-alpha.4.local.1' '-PelymbotAlphaVersionCode=12' --offline
```

W10 隔离 QA 包单独使用仓库内的 [W10 init 脚本](../../../../app/src/androidTest/gradle/qq-official-qa.init.gradle)。脚本只调整 `:app` Debug application ID 为 `com.elymbot.android.alpha.debug.qa41`，并将 App 和 AndroidTest 构建输出放进仓库忽略的 `build/t04.41-qa41/app-build/`。Alpha 发行版本、正式入口、Release variant 和通用 Gradle 配置不变。测试 APK application ID 为 `com.elymbot.android.alpha.debug.qa41.test`。

```powershell
.\gradlew.bat -I app/src/androidTest/gradle/qq-official-qa.init.gradle :app:assembleDebug :app:assembleDebugAndroidTest '-PelymbotReleaseChannel=alpha' '-PelymbotAlphaVersionName=0.4.0-alpha.4.local.1' '-PelymbotAlphaVersionCode=12' --offline
```

签名插件是本地测试输入，须用已批准且与夹具固定公钥对应的发布者私钥构建。不要把私钥或实际密钥路径放进仓库、日志或命令记录。

```powershell
pwsh -NoProfile -File plugins/qq-official/package-plugin.ps1 -Version 0.4.0-alpha.4.local.1-debug -SigningPrivateKeyPath <local-publisher-private-key> -Offline
```

产物为 `plugins/qq-official/build/outputs/elymbot-plugins/qq-official-0.4.0-alpha.4.local.1-debug.elymbot-plugin`。将它在受控设备准备过程中改名并放入 `.qa41` App 私有 cache 的 `cache/t04-41-qq-official-qa/qq-official.elymbot-plugin`，并把同一密钥导出的公开 DER 放为 `cache/t04-41-qq-official-qa/publisher.der`。固定公钥校验由夹具执行。签名插件和公开 DER 不进入发行目录、基础 APK 或应用资源。当前仪器不自动写入此 cache，设备准备须先完成这两个输入。

只将 init 构建输出的 `.qa41` App 与同次构建的 `.qa41` AndroidTest 配对安装。APK 分别位于 `build/t04.41-qa41/app-build/outputs/apk/debug/app-debug.apk` 与 `build/t04.41-qa41/app-build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`，对应包名为 `com.elymbot.android.alpha.debug.qa41` 与 `com.elymbot.android.alpha.debug.qa41.test`。不要将普通 Alpha Debug App 或 AndroidTest 与 `.qa41` 另一侧混配。实体设备安装到获准的隔离 Android 测试用户，模拟器沿用当前用户。临时测试 APK 不装到主用户。先确保空白 QA App，再依次运行下列正式入口。`install` 只装载并启用签名插件，不自动扫码或绑定。

```text
adb shell am instrument -w -r -e class com.elymbot.android.qqofficialqa.QqOfficialQaPluginFixtureTest#installSignedPackageForFormalPlatformUi -e t04QqOfficialQa install com.elymbot.android.alpha.debug.qa41.test/androidx.test.runner.AndroidJUnitRunner
```

主人随后须在正式 QQ 平台 UI 启动连接、本人扫码并选择主人绑定。仪器不会自动扫码。绑定和在线状态核对通过后，可用 `replace` 阶段复核同版包替换后的当前连接与原绑定。执行人提供本次签名包 SHA-256，不填账号或目标 ID。

```text
adb shell am instrument -w -r -e class com.elymbot.android.qqofficialqa.QqOfficialQaPluginFixtureTest#replaceSameVersionSignedPackageAndPreserveLogin -e t04QqOfficialQa replace -e t04QqReplaceExpectedVersion 0.4.0-alpha.4.local.1-debug -e t04QqReplacePackageSha256 <local-signed-package-sha256> com.elymbot.android.alpha.debug.qa41.test/androidx.test.runner.AndroidJUnitRunner
```

### 私聊、群与图片入口

`tools` 要求已在线且主人绑定一致，执行一次获准主人私聊真实 `qq_official_user_info` 查询和拒绝参数检查，再进行本轮指定群原生 @。每轮由执行人提供两个不同的 12–32 位英数字 nonce。出现 `READY_FOR_PRIVATE_EVENT` 后，主人在自己已绑定的 QQ 私聊发送 `T04.41.QA.PRIVATE.<fresh-private-nonce>`；出现 `READY_FOR_GROUP_EVENT` 后，同一轮指定群内由本轮获准成员原生 @ 发送 `T04.41.QA.GROUP.<different-fresh-group-nonce>`。显式 `once-per-source` 会在各自核验通过后允许一条原位回复。

```text
adb shell am instrument -w -r -e class com.elymbot.android.qqofficialqa.QqOfficialQaPluginFixtureTest#authorizedPrivateAndGroupToolsUseSyntheticModel -e t04QqOfficialQa tools -e t04QqPrivateNonce <fresh-private-nonce> -e t04QqGroupNonce <different-fresh-group-nonce> -e t04QqPassiveReply once-per-source com.elymbot.android.alpha.debug.qa41.test/androidx.test.runner.AndroidJUnitRunner
```

群 Reply 独立复现使用已在线安装、已绑定主人、恰好一个启用群和一个成员选择的 QA 设置。该单群单成员是本条受控用例的范围条件，不是产品的群数量或成员数量限制。群 ToolQuery 返回 `source_denied`，不生成授权回执，不访问群资料接口。

```text
adb shell am instrument -w -r -e class com.elymbot.android.qqofficialqa.QqOfficialQaPluginFixtureTest#authorizedPrivateAndGroupToolsUseSyntheticModel -e t04QqOfficialQa group -e t04QqGroupNonce <fresh-12-32-alphanumeric-nonce> -e t04QqPassiveReply once-per-source com.elymbot.android.alpha.debug.qa41.test/androidx.test.runner.AndroidJUnitRunner
```

history-image 要求同一稳定安装和主人私聊中已有唯一、字节匹配的 QA 原图。提供该样图 nonce 和另一个新鲜指令 nonce。出现 `READY_FOR_PRIVATE_HISTORY_IMAGE_EVENT` 后，主人只发送这条 ASCII 文本，不附图、不引用回复。此处每次运行对手机产生一张真实图片回复的外部副作用，须由执行人安排。无同源输入、映射不唯一或字节摘要不符时不会放行。

```text
adb shell am instrument -w -r -e class com.elymbot.android.qqofficialqa.QqOfficialQaPluginFixtureTest#authorizedPrivateCurrentMediaReplyUsesSyntheticModel -e t04QqOfficialQa history-image -e t04QqMediaNonce <existing-image-sample-nonce> -e t04QqHistoryCommandNonce <fresh-distinct-command-nonce> com.elymbot.android.alpha.debug.qa41.test/androidx.test.runner.AndroidJUnitRunner
```

```text
T04.41.QA.MEDIA.<fresh-distinct-command-nonce>, please send me the previous image
```

### 生命周期入口与能力范围

lifecycle 放在所有需要登录的群和媒体用例之后。运行后先等 `WAITING_FOR_MANUAL_START`，设备员从正式平台 UI Start 或 Reconnect，再依次按提示 Stop、Reconnect、Stop 和本地 `退出登录`。仪器不执行这些动作、不扫码、不发消息。完整生命周期已由最新包实测通过。最终本地退出会清除隔离 App 登录、owner 绑定和账号资料授权，因此后续用例需重新由本人登录和绑定。

```text
adb shell am instrument -w -r -e class com.elymbot.android.qqofficialqa.QqOfficialQaPluginFixtureTest#observeQqLifecycleThroughFormalUiOnly -e t04QqOfficialQa lifecycle com.elymbot.android.alpha.debug.qa41.test/androidx.test.runner.AndroidJUnitRunner
```

私聊资料读取仅在主人自己的获准私聊来源中实测。群 `ACCOUNT_READ` 仍按来源被拒，不查询群状态、群成员或其他 QQ 用户资料。群用例限定单群和单成员仅为测试前置。history-image 使用现有宿主 `IMAGE / HISTORY` token 和图片回传能力，不扩展产品契约。合成模型请求只发往本机回环，不接触真实模型或密钥。独立签名插件只在 `.qa41` 夹具内装载，未进入发行目录，也不表示正式插件发现或本地导入。

- 仓库内 W10 init 脚本已由 host41 实际使用，normal 与 `.qa41` App/AndroidTest 编译组装通过，包身份匹配且同 Debug 签名，宿主 JVM 382/382，冷启提示和退出两个隔离 Android 合成回归 2/2 通过，真实 UI 登录和退出的设备证据早于提示改动。
- device 用新配对完成正式 uninstall cleanup stage 1/1，核对本轮账号认证与权限、模型和分配均已清理，本地退出先将 owner 资料权限置为 `DENY`，随后只卸载两隔离包且不保留数据，其他应用登记未变，日志与网络设置恢复，专用模拟器已关闭。

## 2026-12-27 Alpha.5 本地发行核验

用户决定撤销 T04.42 双 QQ 联验，准备 Alpha.5。不以 T04.41 单平台证据替代双 QQ 联验，不开始下一平台。Checklist 当前为 70 项有效、54 项已勾选、16 项未完成，另 1 项已撤销。T04.43 保持未勾选，其他未完成项不变。

### 源码与构建

- 分支 `T04-多平台接入与联网能力`，源码基线 `a68e41193fb87913cab638ab8a058c4812936f3d`。发行 App 为该基线加 `app/build.gradle.kts` 中 Alpha sequence 5、`versionCode=13` 的默认值改动。其他共享文档改动不属于构建输入。
- App 执行 `./gradlew.bat :app:assembleRelease "-PelymbotReleaseChannel=alpha"`，成功使用默认版本 `0.4.0-alpha.5` / code 13。插件执行 `./plugins/qq-official/package-plugin.ps1 -Version 0.4.0-alpha.5 -SigningPrivateKeyPath <本机插件发布者私钥路径>`，内部 Gradle 任务 `:plugins:qq-official:packagePluginDex` 成功。首次插件构建因进程环境缺少 SDK 根目录而在 Gradle 配置阶段失败，随后仅为本次进程设置 SDK 环境并重试通过，没有修改 `local.properties`。

### App 和插件制品

| 文件 | 大小 | 身份与签名核验 | SHA-256 |
| --- | ---: | --- | --- |
| `ElymBot-v0.4.0-alpha.5.apk` | 16,351,509 bytes | `com.elymbot.android.alpha`，`0.4.0-alpha.5` / code 13。`aapt`、Alpha sidecar 和 `apksigner` 通过。正式 App 证书为 `FD4EF592C4DDB82BB26411F977180F689313E8138F1795BA18064B301CF1928F`。 | `5704433BC2232C79A7D96E7ED292AF7714021A2791C7D73839D2D185C6D0C8C9` |
| `qq-official-0.4.0-alpha.5.elymbot-plugin` | 2,394,920 bytes | 发布者 `elymbot`，插件 ID `qq-official`，API `elymbot-plugin-api-v2`，ABI `arm64-v8a`。发布者签名通过。 | `FA8EA592B0EB6B78F80447F7BA5F5A8474F7F70FD2C19D092F0965B5C23C2AB2` |

APK 的 `BuildConfig.RELEASE_CHANNEL` 和 sidecar 均为 `alpha`。内置根 DER SHA-256 为 `CE097AC1F107E93D5D2F899376171C70F29A59AB60500924278B0358B1A871A2`，与仓库公开 DER 相同。

### 目录和线上状态

- 使用 Alpha.4 原 `elymbot-plugin-directory.json` 与 `.sig` 作为保留基线，两者根验签通过，目录语义与已签索引一致。新目录保留原 18 条记录，逐条未变，增加 `qq-official` 后共 19 条。新插件版本为 `0.4.0-alpha.5`，`minHostVersionCode=13`，`minHostVersionName=0.4.0-alpha.5`。最终目录签名通过，SHA-256 为 `4249943FC91C073FD6F16405638B817C6BA909427F20B1B40D096CE615FAD866`。
- 本地候选 `release-index.json` 根验签通过并保留 Stable，SHA-256 为 `3DA52BDEE7CEDA5A618D42EDAA82D1D2374B65957B93E0BAB78820114B61FED9`。GitHub Raw 和 Gitee Raw 线上索引仍字节一致，SHA-256 为 `9D8334F1F421546DA4B5DFADD1EE4BB11DA1FD736C92714EECA31227855E41EE`，内容仍是 Alpha.4 / code 12 且没有 `qq-official`。本次没有写入线上索引。
- 线上旧 App 和五个插件的双源直链完成 12 次 HTTP HEAD，长度与索引声明一致。没有完整下载这些旧附件，本轮不据此声称其字节摘要重新核验通过。
- [Alpha.5 更新说明](../../../../updates/alpha/v0.4.0-alpha.5/CHANGELOG.md)仅列本次两个附件名，没有公开下载链接。没有创建 tag、Release、PR 或更新远端发布索引。

### 未覆盖范围

未安装 Alpha.5、未登录 QQ 账号、未进行 QQ 实际收发或 Alpha.5 OTA 验收。T04.42 双 QQ 联验按用户决定撤销，未测试。App 编译有 Kotlin 编译器警告，Gradle 提示未来 Gradle 10 不兼容的弃用用法，构建与 lint 任务成功。

### 2026-12-28 Alpha.5 双源发布与索引同步

- [GitHub 预发布](https://github.com/undertaker33/ElymBot/releases/tag/v0.4.0-alpha.5) 与 [Gitee 预发布](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.4.0-alpha.5) 的标签、标题、正文及发行类型一致。`ElymBot-v0.4.0-alpha.5.apk` 和 `qq-official-0.4.0-alpha.5.elymbot-plugin` 两个附件在两端均匿名完整下载核对通过，大小及 SHA-256 与上方本地制品记录一致。
- [Alpha.5 更新说明](../../../../updates/alpha/v0.4.0-alpha.5/CHANGELOG.md)已补充两端标准附件直链。
- GitHub `release-index` 提交 `e82a6390033fb1956c15500f1664836e9bdc2907` 与 Gitee `main` 提交 `35fbe81298ceb0302a7c88e0c65a3a9074450952` 已推送，两端 Git blob 一致。两端正式签署结果与候选相同。索引将 Alpha 更新为 `0.4.0-alpha.5`、版本码 13，插件目录保留原 18 条并新增 `qq-official`，Stable 未变。
- GitHub 固定 Raw 与对应提交 Raw、Gitee 固定 Raw 与对应提交 Raw 四个地址均匿名返回 HTTP 200，未添加破坏缓存的查询参数。每份均为 37,197 bytes，SHA-256 均为 `3da52bdee7ceda5a618d42edaa82d1d2374b65957b93e0bab78820114b61fed9`，四份均通过应用内置公开根 DER 验签。
- 本次索引核验不包含设备安装或 OTA 验收，详见上方未覆盖范围。

## Stable 0.4.0 阶段交付

2027-01-01 按[用户决定](../T04-多平台接入与联网能力.md#stable-范围与-t05-衔接)独立准备 Stable 候选。远端 `main` 的核对基线为 `86ccb05`，`v0.4.0-alpha.5` 对应 `0ade6a6`。从 `7ffe7ee` 分出阶段交付分支，保留 Alpha.5 发布文档及[人工代回复和历史恢复修复](W14-QQ%20官方机器人接入-feedback.md#2026-12-28-人工代回复与历史恢复修复)。原 T04 分支保留后续探索和实现，Alpha.6 本地候选、任务中心、小黑盒和 B 站不随本版交付。

### 验收范围

- 微信已获用户确认。Telegram、QQ 官方机器人、资料空间的工程证据见 [W13](W13-Telegram接入-feedback.md)、[W14](W14-QQ%20官方机器人接入-feedback.md) 和 [W22](W22-资料空间界面-feedback.md)。尚未取得上述三项的用户验收结论。napcatqq 接入有风险，真实联验暂停。T04.42 双 QQ 联验已撤销。
- 原清单有效 64 项通过 48 项，统一资料空间增补 6 项通过 6 项。合计 54/70，另有 1 项撤销。16 个未勾选项包含 T04.28–31、39、43，暂缓的 T04.44–51，以及整包 T04.52–53。本阶段审查仅覆盖本版，未关闭整包。
- 本次授权为准备制品和创建 PR。合并、公开发布以及实际双源附件和线上索引同步另行处理。

### 源码与自动化验证

- 分支 `T04-v0.4.0-stable`，构建输入 `e4dac7e`。与 `7ffe7ee` 比较只更新 Stable 默认版本 `0.4.0` 和版本码 14。Alpha 保持 `0.4.0-alpha.5` 和版本码 13。文档提交 `a74e6de` 不改变 App 或插件的生产构建输入。公开发布前仍须核对合并后的 `main`，输入变化时重建并复验受影响部分。
- Gradle Wrapper 离线执行 `:core:test`、`:app:testDebugUnitTest` 和六款插件各自的 `testDebugUnitTest`。共 1,017 项，1,015 项通过、2 项跳过、0 项失败。Core 285、App 382、QQ 197、QQ 官方机器人 65、Telegram 15、微信 16、定时任务 33 项全部通过。联网搜索 24 项中通过 22 项，未显式开启普通公网网站及 Tavily 两项在线测试。
- 全仓文档更新已独审，保留已发布版本和历史记录。首次升级须先另存重要资料及待重建任务，卸载受影响的旧插件和旧版 Stable，再安装新宿主、所需插件并重新配置。外部资料目录可保留，无法从会话副本自动恢复。

### 应用与版本

使用 Stable 默认版本执行 `:app:assembleRelease`、`:app:assembleDebug` 和 `:app:lintVitalRelease`，正式发行与 Debug 签名、sidecar、频道、基础 APK 隔离均已核对。公开根 DER 的 SHA-256 为 `CE097AC1F107E93D5D2F899376171C70F29A59AB60500924278B0358B1A871A2`。

| 安装包 | 字节数 | 包名与版本 | SHA-256 |
| --- | ---: | --- | --- |
| `ElymBot-v0.4.0-release.apk` | 16,366,497 | `com.elymbot.android` · `0.4.0` / 14 | `DB11719074C1F00972302D9D2CFBE43B1E01D88688FB228ED6335019AED746C1` |
| `ElymBot-v0.4.0-debug.apk` | 22,807,454 | `com.elymbot.android.debug` · `0.4.0-debug` / 14 | `3CB2A440958A21941380C0707833C9C49807E9A26524F9B34376E797E7EF1B3E` |

Android 15 模拟器以没有存量安装和数据的用户分别安装两款候选。设备 APK 摘要与上表一致，设置页均可见「资料空间」和「权限中心」。实际进入「设置 → 关于」，两者均显示短版本 `0.4.0`。Debug 后缀在系统包元数据中核实。未做旧版数据覆盖安装。

### 六款 Stable 插件

各模块分别执行 `./plugins/<插件 ID>/package-plugin.ps1 -Version 0.4.0 -SigningPrivateKeyPath <发布者私钥路径> -Offline`。QQ 另传 `-RootfsPath`，使用经已签包及脚本摘要核对的原运行资产。原 Stable 的 QQ 和定时任务使用旧版插件协议，本次两者升级至 v2，其他四款首次随 Stable 交付。发布者 `elymbot`，ABI 为 `arm64-v8a`。逐份核对入口、DEX、所属资源、发布者签名及篡改拒绝。

| 插件包 | 字节数 | SHA-256 |
| --- | ---: | --- |
| `qq-0.4.0.elymbot-plugin` | 65,921,907 | `D5CD6CC902EB9255E44B1CA96574B0393893EA6EC847F9775FF6ACCF51DE60FC` |
| `qq-official-0.4.0.elymbot-plugin` | 2,394,952 | `00B437079B94971B8D1279DB2883FBE8B7FF70769040136DA7531FA71E08893D` |
| `scheduled-tasks-0.4.0.elymbot-plugin` | 272,490 | `ACA98774B0B0D3B33F498EDA435A61B0A85E8D3E2C9E7C329A1056C2DBA44D1A` |
| `telegram-0.4.0.elymbot-plugin` | 1,585,040 | `B872098739ADF3D514BEF3FCFCCF3C25A53A7432BD7965569B7BAB2955DDAD0F` |
| `web-search-0.4.0.elymbot-plugin` | 1,872,387 | `52BE3BC94A8CDBE6A084B924DF26992163FA8D8E281B15BF4420B3E9850AB4F7` |
| `wechat-0.4.0.elymbot-plugin` | 2,140,839 | `C9670597BB1681AEA90543E4C45DE018EA285400E7D0E1ED974AD712E9C324D4` |

### 目录与发布边界

- 双源公开索引在准备阶段一致，SHA-256 为 `3DA52BDEE7CEDA5A618D42EDAA82D1D2374B65957B93E0BAB78820114B61FED9`。Stable 为 `0.3.0`，Alpha 为 `0.4.0-alpha.5`。新签 Stable 目录保留 4 条旧记录，新增 6 条 `0.4.0`，均要求最低应用版本码 14。Release 和 Debug 共用插件目录。
- 本地候选目录的 SHA-256 为 `8E00F1C7EE1897EB9645189C13B9490A1D3C21ED19D09BD8E0779202826874B5`，签名候选索引为 `8B988BCE8C98A18A5CB45347EAFBC3BCC653A97B53D57AAE47D3502F3DA9848B`。已核对根签名、篡改拒绝及 Alpha 频道不变。本地候选中的下载地址尚未上线，不能用于证明双源公开下载、市场安装或 OTA。
- [Stable 0.4.0 更新说明](../../../../updates/stable/v0.4.0/CHANGELOG.md)列出八个附件。核对入口为「设置 → 关于」「设置 → 资料空间」和「设置 → 权限中心」。正式目录上线后再从「插件 → 发现」安装所需插件，按[平台与插件上手](../../../../README.md#平台与插件上手)完成配置。

### 模拟器离线联验与独立审查

- Stable Debug 使用配套的 `:app:assembleDebugAndroidTest` 仪器包。将六款已核验的签名插件按 `<id>.elymbot-plugin` 和发布者公开密钥 `fixture.der` 放入测试包专用的 `cache/signed-plugin-integration/`。设备与本地七份输入逐件核对摘要。设置 `signedPluginFixtures=true` 和 `signedPluginAllSix=true` 后执行 [SignedPluginIntegrationTest.allSixTogetherOffline](../../../../app/src/androidTest/kotlin/com/elymbot/android/runtime/pluginpackage/SignedPluginIntegrationTest.kt)，1 项通过。覆盖验签、装载、工具归属、平台停止态、停用、重新启用、重建管理器恢复和卸载。没有启动真实平台服务。
- 另运行 `QqOfficialReplyTargetUiTest`、`ManualReplySheetTest`、`MaterialHistoryAccessIntegrationTest`，以及 `T04PlatformHostTest` 中的 `telegramStoredPrivateContextFollowsResetAndCheckpointWithoutCrossingSessions`、`failedManualRepliesCanBeRemovedWithoutSendingOrAffectingOtherTargets`、`resetRetiresLaterManualReplyToAnEarlierPlatformTurnWithoutResending`。10 项合成用例通过，覆盖原目标、明确失败与未知投递的不同处置、重置及检查点恢复、会话隔离及资料授权。两批共 11 项通过，零跳过。未使用真实账号收发。
- 独立版本审查核对了与 `main` 的差异、交付边界、升级说明、八个附件的名称、大小、摘要、侧车与签名目录记录以及 Alpha 频道保留情况。未发现本阶段候选或 PR 阻塞。签名与篡改拒绝由发布代理验证，装机和离线用例由设备代理另验。
- 测试结束后移除本轮新增的 Release、Debug、仪器包及私有夹具。复核各用户无三包登记，临时文件、相关进程与本轮启动的模拟器及专用连接均已清理。

## Stable 0.4.0 双源发布

2027-01-02，[PR #6](https://github.com/undertaker33/ElymBot/pull/6) 合并提交 `5f02720` 与标签 `v0.4.0-stable` 一致，仓库文件树与候选分支 `ddc918d` 相同。[GitHub](https://github.com/undertaker33/ElymBot/releases/tag/v0.4.0-stable) 已设为最新正式版，[Gitee](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.4.0-stable) 同步了版本类型、名称、发布正文和八件附件。

- 两端各匿名完整下载两份 APK 和六款插件。16 次下载均成功，逐件名称、长度和 SHA-256 与[阶段交付记录](#stable-040-阶段交付)一致。两源直链已补入[更新日志](../../../../updates/stable/v0.4.0/CHANGELOG.md#downloads)。
- GitHub `release-index` 提交 `f8a1cf0e7dac086114049e560942f04e821881e7`，Gitee `main` 提交 `e66ecd894b61dc1286ab6bb70ee7c6fb338c95c8`。两端的固定 Raw 地址和对应提交 Raw 地址均返回 HTTP 200，均为 46,057 字节，SHA-256 为 `8B988BCE8C98A18A5CB45347EAFBC3BCC653A97B53D57AAE47D3502F3DA9848B`，均通过应用内置公开根验签。
- Stable 频道包含 `0.4.0`、`0.4.0-debug` 两个版本码 14 的应用记录。原有 4 条插件记录保留，新增 6 条，最低宿主版本码 14。Alpha.5 完整保留。未以 Raw 回读代替设备端 OTA 或用户验收。T04 从本版发布后暂缓，待 T05 完成后接续。
