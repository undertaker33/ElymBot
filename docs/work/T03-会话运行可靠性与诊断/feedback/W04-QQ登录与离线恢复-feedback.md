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

## 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T03.11 A03（合成逻辑子集） | `:plugins:qq:testDebugUnitTest --tests "*QqOneBotHistoryTest" --tests "*QqOneBotHistoryAdapterTest"` | Gradle Wrapper 9.9.1；Windows JVM 单元测试；Android SDK 通过当前命令环境提供 | 17 项合成测试通过（历史 client/parser 9 项、adapter/lease/race 8 项）。覆盖私聊/群最近窗口参数、50 条上限、本人序号/ID 下界、缺序号时保留响应顺序、系统记录跳过与外来身份整批拒绝、无连接/拒绝响应、private/group `CONTEXT_ONLY`、公共群设置复核、重叠媒体 lease、history-first/live-first、真实并发 history/live 与实时触发策略拒绝。未勾选真机验收项。 | 对应插件测试源码；Gradle `testDebugUnitTest` 结果 |
| T03.11 A03（宿主契约桥接合成子集） | `:plugins:qq:testDebugUnitTest --tests "*QqOneBotBackfillBridgeTest"` | Gradle Wrapper 9.9.1；Windows JVM 单元测试；Android SDK 通过当前命令环境提供 | 4 项合成测试通过：拒绝 legacy sink/未核验账号、私聊和公共群 canonical route、显式 BACKFILL 来源及 policy revision、查询后账号变化不投递。与冻结批一起运行时 21 项通过。 | `QqOneBotBackfillBridgeTest.kt`；Gradle `testDebugUnitTest` 结果 |

测试使用合成 OneBot 输入和本地 fake action/sink。执行命令时仅临时为 Gradle 提供当前 Android SDK 环境变量，未写入 `local.properties`。v4.18.42 上游代码静态核验不等同于运行探针。Checklist T03.11 的固定版本真机回包、50 条窗口以外的离线覆盖、响应顺序、跨端本人回执锚点、真实事件交叠及图片可读仍未验证。

## 限制与待验

- Core 的可选 scope/source contract 已落地；当前 App 树尚未提供 `PlatformHistoryScopeProvider` 或 source-aware sink。运行时因此会跳过补拉，等待 W02 T03.06 host 接线与 `HISTORY -> REAL_TIME` inbox promotion；其间不得将 QQ 侧视为 A03 闭环。
- 上游调用只请求最多 50 条最近记录，因此下界早于该窗口时不能保证补齐全部离线消息；跨端本人消息与下界仍需固定版本受控探针确认。
- 尚未接入 OneBot `meta_event/heartbeat`、启动态登录策略与退避恢复；待后续 W04 实施。
- 未执行真实 QQ、设备、账号、外部 OneBot 网络、Android 仪器或真机操作。固定 NapCat v4.18.42 真实回包结构和 remote message ID/sequence 对应仍由总控受控探针验证。
