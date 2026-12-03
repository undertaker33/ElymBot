# W03 QQ 收发与媒体 Feedback

日期：2026-12-04
状态：实现已冻结，QQ 定向 JVM 测试通过 97/97。

## 实际改动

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

## 关键决定与限制

- `PlatformDeliveryResult` 没有专用的部分送达类型。QQ 在已确认至少一片送达后，将后续明确失败映射为 `Unknown`，要求宿主先核对结果再决定重试。
- 运行时没有新增共享依赖或插件构建依赖。媒体下载使用直接 TLS socket；本地测试以响应字节、DNS 地址和重定向 fixture 验证策略，未连接真实 QQ CDN。
- 允许的 QQ 媒体主机由 NapCat 仓库 issue 中的 OneBot 日志示例佐证：[`gchat.qpic.cn`](https://github.com/NapNeko/NapCatQQ/issues/1504) 与 [`multimedia.nt.qq.com.cn`](https://github.com/NapNeko/NapCatQQ/issues/458)。
- `InetAddress.getAllByName` 是同步系统 DNS 调用，不能由 socket deadline 中断；解析返回后按剩余 30 秒期限连接并读取，TLS 握手设置当时的剩余期限。HTTP 慢速滴流由 fixture 覆盖，未进行真实 CDN/TLS 往返。未将签名 URL 或 query 写入日志或插件消息元数据。
- W03 Worker 未执行 ADB 或设备验收；NapCat/QQ 实际下载及真实图片往返由整包真机验收确认。

## 验证

- 初次插件 JVM 运行报告 97 项中 3 项失败：两项测试仍假设旧 command 默认值；stash replay 测试的 `/alias` 被新默认管理员限制拦截。对应测试现已显式表达原测试场景或更新新默认预期。
- 总控运行 `gradlew.bat :plugins:qq:testDebugUnitTest --offline --console=plain`：通过，97/97。
- `git diff --check`：无空白错误；输出只有现有工作文件的行尾规范化提示。
- 未运行设备测试。真机路径和整包 Checklist 由总控继续验收。
