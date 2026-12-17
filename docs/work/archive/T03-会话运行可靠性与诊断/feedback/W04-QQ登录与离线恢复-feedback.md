# W04 · QQ 登录与离线恢复 Feedback

## 实际结果

- **2026-12-05，历史适配首批返工后冻结。** 私聊和群聊历史动作均请求最近窗口，`count=50`，不传 `message_seq` 或 reverse 参数。解析到稳定序号时按序号升序；没有完整序号时保留 NapCat 响应顺序，不按时间戳或猜测反转。最多交付 50 条，不按时间过滤。
- 最近窗口内的已确认本人消息，以及宿主提供的本人消息序号/ID，构成截断下界；宿主序号未出现在回包时使用本人远端消息 ID 回退。本人消息本身不投递。
- 系统类记录跳过；格式错误、消息身份不完整或回包中的账号、群、私聊 peer 与授权 scope 不符时，整批失败。私聊发件人须为账号本人或该 scope peer。
- 历史条目使用和实时事件相同的账号与远端 message ID，强制 `CONTEXT_ONLY`，不执行命令、唤醒词策略或速率限制。仅接受当前 QQ 设置仍允许的私聊 peer 与已开启公共历史的群。
- 实时来源与 backfill 来源共用插件内 reservation。历史先到后，实际到达且通过当前实时触发策略的消息可继续进入宿主；实时先到时，后续 backfill 被抑制。宿主仍须按来源与 canonical ID 实现 history-first 时的幂等提升。
- 媒体 source locator 仅在 `QqMediaSourceRegistry.withEventSources` 覆盖的 `sink.accept()` 期间可读。相同 resource ID 的重叠 lease 独立释放；本批不改变 Core/App 的媒体持久化。
- 静态检查的固定 NapCat Shell v4.18.42 发行包 SHA-256 为 `02e5ff0f79916c1e04c81c1b4590056406fb4293f1f1300c955e71fd08b2829d`。私聊 `get_friend_msg_history` 与群聊 `get_group_msg_history` 在不传 `message_seq` 时均走 `getAioFirstViewLatestMsgs(peer/group, count)` 最近窗口路径；传序号才走 `getMsgHistory` 并受 reverse 参数影响。代码因此不把本人序号传给上游窗口请求。
- 首批独占文件：
  - `plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/OneBotMessageParser.kt`
  - `plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqOneBotHistory.kt`
  - `plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqOneBotInboundAdapter.kt`
  - `plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqInboundPolicy.kt`
  - `plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqEventDeduplicator.kt`
  - `plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqOneBotHistoryTest.kt`
  - `plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqOneBotHistoryAdapterTest.kt`

## 新契约桥接

- **2026-12-05，新增独立 bridge。** QQ 在账号经 OneBot `get_login_info` 校验并进入 `CONNECTED` 后，每个连接代次只调度一次 scope snapshot。仅当 `PlatformRuntimeHost` 实现 `PlatformHistoryScopeProvider` 且 sink 实现 `PlatformInboundSourceAwareSink` 时补拉；缺少任一可选接口即不发起请求。
- Bridge 核对 snapshot 账号、policy revision、QQ channel/account、私聊 canonical route 与 peer/actor 对应关系，以及仅公共群 route。它把 host canonical route 原样设置到回填 envelope，并通过 `acceptBackfill(envelope, policyRevision)` 交付；账号变更时在每个 scope 和 sink callback 前停止。App 宿主仍需在 `acceptBackfill` 内重验安装、账号、route grant 与当前 policy。
- 本批只新增 `plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqOneBotBackfillBridge.kt`、调整 `QqPluginEntrypoint.kt` 的 CONNECTED 后调度，并新增 `QqOneBotBackfillBridgeTest.kt`；未改首批冻结文件。

## 自动登录偏好

