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
