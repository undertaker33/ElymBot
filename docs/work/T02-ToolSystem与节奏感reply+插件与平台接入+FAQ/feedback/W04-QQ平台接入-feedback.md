# W04 · QQ 平台接入 Feedback

## 实际结果

- 新增 Core 平台插件边界：`PlatformPluginHandle` 暴露短期运行状态、登录/重连动作、出站回执和有字节上限的媒体读取；`PlatformRuntimeHost`/`PlatformGuestProcess` 提供宿主绑定的 guest 进程控制，不暴露 Android 类型。入站 envelope 明确区分 `TRIGGER_AGENT` 与 `CONTEXT_ONLY` 及私聊、成员隔离和群公共历史可见范围。
- 新增 QQ 模块构建依赖与首个纯 Kotlin 接入切片。OneBot 解析器将文本、图片、语音、视频、文件及引用转为 Core 消息；路由按 QQ 账号、私聊用户或群成员隔离。获准的群公共材料使用共享群路由且不触发 Agent。
- D07 策略切片接受配置快照，覆盖用户/群/用户与群组合准入、配置管理员绕过、命令别名、私聊唤醒、群 @/唤醒、关键词屏蔽、限频丢弃或有界暂存重放，以及获准群公共材料。事件 ID 在 QQ 插件内去重，App 入站仍需负责持久幂等和最终绑定授权。
- 交付文件：`core/src/main/kotlin/com/elymbot/core/contract/PlatformPluginContracts.kt`、`plugins/qq/build.gradle.kts`、`plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/`、`plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/`。

## 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T02.08 A05`（入站合成部分） | 总控执行 `:plugins:qq:testDebugUnitTest --offline --console=plain` | Windows amd64；Gradle Wrapper 9.9.1、Microsoft JDK 17.0.17、AGP 9.5.1、Android SDK Build Tools 37.0.0 | 16/16 JVM 单元测试通过、0 跳过。合成 OneBot 输入覆盖文本、图片、语音、视频、文件、引用及稳定路由；未覆盖出站不支持类型回执，也不是 OneBot 真连接或媒体下载验收 | `plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/OneBotMessageParserTest.kt`、`QqOneBotInboundAdapterTest.kt` |
| `T02.08 A08、A09`（策略合成部分） | 同一 JVM 单元测试任务 | 同上 | 覆盖成员隔离、群公共 `CONTEXT_ONLY`、私聊/群触发策略、管理员绕过、命令别名、关键词屏蔽、重复事件及限频暂存顺序；未覆盖正式 App 会话、真实收发或设备恢复 | `plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqInboundPolicyTest.kt`、`QqEventDeduplicatorTest.kt`、`QqRateLimiterTest.kt` |
| `T02.07 A06–A08、A17` | 未执行 Android 构建、插件安装、容器启动或设备操作 | 不适用 | 未验证；当前交付不包含 QQ `PluginEntrypoint`、ON-04 资产准备/运行控制或正式 Proot 接线。依总控指示，QQ 登录与设备测试留待后续阶段。Checklist 未勾选 | `plugins/qq/`；[ON-04 真机历史记录](../../../../探索/T02/QQ验证/记录.md) |

## 限制与待验

- 本次为 Core 契约、OneBot 合成适配及 D07 纯 Kotlin 策略阶段，不代表 W04 或 T02.07/T02.08 完成。
- 下一阶段需补 QQ 插件正式入口、配置读取、ON-04 私有运行资产准备和进程生命周期、OneBot 连接/发送及真实 receipt；W02 负责把 `PlatformRuntimeHost` 绑定到 active 安装身份的数据目录并接入现有 Proot launcher。
- `copyMedia` 契约与事件期间的媒体来源索引已定义，但真实 OneBot 媒体读取、类型/字节限额接线及 App 附件持久化尚未实现。出站 QQ 媒体尚未实现；不支持类型须返回受控失败。
- 未运行真实 QQ 登录、二维码扫码、私聊/群收发、后台/锁屏或断线重连；未进行 APK/插件安装、真机或模拟器验证。测试使用合成 JSON 输入，不包含账号或凭据。

## 复审修复（2026-11-23）

- 修复暂存重放沿用旧策略的问题。`PendingQqInbound` 现在保存解析后的原始 OneBot 事件；实际重放时重新按传入的当前 D07 配置评估准入、触发、命令别名和公共性，再构造交给宿主的 envelope。策略拒绝的暂存消息不会到达宿主。
- 将插件内去重改为 reservation 生命周期。并发期间同一 event key 仍会被挡住；宿主明确返回 `Accepted` 或 `Duplicate` 后 reservation 才进入已完成集合。宿主 `Rejected`、异常、取消、限流丢弃和暂存过期会释放 reservation。限流器现在把过期/清理项交给适配器释放，并在重放异常时释放本批尚未处理项。
- 补充合成 JVM 回归用例：当前白名单撤销时丢弃已暂存事件并允许配置恢复后重投；重放使用当前命令别名及原始输入；`Rejected(PERSISTENCE)`、异常、取消后可以重投；并发重复事件只调用宿主一次；过期暂存释放 reservation。
- 总控在 Windows amd64、Gradle Wrapper 9.9.1、Microsoft JDK 17.0.17、AGP 9.5.1、Android SDK Build Tools 37.0.0 环境执行 `:plugins:qq:testDebugUnitTest --offline --console=plain`：25/25 JVM 测试通过、0 跳过。覆盖本节策略重评、reservation 生命周期、并发重复及过期暂存用例。此前 16/16 结果对应修改前源码；本轮未执行设备或 QQ 登录操作。

## ON-04 运行入口与安全切片（2026-11-23）