- **2026-12-05，QQ 自动登录小批完成并冻结。** QQ handle 实现 W01 可选 `QqAutoLoginSettingsHandle`；偏好存于插件私有 `qq-settings.json` 顶层 `autoLoginEnabled`，使用独立 `autoLoginRevision`。旧文件缺字段默认启用；平台设置、命令设置、自动登录偏好由同一原子替换保留各自 revision。
- 偏好关闭时，宿主恢复调用 `start()` 会进入 `WAITING_FOR_LOGIN`，不启动 guest 或读取登录态；用户调用现有手动登录/刷新动作时，`refreshLogin()` 才启动 guest 并沿用原 NapCat 私有登录状态及扫码状态路径。关闭偏好不会删除已保存登录数据；默认开启维持原启动行为。
- 自动登录独占文件：`plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqPlatformSettingsStore.kt`、`plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqPluginEntrypoint.kt`、`plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqPlatformSettingsStoreTest.kt`、`plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqAutoLoginSettingsTest.kt`。此次未改 Core 契约、App 或界面。
- **2026-12-06，自动登录复审返工完成。** 手动等待态使用单调 generation 标识；`refreshLogin()` 在持有操作锁时再次核对同一 generation 和 `WAITING_FOR_LOGIN`。显式 `stop()`、新启动以及清理都会使旧等待失效，因此 stop 保留的 host 句柄不能被旧刷新调用重新启动。已有 guest 的扫码刷新在锁内捕获 startup attempt，API 返回后继续核对 attempt，避免旧回调覆盖新状态。
- 普通启动和手动启动共用 `startGuestWithFailureHandlingLocked()`：启动失败在非取消清理中停止 guest、关闭 OneBot、取消作业并清空 progress，再发布真实 `FAILED`；取消时在 `NonCancellable` 清理后恢复 `STOPPED`。手动启动不调用 `refreshQr()`，仍沿用已保存 NapCat 登录状态。新增合成回归验证 stop→refresh 不重启、guest 启动失败的 `FAILED` 与 OneBot loopback 端口释放，以及启动中取消后的 guest 停止、progress 清理和端口释放。为回归使用的端口由插件内部测试 override 指定为临时 loopback 端口。
- 本次返工独占改动文件：`plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqPluginEntrypoint.kt`、`plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqAutoLoginSettingsTest.kt` 与本 Feedback；未改历史 adapter、parser、bridge、Core、App 或 heartbeat。

