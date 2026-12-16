# W04 · Stable 登录恢复

## 修复

- 对应 T03.10、A10 和原始 Checklist 第 21 项。已登录设备停止平台后重新启动进入扫码等待。固定 NapCat 4.18.42 的启动逻辑需要明确的自动登录账号，现有启动流程只启动 guest，未保存经核验的账号选择。
- QQ 插件在登录状态与当前 OneBot 账号核验通过后，将账号选择保存在插件私有目录。正常停止保留，显式退出清除；新账号仅在核验通过后替换。旧版没有已确认选择时保留扫码入口。
- 启动后使用现有本地 WebUI 认证调用 `GetQuickLoginList` 和 `SetQuickLogin`。仅尝试已保存且仍在可快登名单中的账号，每次启动最多尝试一次。失败、无资格或响应异常时继续现有扫码流程。手动启动可复用保存的登录态，主动刷新二维码优先。稳定连接期间不增加登录轮询。
- 未修改启动脚本、运行资产、宿主接口或发布配置。插件不把账号选择写入模型、事件或日志，快登请求通过本机认证接口传递。Guest 标准输出由宿主丢弃。

## 固定版本依据

- 核对 `NapCat.Shell-v4.18.42.zip` SHA-256 为 `02e5ff0f79916c1e04c81c1b4590056406fb4293f1f1300c955e71fd08b2829d`。包内快速登录列表来自 `LocalLoginInfoList` 中 `isQuickLogin` 的账号字符串，`SetQuickLogin` 接受 `uin`，结果仍需登录状态与 OneBot 身份核验。
- `root_launcher.sh` 每次重建受控 WebUI 配置。修复使用插件私有选择，不保留外部 WebUI 网络配置，也不把账号加入进程参数。

## 验证

- Windows JVM 合成测试通过 23/23。命令为 `./gradlew.bat :plugins:qq:testDebugUnitTest --offline --console=plain --tests '*QqNapCatLoginApiTest' --tests '*QqAutoLoginSettingsTest' --tests '*QqPlatformRuntimeMonitorTest' --tests '*QqPlatformPluginHandleRetryTest'`。
- 使用固定版同形 HTTP 响应和本地 OneBot 测试连接验证账号核验、私有保存、停止与重启、自动关闭后的手动复用、自动开启后的恢复、退出清理及显式刷新优先。真实 QQ 登录、失效登录态和设备恢复仍待授权实测。

## 登录列表就绪竞态复验

- 固定包先请求二维码，再异步取得可快登列表。列表为空或暂不可用时，沿现有登录等待轮询最多检查三次。确认目标在列表后才提交；提交结果丢失也不再次提交。显式刷新、停止和退出会抑制尚未发出的请求。
- 补充合成覆盖空列表后出现目标、列表持续为空、提交响应丢失，以及查询期间主动停止。均不增加已连接状态的登录轮询。
- 定向复验 `./gradlew.bat :plugins:qq:testDebugUnitTest --offline --console=plain --tests '*QqNapCatLoginApiTest' --tests '*QqPlatformRuntimeMonitorTest'`，8/8 通过。

## 账号变化补充验证

- 增加同一插件先认证 A、再切换 B 的合成用例。WebUI 与 OneBot 身份不一致时保留原选择，双核验通过后替换为 B；重启时即使 A 在快登列表前，也只提交 B。退出清除选择复用已有用例。
- `./gradlew.bat :plugins:qq:testDebugUnitTest --offline --console=plain --tests '*QqPlatformRuntimeMonitorTest.verifiedAccountChangeReplacesSavedSelectionAndRestartUsesOnlyTheNewAccount'` 通过，1/1。

## 恢复与发送边界复验

- 停止失败的定向测试先复现旧行为错误报告已停止。现保留未确认退出的句柄并报告失败，停止成功后才释放；再次启动须先完成停止。关闭与启动交错时也先登记句柄，停止失败保留责任。
- 登录双核验成功后结束本次快登尝试。关闭自动登录后，当前 guest 后续进入扫码等待不会自行快登。普通回复及管理回复均仅向已核验账号对应的连接代次发送，连接更换或身份未确认时拒绝发送，未知结果不重发。
- Windows JVM 定向复验 `./gradlew.bat :plugins:qq:testDebugUnitTest --offline --console=plain --tests '*QqPlatformRuntimeMonitorTest' --tests '*QqPlatformPluginHandleRetryTest' --tests '*QqOneBotReverseWebSocketServerTest'`，23/23 通过。真实自有 JVM 子进程异常退出后驱动生产监控退避恢复，结合合成 NapCat/OneBot 确认原账号只快登一次。另覆盖连接更换时拒发、管理回复、关闭交错及停止失败重试。该结果不证明 Android PRoot 信号与真实 QQ 恢复。
- 最终定向复验 `./gradlew.bat :plugins:qq:testDebugUnitTest --offline --console=plain --tests '*QqPlatformRuntimeMonitorTest.outboundRequiresTheVerifiedConnectionForRepliesAndManagement' --tests '*QqPlatformPluginHandleRetryTest.stopFailureRetainsGuestAndPreventsDuplicateStartUntilStopSucceeds'`，2/2 通过。新连接核验后，之前未知或拒发的请求未自动重放，新的显式发送成功；停止失败后再次启动先清理旧句柄，清理成功才启动新 guest。

