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
| T03.11 A03（合成逻辑子集） | `:plugins:qq:testDebugUnitTest --tests "*QqOneBotHistoryTest" --tests "*QqOneBotHistoryAdapterTest"` | Gradle Wrapper 9.9.1；Windows JVM 单元测试；Android SDK 通过当前命令环境提供 | 17 项合成测试通过（历史 client/parser 9 项、adapter/lease/race 8 项）。覆盖私聊/群最近窗口参数、50 条上限、本人序号/ID 下界、缺序号时保留响应顺序、系统记录跳过与外来身份整批拒绝、无连接/拒绝响应、private/group `CONTEXT_ONLY`、公共群设置复核、重叠媒体 lease、history-first/live-first、真实并发 history/live 与实时触发策略拒绝。未勾选真机验收项。 | 对应插件测试源码；Gradle `testDebugUnitTest` 结果 |
| T03.11 A03（宿主契约桥接合成子集） | `:plugins:qq:testDebugUnitTest --tests "*QqOneBotBackfillBridgeTest"` | Gradle Wrapper 9.9.1；Windows JVM 单元测试；Android SDK 通过当前命令环境提供 | 4 项合成测试通过：拒绝 legacy sink/未核验账号、私聊和公共群 canonical route、显式 BACKFILL 来源及 policy revision、查询后账号变化不投递。与冻结批一起运行时 21 项通过。 | `QqOneBotBackfillBridgeTest.kt`；Gradle `testDebugUnitTest` 结果 |
| T03.10 A10（自动登录偏好合成子集） | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; .\gradlew.bat :plugins:qq:testDebugUnitTest --offline --console=plain --tests '*QqPlatformSettingsStoreTest' --tests '*QqAutoLoginSettingsTest' --tests '*QqPlatformPluginHandleRetryTest'` | Gradle Wrapper 9.9.1；Windows JVM 单元测试；临时 Android SDK 环境变量 | 2026-12-06 复验 15/15 通过（settings store 7、auto-login 5、相邻启动/停止与恢复 3）。覆盖旧字段默认开启、独立 revision 冲突与持久化、设置写入互不覆盖、关闭后等待手动登录、复用模拟登录态、默认启动兼容、stop→refresh 拒绝旧等待、手动启动失败清理到 `FAILED`、启动取消清理到 `STOPPED` 并释放本地 OneBot 端口。 | 对应插件测试源码；Gradle XML 测试结果 |

测试使用合成 OneBot 输入和本地 fake action/sink。执行命令时仅临时为 Gradle 提供当前 Android SDK 环境变量，未写入 `local.properties`。v4.18.42 上游代码静态核验不等同于运行探针。Checklist T03.11 的固定版本真机回包、50 条窗口以外的离线覆盖、响应顺序、跨端本人回执锚点、真实事件交叠及图片可读仍未验证。

## 限制与待验

- Core 的可选 scope/source contract 已落地；当前 App 树尚未提供 `PlatformHistoryScopeProvider` 或 source-aware sink。运行时因此会跳过补拉，等待 W02 T03.06 host 接线与 `HISTORY -> REAL_TIME` inbox promotion；其间不得将 QQ 侧视为 A03 闭环。
- 上游调用只请求最多 50 条最近记录，因此下界早于该窗口时不能保证补齐全部离线消息；跨端本人消息与下界仍需固定版本受控探针确认。
- 尚未接入 OneBot `meta_event/heartbeat`、稳定连接退出轮询移除、guest exit 驱动和有界退避/熔断；待下一 W04 批次实施。自动登录测试仅为合成，不替代 SDK 真机的会话保存、二维码过期、显式退出与停止优先验收。
- 未执行真实 QQ、设备、账号、外部 OneBot 网络、Android 仪器或真机操作。固定 NapCat v4.18.42 真实回包结构和 remote message ID/sequence 对应仍由总控受控探针验证。