## 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T03.10 A08（监控审查返工） | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; .\gradlew.bat :plugins:qq:testDebugUnitTest --offline --console=plain --tests '*QqOneBotRuntimeEventParserTest' --tests '*QqPlatformRuntimeMonitorTest' --tests '*QqPlatformPluginHandleRetryTest' --tests '*QqAutoLoginSettingsTest'`；返工后仅运行 `--tests '*QqPlatformRuntimeMonitorTest'` | Gradle Wrapper 9.9.1；Windows JVM 单元测试；本地合成 WebSocket、fake Login API 与 fake PRoot 启动 | 首次选择性运行 15 项，13 项通过；两项新 monitor 夹具失败：RefreshQRcode 假响应缺少 NapCat 成功字段，logout 夹具等待了被 logout 持锁阻塞的状态提交。补齐假响应，并用第二次 guest launch 闸门先连接 WS 再启动 monitor 后，仅复跑 monitor 类，4/4 通过。其余 11 项已通过且未重复运行。 | `QqPlatformRuntimeMonitorTest.kt`；Gradle XML 测试结果 |
| T03.10 A08（QQ 事件驱动监控合成子集） | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; .\gradlew.bat :plugins:qq:testDebugUnitTest --offline --console=plain --tests '*QqOneBotRuntimeEventParserTest' --tests '*QqPlatformRuntimeMonitorTest' --tests '*QqOneBotReverseWebSocketServerTest' --tests '*QqOneBotBackfillBridgeTest' --tests '*QqAutoLoginSettingsTest' --tests '*QqPlatformPluginHandleRetryTest'`；夹具修订后仅运行 `--tests '*QqPlatformRuntimeMonitorTest'` | Gradle Wrapper 9.9.1；Windows JVM 单元测试；临时 Android SDK 环境变量；本地合成 WebSocket 与 fake PRoot 退出 | 组合定向运行 19 项、18 项通过；monitor 测试先后暴露异步状态断言过早，以及 Windows TCP TIME_WAIT 使立即重绑端口失败。将断言改为等待 status 调用完成，并以 TCP connect-refused 探针确认 listener 已关闭后，按总控要求单独复跑 monitor 类 1/1 通过。覆盖稳定心跳持续超过 2 秒无登录 REST 轮询、离线心跳触发一次核验及恢复、WebSocket 断开触发一次核验、guest exit 到 `FAILED` 并清理 progress 与 listener。未重跑其余 18 项，因为后续只改了 monitor 测试夹具，没有修改生产代码。 | `QqOneBotRuntimeEventParserTest.kt`、`QqPlatformRuntimeMonitorTest.kt`；Gradle XML 测试结果 |
| T03.11 A03（合成逻辑子集） | `:plugins:qq:testDebugUnitTest --tests "*QqOneBotHistoryTest" --tests "*QqOneBotHistoryAdapterTest"` | Gradle Wrapper 9.9.1；Windows JVM 单元测试；Android SDK 通过当前命令环境提供 | 17 项合成测试通过（历史 client/parser 9 项、adapter/lease/race 8 项）。覆盖私聊/群最近窗口参数、50 条上限、本人序号/ID 下界、缺序号时保留响应顺序、系统记录跳过与外来身份整批拒绝、无连接/拒绝响应、private/group `CONTEXT_ONLY`、公共群设置复核、重叠媒体 lease、history-first/live-first、真实并发 history/live 与实时触发策略拒绝。未勾选真机验收项。 | 对应插件测试源码；Gradle `testDebugUnitTest` 结果 |
| T03.11 A03（宿主契约桥接合成子集） | `:plugins:qq:testDebugUnitTest --tests "*QqOneBotBackfillBridgeTest"` | Gradle Wrapper 9.9.1；Windows JVM 单元测试；Android SDK 通过当前命令环境提供 | 4 项合成测试通过：拒绝 legacy sink/未核验账号、私聊和公共群 canonical route、显式 BACKFILL 来源及 policy revision、查询后账号变化不投递。与冻结批一起运行时 21 项通过。 | `QqOneBotBackfillBridgeTest.kt`；Gradle `testDebugUnitTest` 结果 |
| T03.11 A03（群历史 actor 归属返工） | `$env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; .\gradlew.bat :plugins:qq:testDebugUnitTest --tests '*QqOneBotBackfillBridgeTest' --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；Windows JVM 单元测试；命令局部 Android SDK 环境变量 | 定向 bridge 类 4/4 通过，0 失败、错误或跳过。获准群成员以 host canonical channel/conversation/account 加解析 sender actor 投递；未获准成员未进入 sink；private route、账号变化拒绝及能力/快照门禁用例仍通过。无 ADB。 | `QqOneBotBackfillBridgeTest.kt`；Gradle `testDebugUnitTest` 结果 |
| T03.10 A10（自动登录偏好合成子集） | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; .\gradlew.bat :plugins:qq:testDebugUnitTest --offline --console=plain --tests '*QqPlatformSettingsStoreTest' --tests '*QqAutoLoginSettingsTest' --tests '*QqPlatformPluginHandleRetryTest'` | Gradle Wrapper 9.9.1；Windows JVM 单元测试；临时 Android SDK 环境变量 | 2026-12-06 复验 15/15 通过（settings store 7、auto-login 5、相邻启动/停止与恢复 3）。覆盖旧字段默认开启、独立 revision 冲突与持久化、设置写入互不覆盖、关闭后等待手动登录、复用模拟登录态、默认启动兼容、stop→refresh 拒绝旧等待、手动启动失败清理到 `FAILED`、启动取消清理到 `STOPPED` 并释放本地 OneBot 端口。 | 对应插件测试源码；Gradle XML 测试结果 |
| T03.10 A08（QR 登录 episode 轮询复审） | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; .\gradlew.bat :plugins:qq:testDebugUnitTest --offline --console=plain --tests '*QqPlatformRuntimeMonitorTest'` | Gradle Wrapper 9.9.1；Windows JVM 单元测试；本地合成 WebSocket 与 fake Login API | 2026-12-06 监控类 4/4 通过。扩展既有 QR 用例覆盖已连接后 `refreshLogin()`、QR1→QR2、`isLogin=true/coreReady=false` 再到 `coreReady=true`、有效 OneBot 身份恢复；期间保持 WebSocket、不发送额外 heartbeat。恢复后观察 2.25 秒，登录状态 REST 调用次数保持不变。 | `QqPluginEntrypoint.kt`、`QqPlatformRuntimeMonitorTest.kt`；Gradle XML 测试结果 |
| T03.10 A08（短 heartbeat 与 refresh fence 复审） | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; .\gradlew.bat :plugins:qq:testDebugUnitTest --offline --console=plain --tests '*QqPlatformRuntimeMonitorTest'` | Gradle Wrapper 9.9.1；Windows JVM 单元测试；本地合成 WebSocket 与 fake Login API | 2026-12-06 monitor 类 4/4 通过。QR 用例让首次 `RefreshQRcode` 返回合成 IOException，确认显式刷新仍进入非 CONNECTED 状态、失败后唤醒登录轮询；随后每 300 ms 发送健康 heartbeat，状态继续经过 QR2、`coreReady=false` 到 `coreReady=true` 和 OneBot 身份核验。稳定 CONNECTED 期间继续发 heartbeat，2.25 秒内登录 REST 调用次数不变。 | `QqPluginEntrypoint.kt`、`QqPlatformRuntimeMonitorTest.kt`；Gradle XML 测试结果 |

测试使用合成 OneBot 输入和本地 fake action/sink。执行命令时仅临时为 Gradle 提供当前 Android SDK 环境变量，未写入 `local.properties`。v4.18.42 上游代码静态核验不等同于运行探针。Checklist T03.11 的固定版本真机回包、50 条窗口以外的离线覆盖、响应顺序、跨端本人回执锚点、真实事件交叠及图片可读仍未验证。

## QQ 事件驱动监控

- **2026-12-06，QQ 事件驱动监控批次完成。** OneBot `meta_event/heartbeat` 解析账号、在线/健康状态和间隔；稳定连接由心跳或连接状态事件唤醒，已连接期间不再以 2 秒频率轮询登录 REST。断连、异常心跳和心跳超时触发登录态重核验；恢复为 `CONNECTED` 仍须同时通过 NapCat 登录态检查和当前 OneBot `get_login_info` 账号确认。PRoot 退出由 `PlatformGuestProcess.awaitExit(60_000)` 可取消等待发现，超时后有界重开；停止、关闭或启动代次变化会结束旧监听。连接回调在取消 backfill 前核验当前 attempt、服务实例和 connection revision，旧代次事件不会取消新连接的历史任务。
- 本批独占文件：`plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqPluginEntrypoint.kt`、`plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqOneBotRuntimeEvent.kt`、`plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqOneBotRuntimeEventParserTest.kt`、`plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqPlatformRuntimeMonitorTest.kt` 与本 Feedback。未改 W01/W02/W05/W06 文件或 `root_launcher.sh`，无需更新运行资产摘要。
- **2026-12-06，Hydrogen 监控审查返工。** 登录态核验捕获启动 attempt、OneBot server/connection revision 和观察 revision；REST 与 `get_login_info` 返回后，在状态锁内复核 token、当前连接、heartbeat 在线/健康值及 heartbeat account ID，只有同一有效连接和账号才可提交 `CONNECTED`。健康失效、连接代次变化、有效心跳超时及 logout 确认都会使旧核验失效；监控错误提交也经过同一快照检查。事件快速路径仅在当前连接、健康状态和账号仍吻合时跳过核验，不清空 `monitorWakeups`。超时降级在同一状态锁内复核最新 heartbeat token 和对应截止时间；账号被清除时取消 backfill。
- 曾到达 `CONNECTED` 的运行若被踢出或登录过期进入 `WAITING_FOR_LOGIN`/`STARTING`，在 guest 仍活跃且不是无 guest 的自动登录关闭等待时恢复 2 秒 status/QR 轮询；每次轮询都执行登录态与 OneBot 身份复核。新增挂起 `get_login_info` 时送达不健康心跳、已连接后掉回 QR 并轮询到新二维码、logout 确认期间挂起账号核验三项合成回归。
- **2026-12-06，QR 中间态复审窄修复。** 在当前启动 attempt 中记录已观察到的 `WAITING_FOR_LOGIN`/`STARTING` 登录 episode；monitor 随后即使看到 `CONNECTING`（NapCat 报告 `isLogin=true/coreReady=false`，或 QR/status 检查短暂失败）仍清除本地 `reachedConnected` 并继续 2 秒轮询。只有核验恢复到 `CONNECTED` 才清除此标记；新启动、显式停止、guest 退出也清除。手动 QR 刷新提交状态后唤醒 monitor，避免稳定连接原本的事件等待延迟下一次检查。既有 QR 用例现覆盖 QR1→QR2→登录已发生但 core 未就绪→core 与 OneBot 身份就绪的完整顺序，并确认恢复稳定后停止 REST 轮询；不发送额外 heartbeat。
- **2026-12-06，Hydrogen 窄复审返工。** 登录 episode 使用单调绝对 2 秒下次轮询期限；旧 WebSocket 的早到 heartbeat wake 只触发重读事件状态，不重置期限。状态请求完成且 episode 仍有效后才重排期限；退出 episode 或恢复 CONNECTED 时清除期限，稳定连接和普通断连仍走事件路径。活跃 guest 上的显式 `refreshLogin()` 在 `startupStateLock` 内递增观察 revision、建立当前 episode、取消旧账号 backfill 并进入 `CONNECTING`/清空账号，然后才调用 refresh API；同一 observation snapshot 约束随后状态回读，旧 RPC 无法覆盖刷新后的状态。成功或失败的外部刷新会在 finally 对仍有效的 attempt 唤醒 monitor；stop/logout 使 attempt 失效后不会由旧刷新唤醒或提交。无 guest 的自动登录关闭等待分支不变。既有 QR 用例现用首次 RefreshQRcode 合成异常验证失败路径，并以每 300 ms 在线 heartbeat 压测 QR2→`coreReady=false`→`coreReady=true`；连接稳定后 heartbeat 继续而 REST 轮询停止。monitor 类 4/4 通过。
- 当前 Core/App 尚无网络恢复可选事件接口，切网恢复待 W01/W05 提供宿主信号后接入；建议由 per-start host 暴露仅在网络从不可用转为可用时发出的可选 Flow，QQ 消费后执行一次状态及账号复核，不修改既有 `PlatformRuntimeHost` ABI。稳定连接无轮询、状态退化和恢复均为合成验证，仍需总控在固定 NapCat 版本及真机验证。

## Guest 退出后的有界恢复

- **2026-12-07，T03.10 guest 退出恢复批次完成。** 仅当当前启动代次的 PRoot guest 实际退出、自动登录仍开启且当前 host/sink 仍有效时，QQ 才启动一个可取消的恢复作业。等待恢复期间维持 `CONNECTING` 和可重试 connection failure，清空已失效账号投影以保留 App 的活动服务阶段；不会伪造 `CONNECTED`，也不在恢复等待期间启动 guest。
- 最多自动重启 3 次，退避分别为 1 秒、3 秒和 8 秒；guest 再次退出或启动本身失败都会消耗同一预算。超过上限进入可手动重试的 `FAILED` 熔断状态。恢复 guest 连续 `CONNECTED` 60 秒后清零连续失败数。guest 启动复用正常入口及保存的 NapCat 本地会话，不强制刷新二维码。
- 自动登录关闭时不安排自动重启。用户手动启动仍走现有自动登录关闭路径并等待明确登录刷新；手动 `start()` 从熔断 `FAILED` 重置预算。显式 `stop()`、`logout()`、关闭及新操作代次会取消旧恢复作业并阻止其启动 guest。恢复前再次检查当前代次、自动登录偏好和当前 host/sink。
- 本批独占改动：`plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqPluginEntrypoint.kt`、`plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqPlatformPluginHandleRetryTest.kt` 与本 Feedback。未改 Core/App/W01/W02/W05/W06 文件、公共 ABI 或运行资产，不需要更新资产摘要。
- 合成回归覆盖进程退出后的 1/3/8 秒重启与上限熔断、手动重试重置、恢复启动失败时 progress 清理及熔断、显式停止取消待恢复，以及自动登录关闭时不恢复且可手动启动。验证命令：`$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; .\gradlew.bat :plugins:qq:testDebugUnitTest --offline --no-daemon --console=plain --tests '*QqPlatformPluginHandleRetryTest'`。首跑因测试文件缺少 `kotlinx.coroutines.flow.first` 导入而在测试编译失败；补齐后 BUILD SUCCESSFUL，7/7 通过，0 失败、错误或跳过。运行环境为 Windows JVM 单元测试及临时 Android SDK 环境变量；未写入 `local.properties`。
- **2026-12-08，Hydrogen 复审两项恢复竞态返工。** 恢复启动捕获本次 startup attempt；若 Stop/Logout 在资产或 guest launch 挂起期间取消恢复作业，取消处理在 `NonCancellable` 中重新取得 operation lock，仅当同一 attempt 仍 current 时关闭 OneBot listener、停止迟到返回的 guest、清 progress 并归并状态。attempt 已被新操作替换时不清理新代资源。
- 退出处理现在在同一 `operationMutex` 临界区内完成 guest 资源清理并启动 lazy recovery job。自动登录关闭或 Logout 不再可能插入“CONNECTING 已发布但 recovery job 尚未登记”的空窗。无活 guest 的 Logout 总是使 NapCat API credential 失效；若状态仍为 PREPARING/STARTING/CONNECTING/CONNECTED 则收敛为可重试 FAILED 并清除残余 listener/progress，STOPPED 与已有 WAITING_FOR_LOGIN 保持可用。
- 新增合成回归：恢复 guest launch 被 Stop 取消时检查已绑定 loopback OneBot listener 释放、迟到 guest 被停止和启动 progress 清空；使用调度门闩证明自动登录关闭要等 recovery job 登记后才拿锁并转入 WAITING_FOR_LOGIN；guest exit 后无活 guest 的 Logout 取消待恢复、收敛到 FAILED，并在后续启动时重新认证 API credential。最终定向类 10/10 通过，0 失败、错误或跳过。测试编译首跑发现 helper trailing lambda 参数顺序与缺失 `yield` 导入，修正后复跑通过；生产 Kotlin 编译通过。
- 本批未执行真实 QQ、设备、账号或网络操作。现有状态投影只有通用 `CONNECTING`/`FAILED`，没有恢复次数、下一次退避或熔断提示；若后续用户体验需要区分恢复阶段，可由 W06/W01 另行评估一个可选的恢复状态投影能力，本批不改共享契约或界面。切网恢复仍待宿主提供可选网络事件信号后接入。

## 限制与待验

- Core 的可选 scope/source contract 已落地；当前 App 树尚未提供 `PlatformHistoryScopeProvider` 或 source-aware sink。运行时因此会跳过补拉，等待 W02 T03.06 host 接线与 `HISTORY -> REAL_TIME` inbox promotion；其间不得将 QQ 侧视为 A03 闭环。
- 上游调用只请求最多 50 条最近记录，因此下界早于该窗口时不能保证补齐全部离线消息；跨端本人消息与下界仍需固定版本受控探针确认。
- 自动登录、心跳状态、断连与 guest exit 及本批退避/熔断目前均为合成测试，不替代 SDK 真机的会话保存、二维码过期、显式退出与停止优先、切网恢复和进程退出验收。
- 未执行真实 QQ、设备、账号、外部 OneBot 网络、Android 仪器或真机操作。固定 NapCat v4.18.42 真实回包结构和 remote message ID/sequence 对应仍由总控受控探针验证。

## 群公共历史 actor 归属返工

- **2026-12-09，W04 bridge 生产修复。** 公共群授权 scope 仍使用 actor 为空的 host canonical route。入站 adapter 已从通过账号、群 ID、公共群开关与 whitelist 校验的历史记录生成 sender route；bridge 交付时仅在 QQ channel、已核验 account、conversation ID 与 canonical route 完全一致且 sender actor 是有效 QQ ID 时，将该 actor 补到 canonical route。群/会话/账号 ID 均保留 host route 的原值。私聊仍直接使用 host canonical route。
- sink 继续拒绝非 `CONTEXT_ONLY`、`GROUP_MEMBER`、无效 route 与非当前账号；snapshot verified account、policy revision、当前设置复核及 App 的安装/账号/route grant/policy 复核均未改。CONNECTED 后历史任务的既有代次键和并发收敛未改。群回归夹具开启公共群历史并启用 whitelist，只允许一个群成员；断言该成员带 sender actor 进入 `GROUP_PUBLIC`/`BACKFILL` 上下文，未授权 sender 不到达 sink，消息 target 为空。既有私聊 canonical route 测试继续通过。
- 此次仅验证 QQ 插件 bridge 的合成 source-aware sink。W02 尚待完成真实 App host 接线与 A03 端到端验收；本记录不代表宿主或真实 QQ A03 闭环。

## 离线图片授权交付的合成端到端补验

- 在 `QqOfflineImageIntegrationTest` 使用内存生成的两种 PNG，经真实宿主缓存、授权读取器、HistoryRead 和 ReAct 投影，核对私聊与公共群图片归属、跨会话拒绝、视觉模型降级及读取后撤权。脚本网关仅在本地处理合成数据，不发送消息或调用外部模型。
- Debug 与 AndroidTest 离线编译成功。独立临时用户运行指定用例 1/1 通过。首轮将后续主模型请求重新投影产生的视觉调用一并计数，已改为核对第二次主模型请求前的调用快照，复编后通过。真实上游 50 条边界和跨端本人截断仍受既有样本范围限制。

## 宿主实时与补拉交叠的并发补验

- `QqOfflineImageIntegrationTest#liveAndBackfillOverlapIsIdempotentOnRoom` 使用真实宿主入站与内存 Room，借合成图片读取门闩分别控制实时先到和补拉先到，复送相同消息 ID，检查触发一次、通知一次、无控制调用及最终触发记录。测试不访问真实 QQ。
- 独立临时用户运行指定用例 1/1 通过。首轮使用已因实时绑定更新而过期的历史快照，宿主按策略拒绝。修正为按当前 revision 核对旧快照结果，并以新宿主 sink 和新快照验证重送去重。此处模拟宿主接入重建，未制造真实 QQ 网络断线。插件协议层的 50 条和本人截断已有合成测试，固定 NapCat 的真实返回上限与跨端本人行为仍需相应真实样本。