## 宿主插件退休边界

- 发现插件替换、禁用与卸载先移除活动实例，随后异步关闭 QQ，停止失败时宿主可能丢失重试入口并继续删除数据。宿主现在在提交变更前等待平台停止并核对状态，失败保留原安装身份和数据。
- 退休期间暂拒该实例的新调用，等待已有调用退出后执行停止。排空与停止等待可取消，提交前检查取消状态，仅持久化提交不可取消。停止失败或等待取消时解除临时门禁，保留原身份、数据和重试入口。未启动的平台无需重复停止，旧版非平台插件沿用原关闭流程。
- `./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --console=plain` 构建成功。新增 AndroidTest `PluginPackageStagerTest#platformStopMustSucceedBeforeReplacementDisableOrUninstall`，覆盖停止抛错、返回失败、阻塞时取消卸载、保留旧身份与数据、并发调用拒绝以及成功禁用。设备执行待总控在隔离用户完成。

## 宿主退休失败与取消复验

- 宿主在替换、禁用和卸载前等待平台停止。停止失败时保留原实例身份、数据与重试入口。等待已有调用或停止时可取消，取消后解除临时门禁。
- 旧版非平台 DEX 的关闭失败保留原安装，重试可继续；恢复仍核对原签名和版本。宿主实现及隔离验证见 [W08 反馈](W08-独立包级审核-feedback.md)。
## 远程下线后的扫码恢复

- 固定版 NapCat 4.18.42 的踢下线回调清登录状态。状态接口分别返回 `isLogin` 和 `isOffline`，后者表示登录服务仍在但网络离线。刷新二维码在重连期间可能失败或暂时无图。
- 已连接后确认未登录且无二维码时，恢复有限的二维码刷新尝试。网络离线不触发扫码或快登；刷新连续失败后显示可重试失败。显式刷新、停止与退出仍优先。
- 连接中接口异常、仍显示登录但账号尚未核验、网络离线时，在现有监控内复查至多 60 秒。有效网络恢复或新连接可继续核验，恢复连接后停止登录轮询。
- 远程下线后断线且无二维码的合成用例先在旧代码超时失败。修复后覆盖接口异常、旧登录状态、离线后清登录并恢复扫码，以及刷新失败次数有界、稳定连接无登录轮询。上述结果为 JVM 合成证据，真实远程下线恢复待设备复验。
- Gradle 定向执行 `QqPlatformRuntimeMonitorTest` 的 `remoteLogoutAfterConnectionRequestsQrAndResumesPolling`、`offlineDoesNotRequestQrAndFailedQrRefreshIsBounded`、`loginPollingResumesAfterConnectedAccountFallsBackToQrWaiting` 与 `connectedMonitorUsesHeartbeatDisconnectAndGuestExitEventsInsteadOfLoginPolling`，4/4 通过。

## 多账号记录与切换

- 插件仅保存双核验通过的账号记录。旧单账号选择一次迁移；账号列表不从 NapCat 快登名单自动导入。选择记录后只尝试该账号，失效时回扫码。新增账号须显式进入扫码流程。
- 退出停止 guest 并持久化手动登录要求，保留账号记录。移除仅清本地记录，在线或仍有 guest 使用的账号须先退出。账号变化时撤销旧传输的发送资格。
- 定向 JVM 复验账号目录 2 项、运行监控 4 项，共 6/6 通过。覆盖迁移、损坏文件保留、显式增号与切回、退出与移除、同连接异号拒绝、退出竞态及自动登录开关。真实多账号登录仍需设备验收。

## 账号配置隔离