- `QqPluginEntrypoint` 是签名插件的无参入口；候选 `prepare` 只创建 handle，不启动 guest。激活后的 `start` 在插件自己的私有数据目录校验/准备资源，再通过宿主 `PlatformRuntimeHost` 启动 guest 并监听 OneBot；同一 handle 暴露运行状态和 `QqPlatformSettingsHandle`。设置变更按 revision 原子持久化，初始 D07 配置仍 fail-closed。
- `PlatformPluginHandle.stop()` 是可逆暂停：停止 monitor、OneBot listener 和 guest，保留安装身份、设置、rootfs 与登录历史，后续 `start` 可重用；`close()` 仍负责最终卸载撤销。重连重启 guest，登录刷新复用 ON-04 的 `QQLogin/RefreshQRcode`，登录状态读取 `QQLogin/CheckLoginStatus`。
- NapCat API 使用本地 WebUI `auth/login`，凭安装私有 WebUI secret 计算登录 hash 并缓存短期 credential；credential 不进入状态、消息或日志。退出不调用未确认的远端登出端点，而是停止并重启 guest，保留 quick-login 历史；只在 guest 仍存活且状态接口确认未登录后返回成功，超时或重启失败抛出失败，不宣称远端凭据已撤销。
- OneBot 反向 WebSocket 绑定 `127.0.0.1:6199`，握手前要求 `Authorization: Bearer <ONEBOT_WS_TOKEN>` 与安装私有令牌精确匹配。每次 guest 启动重写 NapCat WebUI/OneBot 配置以替换旧固定 token；token 由安装私有 secrets 文件保存，初次生成 256-bit 随机值。移除了配置快照以及 secrets 内容、长度或路径日志。受控异常日志只报告阶段，不输出 credential/token。
- 使用 ON-04 资源名 `runtime/ubuntu-rootfs.tar.xz`（64,133,552 bytes，SHA-256 `91acaa786b8e2fbba56a9fd0f8a1188cee482b5c7baeed707b29ddaa9a294daa`）与 `runtime/root_launcher.sh`。后者当前为 14,900 bytes，SHA-256 `b67c6afbfb2764c4e609d2e2f2b4e5caca0150e77dae342dd8f5a0512dd34c64`，与源码内校验常量一致。根文件系统只作为签名插件 JAR 资源，不加入基础 APK 或仓库源码；实际签名插件包大小仍待 W03 打包验证。
- 插件独立运行依赖 Commons Compress 1.28.0、XZ 1.10 及其 runtime transitives（Commons Codec 1.19.0、Commons IO 2.20.0、Commons Lang 3.18.0）；Core、协程和 JSON 使用宿主提供的 compileOnly API。HTTP 使用 Android 可用的 `HttpURLConnection`。

| 检查 | 方法或命令 | 环境 / 输入 | 结果与证据 |
| --- | --- | --- | --- |
| 运行入口与 AAR 编译 | 总控先前执行 QQ Kotlin/AAR 构建探针 | Windows amd64；Gradle Wrapper 9.9.1、Microsoft JDK 17.0.17、AGP 9.5.1 | 当时生产 Kotlin 与 QQ AAR 编译通过；随后新增本节令牌/退出改动及测试夹具修复后尚待总控复跑，不能作为当前源码绿色证据 |
| JVM 定向测试 | `:plugins:qq:testDebugUnitTest --offline --console=plain`，总控执行 | 合成 OneBot 消息和本地 loopback 握手；不连接 QQ | 本轮修复带默认唤醒词导致的测试拒绝，并给协调等待加 2 秒超时；新增 `QqOneBotReverseWebSocketServerTest` 核对无令牌、错误令牌返回 401，正确 Bearer 才完成 WebSocket upgrade。测试尚未复跑 |
| 资源核对 | 本地文件字节数与 SHA-256 对照 `QqRuntimeAssets` 常量 | ON-04 launcher 文本资源；rootfs 为 W03 已核对的资源输入 | launcher 字节数和 SHA-256 匹配；rootfs 数值沿用 W03 输入清单；本轮未重新打包签名 JAR |
| QQ 登录与设备运行 | 未执行 | 不适用 | 未扫二维码、未接真实 QQ、未运行 ADB/模拟器或启动容器；MuMu 仅获准用于 non-QQ 验证。登录、扫码、私聊/群收发、退出二维码呈现、锁屏/后台及 ARM64 真机稳定性均待后续验收 |

本阶段提供正式 QQ 插件入口、私有 ON-04 资源准备和生命周期、OneBot loopback 鉴权及 D07 设置持久化切片；尚不代表 T02.07/T02.08 完成。后续需总控复跑 QQ JVM/AAR，W03 验证签名插件 JAR 内容与 64 MiB 单文件上限，W02/W06 接入宿主后再完成真实入口与设备验收。

## W08 返工与登录二维码矩阵（2026-11-24）

