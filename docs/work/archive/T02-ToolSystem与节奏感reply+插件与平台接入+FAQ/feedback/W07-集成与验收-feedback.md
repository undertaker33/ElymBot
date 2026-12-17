# W07 · 集成与验收 Feedback

## 2026-11-23 · Reply 集成

- 更新现有真实模型验收，从正式 App 配置页验证结构化工具能力，从专属会话发送固定文本探针，并核对该轮的 Reply 回执和聊天气泡。验收输出不记录服务标识和模型回复内容。

| Checklist 项 | 方法或命令 | 平台或产物版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T02.12` · A02、A15 | `:app:assembleDebug`，覆盖安装，`am start -W` 启动 `MainActivity` | Android 15 / API 35 模拟器，Debug `0.1.0` (`versionCode=1`) | 构建成功，覆盖安装后冷启动成功。设备 APK SHA-256 与本地产物一致，为 `446607F095351F7D78BC74E1186B19913F870FC6D5FFC862D2F4BF1C51CE3D63`。 | [Android 正式应用入口](../../../../../app/src/main/kotlin/com/elymbot/android/ElymBotApplication.kt) |
| `T02.12` · A02–A04 | `:app:assembleDebug :app:assembleDebugAndroidTest`，覆盖安装后由 `AndroidJUnitRunner` 运行 `ReplyHostIntegrationTest`、`AppSessionIntegrationTest`、`AppFailureIntegrationTest` 和 `RoomReplySubmitterTest` | Android 15 / API 35 模拟器，Debug `0.1.0` (`versionCode=1`) | 两 APK 均构建成功。App SHA-256 `BB4E9B6D360B048B642300E899F0453F3C4AE65A7E1645D930AD9F7BAB889DE3`，AndroidTest SHA-256 `D2BC152F56F83DA8A34523311319EE9AA01BFC4037DB29FC8E202518ED3FB671`。11 项中 8 项通过。两个 ReplyHost 测试和跨会话测试在合成 HTTP 夹具等待初始请求时超时，交 W02 定位。 | [W02 Feedback](W02-Android会话与投递-feedback.md) |
| `T02.12` · A02 | `ConfiguredModelAcceptanceTest` | Android 15 / API 35 模拟器，Debug `0.1.0` (`versionCode=1`) | App 的已保存配置没有分配文本模型，用例在发起模型请求前结束。真实模型验收待使用具备文本配置的设备执行。 | [真实模型验收](../../../../../app/src/androidTest/kotlin/com/elymbot/android/ConfiguredModelAcceptanceTest.kt) |

- 后续诊断使用 App SHA-256 `CD8D6A16952187D5A963941687D5C1E50B4ED43BE4EE0A00F394BF70316758D6` 和 AndroidTest SHA-256 `4C9CBA21CD81F4D583A8AE40CC0EED793B55F38151B87A94FE0B08C08CBE28F8`。单条 Reply 用例仍停在合成 HTTP 入口，测试服务读到的请求数为零。真实模型用例使用同一制品确认配置缺失。
- `:app:dependencies --configuration debugRuntimeClasspath` 显示基础 App 的工程依赖只有 `:core`。基础 APK 容器项为 ARM64 的 PRoot、loader 与 talloc。APK 中未发现 Ubuntu rootfs、NapCat、Linux QQ 或插件 DEX 包。

## 2026-11-23 · Reply 与装载复验

- MuMu Android 15 确认数字回环地址的夹具请求因调试版域名规则失败。改用已允许的 `localhost` 后，正式入口的到期释放、后台未读、跨会话隔离、不兼容模型、取消待发和网络失败重试通过。压缩后 HistoryRead 与检查点回退通过。运行命令、具体用例和制品哈希见 [W02 Feedback](W02-Android会话与投递-feedback.md)。
- 在完整 `ElymBotStorageTest` 的 28 项中，首次 27 项通过。视觉模型直接处理与回退用例改用 Reply 夹具后单项复验通过，保留图像探测缓存、原图投递、回退描述和主模型投影的检查。复验使用同一个 App APK，AndroidTest SHA-256 为 `7809045A5C8899E2309A46C1CC1F6D57720B16104E6B7A251FB51F8C4D99C4FB`。
- 独立编译 D8 的合成签名包在基础 App 进程中通过实际 `DexClassLoader` 生命周期测试。覆盖安装后启用失败、重试成功、更新失败保留旧版、停用与恢复，以及从持久记录恢复安装身份。制品和生成方法见 [W03 Feedback](W03-插件底座与分发-feedback.md)。
- 定时任务模块 `:plugins:scheduled-tasks:testDebugUnitTest :plugins:scheduled-tasks:assembleDebug` 通过，16 项单测无跳过。实际 AAR 的 `classes.jar` 通过 D8 生成只含 `classes.dex` 的插件 JAR，供宿主装配后验证正式触发。包级签名和系统调度尚未验收。

## 2026-11-23 · 现有正式发行基线

- 读取 [GitHub 最新发行 API](https://api.github.com/repos/undertaker33/ElymBot/releases/latest)，版本名称为 `v0.1.0`，标签为 `正式版`，资产只包含调试和正式 APK。正式 APK 的 API 摘要为 `6861704B7CA84E63A2E000A94F19EFAF69E8B2B2C57219E9A1EAC16E3907AC3B`，与已有本地正式 APK 完全一致。
- SDK Build Tools 37.0.0 的 `aapt dump badging` 核对同一 APK 为 `com.elymbot.android`、`versionCode=1`、`versionName=0.1.0`。`apksigner verify --print-certs` 核对其 V2 签名证书 SHA-256 为 `FD4EF592C4DDB82BB26411F977180F689313E8138F1795BA18064B301CF1928F`。此记录提供 A14 的已发布基线。候选包的版本检查、安装更新和异签拒绝待执行。

## 2026-11-23 · 定时任务集成验收制品准备

- 用实际 W05 AAR 生成的 DEX JAR 构建合成签名插件包。ZIP 条目为 `manifest.json`、`signature.bin` 和 `payload/plugin.jar`。使用临时 RSA 公私钥在本地签署清单并复验签名，清单绑定入口类、ABI、版本和 JAR 摘要。插件包 SHA-256 为 `EB41B036FD196C2029692C47AC6E38071117BF89FD748F6EC479F6459F5CC0B2`。此制品供宿主合成信任环境测试，正式发行和 Android 安装待验。

## 2026-11-23 · 设置、Reply 和目录联编复验

- App 和 AndroidTest 联编通过，MuMu 覆盖安装并冷启动成功。设置同卡的 FAQ 和关于、独立搜索、首次配置和模型页返回，在正常动画与关闭动画下通过定向测试。[W06 Feedback](W06-Android页面与引导-feedback.md)
- 同一 App 候选验证正式 Reply、跨会话、不兼容模型及 Room 投递的 12 个用例，全部通过。[W02 Feedback](W02-Android会话与投递-feedback.md)
- 修订为隔离目录与允许的本地 HTTP 域后，签名目录合成测试 5 项通过，包含签名缓存、主源摘要不符时拒绝备用，以及主源传输失败后核对备用文件摘要。[W03 Feedback](W03-插件底座与分发-feedback.md)

## 2026-11-23 · 定时任务和设置入口复验

- 基础 App `0DEC37D7CF4A539A70777879813F3BA66267BB0D1AC30D8E8F5074BF6456D116` 联编通过。检查 `:app:dependencies --configuration debugRuntimeClasspath`、APK ZIP 条目及 14 个 DEX 的 `dexdump -f` 类定义。基础 App 的工程依赖为 `:core`，容器原生文件限 ARM64 PRoot、loader 和 talloc。ZIP 无 rootfs、NapCat 或插件 JAR，DEX 无 QQ、定时任务、Commons Compress 或 XZ 的实现。
- 在 MuMu Android 15 / x86_64 实际装载新旧签名定时任务制品，覆盖新版引导状态持久化和旧版忙碌主会话排队。宿主启停的定向复验使用记录式调度器，覆盖取消唤醒、重新登记和保留待运行任务入队。[W02 Feedback](W02-Android会话与投递-feedback.md) · [W05 Feedback](W05-主会话定时任务-feedback.md)
- Compose 定向通过常见问题、关于、任务入口门禁和暂停任务手动运行。Activity 重建用例验证收到合成下载票据后回收。正式制品安装、任务启用和系统升级留作端到端验收。[W06 Feedback](W06-Android页面与引导-feedback.md)

## 2026-11-23 · 真实模型 Reply 复验

- MuMu 上已分配的真实文本模型接受自动结构化工具调用。能力探测使用与正式请求一致的工具选择后，App 定向用例 1/1 通过。同一 Reply 调用的两条消息均成功入账并按序可见，持久化投递时间相差 1,200 ms。[W01 Feedback](W01-Core工具与Reply-feedback.md)

## 2026-11-24 · 定时任务插件目录安装

- `:app:assembleDebugAndroidTest` 通过。MuMu Android 15 / x86_64 运行 `OfficialPluginDistributionRepositoryTest`（参数 `t02ScheduleUiProbe=true`），6 项通过，无跳过。从本地合成签名目录经 App 插件管理服务下载实际 W05 定时任务插件，验证启用、停用、无须重新下载即可重新启用和卸载清理。App SHA-256 `1C3D53993B2C631F6CF238A3571AC78F3F5F077D227A8B864909B201D2F43726`，AndroidTest SHA-256 `13D79307B9EC38979D39AC34ACDB3D1B167845B379B7919D605AE11D1EEC59BA`，定时任务签名包 SHA-256 `E9F1392B9F72F436D8830C8356114C0277A58A14490E0DB7641ECD9E235E51D2`。证据覆盖 A06、A07、A12 的安装路径和目录异常回归。[目录安装验收测试](../../../../../app/src/androidTest/kotlin/com/elymbot/android/runtime/pluginpackage/OfficialPluginDistributionRepositoryTest.kt)

## 2026-11-24 · 系统任务登记与重开补跑

- 以 `ef94a40` 构建隔离 Debug 探针，使用独立应用包名、本地签名测试目录和合成模型。定时任务经正式 App 服务创建，使用实际签名 W05 插件和正式的 WorkManager 装配。到期前，Android JobScheduler 可见登记的 `SystemJobService`，App 的任务运行表未出现提前触发。
- 在 MuMu Android 15 / x86_64 分别测试结束 instrumentation、正常 Activity 退后台后回收进程，以及后台进程仍存活但被冻结。自然到期未启动后台服务。手动请求系统执行和后续自然调度均出现 `user 0 is stopped` 的服务启动拒绝，同期系统用户状态查询为 `RUNNING_UNLOCKED`。受支持 ARM64 设备的自然唤醒仍待验。
- 重新进入 App 后，`ScheduledTaskWakeWorker` 实际运行。三个到期时间各有一条 `SCHEDULED/SUCCEEDED` 主会话记录、一个完成轮次和一条已送达的 App Reply，分别迟到约 198、97、78 秒。两个未更换安装身份的运行回执均确认。剩余一个发生在探针重装插件与终态回执交接并发时，App 保留成功记录但待写回标记仍在，已纳入旧安装回执处理的定向返工。

## 2026-11-24 · 启动和手动版本检查

- MuMu Android 15 / x86_64 定向复验启动及手动版本检查。App 管理服务启动时请求一次，HTTP 503 产生网络错误状态；再次发起自动检查未增加请求。手动检查复用该服务并识别更新，确认前未请求 APK。该用例使用合成本地 Release，覆盖 T02.04 的 A14 装配检查。[定向用例](../../../../../app/src/androidTest/kotlin/com/elymbot/android/runtime/pluginpackage/OfficialAppUpdateServiceTest.kt) · [联编制品摘要](W02-Android会话与投递-feedback.md#2026-11-24-高审-p2-媒体清理与授权快照修复)

## 2026-11-24 · ARM64 调度观察与签名插件装配

- 在 Android 16 / API 36 ARM64 设备上安装独立测试 App，由正式服务加载签名定时任务插件并登记一次任务。登记后正常退至后台，结束该测试进程，保留 Android JobScheduler 的任务。到期后观察 13 分 57 秒，系统任务处于 `ready`，App 进程未启动，任务运行表、轮次和投递表无记录。随后用 `cmd jobscheduler run -s` 请求系统在满足约束时执行，系统返回 `Running job`，后续 25 秒仍无进程或模型请求。未观察到该设备在进程结束后的自然唤醒。
- 超过 15 分钟后以正常 App 入口冷启动，定时任务插件的持久记录从零条增加为一条 `MISSED`。App 任务运行表、轮次表和投递表仍为空，没有模型请求。
- 同一设备安装独立 QQ 测试 App，App 管理服务从本地合成签名目录安装两个独立插件，`scheduled-tasks` 和 `qq` 均返回 `Completed`。QQ 新命令设置能力可读。通过正式宿主启动 QQ，Ubuntu rootfs 解包完成，容器内入口已写入 `install-base`（15%）状态。此处确认 ARM64 下签名安装及原生容器启动，登录码与收发继续实测。
- QQ 测试 App SHA-256 `6983EC06C9946685F7A7D3AF634E4A83C07CFC8AF6A23C8A555A528B06735006`。QQ 签名包为 65,735,084 字节，内层 JAR 65,734,240 字节，低于 64 MiB，外层 SHA-256 `FB5495F9788B00312A2CADF338FDA2B7FF7218CCF2F4F8E024BF65820D500379`。定时任务签名包 SHA-256 `78B2BEEEF349B60702272A3C63075F4647C39E0043FA853B5ED3450044B619A7`。测试签名与本地目录仅用于隔离环境。
- Ubuntu APT 基础依赖实际安装完成，随后入口停在 `download-installer`（45%），宿主报告 `FAILED/STARTUP`，没有出现登录码。保留初始现场后，使用同一 APK 安装的 PRoot、loader 与 talloc，在原隔离 Ubuntu 内通过 curl 分别请求固定安装器 API 与固定提交 Raw，均返回 HTTP 404。Desktop 同样收到 404。已验证 APK 仅包含核准的三项 ARM64 容器启动文件，未含 rootfs、可选插件 JAR、NapCat 或 Linux QQ 制品。

- 在同一 ARM64 探针中另建一次任务后正常退至后台，保留 App 进程。到期约 4 小时 32 分钟后，该进程仍存活，JobScheduler 显示任务为 `ready` 且未被领取，系统记录应用未停止，两项后台运行 AppOps 为默认允许，合成模型没有收到请求。该轮未观察到后台自然触发。

## 2026-11-24 · ARM64 QQ 在线安装与 NapCat 状态检查

- 同一 Android 16 / API 36 ARM64 真机隔离探针中的原固定安装器入口，在隔离 App 的 `download-installer`（45%）停住并返回 HTTP 404。按 [W04 在线运行来源恢复与资源 pin 复验](W04-QQ平台接入-feedback.md) 固定来源恢复后，两个固定 commit 上游源码与同版本 Shell 字节归档均逐项通过仓库已有 SHA-256 pin 核对；三项下载内容只写入该 App 的测试私有缓存。随后从 `run-installer`（65%）继续，下载 207,538,924 B ARM64 Linux QQ deb，安装目录出现 QQ 可执行文件，并推进到 `start-napcat`（96%）。
- 设备侧只读观察确认 QQ 与 NapCat 进程仍在运行，loopback 6099 与 6199 均监听。NapCat WebUI 在 6099 的 `GET /` 返回 HTTP 301。6199 的 listener 只证明端口监听，不代表已完成认证的 OneBot 反向 WebSocket 连接。
- 隔离 App UI 仍显示「正在启动 QQ」和「未登录 QQ」，未显示二维码。同一隔离 App 身份的 shell 对 NapCat `auth` 与 `CheckLoginStatus` 发出只读 POST，两者均返回 HTTP 200 且 `code=0`；登录状态为 `isLogin=false`、`coreReady=false`，`auth` 响应的 `qrcodeurl` 非空。未记录 token、二维码内容或账号信息。这只证明 NapCat 后端已生成二维码数据，不证明 App 展示二维码、扫码登录或消息收发。
- Probe Activity 的 180 秒是观察退出上限；观察结束时 App 和 guest 进程仍在运行。该结果不证明长时间稳定性。新固定 URL 的代码与 AAR pin 复验见 [W04 Feedback](W04-QQ平台接入-feedback.md)；尚未用干净 ARM64 真机和正式在线制品复验。

## 2026-11-25 · 网络策略修复与 ARM64 QQ 登录续验

- App 网络安全配置收敛到主 source set。主配置默认拒绝明文流量，仅对 `127.0.0.1` 开放；Debug 配置额外允许 `localhost`。移除旧 Debug manifest 与旧配置资源，新增 `NetworkSecurityPolicyTest` 检查 Debug 下两个 loopback 名称可用且外部域名不允许明文。
- 总控报告 Debug App 与 AndroidTest 构建成功，Release merged manifest 核对通过。解包检查 Debug APK 中的有效配置为 `base-config cleartextTrafficPermitted=false`，仅允许 `127.0.0.1` 和 `localhost`；Release 主配置仅允许 `127.0.0.1`。本轮只确认 AndroidTest 构建，未报告执行该 instrumentation test；旧 Release APK 不作为本轮证据，未确认新的 Release APK 行为。具体构建命令未随本轮结果提供。
- 用户手动覆盖安装同证书、`versionCode=1` 的隔离辅助 APK，SHA-256 为 `09800FCDDD712EBC91AEC0669D04FF38469E3C7E9598B2643DCF184B5F97B197`；总控核对设备已安装字节与候选一致。保留此前已安装的 Linux QQ，不重复执行已经验证过的启动流程。
- 正式插件页面显示 `WAITING_FOR_LOGIN` 且二维码可见。用户确认扫码后，界面显示「已连接」、二维码移除，OneBot loopback WebSocket 已建立。账号栏仍显示「未登录QQ」，账号身份字段待排查；该状态不足以确认身份信息已正确呈现。未验证消息发送或接收。
- 本轮是真机登录界面与 loopback 连接的续验，不关闭 QQ Checklist：真实 QQ 身份状态、OneBot 消息往返、后台/锁屏及断线重连仍待验证。

## 2026-11-30 · 底座稳定基线与隔离 App 联编

- 稳定底座代码提交为 `9598ba3fc5e64cafd6fd60616e4dadae6924c184`。本提交包含五项 App 底座与 QQ 被动候选/设置规则实现，40 个源码和测试文件；不包含旧 Compose 页面草稿、双语页面资源、`QqPlatformUiTest`、本地 AGENTS 或个人配置。
- Core/QQ 复用前序对未变更 Core/QQ 源码的定向验证：`:core:test :plugins:qq:testDebugUnitTest :plugins:qq:assembleDebug --offline --console=plain`，Core 81 项与 QQ 62 项测试通过，QQ Debug AAR 组装通过。该组未在本次隔离 App 树重复运行。
- 隔离于稳定提交的干净 worktree，在 Android SDK 环境下执行 App 验证：

```powershell
$env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android/Sdk'
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest --offline --console=plain
```

  结果为 `BUILD SUCCESSFUL`，78 个 Gradle task 执行完成。JUnit XML 实数为 8 suites、22 tests，failures 0、errors 0、skipped 0。Debug APK 与 AndroidTest APK 均成功组装；未运行 instrumentation。
- 此证据属于 JVM 单元测试与 Android APK 编译/组装。未连接设备或运行 ADB/connected 任务，未在真实 Room 8 数据库上执行 8→9 迁移，也未做 QQ 插件到 App 的真机收包集成验证。
- 候选观察采用可选 Core 能力 `QqInboundCandidateObservationSink`，由现有 `PlatformInboundSink` 在插件 `start` 时传入；旧插件无需改变既有 `start` 签名，不实现可选能力时只是不记录候选。QQ 插件通过 OneBot `get_login_info` 和当前连接代际确认账号，观察通过解析且账号匹配的非自身入站事件；只传账号、发送者/群的 ID 与可选名称，不传消息正文、不调用模型、不改既有白名单裁决。数据库按插件、渠道、账号、安装实例、候选类型及群作用域隔离。
- `listQqFriends`、`listQqGroups` 和 `listQqGroupMembers` 从 Room 读取观察结果。有效连接下尚无观察记录时返回 `Available(emptyList())`；未连接或无法确认当前身份时返回 `NOT_CONNECTED`。`QqDirectoryEntry.name` 可空，缺名时页面以 ID 展示。Room 8→9 的 `MIGRATION_8_9` 仅新增 `platform_launch_selection` 与 `qq_observed_candidates` 表，不删除或改写既有数据。未保存平台选择时默认选择当前可用平台，保存的显式空集保持空集；QQ 候选表初始为空，观察候选不会自动加入白名单。
- `QqPlatformSettings` 数据类字段与既有 JSON 字段名、修订号保持不变；Core 契约注释标明 `ignoreAtAllEventEnabled`、`replyOnAtOnlyEnabled` 为 QQ 专属项，其余字段仍为通用设置。规则拒绝分别返回 `INVALID_KEYWORD_PATTERN`、`INVALID_COMMAND_ALIAS`、`INVALID_RATE_LIMIT` 等可区分原因。关键词 regex 必须可编译；命令别名不能覆盖 `op`、`deop`、`wl`、`dwl`，旧格式的合法斜杠别名继续兼容；限频窗口和消息上限必须为正，`STASH` 暂存数量/时长必须为正，`DROP` 的旧 `maxStashedMessages=0` 占位仍有效。

### 稳定底座变更文件

- Core 契约：`core/src/main/kotlin/com/elymbot/core/contract/QqPlatformDirectoryContracts.kt`、`core/src/main/kotlin/com/elymbot/core/contract/QqPlatformSettingsContracts.kt`。
- App 数据、存储与启动：`app/build.gradle.kts`、`app/src/main/kotlin/com/elymbot/android/MainActivity.kt`、`app/src/main/kotlin/com/elymbot/android/data/AppearancePreferences.kt`、`app/src/main/kotlin/com/elymbot/android/data/ElymBotDatabase.kt`、`app/src/main/kotlin/com/elymbot/android/data/PlatformStorage.kt`、`app/src/main/kotlin/com/elymbot/android/data/SessionStorage.kt`。
- App 插件更新：`app/src/main/kotlin/com/elymbot/android/runtime/pluginpackage/AppHostManagementUiService.kt`、`app/src/main/kotlin/com/elymbot/android/runtime/pluginpackage/AppUpdateInstallCompletion.kt`、`app/src/main/kotlin/com/elymbot/android/runtime/pluginpackage/PluginUpdateAvailability.kt`、`app/src/main/kotlin/com/elymbot/android/runtime/pluginpackage/PluginVersionComparison.kt`。
- App 会话、平台与接口：`app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`、`app/src/main/kotlin/com/elymbot/android/session/ExternalConversationTimeline.kt`、`app/src/main/kotlin/com/elymbot/android/session/PlatformBatchActions.kt`、`app/src/main/kotlin/com/elymbot/android/session/PlatformLaunchSelection.kt`、`app/src/main/kotlin/com/elymbot/android/session/QqObservedCandidateScope.kt`、`app/src/main/kotlin/com/elymbot/android/ui/ElymBotApp.kt`、`app/src/main/kotlin/com/elymbot/android/ui/ElymBotUiService.kt`。
- App JVM 测试：`app/src/test/kotlin/com/elymbot/android/data/AppearancePreferencesTest.kt`、`app/src/test/kotlin/com/elymbot/android/runtime/pluginpackage/AppUpdateInstallCompletionTest.kt`、`app/src/test/kotlin/com/elymbot/android/runtime/pluginpackage/PluginUpdateAvailabilityTest.kt`、`app/src/test/kotlin/com/elymbot/android/runtime/pluginpackage/PluginVersionComparisonTest.kt`、`app/src/test/kotlin/com/elymbot/android/session/ExternalConversationTimelineTest.kt`、`app/src/test/kotlin/com/elymbot/android/session/PlatformBatchActionsTest.kt`、`app/src/test/kotlin/com/elymbot/android/session/PlatformLaunchSelectionTest.kt`、`app/src/test/kotlin/com/elymbot/android/session/QqObservedCandidateScopeTest.kt`。
- QQ 插件：`plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/OneBotMessageParser.kt`、`plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqIdentifier.kt`、`plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqInboundPolicy.kt`、`plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqOneBotInboundAdapter.kt`、`plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqOneBotLoginIdentity.kt`、`plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqOneBotReverseWebSocketServer.kt`、`plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqPlatformSettingsStore.kt`、`plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqPluginEntrypoint.kt`。
- QQ JVM 测试：`plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqInboundCandidateObservationTest.kt`、`plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqNapCatLoginApiTest.kt`、`plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqOneBotLoginIdentityTest.kt`、`plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqPlatformPluginHandleRetryTest.kt`、`plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqPlatformSettingsStoreTest.kt`。

## 待验

- 已启用插件的任务正式入口、系统自然唤醒、ARM64 QQ 与平台投递、正式双源分发及同签名 App 更新仍待按 A01–A17 验收。

## 2026-12-01 · 页面实施合并构建与 Meizu 验收

- v3 QA 配置以同一份插件代码验证合成签名 scheduled-tasks v0.3，以及 QQ v0.3/v0.4 目标。
- 最新合并构建中，Core 76 项、App JVM 25 项、QQ 64 项（含 2 项媒体测试）、定时任务 20 项通过；Android 基础 APK 与 AndroidTest APK 构建通过。
- Meizu 升级前界面显示 3 项可更新。由 UI 将 QQ 更新到 v0.4 后，白名单和 revision 保持不变，更新红点清除。定时任务列表和表单均能打开；显式空的平台选择经进程重启后仍显示「No Selection」。重新选择平台后，一键启动和停止均完成。
- 新生成的 AndroidTest 专用 APK 安装被系统以 INSTALL_FAILED_USER_RESTRICTED 拒绝。新增的定时任务双目标合成用例、签名更新失败与截断用例目前只确认编译，未执行。
- 按用户要求，人工验收仍待进行：QQ 登录、真实私聊/群聊及候选观察，DeepSeek 中文回归，真实定时任务自然触发回调，以及正式发布验证。较早的一次独立自然触发探针登记了任务，worker 报告 SUCCEEDED，但没有 Room 会话记录或模型调用，唤醒证据不明确，不计为通过。

## 2026-12-01 · Meizu 合成模型回合与规则页复核

- Meizu 安装的是 v3 QA 精确产出的签名 QQ 与 scheduled-tasks v0.3 插件。实际 App 通过合成 OpenAI-compatible loopback 完成一轮：结构化工具探测结果为支持；服务先返回普通正文，随后仅一次有界纠偏提交 Reply，省略 delayMillis，最后返回空 STOP。界面只出现一条中文 Reply，未显示协议错误。此结果证明合成 loopback 的 App 回合可用，不代表 DeepSeek 真实服务行为。
- 当前最终规则页对照帧测量为 P95 17ms（对照值 73ms）；76 帧中有 2 帧卡顿，P99 桶位为 250ms。长帧仍应如实披露，不据此声称无卡顿。
- Meizu 上验证了减少动效设置开启时 Sheet 打开、Android Back 返回和点击遮罩关闭；检查后恢复标准动效。
- 真实 DeepSeek 中文回归、QQ 登录与实际私聊/群聊及候选观察、定时任务自然触发回调仍待人工验证。自然触发结果暂不记录；本节的合成 loopback 结果不替代这些验收。

## 2026-12-01 · Meizu 一次性定时任务冷启动恢复观测

- Meizu 隔离 v3 签名 QA 环境中，从正式 App 打开定时任务页并保存一个自有的一次性任务，计划时间为本地 02:28。App 转到后台后，未使用 force-stop，终止了对应的精确 Debug 进程；包状态仍为 stopped=false，JobScheduler 中保留着该任务的 SystemJobService 超时作业。
- 到期后持续观察 5 分钟：约束已满足、任务保持 ready、App 进程不存在，但没有 worker 尝试或模型调用。执行显式 cmd jobscheduler run --satisfied 后系统回应 Running job；随后仍是 ready 状态、进程不存在，WorkManager SQLite 为 ENQUEUED、attempts=0。该段证据不构成自然回调成功，未确认未启动的原因。
- 本地 02:33:40 冷启动 App 后，任务在 15 分钟窗口内恰好恢复一次。Room 结果为 (SCHEDULED, SUCCEEDED, 1 次, 延迟 342.2 秒, receiptPending=0)。
- 主会话历史共 2 个 COMPLETED 轮次及 2 条 APP_TRANSCRIPT DELIVERED 记录，分别对应普通合成回合和冷启动恢复后的合成定时回合，各一条。两次 Reply 都省略 delayMillis，持久结果均为 0。没有外部投递目标连接，也没有使用真实模型。

## 2026-12-01 · Meizu 调度器 ready 状态独立诊断

- 另做小型独立探针，使用未分配真实任务目标和模型的合成任务，计划时间为本地 09:51。精确 QA 进程退出时未执行 force-stop，包状态为 stopped=false；调度任务从 waiting 转为 ready。
- 显式执行 cmd jobscheduler run --satisfied 后系统回应 Running job。之后 12 次采样仍全部为 ready，App 进程不存在；定向 Android 进程事件日志及 WorkManager/SystemJobService 标签没有相关记录，WorkManager 仍为 ENQUEUED、attempts=0。该结果不证明自然任务已执行。
- RUN_IN_BACKGROUND 与 RUN_ANY_IN_BACKGROUND 的 AppOp 为默认 allow，standby bucket 为 ACTIVE，系统限制标签为 adaptive_bucket。静态复核未发现具体的 worker 构造或 dispatch 源码缺陷；供应商或 Android 调度原因仍未确定。此前已证明的恢复路径仍只有重新打开 App 后恢复执行。
- A11 保持待验；本探针不改变其状态。

## 2026-12-01 · Alpha 发布与匿名双源核验

- 用户发布 GitHub Alpha tag，指向 T02 commit 9c8c9ac，并同步到 Gitee。匿名双源核验确认 GitHub 与 Gitee 提供相同签名索引和三份制品。
- 发布检查不代表设备端验收。App 内渠道切换与更新安装、定时任务实际使用及插件页用户问题仍待验证；T02 保持未验收。

## 2026-12-03 · App 包身份、更新索引与数据库迁移核验

- 稳定构建运行 `:app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease --offline --console=plain`，构建通过。另运行 `:app:processDebugMainManifest -PelymbotReleaseChannel=alpha --offline --console=plain`，合并 Manifest 确认 Alpha Debug 包名 `com.elymbot.android.alpha.debug`、标签 `ElymBot-α` 和 `alpha` 频道标记。
- Stable Debug APK 与对应 AndroidTest APK 安装后，执行 `adb shell am instrument -w -r -e class com.elymbot.android.runtime.pluginpackage.OfficialAppUpdateServiceTest com.elymbot.android.debug.test/androidx.test.runner.AndroidJUnitRunner`，结果 `OK (14 tests)`。测试使用受控签名索引和本地 HTTP 响应，覆盖 Debug signer 匹配/不匹配、Release 与 Debug 记录选择、缺失更新记录、Alpha 旧包名拦截及已安装版本与索引版本相等时的 `UP_TO_DATE`；稳定 APK 的 `versionCode=1`，因此更低正整数版本记录的情况未实测。测试不是公开索引或双源 OTA 验收。
- Room v9 到 v10 的定向迁移用例在 Android 设备上 `OK (1 test)`。该结果只证明迁移用例，不代表从已发布 Alpha.1 包完成 App 覆盖安装。
- App sidecar 校验接受带正确频道元数据的 Stable Release 与 Stable Debug APK；错误频道和其他 Debug 签名均被拒绝。Release-index 脚本完成 AST 语法核对，并以本地生成的 RSA 签名索引验证 Stable `app` 与 `debugApp` 记录；输入中的已签 Alpha.1 频道记录被保留，Alpha `debugApp` 和不完整的 Debug 输入组被拒绝。该合成索引未发布。
- 复制历史包身份用于解释新旧升级边界：已发布 Stable `v0.1.0` 为 `com.elymbot.android`、`versionCode=1`，Release 证书摘要见前文「现有正式发行基线」；Alpha.1 tag `Alpha` 指向 `9c8c9ac`，该源码的 Alpha 包名仍是 `com.elymbot.android`，Room schema 为 v9，既有发布记录为 `0.2.0-alpha.1` / `versionCode=2`。新 Alpha.2 使用独立包名 `com.elymbot.android.alpha`，Room v10，与旧 `.android` 包的数据隔离；从 Alpha.1 到 Alpha.2 的覆盖安装未执行。
- 本节不记录页面 UI 或公开候选 OTA 结果；相应证据待实际验收后追加。T02 仍未验收。


<a id="alpha-2-candidate-2026-12-03"></a>

## 2026-12-03 · T02 页面集成与 Alpha.2 发布候选

- **源码与构建。** 页面经复审后合入 T02 `75c1493`。最终候选构建自 `659d0a1`，区别为定时任务插件两语说明校正。合并后运行 `:app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest --offline --console=plain` 通过，JVM 31/31。最终 APK 运行 `:app:assembleRelease -PelymbotReleaseChannel=alpha --offline --console=plain` 通过。
- **受控页面验证。** 魅族上的 QQ 拒绝原因滚动、插件进度、App 更新进度、关于页共 4 项通过。进度测试使用可控状态流，覆盖续传字节与百分比、HTTP 200 对应归零、校验、插件安装、失败与重试。更新服务 14 项和 Room 9→10 迁移 1 项的证据见上节。
- **APK 静态核验。** `aapt`、`apksigner` 与严格 sidecar 核对 `com.elymbot.android.alpha`、`0.2.0-alpha.2`、`versionCode=3`、桌面名称 `ElymBot-α`、`alpha` 渠道和正式签名。APK 内的目录根 DER 与仓库一致，SHA-256 为 `ce097ac1f107e93d5d2f899376171c70f29a59ab60500924278b0358b1a871a2`。
- **插件静态核验。** 两个 `arm64-v8a` 插件由 `scripts/package-plugin.ps1` 生成并由目录脚本验签。最终改动仅涉及 App 字符串，沿用合并提交所产插件。已签本地目录保留线上两个 `0.1.0-alpha.1` 原记录，并加入两个 `0.1.0-alpha.2`。
- **实际目录与安装。** 魅族的预览版从公开 Alpha 索引看到 QQ 和定时任务 `0.1.0-alpha.1`，经详情页下载并启用旧版定时任务。该安装保留为后续线上升级的起点。
- **实际设备覆盖与共存。** 魅族先安装独立预览包名、同渠道、同正式签名的内部 vc2 夹具，再由 ADB 覆盖到 vc3。最终 APK 重装并正常启动。Stable 本地 vc4 与 Alpha.2 在同机均可启动，包名和数据目录独立。最终 APK 的关于页显示 `0.2.0-alpha.2 (3)`，对当前公开旧包名记录显示「未找到更新信息」。
- **公开 OTA 边界。** 公开 Alpha.1 仍是旧包名。公开 App 内更新和两个新版插件的线上升级使用各自渠道制品发布后另行验收，候选与双源索引待授权。定时任务后台自然唤醒归 T03。

| 发布资产 | 字节数 | SHA-256 |
| --- | ---: | --- |
| `ElymBot-v0.2.0-alpha.2.apk` | 12477241 | `578d2281d32cfa8800567c3b12d4093ac6fe91f83f1b62c4c520f086ecc9d5ba` |
| `qq-0.1.0-alpha.2.elymbot-plugin` | 65752347 | `ef2fa3274351a95ce48e41e2da8225ac8c9c2ae3f3371a241d20b4b846415992` |
| `scheduled-tasks-0.1.0-alpha.2.elymbot-plugin` | 203043 | `0b0c35fdf4037ad9855cbbec7883e29c9407de461a04a2b65c924cccae651e05` |

<a id="alpha-2-a10-a12-2026-12-03"></a>

## 2026-12-03 · A10、A12 真机复验与 Alpha.2 重打

- **A12 目录推荐。** `928bded` 为只读目录工具提供已验签、兼容且尚未安装的插件列表。运行时仍在恢复或缺少已验签目录时返回不可用。魅族上使用已配置的真实模型，模型只推荐未安装的 `qq@0.1.0-alpha.1`，识别定时任务已安装，并说明安装由用户操作。安装状态检查确认 QQ 仍未安装。
- **A10 创建与修改。** 使用基于 `30f718f` 的独立本地 Release 测试构建，包名、频道和 APK 签名与正式 Alpha 相同，通过隔离测试索引从官方签名的 `scheduled-tasks@0.1.0-alpha.1` 升到 `0.1.0-alpha.2`。App 主会话真实模型于 09:14 免确认创建 `A10Water`，聊天保留一个可打开的任务入口，计划为 09:44、时区 `Asia/Shanghai`。拒绝调整到 10:15 后仍是 09:44，批准另一项修改后变为 11:00。强制停止再打开 App，仍可从原聊天入口查看任务详情。
- **A10 立即运行。** 初次试跑生成执行记录，但模型把 `Drink water` 当作普通对话并误称任务不存在。`1acc74a` 为手动和计划触发提供仅模型可见的任务上下文。手动提示词仍原样显示，自动触发的提示词在聊天中隐藏。包含修复的隔离测试构建上，11:07 一次真实模型调用仍报「模型服务响应格式异常」，原因未查明。11:10 和 11:11 两次均记录「已完成 · 手动触发」，聊天显示原始用户消息及正确的喝水提醒，任务计划保持不变。
- **本地构建与仪器测试。** `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest --offline --console=plain` 成功。JVM 通过 34/34，含 3 项目录工具回归。魅族 ARM64 使用签名测试插件，在 `ScheduledTaskHostIntegrationTest` 中运行 `scheduledPromptProjectionHidesOnlyAutomaticInputsAndKeepsBothInHistory` 与 `runNowPersistsOnceAndWaitsForTheBusyMainSession`（`am instrument -w -e t02ScheduleProbe true` 并限定这两项），通过 2/2。
- **最终发布候选。** T02 任务分支从 `1acc74a` 的无未提交运行时代码重打（仅验收记录在整理）。`./gradlew :app:assembleRelease -PelymbotReleaseChannel=alpha --offline --console=plain` 成功。`aapt dump badging` 确认 `com.elymbot.android.alpha`、`ElymBot-α`、`0.2.0-alpha.2`、`versionCode=3`。`apksigner verify --print-certs` 核对正式证书 SHA-256 `fd4ef592c4ddb82bb26411f977180f689313e8138f1795ba18064b301cf1928f`，sidecar 使用 `-Variant release -ExpectedChannel alpha -ValidateOnly` 通过。APK 中官方目录根 SHA-256 与仓库一致（`ce097ac1f107e93d5d2f899376171c70f29a59ab60500924278b0358b1a871a2`）。
- **实际装机与验证范围。** 正式候选覆盖本地测试构建后，魅族「关于」显示 `0.2.0-alpha.2 (3)`，定时任务已恢复为当前公开目录可安装的 `0.1.0-alpha.1`，验收任务保持暂停。已公开的 App 条目仍是旧包名的 Alpha.1，候选显示「未找到更新信息」。本轮的插件升级和真实模型测试使用本地测试索引与签名插件。公开 Release、双源索引与线上升级尚未执行，系统后台自然唤醒归 T03。QQ 本轮只验证目录推荐。
- **最终制品。** APK 以下表为准。两个插件的模块输入未变，沿用先前签名的 Alpha.2 包与签名目录输入。

| 发布资产 | 字节数 | SHA-256 |
| --- | ---: | --- |
| `ElymBot-v0.2.0-alpha.2.apk` | 12477441 | `e335ef34b44552f4c1cf04abf9676c9c24e4dde13060aa3db823985ad8177a28` |
| `qq-0.1.0-alpha.2.elymbot-plugin` | 65752347 | `ef2fa3274351a95ce48e41e2da8225ac8c9c2ae3f3371a241d20b4b846415992` |
| `scheduled-tasks-0.1.0-alpha.2.elymbot-plugin` | 203043 | `0b0c35fdf4037ad9855cbbec7883e29c9407de461a04a2b65c924cccae651e05` |

<a id="alpha-2-publication-status-2026-12-03"></a>

## 2026-12-03 · Alpha.2 双源发布核验

- **Release 与制品。** GitHub 版本预发布 tag `v0.2.0-alpha.2` 指向 `c4f03ac`。Gitee 同版本 Release ID 为 `1400582`。两端均匿名完整下载了 APK、QQ 插件包和定时任务插件包，文件名、大小及 SHA-256 与上方最终 Alpha.2 候选表一致。[GitHub Release](https://github.com/undertaker33/ElymBot/releases/tag/v0.2.0-alpha.2) · [Gitee Release](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.2.0-alpha.2)
- **索引。** GitHub `release-index` 分支提交 `a0d233a`，Gitee `main` 提交 `57023d1`。两端默认 Raw 地址返回相同的 6,941 字节，SHA-256 为 `0ffba32fcc230f6ed65de104151b7738dcaa83708b3e7267c0dda26ff880ebfc`；索引通过官方根 RSA 签名验证。`channels.alpha.app` 指向 `com.elymbot.android.alpha` / `0.2.0-alpha.2` / `versionCode=3`，插件目录保留两个旧 `0.1.0-alpha.1` 条目并包含两个新版 `0.1.0-alpha.2` 条目。
- **设备与验收。** 此前装机测试使用正式签名的 Alpha.2 候选 `0.2.0-alpha.2 (3)`。发布后未实测设备端 App OTA 安装或 QQ 功能；此前记录的验收限制保持不变，T02 仍未通过用户验收，系统后台自然唤醒仍归 T03。

<a id="t02-alpha-host-version-cutover"></a>

## T02 下次 Alpha 发布 · 插件门槛直接切换

用户已确认本次直接切换。下次 Alpha 发布启用签名目录中的门槛字段。旧版 `0.2.0-alpha.2` 的严格解析器会拒绝含未知插件字段的共享索引，应用内检查更新和插件目录刷新都会受影响。该次 `CHANGELOG.md` 必须明确提示旧版用户从 GitHub Release 手动下载并安装新版 APK。历史 Alpha.1 的包名不同，按新包安装。

用仍应提供的签名插件包及当前核验通过的双源直链重建 `channels.alpha.pluginDirectory`。首个条目从空目录开始生成，后续条目传入上一轮新生成的目录与签名，按首次随发 APK 回填以下字段。Alpha.1 发行标签已改为 `v0.2.0-alpha.1`，重建时核验新标签的附件直链。

| 插件版本 | `minHostVersionCode` | `minHostVersionName` |
| --- | --- | --- |
| `qq@0.1.0-alpha.1`、`scheduled-tasks@0.1.0-alpha.1` | 2 | `0.2.0-alpha.1` |
| `qq@0.1.0-alpha.2`、`scheduled-tasks@0.1.0-alpha.2` | 3 | `0.2.0-alpha.2` |

当次如有新增或更新的插件，使用随发 APK 的版本。仅更新 App 时，沿用原签名插件包，不把旧插件提升到本次 APK 的门槛。新索引按[双源制品与索引顺序](../../../../rules/发布与签名规则.md#双源制品与索引顺序)同步。

<a id="alpha-3-gitee-index-2026-12-03"></a>

## 2026-12-03 · Alpha.3 发版前 Gitee 索引复验

- App 更新和插件目录共用的索引提供器，允许 Gitee 索引重定向到 `giteeusercontent.com` 及其子域名，保留 HTTPS、端口、用户信息和片段校验。APK 与插件包备源当前均由 `gitee.com` 跳转到 `foruda.gitee.com`，已有下载规则覆盖。
- `:app:testDebugUnitTest` 通过 43/43，包含域名边界、仿冒域名和 URL 限制回归。最终版 Alpha Debug 在魅族运行 AndroidTest 定向用例，2/2 通过，分别覆盖 Gitee 302 后的索引验签和签名 App 制品地址的域名限制。Alpha 频道的本地 `0.2.0-alpha.2-gitee-validation (3)` Release APK 构建成功，签名证书与公开 Alpha 一致。
- 魅族 20 Pro、Android 16、ARM64 新建测试用户，首次启动 App 时无索引缓存。设备未配置系统 HTTP 代理，GitHub Raw 直连连接重置，Gitee Raw 匿名请求跟随一次重定向后返回 HTTP 200。「关于」手动检查后显示「已是最新版本」，「插件」刷新后显示 QQ 与定时任务的 `0.1.0-alpha.2`。线上仍提供 Alpha.2 签名索引，结果覆盖两个正式入口的 Gitee 索引回退。

<a id="alpha-3-release-candidate-2026-12-03"></a>

## 2026-12-03 · Alpha.3 签名发布候选

- 从 T02 干净提交 `a316fd3` 构建。App 使用 `.\gradlew.bat :app:assembleRelease -PelymbotReleaseChannel=alpha -PelymbotAlphaBaseVersionName=0.2.0 -PelymbotAlphaSequence=3 -PelymbotAlphaVersionCode=4 --offline --console=plain`。QQ 由 `scripts/package-plugin.ps1` 构建独立签名包，版本为 `0.1.0-alpha.3`，ABI 为 `arm64-v8a`。
- APK 实测包名 `com.elymbot.android.alpha`，版本 `0.2.0-alpha.3 (4)`，清单渠道为 `alpha`。App sidecar 的 `-ValidateOnly` 通过，`apksigner verify --print-certs` 确认正式证书 SHA-256 为 `fd4ef592c4ddb82bb26411f977180f689313e8138f1795ba18064b301cf1928f`。APK 内目录根 DER 与仓库一致，SHA-256 为 `ce097ac1f107e93d5d2f899376171c70f29a59ab60500924278b0358b1a871a2`。
- QQ 发布者签名、载荷摘要、Ubuntu rootfs 摘要和启动脚本校验常量均通过制品核对。真机结果见[索引直连复验](#alpha-3-gitee-index-2026-12-03)和[QQ 冷启动验证](W04-QQ平台接入-feedback.md#alpha-3-qq-cold-start-2026-12-03)。
- Alpha.1 两个既有插件均从更名后的两端 Release 直链匿名完整下载，大小和摘要与已签目录匹配。Alpha.2 既有插件沿用已验证的发行附件。四个历史插件条目已按随发版本重建本地签名输入，门槛分别为 2、3。新 QQ 插件将在两端资产核验后按门槛 4 加入。
- GitHub 与 Gitee 的公开签名索引仍一致，SHA-256 为 `0ffba32fcc230f6ed65de104151b7738dcaa83708b3e7267c0dda26ff880ebfc`，App 条目仍为 `0.2.0-alpha.2`，两类插件各保留 Alpha.1、Alpha.2。当前交付范围为本地发布候选。用户发布 GitHub 预发行版后继续核验、镜像和索引同步。公开渠道 OTA 与正式插件生命周期继续待验。 [Alpha.3 更新日志](../../../../../updates/alpha/v0.2.0-alpha.3/CHANGELOG.md)

| 发布资产 | 字节数 | SHA-256 |
| --- | ---: | --- |
| `ElymBot-v0.2.0-alpha.3.apk` | 12497093 | `ba8555300bc89b8b39e7d00c02fd79d1bb75bb778ddb037b1cdb34b4eff49861` |
| `qq-0.1.0-alpha.3.elymbot-plugin` | 65755719 | `a60596c664984dd8a0ddb791900fb3a616b2f4d1b9425bcfb8776653688a72da` |

<a id="alpha-3-publication-2026-12-03"></a>

## 2026-12-03 · Alpha.3 双源发布

- GitHub 预发行 tag `v0.2.0-alpha.3` 指向 `5791b09`，与构建提交 `a316fd3` 的 App、Core、插件、脚本和 Gradle 构建输入一致。Gitee 同名预发行 ID 为 `1403265`，使用 GitHub 发布说明。[GitHub Release](https://github.com/undertaker33/ElymBot/releases/tag/v0.2.0-alpha.3) · [Gitee Release](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.2.0-alpha.3)
- 两端均匿名完整下载 APK 与 QQ 签名插件，HTTP 200，文件名、字节数和 SHA-256 与[发布候选](#alpha-3-release-candidate-2026-12-03)一致。定时任务沿用原发布资产。
- 签名索引同步到 GitHub `release-index` 的 `7c75a45` 与 Gitee `main` 的 `73233ad`。GitHub Raw 在缓存刷新后与 Gitee Raw 匿名返回同一份 8,801 字节索引，SHA-256 为 `c7f3d5187a4d3728fd742c5d7c251894f3472b88a51b5fdf101d26b685674498`，两份响应均使用 App 内官方根 DER 验签通过。
- Alpha App 条目为 `0.2.0-alpha.3`、`versionCode=4`。目录保留 QQ 与定时任务的 Alpha.1、Alpha.2 各两项，按首次随发宿主回填门槛 2、3，并加入门槛为 4 的 `qq@0.1.0-alpha.3`。Alpha.2 用户按更新日志手动覆盖安装。

<a id="alpha-3-release-qa-2026-12-04"></a>

## 2026-12-04 · Alpha.3 正式插件生命周期、宿主恢复与立即运行

- **正式插件市场。** 魅族 20 Pro、Android 16、ARM64 的独立临时用户使用 Alpha Debug 宿主，从公开签名目录安装 `qq@0.1.0-alpha.2`。宿主 versionCode 3 时，Alpha.3 详情显示需要宿主 `0.2.0-alpha.3 (4)`，无安装入口。宿主升级到 4 后，市场仍将 QQ 聚合为一项，升级到公开签名的 `qq@0.1.0-alpha.3`，可查旧版详情。随后从正式插件页停用、卸载及重装，重装后显示已启用。
- **宿主恢复修复。** Android 16 在已加载的安装载荷旁生成 `payload/oat/plugin.jar.cur.prof`，升级宿主后同一路径也可留下空 `oat` 目录。旧校验会判定为未签名载荷并使插件不可用。恢复时只容忍这两个已观察到的旧状态，其余额外文件及符号链接继续拒绝。DexClassLoader 从宿主代码缓存中加载经大小和 SHA-256 复核的只读 JAR 副本。临时用户覆盖升级到修复 Debug 包后，原正式签名 QQ 插件重开恢复为「已启用」，无需重装。通过 ADB 确认缓存中的只读 JAR 与签名载荷大小一致。
- **构建与仪器测试。** `:app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest` 使用 Alpha 频道、versionCode 4、`0.2.0-alpha.3-art-validation`，JVM 43/43 通过，两个 APK 构建通过。修复后的魅族定向仪器测试 3/3 通过，覆盖签名插件升级失败保留旧版、旧 profile 与空目录恢复及反例、立即运行主会话只留一轮。立即运行用例使用签名的定时任务测试插件和合成目标，两个外部目标各有一条记录，失效后分别标记 `STALE`，App 历史不重复。此前同机通过的两个 App OTA 下载与校验用例沿用为合成证据。一次真实模型的响应格式异常缺少原始响应证据，具体原因仍待确认。
- **公开 App 更新。** 在同一隔离用户使用支持新索引格式、正式 Release 签名的 versionCode 3 起点包。「关于」通过公开索引提示可更新至 Alpha.3，下载操作进入系统安装来源权限流程。Flyme 安装器首次启动提示需用户确认联网，停在确认前。公开 App OTA 完整下载与安装、新版真机 QQ 登录和消息互通仍待验。
- **清理。** 原用户正式 Alpha.2 APK 已恢复，原用户应用数据保留。已切回原用户，确认测试用户及其数据已清除。

<a id="t02-qq-tool-rework-2026-12-04"></a>

## 2026-12-04 · QQ 收发与工具结果可靠性复验

范围见[用户返工要求](../QQ收发与工具结果可靠性-返工要求.md)和 [T02 Checklist](../T02-ToolSystem与节奏感reply+插件与平台接入+FAQ-checklist.md#t02-qq-tool-rework-checklist)。

本轮验收返工于北京时间 05:44 开始，基线为 T02 提交 `a3fe45d`，验证构建输入为 `d9c7eb9`。测试运行在 Windows Gradle Wrapper 和魅族 20 Pro、Android 16、ARM64 真机上，临时 APK 使用独立 Android 用户。

- Core `:core:test` 109/109，QQ `:plugins:qq:testDebugUnitTest` 97/97，App `:app:testDebugUnitTest` 48/48，均使用 `--offline --console=plain`。App Alpha Debug `0.2.0-alpha.3-f01-validation-debug (4)` 和 AndroidTest APK 构建通过。
- 真机定向仪器测试 8/8，覆盖完整长回复落盘、检查点回退回执与去重、帮助文本状态、正式 AgentRequest 装配、删会话与删除空人格草稿后的工具缓存清理，以及媒体体积与授权变化时的清理。方法见 [W02 App 接入](W02-Android会话与投递-feedback.md#t02-qq-host-storage-2026-12-04)。
- `:app:dependencies --configuration debugRuntimeClasspath` 只包含 `:core` 工程依赖。Core 无 Android 或可选插件实现导入，App 无 QQ 实现引用。基础 APK 无 QQ/定时任务 DEX 定义、Ubuntu rootfs、LinuxQQ、NapCat 或插件 JAR。用 `dexdump -f` 检查了 14 个 DEX。拒绝提示和 QQ 指令帮助在默认与英文资源中对应键均各出现一次。
- 独立回环测试构建 `0.2.0-alpha.3-f01-loopback-debug (4)` 使用单独的测试签名根和本机目录。通过实际插件市场安装签名的 `qq@0.1.0-f01-probe`，冷启动前显示「已启用」。从主会话调用 `/help`，未安装和停用时均只出现 5 条基础命令，启用后可见 `/op`、`/deop`、`/wl`、`/dwl`。重新启用后，QQ 配置页显示「仅管理员可用插件命令」已打开。
- 测试目录索引和 QQ 安装包 manifest 使用各自的测试公钥验签成功，包体 65,775,826 字节，SHA-256 为 `948ebfb88ef1d46e51f3326738a936a4358ad5a840e7ebdbe525fa55cef3e784`。测试用户无既有 QQ 运行数据，设备未配置系统 HTTP 代理。由 QQ 配置页点「启动 QQ」，先后看到约 61%、79%，运行标记到 `start-napcat`，约 4 分半进入「等待扫码登录」。制品以本地签名索引安装，QQ 运行附件仍使用插件内固定源。
- 本轮停在扫码页，未进行账号登录、发 QQ 消息或真实模型请求。已退出并确认临时 Android 用户清除，移除测试回环映射。原用户正式 Alpha.2 与原应用数据保留。

### 真实账号与模型验收步骤

1. 在隔离用户启动测试 QQ 并扫码，用测试模型连接配置原复现使用的视觉模型。凭据仅通过手机上的配置入口录入。
2. 绑定关联账号的私聊到 App 主会话，用关联账号发普通文本，核对 QQ 回复和 App 主会话同步。允许一个测试群，发无 @ 普通文本和仅 @ 机器人的消息，核对默认触发。将验收发送者加入管理员后，从 QQ 调用 `/help`，核对四条指令。
3. 从 QQ 发纯图和图文各一条，用原先报错的多字图分别复现，核对附件同步、看图回复和模型是否仍报格式异常。要求模型输出一条超 4,000 字的答复，核对 App 完整保留、QQ 按顺序收到多段。
4. QQ 回复送达后，在主会话执行 `/reset` 和一次指向较早检查点的 `/checkpoint <编号>`，核对回退后无已送达残留。

<a id="t02-live-acceptance-2026-12-04"></a>

## 2026-12-04 · 真实模型、QQ 私聊与公开 OTA

- **魅族真机环境。** 魅族 20 Pro、Android 16、ARM64 独立测试用户。Alpha Debug `0.2.0-alpha.3-t02-device-debug (4)` 基于 `7951630`，使用测试签名根和受控回环目录安装同提交的签名 QQ 测试插件及正式定时任务 Alpha.2 插件。扫码后 OneBot 显示「已连接」，已绑定的关联账号发送一条普通私聊文本，在主会话记录一轮，QQ Reply 回执为已送达。
- **立即运行与投递。** 暂停任务后通过主会话定时任务页点击「立即运行」。使用真实 DeepSeek `deepseek-flash`，带 QQ 目标时各有一条 App 助手消息，并向 App 与绑定私聊分别投递。对应投递记录均为 `DELIVERED`。停用 QQ 后同一任务另一次手动运行，只产生一条 App Reply 和 App 投递记录。有 QQ 目标的短回复、长回复和回退用例，以及零外部目标用例均在任务页显示「已完成」。两个合成外部目标的仪器测试见 [Alpha.3 正式插件生命周期、宿主恢复与立即运行](#alpha-3-release-qa-2026-12-04)。真实 QQ 与合成第二目标同轮投递仍待补。
- **长回复与视觉。** 一次任务输出 8,481 字符，首尾标识完整，Room 只保留一条助手消息，App 完整展示。真实 QQ 平台投递返回聚合回执 `DELIVERED`。QQ 插件按 3,500 码点阈值分段，按实现只有全部分段返回成功才会标为送达。用户在 QQ 客户端确认长回复分为多条，首尾标识分别可见。通过 App 附件入口分别发送 745,252 字节的合成图文与 824,556 字节的合成纯图，两轮均落盘附件，模型分别读出各图中的校验码。之后用用户原复现多字图从真实 QQ 绑定私聊分别发送纯图和图文。主会话各落盘一张附件，大小为 244,082 与 339,581 字节。两轮均完成模型回复并返回 QQ 送达，主会话能显示图片附件，未出现响应格式异常。用户确认两次均读对图片内容。
- **停用和恢复。** 主会话 `/help` 在 QQ 启用时含四条管理命令，停用时只含五条基础命令。重新启用并点「启动 QQ」后，复用了登录状态并恢复 OneBot 连接。重新启用生成新的安装身份，原身份的私聊绑定失效。首轮重启后已重新绑定原测试私聊。此后在同一安装身份点击「重新连接」，并在启动中短暂熄屏后唤醒，最终恢复「已连接」，绑定仍有效。
- **QQ 管理命令和群聊。** 已绑定私聊发出 `/help`，实际回执含 `/op`、`/deop`、`/wl`、`/dwl` 并成功送达。放行群里，无 @ 的消息只进入群公共上下文，未启动模型轮次。两条 @ 测试均完成并返回 QQ 送达。首条从入站到送达约 115 秒，其中启动执行到接受 Reply 约 113 秒、接受后投递约 0.2 秒。第二条约 2 秒。App 从会话列表打开群聊，显示「只读会话」，没有输入框或发送按钮。
- **回退。** 在有三条真实 QQ 送达记录时执行 `/reset` 回到检查点 1。回退后聊天底部与 Room 均无已送达残留。新增一条已送达的 QQ 任务回复后，用 `/checkpoint 1` 再回退，已送达残留仍为零。两次回退后去重记录分别为 4 条与 9 条。
- **公开 App OTA。** 在 MuMu Android 15 隔离用户中，从支持新签名索引的正式签名起点 `0.2.0-alpha.2-gitee-validation (3)` 打开「关于」，经公开签名目录发现 Alpha.3。通过 App 下载、验签、允许该安装来源，在用户授权后确认 Android 更新。安装后 Package Manager 与「关于」均显示 `0.2.0-alpha.3 (4)`。本轮完成 MuMu 上的公开制品升级，魅族上此前已验证更新发现及进入安装权限流程。另一隔离用户使用 Android 包管理器尝试覆盖同包名、同版本码的本地异签 APK，系统返回 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。设备仍保留正式 Alpha.3 (4)，从设备读回的 APK 与公开制品 SHA-256 完全一致。两次 MuMu 验证后均切回原用户并确认临时用户清除。
- **公开插件附件故障注入。** MuMu Android 15 使用公开 Alpha.3 与真实签名索引，应用安装并启用 `scheduled-tasks@0.1.0-alpha.2`。测试代理拒绝 GitHub 附件连接。在拒绝两个域的对照中仍可观察安装成功，并看到了 Gitee 的尝试。该注入无法排除代理外连接，最终下载源未确认，A13 的公开附件故障回退保持待验。测试结束已恢复 MuMu 网络配置并清理隔离用户。
- **清理。** 魅族测试结束后切回原用户，确认测试用户和回环转发均已删除。原用户的正式 Alpha.2 保留。
- **待验条件。** 准入边界、限频、已发消息候选和熄屏期间的实际收发仍待对应账号与消息。首次群聊长延时已定位到 Reply 入队前，模型请求级原因尚无证据。首次配置探针与已配置升级见 [W06 引导与动效](W06-Android页面与引导-feedback.md#t02-guide-motion-2026-12-04)。系统后台自然唤醒归 T03。

<a id="t02-closeout-2026-12-04"></a>

## 2026-12-04 · 余项补验与 Core 隔离

- **用户验收与范围。** 用户确认 GitHub 主源受阻后的公开 Gitee 插件附件路径可用，关闭 A13。上一轮 MuMu 代理实验仍只计原有证据等级。QQ 准入边界、限频、已发消息候选与熄屏期间实际收发转 T03。既有 T02 QQ 功能验收和合成策略证据保留。
- **Stable 同包迁移。** MuMu Android 15 隔离用户安装 T01 正式 `0.1.0 (1)`，通过原界面创建人格、选择测试模型并发出一条会话消息。用相同应用 ID 和相同签名证书覆盖到 T02 本地 Stable Release `0.2.0 (2)`，全程保留应用数据。旧人格、主会话、用户消息和模型服务分配可用，并通过原配置连接本地合成 HTTP 模型完成新一轮 Reply。保留前序 `Room9To10MigrationTest` 对迁移字段与既有消息的定向证据。MuMu 已清理该隔离用户。
- **定时任务引导重置。** MuMu 用公开 Alpha.3 从市场安装签名 `scheduled-tasks@0.1.0-alpha.2`，先创建并暂停一个任务，确认引导消失和旧任务存在。勾选「清除插件数据」卸载并从市场重装，任务列表为空，「创建第一个定时任务」重新出现。
- **QQ 清除数据后重装。** 魅族 20 Pro、Android 16、ARM64 隔离用户，Alpha Debug 5 从公开签名目录安装 `qq@0.1.0-alpha.3`。先保存非默认的「忽略自身消息」并核对私有设置，选择清除插件数据后卸载，原设置文件消失。重装后此项恢复默认关闭，无系统 HTTP 代理冷启动进入「等待扫码登录」。本轮验证设置清除与登录引导，未使用 QQ 账号。测试结束后移除隔离用户并切回原用户。
- **Core 与插件的编译和制品隔离。** `:core:dependencies --configuration runtimeClasspath` 为 JVM 依赖，App 的 `releaseRuntimeClasspath` 只有 `:core` 工程依赖。两插件用 `compileOnly(project(":core"))`，其发行运行时依赖不带 Core，生产源码取用 `com.elymbot.core.contract`。Core JVM 109/109 通过。当前 Stable Release 的 3 个 DEX 有 333 个 Core 类定义和 0 个插件类定义，APK 未含 QQ 运行资产。公开 QQ Alpha.3 与定时任务 Alpha.2 各含独立 DEX 和各自清单入口，双方制品均有 0 个 Core 类定义。Stable 候选在无已安装插件的同包升级环境完成上述 Reply。
- **契约与运行时耦合。** Core 的公开契约中保留 QQ 专属规则和定时任务能力接口。插件编译能看到整个 `:core`，当前的契约边界通过源码约束维持。App 以宿主契约类加载器作为 `DexClassLoader` 的父加载器，在同一进程按安装身份装配可选实现。结论为实现、构建、交付层隔离，接口与宿主运行时仍共享。[QQ 契约](../../../../../core/src/main/kotlin/com/elymbot/core/contract/QqPlatformSettingsContracts.kt) · [定时任务契约](../../../../../core/src/main/kotlin/com/elymbot/core/contract/ScheduledTaskContracts.kt) · [插件加载器](../../../../../app/src/main/kotlin/com/elymbot/android/runtime/pluginpackage/PluginRuntimeLoader.kt)
- **混合目标。** 已有账号的真实 QQ 单目标、零外部目标及双合成目标仪器测试均保留。生产目标快照当前只向活动已绑定 QQ 添加外部目标，混合用例需要可登录的测试 QQ 和定向测试中的第二目标接线。实测同轮混合投递仍待补。[目标快照](../../../../../app/src/main/kotlin/com/elymbot/android/session/AppReplyTargetSnapshotProvider.kt)

<a id="t02-stable-mixed-2026-12-04"></a>

## 2026-12-04 · Stable 候选同轮混合投递

- 魅族 20 Pro、Android 16、ARM64。独立测试用户安装基于 `cbff95d` 的 `0.2.0-debug (2)` 候选，并由官方签名目录装载 QQ 与定时任务 `0.1.0`。通过宿主「立即运行」入口触发，由伴随仪器测试对这一轮增加一个未安装的合成目标。
- 任务页显示任务已完成。仪器测试等待 300 秒时，主会话已落盘一条助手回复，App 为 `DELIVERED`，合成目标为 `STALE`（`inactive-installation`），QQ 为 `PENDING`。QQ 当时等待扫码。用户在 ElymBot 前台用同一账号重新扫码后，通过只读 Room 复核原轮次仍只有一条助手回复，App 和 QQ 均为 `DELIVERED`，合成目标仍为 `STALE`。期间只触发一次任务。
- 本轮验证的是前台、真实 QQ 与第二合成目标的同轮投递和独立终态。后台保活与自然唤醒归 T03。整包用户签收和 Stable 公开发行仍待完成。
- 用户确认 Stable v0.2.0 由 App 创建和管理任务，QQ 本人绑定私聊接收任务结果。QQ 创建任务纳入 T03 的 Tool System 工具准入。

<a id="t02-stable-ui-refresh-2026-12-04"></a>

## 2026-12-04 · Stable 界面候选覆盖安装

- 在 T02 `cbff95d` 与工作区未提交的 App 局部界面改动上执行 `.\gradlew.bat :app:assembleRelease :app:assembleDebug "-PelymbotStableBaseVersionName=0.2.0" "-PelymbotStableVersionCode=2" --offline --console=plain`，构建成功。Release 为 `com.elymbot.android`、`0.2.0 (2)`，SHA-256 为 `df52b7c54d27f047a6ff6289aea8bf17e6286d7d5b9199a7447f350e4b48e0a4`。Debug 为 `com.elymbot.android.debug`、`0.2.0-debug (2)`，SHA-256 为 `cd03080422c9ff4d14752cb52db64f1266e3b8b08e85cd3b74e8fefdb5694f4b`。两包的官方签名及内置目录信任根已核验。 本轮构建使用的 App 界面改动已归档至 `79290e3`。
- 更新两份 APK 的 sidecar 和 Stable 候选签名索引。新索引中的摘要及大小与 APK 一致。两份正式签名插件和目录内容校验通过，沿用原插件制品与 Alpha 索引条目。
- 魅族 20 Pro、Android 16、ARM64，在原独立验收用户以覆盖安装替换 Stable Debug 候选。设备安装包摘要与本地新版一致，「关于」显示 `0.2.0-debug (2)`，插件页仍显示原已安装的 QQ 与定时任务。本轮完成新版安装和制品核验，新增界面行为待验收。
- 按用户要求结束本轮设备验收并恢复魅族。已切回机主并删除本轮 Stable 独立验收用户，机主原有 Alpha.2 APK 的 SHA-256 与归档一致，Flyme 系统分身保留。

<a id="t02-stable-pr-version-2026-12-04"></a>

## 2026-12-04 · Stable PR 版本核验

- 用户确认本次走 Stable 发行并授权创建 PR。在 T02 提交 `7125f33` 上将 App 的 Stable 默认版本更新为 `0.2.0`、`versionCode=2`。Windows 本地以仓库 Wrapper 执行 `:app:assembleRelease :app:assembleDebug --offline --console=plain`，两份 APK 均构建成功。
- `aapt dump badging` 与 `apksigner verify --print-certs` 确认 Release 为 `com.elymbot.android`、`0.2.0 (2)`，Debug 为 `com.elymbot.android.debug`、`0.2.0-debug (2)`，两者均使用各自正式签名。与前次签名候选比较，Debug APK SHA-256 一致，Release 的 ZIP 条目仅 AGP 源码版本元数据不同。
- Release 装入 MuMu 独立临时用户，经「设置 → 关于」确认显示 `0.2.0 (2)`，随后切回机主并删除临时用户。正式发布制品以合并后的源码为基线。

<a id="t02-stable-publication-2026-12-05"></a>

## 2026-12-05 · Stable 双源发布

- 用户授权合并 PR #2，`main` 合并提交和 GitHub 发行标签 `v0.2.0-stable` 均指向 `f54657c`。公开制品使用 `com.elymbot.android` `0.2.0 (2)` 与 `com.elymbot.android.debug` `0.2.0-debug (2)`，随发 QQ 与定时任务签名插件 `0.1.0`。Gitee 同名正式发行 ID `1408548`。 [GitHub 发行](https://github.com/undertaker33/ElymBot/releases/tag/v0.2.0-stable) · [Gitee 发行](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.2.0-stable)
- 两端四个附件均经匿名完整读取，长度和 SHA-256 与获验收的本地签名制品一致。Stable 两个新插件条目的最小宿主 `versionCode` 均为 2，原 Alpha 频道记录一致。Stable v0.1.0 到本次发行使用手动覆盖安装，迁移证据见 [Stable 同包迁移](#t02-closeout-2026-12-04)。 [Stable 更新日志](../../../../../updates/stable/v0.2.0/CHANGELOG.md)
- GitHub `release-index` 提交 `d8b797a`，Gitee `main` 提交 `0519599`。GitHub Raw CDN 缓存刷新后，两个客户端固定地址均匿名返回 HTTP 200 与同一份 12,937 字节索引，SHA-256 为 `e0fe6d0174adfb362dfce68ac76986714d17c59641b2e631ecdfc9005074fc7e`，均经 App 内正式根公钥验签。用户早先刷新时线上仅提供 Alpha 条目，Stable 发布后已核对目录条目及两端附件。

<a id="t02-final-checklist-2026-12-05"></a>

## 2026-12-05 · 发布后 Checklist 证据对照

| 任务 | 采用的证据 |
| --- | --- |
| T02.04 · 宿主、媒体、任务 | W02 的 MuMu 宿主路由/授权、媒体读取与拒绝、任务忙碌排队与去重仪器测试，W04 的五类 OneBot 样本，以及 W07 的真实 QQ 纯图与图文、绑定路由和 Stable 混合投递。 [W02](W02-Android会话与投递-feedback.md) · [W04](W04-QQ平台接入-feedback.md) · [真实 QQ](#t02-live-acceptance-2026-12-04) · [Stable 混合投递](#t02-stable-mixed-2026-12-04) |
| T02.05、T02.06 · 插件与双源更新 | W03 的真实 DEX 加载和生命周期、签名/ABI 及传输故障反例，W07 的更新检查、公开 Alpha.3 OTA 与异签拒绝、用户确认的 Gitee 备源，以及本轮 Stable 两端公开附件和固定索引。 [W03](W03-插件底座与分发-feedback.md) · [A13 用户反馈](#t02-closeout-2026-12-04) · [Stable 发行](#t02-stable-publication-2026-12-05) |
| T02.08 · QQ 策略与收发 | W04 合成事件回归及 W07 真机私聊绑定、群聊触发、只读会话、OneBot 重连和停用恢复。QQ 完整准入、限频、已发消息候选和熄屏实际收发按用户决定归 T03。 [W04](W04-QQ平台接入-feedback.md) · [W07](#t02-live-acceptance-2026-12-04) |
| T02.09 · 任务触发 | W05 JVM 采用合成时钟核对时区、最近一次补跑、过窗、去重及领取条件。W02 用签名插件覆盖宿主忙碌、恢复、停用和再启用，W07 用真实模型核对前台手动触发和逐目标送达。系统后台自然唤醒归 T03。 [W05](W05-主会话定时任务-feedback.md) · [W02](W02-Android会话与投递-feedback.md) · [W07](#t02-stable-mixed-2026-12-04) |
| T02.10、T02.11 · 页面、任务与引导 | W06 的聊天提示与定向运行、正式任务及更新入口、FAQ 与两档动效证据，结合本轮 Stable 的插件详情、版本下拉、安装和风险提示复验。 [W06 记录](W06-Android页面与引导-feedback.md) |

- **公开 Stable App 市场。** MuMu Android 15 独立用户安装已发布的 Release APK `0.2.0 (2)`。从「插件 → 发现」读到 QQ 和定时任务 `0.1.0`。打开 QQ 详情，验证版本位于名称右侧、下拉条目显示 `v0.1.0 · 62.7 MB`、风险提示的关闭操作返回详情、「我已知晓」进入实际下载并显示字节进度。两份插件均从公开目录下载、验签并在「已安装」显示「已启用」。QQ 容器登录仍采用 W07 的 ARM64 真机证据。
- **T02.07 用户补验。** 用户确认在正式版 ARM64 真机主动刷新登录二维码、在已登录状态点击「退出登录」均验证通过。与原有魅族冷启动、扫码、停用恢复、重新扫码及 OneBot 重连证据一起关闭 QQ 容器与登录验收。 [冷启动](W04-QQ平台接入-feedback.md) · [真实账号](#t02-live-acceptance-2026-12-04) · [重新扫码](#t02-stable-mixed-2026-12-04)
- **整包结项。** 用户完成 Stable 发行并要求 T02 收尾，补验确认 QQ 刷新登录二维码与退出登录通过。签名分发、正式版市场、真机交互、合成边界和独立审核证据已逐项对应 Checklist。QQ 的完整权限、限频、候选和熄屏实际收发，QQ 主会话私聊创建任务的工具准入，以及系统后台自然唤醒，沿用 T03 的范围决定。 [W08 审核](W08-独立审核-feedback.md) · [W06 回归](W06-Android页面与引导-feedback.md#t02-androidtest-closeout-2026-12-05)