- 白名单、管理员、群历史、别名、唤醒与接入规则、命令和限流按已核验账号分别保存。新账号使用默认限制。自动登录开关全局共享。旧配置仅迁入唯一已确认的旧账号，迁移先于选择变更。
- 切换、断线和退出时撤销配置投影。重新核验后恢复对应账号配置，设置与命令版本跨切换和插件重载递增。未核验时拒绝配置写入。
- 移除先暂存该账号配置，再提交本地记录删除。失败回滚，重启按记录恢复或清理暂存。聊天记录保留。固定版状态接口没有账号字段时，登录就绪后通过 `GetQQLoginInfo` 读取账号，与 OneBot 身份匹配。
- 账号目录、配置隔离、登录接口、身份核验、运行监控、插件恢复与自动登录设置共 37 项 JVM 定向测试通过。最终修改增量复验 11/11 通过。宿主统一离线编译及设备定向 9/9 通过。真实新版本账号配置迁移与切换仍待设备验收。

## 启动二维码与快登重查

- 状态接口明确返回未登录后才进入登录恢复。重连、初始化、扫码处理中等待状态恢复。刷新响应的 `restarting` 不消耗有效刷新预算，间隔重试并受 60 秒登录窗口限制。有效二维码优先显示。
- 二维码请求单独使用覆盖上游等待的超时，取消时断开请求。已核验连接不增加登录轮询。
- 登录服务可请求时可先查询所选账号的快登资格。连接代次变化且尚未提交时在原预算内重查，已提交或结果未知不重复发送。已核验错号报告登录失败，配置持久失败报告运行失败，连接超时报告连接失败。
- 合成覆盖重连后晚到二维码、连续刷新返回 `restarting` 后出码、挂起快登列表时传输代次变化以及错号拒绝。真实设备切号仍待复验。
- 定向 Gradle 复验运行监控 5 项、登录接口 2 项，共 7/7 通过。此前登录身份核验与相关恢复路径定向通过。

## 首次容器准备期间的连接等待

- 首装依赖安装可能持续数分钟。此前首次 WebUI 不可达即启动 60 秒连接重查，安装尚未完成时会显示连接失败并停止重查。现按当前 guest 代次读取既有启动进度，准备期间保持启动状态。尚无首条进度时沿用 60 秒连接预算并隐藏临时错误，进度到达启动服务阶段后恢复原连接预算。
- 准备期间允许最长 10 分钟无进展，总准备时间上限 45 分钟。超时进入可重试失败，旧代次不得影响新启动。WebUI 曾可达后继续使用原连接恢复语义，稳定连接不增加轮询。
- 定向 JVM 测试 2/2 通过，覆盖虚拟时间的慢准备、进度结束、无进展与总时限，以及模拟网络恢复后自主出码、卡死失败后手动重试。未据此声明真实设备首装已复验。

## 二维码刷新拒绝后的离线相位

- 固定 NapCat 4.18.42 在刷新失败且没有旧二维码时可将登录相位设为 offline。状态接口的 isOffline 依据登录状态和 OneBot 在线状态计算，两者可以同时为 offline 相位与 isOffline=false。
- 此前插件在该相位停止刷新，60 秒等待到期后报告连接失败。现仅对本次启动已收到明确应用层拒绝的刷新，在未登录、未离线且相位为 offline 时按原有冷却、三次上限和等待期限重试。网络异常、已登录、真实离线和其它相位保留原限制。快登资格判断保持原样。
- 定向 JVM 回归 1/1 通过，模拟首次刷新被拒绝后进入 offline 相位，随后重试获得二维码，未提交快登。真实设备仍需复验。

## 登录请求节流

- 根据用户最新决定，登录检查使用 2、5、10、15 秒递增退避，等待扫码后最多每 30 秒检查一次。稳定连接无登录轮询。网络事件合并，连接变化的提前检查有界，停止优先。
- 每次登录意图最多提交一次快登、自动补码一次。明确拒绝、限制及有副作用请求结果未知后停止自动动作。手动刷新串行且有冷却，必须先确认未登录、未离线。恢复启动沿用动作预算，稳定连接满 60 秒后的异常退出最多正常恢复一次。
- 插件私有状态只保存冷却到期时间及是否需手动恢复。请求前记录待确认状态，进程重载后不得自动重发。HTTP 403/429 尊重 Retry-After，缺省至少等待 5 分钟。普通拒绝或未知结果至少等待 60 秒，之后需明确手动恢复。
- 使用虚拟时间和模拟 WebUI 验证退避、事件合并、单次动作、未知结果、限制与恢复边界。真实登录和设备复验尚未执行。
- 首轮合并测试 37 项中有 2 项失败，未保留完整 XML，首次出站失败原因未能复现。精确复跑 2/2、策略与接口 9/9、重试 11/11 通过。冻结源码最终合并复验 37/37 通过，无失败、错误或跳过，涵盖运行监控 17 项、重试 11 项、节流 5 项、登录接口 4 项。仅模拟测试，未发起真实登录。