- **P2：reconnect 取消清理。** `startGuestLocked` 在宿主 launch 返回后立即检查协程取消；`reconnect` 捕获取消后在 `NonCancellable` 中运行 `stopGuestLocked`，再发布 `STOPPED` 并重新抛出取消。回归用例让 fake host 的 `launchGuest` 挂起，取消 reconnect 后再返回 guest，检查该进程已停止且状态为 `STOPPED`。
- **P2：静默期间重放暂存消息。** 正式 OneBot 入站处理完成后唤醒安装期的重放协程；有暂存消息时按短间隔检查限频窗口，无暂存时挂起等待新事件或设置变更。每次重放读取当前 QQ 设置快照和当前宿主 sink；停止/卸载时取消重放任务。回归用例在无后续入站消息时等待限频窗口到期，并在暂存后变更命令别名及 sink，确认重放使用当前别名和 sink。
- **P2：OneBot 异步回执。** `ok + retcode 0` 才报告 `Delivered`；`failed` 且 retcode 不是 `0/1` 才报告明确失败；`async + retcode 1`、字段类型错误、未知状态和状态/retcode 矛盾均为 `Unknown(RESPONSE_INVALID)`，宿主不得据此自动重试。依据 [OneBot 11 HTTP 响应定义](https://github.com/botuniverse/onebot-11/blob/master/communication/http.md) 和 [WebSocket 响应定义](https://github.com/botuniverse/onebot-11/blob/master/communication/ws.md)。
- **登录挑战边界。** Core `PlatformLoginChallenge` 现在携带 `PlatformQrMatrix`：dimension 为 1–177，`darkModules` 行优先且 `true` 表示深色；`copyOf` 校验维度并复制到只读列表。QQ 插件独立使用 ZXing Core 3.5.3、`margin=0` 将 NapCat 原始 challenge 编码为矩阵；原文不进入 Core 状态、UI 或模型。插件缓存同一短期 challenge 的矩阵，登录、停止、刷新或 challenge 变化时清理/替换。上游响应未提供可确认的有效期，因此 `expiresAtEpochMillis` 保留为 `null`。
- Commons Compress 与 XZ 依赖版本移入版本目录，新增的 ZXing 依赖仅由 QQ 插件运行时携带。TAR 解包改用 `getNextEntry()`，并显式检查父目录创建。

| 检查 | 方法或命令 | 环境 / 输入 | 结果与证据 |
| --- | --- | --- | --- |
| 三项 P2 JVM 回归 | `:plugins:qq:testDebugUnitTest --offline --console=plain`，由总控执行 | Windows amd64 构建环境；合成宿主和 OneBot JSON | 总控回报 33/33 JVM 测试通过、0 跳过。该轮构建期间最后把 reconnect 初始 `stopGuestLocked()` 移入取消处理 try 块，不能确定该行变更是否进入该产物；总控将联合复跑作为最终证据 |
| QQ AAR 编译 | `:plugins:qq:assembleDebug --offline`，由总控执行 | Windows amd64 构建环境 | 总控回报 AAR 构建成功，SHA-256 `C078B15D0D3BD3D783FCD840D83216F7CB39688D2ACCF293188C5E7B9749C44C`。由于上述源码并发变更，本轮结果仍待最终联合复跑 |
| QQ 专属依赖 | 总控离线核对依赖图 | ZXing Core 3.5.3 | 总控确认 ZXing 仅在 QQ 插件依赖图内，基础 App 不包含；当前 JAR 容量需随最终联合封包再次核对 |
| 签名插件 JAR | W03 打包脚本，synthetic key 和 ON-04 rootfs | 上一轮无 ZXing 制品 65,434,541 bytes | 该旧制品低于 64 MiB 单文件上限，不覆盖新增 ZXing 后的包。新版签名 JAR 尚待重新打包并核对 |
| 二维码与 QQ 真机 | 未执行 | 仅静态代码和合成 URL | 未进行真实 NapCat 返回载荷、二维码扫描、登录或 QQ 收发验证；`expiresAtEpochMillis` 无上游证据，暂为 `null` |

### 最终制品复验

- 总控在冻结源码上运行 `gradlew.bat :plugins:qq:testDebugUnitTest :plugins:qq:assembleDebug --offline --console=plain`，JVM 33/33 通过、0 跳过。Debug AAR SHA-256 为 `BA0A76985787DCDD30D8F459CD8C466171C7390FCD8807331BD180CCAE952148`。
- 用 W03 打包入口及本地测试签名者构建 ARM64 签名插件，内层 JAR 65,714,944 bytes，低于 64 MiB 单文件上限。外层文件 65,715,793 bytes，SHA-256 `1BB4AFD992257417F6AE2DF9209F6B61F7A5C7235868DCAEF9D2757E013A833C`。核对内层 `classes.dex`、`runtime/root_launcher.sh`、`runtime/ubuntu-rootfs.tar.xz` 及嵌入 rootfs 的已固定摘要。
- 依赖图确认 ZXing Core 3.5.3 只由 QQ 提供，基础 App debug runtime 图无 QQ 模块和 ZXing。复审关闭三项 P2；QQ 管理命令专项及真实 ARM64 扫码、登录和消息往返仍待验收。
- Windows 默认 `core.autocrlf=true` 会改写按原始字节核验的启动脚本。为该脚本固定 LF，使用 `git -c core.autocrlf=true checkout-index` 定向复验，检出文件摘要为已验证的 `B67C6AFBFB2764C4E609D2E2F2B4E5CACA0150E77DAE342DD8F5A0512DD34C64`。

## D07 QQ 命令管理与群历史修正（2026-11-24）

- 旧版 `QqBotCommandRuntimeService` 对 QQ 端所有非空 slash 命令使用 `pluginCommandsAdminOnlyEnabled` 总门禁；拒绝提示仅在 `replyWhenPermissionDenied=true` 时发送，默认两项均为 false。`BotCommandRouter` 的 `/op`、`/deop`、`/wl`、`/dwl` 只有该总门禁，没有独立动作鉴权：管理员/白名单分别按传入非空字符串增删，不会自动启用白名单。旧 `QqWhitelistMatcher` 中纯数字可同时匹配用户 ID 与群 ID，`user_group` 仅匹配指定群成员。
- Core QQ 设置追加 `pluginCommandsAdminOnlyEnabled` 与 `replyWhenPermissionDenied`，默认 false；旧设置文件缺少两字段时按 false 读取，并在后续写入时持久化。
- QQ 命令处理在正式 OneBot 去重与入站策略后、宿主 sink 前执行。四条配置管理命令始终要求当前 `adminUserIds` 中的 QQ 用户；其他 slash 命令只受可配置总门禁限制。拒绝提示原路由发送旧版管理员提示。无效参数被消费并返回用法，不进入 Agent。
- `/op`、`/deop` 原子增删管理员 UID。`/wl <UMO>`、`/dwl <UMO>` 把数字映射为 `allowedUserIds` 与 `allowedGroupIds`，把 `user_group` 映射为 `allowedGroupMembers`；删除不清除 App 使用的 `allowedPrivateUserIds`。ACL 变更通过私有设置 Store 的 revision 更新；成功落盘后先完成事件 reservation，再发送确认。未知发送回执不重放管理副作用；明确持久化失败释放 reservation，允许安全重试。用户定义的命令别名可映射到四条命令，规范命令名保留。
- 群历史策略修复：普通未触发且获准的公共群消息使用 `CONTEXT_ONLY + GROUP_PUBLIC`，群内触发消息使用 `TRIGGER_AGENT + GROUP_MEMBER`。触发消息保留成员隔离路由与原群回复目标，以符合 App 入站 envelope 校验。
- 添加合成 JVM 用例覆盖：管理员权限与默认静默拒绝、可配置总门禁与旧拒绝文案、别名、参数校验、持久化管理员 ACL、纯数字和 `user_group` 准入实际效果、保留 App 私聊授权、重复事件与未知回执不重复变更、公共群上下文和成员触发隔离，以及旧设置缺少新增字段时的默认值。
- 旧 `BotCommandRouter` 还包含多 Agent 控制与 STT/TTS 等命令；这些行为依赖旧版多 Agent/语音范围，本次不在 QQ 管理命令中重建。约定的宿主会话命令由 W02 按当前身份和原回复路由处理。真实 QQ 登录和设备消息往返未执行；构建与 JVM 验证由总控执行并列于下表。

| 检查 | 方法或命令 | 环境 / 输入 | 结果与限制 |
| --- | --- | --- | --- |
| QQ 定向 JVM 与 AAR | 总控执行 `:plugins:qq:testDebugUnitTest :plugins:qq:assembleDebug --offline --console=plain` | 合成 OneBot 消息与临时插件设置目录；Windows amd64，Gradle Wrapper 9.9.1、Microsoft JDK 17.0.17、AGP 9.5.1 | 43/43 JVM 测试通过、0 跳过；Debug AAR SHA-256 `46D71340B2C34DED63CA3ED87B5C0F696595C403AF32CAF284FE7537FBAF23CC`。不代表 QQ 登录或真实设备验收 |

- 去重 reservation 只保存在插件进程内；设置 CAS 和集合增删在单次更新中幂等，但没有持久化 OneBot 命令事件收据。当前没有证据确认 NapCat 会在进程重启后重放旧事件；若重启后旧 `/op` 在较新的 `/deop` 之后重放，旧命令仍可能重新授予权限。需要先核实上游事件是否跨重启重放；若会重放，应把有界 command event IDs 与 ACL 更新放在同一 settings 文件事务中持久化。

## W04 D07 通知行为收尾（2026-11-24）

- 入站策略为私聊缺少必需唤醒词增加独立的 `WAKE_WORD_REQUIRED` 拒绝原因；白名单拒绝和该原因仅在独立 `QqPlatformCommandSettings.replyWhenPermissionDenied` 为 true 时按原 OneBot 消息路由提示。限频策略最终丢弃也使用该开关提示；暂存消息不提示。
- 关键词检测仅作用于通过准入且已触发的消息。匹配时始终按原消息路由发送旧版屏蔽提示，不依赖权限拒绝提示开关。获准但未触发的公共群消息仍以 `CONTEXT_ONLY + GROUP_PUBLIC` 交给宿主，不发送策略提示；忽略自己、忽略 @全体和其他未触发消息仍静默。
- `QqOneBotInboundAdapter` 从插件设置 Store 读取可选命令设置，提示复用原管理回复发送入口；提示发送结果不改变宿主准入决定。
- 暂存回放后重评当前事件的行为已在当前实现中：`dispatchReady` 处理旧事件后，`dispatchCurrentAfterReplay` 重新读取 D07 设置，再决定当前消息是否进入宿主。`QqManagementCommandsTest.currentAllowedEventIsReevaluatedAfterEarlierReplayChangesAcl` 覆盖前条 `/dwl` 移除当前发送者后、当前消息被拒绝且不调用宿主的情况。
- 新增/调整合成 JVM 用例覆盖：默认静默、白名单和私聊唤醒拒绝的权限提示、关键词始终提示、限频 DROP 提示，以及关键词命中的非触发公共群上下文仍静默。

| 检查 | 方法或命令 | 实际结果与限制 | 证据 |
| --- | --- | --- | --- |
| 源码静态核对 | 阅读 D07 policy、OneBot adapter、QQ 插件设置接线及对应合成用例 | 确认通知按原事件路由发送，策略拒绝不会交宿主；未构成编译或运行证据 | `plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqInboundPolicy.kt`、`QqOneBotInboundAdapter.kt`、`QqPluginEntrypoint.kt` |
| QQ JVM 与 AAR | 本轮未执行；依总控安排待复跑 | 本轮源码变更后，先前的 JVM 通过结果和 AAR 摘要不再证明当前源码状态 | `plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqInboundPolicyTest.kt`、`QqManagementCommandsTest.kt` |
| QQ ARM64 真机收发 | 未执行 | 登录、真实通知发送、私聊/群聊往返仍待联合验收 | 待 W07 联合验收 |

### 复验返工：拒绝通知去重（2026-11-24）

- 更新 reservation 收尾语义：拒绝分支只有确实要发送策略或限频通知时才先 `complete()` 再发送；无提示的拒绝继续 `release()`，允许消息在准入条件变化后重新提供。相同 OneBot event ID 再次到达时，有通知的拒绝（包括通知回执为 `Unknown`）不会重复发送；暂存、取消、异常、过期及宿主可重试拒绝继续按各自语义释放 reservation。
- 修正私聊提示路由断言以包含解析器提供的 `actorId`：白名单拒绝使用对应发送者 ID，唤醒词及关键词、限频通知使用 `2000`。
- 在关键词和限频 DROP 通知用例中复用完全相同的消息 payload，并模拟 `Unknown(CONNECTION_LOST)` 通知回执；断言重复入站返回 `Duplicate` 且仅产生一条通知。既有无通知拒绝的暂存回放重投用例保持原预期。用例尚未执行，等待总控联编复验。
- 总控联编反馈：52 个 QQ JVM 用例中仅 `stashReplayReevaluatesCurrentWhitelistAndReleasesDroppedReservation` 失败，原因是无通知策略拒绝被错误地标记为完成；本次改为无通知继续释放，待总控重跑确认。

| 检查 | 方法或命令 | 实际结果与限制 | 证据 |
| --- | --- | --- | --- |
| 路由与 reservation 源码核对 | 阅读 OneBot parser、adapter 及对应合成用例 | actorId 与发送者 ID 对齐；四个确定性丢弃分支在通知前完成 reservation；未构成运行证据 | `plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqOneBotInboundAdapter.kt`、`OneBotMessageParser.kt`、`plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqManagementCommandsTest.kt` |
| QQ JVM、AAR 与 ARM64 设备 | 本轮未执行；依总控安排待复验 | 当前源码和测试尚未联编；没有新增真实设备证据 | 待总控复验 |

- 总控复跑 `gradlew.bat :plugins:qq:testDebugUnitTest :plugins:qq:assembleDebug --offline --console=plain`，52/52 通过，无跳过。Debug AAR SHA-256 `D22A88F80A017A8278BF996CBCA13ECD4ADDC8E11F16982A3B80B7180BC5E192`。此证据覆盖原路由通知、同事件未知回执不重发、无通知暂存消息重新提交和最新设置复核。ARM64 真实运行与宿主 slash 回执另验。

## 在线运行来源恢复与资源 pin 复验（2026-11-24）

- 原 NapNeko 固定安装器 API 与 Raw 地址返回 HTTP 404 后，脚本先改用固定原 commit 的公开 Raw 字节归档；魅族同一已安装隔离 App UID 的 Android shell curl 随后实测这两类 Raw URL 均 TLS 失败（curl 35 / HTTP 000）。当前改用固定原 commit 的 GitHub Contents API，并沿用已有 `Accept: application/vnd.github.raw+json` 请求头。总控在该 Android shell 中实测两条 Contents API 均 HTTP 200，收到字节分别匹配原固定 SHA-256；固定 commit 的 jsDelivr 候选同样 TLS 失败。Shell 继续使用同 v4.18.42 的公开 release 字节归档，该 Android shell 对归档 URL 的 HEAD 最终返回 HTTP 200。三项来源都不是原发布者入口，下载仍受原有 HTTPS 与三项 SHA-256 校验限制，未更改版本或摘要。Android shell 结果不等于干净 Ubuntu PRoot 内运行验证。

| 运行输入 | 来源 | 字节数 | SHA-256 |
| --- | --- | ---: | --- |
| NapCat 安装器 | [towjf fork，原 commit Contents API](https://api.github.com/repos/towjf/napcat-linux-installer/contents/install.sh?ref=fb84f1f78db6ee74ab43d2410f590b844b1c9bf9) | 12,293 | `bd6a04d3f4b3fcf1bf4f33d8f02a28c829514497484cb149cc7eb27a59dc341b` |
| NapCat launcher source | [bianyuan456 fork，原 commit Contents API](https://api.github.com/repos/bianyuan456/napcat-linux-launcher/contents/launcher.cpp?ref=557b5ea2de8867ae8d72f5054ab0cdd96c0aa9c7) | 9,992 | `4bb4c04b379cb6bb361dee6b3561ec24f85f32e13ca86a359895e9c67203e258` |
| NapCat Shell v4.18.42 | [XingYunStar release 字节归档](https://github.com/XingYunStar/NapCatQQ/releases/download/v4.18.42/NapCat.Shell.zip) | 35,967,555 | `02e5ff0f79916c1e04c81c1b4590056406fb4293f1f1300c955e71fd08b2829d` |

- 两个脚本来源的固定 commit tree 均未发现 LICENSE 文件；公开可见性不作为再分发授权依据。本次仅修复在线取回相同固定字节的地址，未将第三方脚本或运行资产捆入 App 或插件包。
- **Android shell 网络探测（总控执行）。** 同一已安装隔离 App UID 内的 Android `curl`（不是 Ubuntu guest）请求两条固定 commit Contents API，均 HTTP 200，且响应字节 SHA 与原 pin 相同；两条 Raw 与两条 commit-pinned jsDelivr 候选均失败为 `curl 35` / HTTP 000；Shell release archive URL 的 HEAD 最终 HTTP 200。该证据仅确认该 Android shell 的传输可达性和内容 pin，不证明 Ubuntu PRoot 内下载、解包、安装器运行、NapCat 启动或 QQ 收发。
- **主机字节复核（本轮执行）。** Windows `curl.exe` 携带现有 `Accept: application/vnd.github.raw+json` 请求头获取两个固定 Contents API 响应，计算长度与 SHA-256 均匹配表中 pin。
- 将 `QqRuntimeAssets` 中 `runtime/root_launcher.sh` 的固定长度更新为 14,914 字节、SHA-256 更新为 `db0cafeaba1608235517ac598ac36cd5eb5a2278600dbcadbfb3831cd08ecbb0`。源文件含 489 个 LF、0 个 CR；Kotlin pin 已同步。Contents API 版本待重新构建并复核 Debug AAR 与签名插件。
- 6.1 Sol 对本次 Contents API HTTPS 传输、固定字节 SHA-256、脚本新长度与摘要 pin 完成独立高复审，未发现 P1/P2。

| 检查 | 方法或命令 | 环境与结果 | 限制 |
| --- | --- | --- | --- |
| Shell 语法 | `bash -n plugins/qq/src/main/resources/runtime/root_launcher.sh` | Git Bash 解析通过 | 静态解析，不执行运行环境 |
| QQ JVM 与 AAR | QQ worker 报告执行 `gradlew.bat :plugins:qq:testDebugUnitTest :plugins:qq:assembleDebug --offline --console=plain`；总控复核现存 Debug AAR 摘要 | Windows amd64；Gradle Wrapper 9.9.1、Microsoft JDK 17.0.17、AGP 9.5.1、Android SDK Build Tools 37.0.0 | worker 报告当前源码 52/52 JVM 用例通过、0 跳过。Debug AAR 为 336,902 字节，SHA-256 `60be08a48f68defb68bc004a80c9856e6a72ceb7a8c64bc252290e5f8bb91326` | AAR 编译不证明签名发行插件在线启动 |
| AAR 资源与 pin | 总控从现存 AAR 的 `classes.jar` 抽取 `runtime/root_launcher.sh`，核对长度、SHA-256、LF/CR 和 Kotlin 常量 | Debug AAR：336,902 字节，SHA-256 `60be08a48f68defb68bc004a80c9856e6a72ceb7a8c64bc252290e5f8bb91326` | 14,914 字节、SHA-256 `db0cafeaba1608235517ac598ac36cd5eb5a2278600dbcadbfb3831cd08ecbb0`；489 LF、0 CR；源码、AAR 资源与 Kotlin pin 一致 | 未进行 Android 设备操作 |
| 差异检查 | `git diff --check` | 通过 | — |

- 正式签名发行插件的 ARM64 在线准备仍待总控验证；本轮不构成发布制品或 QQ 登录、收发验收。


## 2026-12-01 · A05 OneBot 媒体边界 JVM 复核

- GPT-6.1 High 独立复核生产 OneBot 入站适配器的合成夹具。formalAdapterNormalizesAllMessageKindsWithStableReferences 覆盖文本、图片、语音、视频和文件五类事件，核对规范化、稳定引用、回复及路由，测试通过。
- unsupportedMediaReturnsControlledFailureForEveryMediaKind 覆盖正式出站适配器不支持的四类媒体；均返回类型化、不可重试的受控失败，测试通过。
- :plugins:qq:testDebugUnitTest 共 64 项、15 个 suite，0 failures。用例位置：[入站适配器测试](../../../../plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqOneBotInboundAdapterTest.kt) · [出站媒体测试](../../../../plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqPlatformOutboundMediaTest.kt)
- 以上均为合成 JVM 证据，不覆盖实际媒体下载、宿主模型投影或真实 QQ 登录与消息收发。只关闭 Checklist 中 A05 正式 OneBot 适配入口这一项；模型投影、设备与其他 A05 验收保持原状态。

## 2026-12-02 · QQ 启动进度与兼容性

- `PlatformRuntimeState` 保留原主构造及 `copy$default` 签名，仅新增由 phase/percent 推导的 `startupStage`。总控用 `javap -s -public` 对照，确认旧 17 个 descriptor 全部保留，只新增 `getStartupStage()`。
- `start`、`reconnect` 和 `logout` 重启共用代次隔离的启动路径。准备阶段从 5 开始：资源释放/校验到 15；冷路径按 XZ 压缩流实际读取字节从 15 推进到 44，解压完成到 45；脚本、网络配置和密钥准备到 50；本地 OneBot 服务绑定后到 55。rootfs 已有效时跳过解压并从资源校验阶段到 45。
- guest 原始 0–100 映射到 55–95；缺失或无效进度文件沿用当前代次最后进度。连接阶段为 95；二维码矩阵就绪或账号核验连接成功时为 100，并不再提供启动阶段。停止、取消和失败会清除进度；代次检查阻止旧 monitor 或 OneBot 回调覆盖新状态。
- JVM 回归覆盖 `QqStartupProgressTest.guestProgressMapsTo55Through95AndMissingSamplesKeepTheLastValue`、`invalidatingStartupClearsProgressAndRejectsStaleUpdates`、`compressedArchiveProgressTracksBytesReadAndStopsBeforeCompletionStage`、`platformRuntimeStatePublishesTypedStagesWithoutChangingLegacyJvmSignatures`，以及 `QqPlatformPluginHandleRetryTest.stopFailureStillClearsStartupProgress` 和重连取消后的进度清理。

| 检查 | 方法或命令 | 环境 / 输入 | 结果与限制 |
| --- | --- | --- | --- |
| Core 与 QQ JVM | 总控执行 `.\gradlew.bat :core:test :plugins:qq:testDebugUnitTest --offline --console=plain` | Windows 11 amd64；Gradle Wrapper 9.9.1、Microsoft JDK 17.0.17、AGP 9.5.1；合成 JVM 输入 | Core 96/96、QQ 69/69 通过，0 失败、0 跳过。覆盖进度映射、缺省样本保持、压缩流字节映射、typed stage、ABI 反射签名及停止失败复位 |
| 二进制签名 | 总控执行 `javap -s -public` 对照 | `PlatformRuntimeState` 公共字节码 | 原 17 个 descriptor 均保留；只增加 `getStartupStage()` |
| QQ 冷启动与二维码 | 未执行设备操作 | 无真实 QQ 账号或设备输入 | 没有真实 QQ 冷启动、二维码扫码、登录或收发证据。暖 rootfs 跳过是代码路径核对；压缩流用例使用合成字节，不代表实际 64 MiB rootfs 解压体验 |

## 2026-12-03 · QQ 首次启动固定资产双源核验

GitHub 和 Gitee 的既有 `v0.2.0-alpha.1` 发行版分别为 Release ID `464742329` 和 `1393013`。此次新增三份运行附件。GitHub 原 APK/插件附件的 ID、大小和摘要复核一致。Gitee 原附件名称和直链在补传前后保持一致。[GitHub Release](https://github.com/undertaker33/ElymBot/releases/tag/v0.2.0-alpha.1) · [Gitee Release](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.2.0-alpha.1)

三份上游文件通过锁定 SHA-256 核验。两端均匿名 GET 完整下载，HTTP 200，大小和 SHA-256 与上游一致。

| 运行附件 | 字节数 | SHA-256 |
| --- | ---: | --- |
| `napcat-installer-fb84f1f7.sh` | 12293 | `bd6a04d3f4b3fcf1bf4f33d8f02a28c829514497484cb149cc7eb27a59dc341b` |
| `launcher-557b5ea2.cpp` | 9992 | `4bb4c04b379cb6bb361dee6b3561ec24f85f32e13ca86a359895e9c67203e258` |
| `NapCat.Shell-v4.18.42.zip` | 35967555 | `02e5ff0f79916c1e04c81c1b4590056406fb4293f1f1300c955e71fd08b2829d` |

请求 `Range: bytes=1024-2047` 时，GitHub 的 ZIP 附件返回 HTTP 206，`Content-Range` 和 1,024 字节均匹配。Gitee 的安装脚本和 ZIP 对相同的 Range 请求返回 HTTP 200，因此访问该备源时会用到全量回退。

双源 `release-index.json` 仍为 Alpha.2 发布时记录的同一份签名索引，SHA-256 为 `0ffba32fcc230f6ed65de104151b7738dcaa83708b3e7267c0dda26ff880ebfc`。改用版本标签后，索引保留的旧 `0.1.0-alpha.1` 定时任务插件在两端的 `Alpha` 标签直链均返回 HTTP 404。新增运行附件使用版本标签直链。

### 代码回归

- `bash -n plugins/qq/src/main/resources/runtime/root_launcher.sh` 通过。启动脚本保持 LF，共 19,221 字节，SHA-256 为 `2eaad6ebe59f100fac08b9856cd9e8f0104da5ce3fe309508cdb7f574846cecf`，对应 `QqRuntimeAssets` 校验常量。
- `./gradlew :plugins:qq:testDebugUnitTest :plugins:qq:assembleDebug --offline --console=plain` 成功。最终单元测试复跑通过 76/76，其中 `QqRuntimeDownloadTest` 通过 7/7。启动脚本用例用模拟 curl 验证两源 URL 约束、慢速主源切换、同一 `.part` 续传、Gitee HTTP 200 后清理重下、HTTP 416、摘要校验和有效分片复用。

<a id="alpha-3-qq-cold-start-2026-12-03"></a>

## 2026-12-03 · Alpha.3 发版前冷启动验证

- NapCat 三份运行附件仍从 GitHub 与 Gitee 的 Alpha.1 发行版按固定摘要获取。最后一个源的传输有界重试并退避。服务器不接受 Range 时清理旧分片后重下。NapCat ZIP 单次下载超时放宽到 600 秒。
- LinuxQQ 改为腾讯官方 `3.2.36-55173` ARM64 正式版。官方签名接口在每次尝试时签发下载地址。校验下载字节数、SHA-256 与 DEB 包名、版本、架构后才进入安装。腾讯下载实测 HTTP 200、210,101,232 字节，SHA-256 为 `e2d1d25df57ff4c705f95f479f2bbb14be6478a5d3e092bd9de475ec68d2eb80`，魅族同一网络的字节范围请求返回 HTTP 206。[QQ Linux 官方配置](https://cdn-go.cn/qq-web/im.qq.com_new/latest/rainbow/linuxConfig.js)
- 首装与中断恢复使用清华 TUNA 和中科大 USTC 的 HTTPS Ubuntu Ports 镜像。启动器恢复 dpkg 中断状态，先安装并确认 LinuxQQ 与依赖，再让固定 NapCat 安装器解压和编译。保留 dpkg 锁，由包管理器等待和释放。
- `:plugins:qq:testDebugUnitTest --offline --console=plain` 通过 81/81，0 失败、0 跳过。包含 `QqRuntimeDownloadTest` 12/12 和 `QqStartupProgressTest` 4/4。模拟传输覆盖最后一源重试上限、Gitee 不支持 Range 后重下、腾讯签名及断点恢复、APT 镜像切换和 dpkg 配置恢复。
- 魅族 20 Pro、Android 16、ARM64，无系统代理，从新用户下的 Alpha Debug 正常导航进入「平台 → QQ → 启动 QQ」。用本地签名目录安装测试签名插件 `qq@0.1.0-alpha.3-cold-probe`，容器安装使用设备直连公开源。启动通过 NapCat 下载、LinuxQQ 下载、APT 安装、NapCat 编译及启动，约 5 分钟后页面显示「等待扫码登录」与实际二维码。dpkg 确认 `linuxqq` 为 `install ok installed`。设备验证后，仅将脚本的 `wc` 字节数输出按空白规范化，最终字节已由 JVM 资源摘要和脚本测试复核。
- 固定 NapCat 4.18.42 的包内映射可找到 `3.2.34-53644-arm64`，尚无 `3.2.36-55173` 的显式映射。实际扫码后的登录、重连、OneBot 消息和权限按原 Checklist 待验。

<a id="t02-qq-message-media-2026-12-04"></a>

## 2026-12-04 · QQ 准入、连接、收图与长消息

日期：2026-12-04
状态：实现已冻结，QQ 定向 JVM 测试通过 97/97。

### 实际改动

| 文件 | 改动 |
| --- | --- |
| `core/src/main/kotlin/com/elymbot/core/contract/QqPlatformSettingsContracts.kt`、`QqPlatformCommandSettingsContracts.kt` | 更新新配置默认值：忽略自身消息关闭、管理员私聊/群聊绕过白名单开启、私聊免唤醒、群聊仅 @ 可触发、QQ 插件命令限管理员。 |
| `plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqPlatformSettingsStore.kt` | 旧配置缺少新增字段时使用当前契约默认值；明确存储的 true/false 仍按原值加载。 |
| `plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqInboundPolicy.kt` | 保留 D07 文本触发规则；群聊 @ 机器人同时带媒体时，即使关闭“仅 @ 回复”也进入处理。 |
| `plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqOneBotReverseWebSocketServer.kt` | 每连接建立容量 16 的 FIFO 事件队列和单消费者。读循环继续解析 action echo；队列过载时关闭连接并取消队列、完成 pending action waiter。关闭通过原子标志只执行一次。 |
| `plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqPluginEntrypoint.kt`、`QqRuntimeAssets.kt`、`QqMediaDownloader.kt` | 图片按 rootfs 本地路径、OneBot `get_image` 返回路径、受限 HTTPS URL 的顺序读取。路径拒绝穿越及符号链接。HTTPS 限定观察到的 QQ 媒体主机、443 端口、同源最多三次跳转；校验所有 DNS 地址后直接连接所选地址，并进行 TLS SNI 与主机名校验。请求不携带凭据；下载受字节上限、30 秒总期限及响应头/分块尾部大小限制。完整读取后才写入 App 输出。 |
| `plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqOutboundTextChunking.kt`、`QqPluginEntrypoint.kt` | QQ 长文本最多每片 3500 个 Unicode 码点，优先在段落或换行边界切分并保留原文。引用只附于首片。若已确认前缀送达而后续返回 Failed，则整体结果为 Unknown；后续 Unknown 原样传递，不触发整条消息自动重发。 |
| `plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqPlatformSettingsStoreTest.kt`、`QqInboundPolicyTest.kt`、`QqOneBotReverseWebSocketServerTest.kt`、`QqInboundMediaTest.kt`、`QqMediaDownloaderTest.kt`、`QqOutboundTextChunkingTest.kt` | 覆盖新旧配置、显式值保留、带图 @ 与仅 @、echo 与事件顺序、过载释放等待者、本地/get_image/URL 拒绝、私网 DNS 地址、HTTPS 响应字节与 trailer 上限、重定向边界、慢速滴流总期限、Unicode/段落切片及部分发送结果。 |
| `plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqManagementCommandsTest.kt`、`QqPlatformPluginHandleRetryTest.kt` | 对命令 gate 关闭和 stashed alias replay 的场景显式关闭管理员限制，避免新默认值改变这些测试的目标行为。 |

### 关键决定与限制

- `PlatformDeliveryResult` 没有专用的部分送达类型。QQ 在已确认至少一片送达后，将后续明确失败映射为 `Unknown`，要求宿主先核对结果再决定重试。
- 运行时没有新增共享依赖或插件构建依赖。媒体下载使用直接 TLS socket；本地测试以响应字节、DNS 地址和重定向 fixture 验证策略，未连接真实 QQ CDN。
- 允许的 QQ 媒体主机由 NapCat 仓库 issue 中的 OneBot 日志示例佐证：[`gchat.qpic.cn`](https://github.com/NapNeko/NapCatQQ/issues/1504) 与 [`multimedia.nt.qq.com.cn`](https://github.com/NapNeko/NapCatQQ/issues/458)。
- `InetAddress.getAllByName` 是同步系统 DNS 调用，不能由 socket deadline 中断；解析返回后按剩余 30 秒期限连接并读取，TLS 握手设置当时的剩余期限。HTTP 慢速滴流由 fixture 覆盖，未进行真实 CDN/TLS 往返。未将签名 URL 或 query 写入日志或插件消息元数据。
- QQ 实施 Worker 未执行 ADB 或设备验收；NapCat/QQ 实际下载及真实图片往返由整包真机验收确认。

### 验证

- 初次插件 JVM 运行报告 97 项中 3 项失败：两项测试仍假设旧 command 默认值；stash replay 测试的 `/alias` 被新默认管理员限制拦截。对应测试现已显式表达原测试场景或更新新默认预期。
- 总控运行 `gradlew.bat :plugins:qq:testDebugUnitTest --offline --console=plain`：通过，97/97。
- `git diff --check`：无空白错误；输出只有现有工作文件的行尾规范化提示。
- 未运行设备测试。真机路径和整包 Checklist 由总控继续验收。

<a id="t02-qq-chunk-boundary-2026-12-04"></a>

## 2026-12-04 · 长文本分片边界复验

- 双换行跨过 3,500 码点硬边界时，候选段落分隔符必须完整位于当前片内。修复后每片不超过 3,500 码点，保留原文拼接和发送顺序。新增跨界回归，`./gradlew :plugins:qq:testDebugUnitTest --tests com.elymbot.android.plugins.qq.QqOutboundTextChunkingTest` 通过。随后 `:plugins:qq:testDebugUnitTest :plugins:qq:assembleRelease --offline --console=plain` 成功，QQ JVM 98/98。Gemini 4 Neon Medium 独立审查无阻塞。
- 魅族上的 8,481 字符真实回复验证使用边界修复前的测试制品。用户确认 QQ 客户端分段，边界修复使用上述定向 JVM 证据。[真实模型与 QQ](W07-集成与验收-feedback.md#t02-live-acceptance-2026-12-04)
