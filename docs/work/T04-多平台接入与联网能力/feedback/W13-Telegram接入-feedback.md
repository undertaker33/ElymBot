# W13 · Telegram 接入 Feedback

## T04.36 Telegram接口核实

### 实际结果

- 当前仅开展 T04.36 接口核实。依据 Telegram 官方 Bot API、FAQ、功能说明及 BotFather 教程，整理身份、接收、回复、媒体、工具和限制。完成本机专用 Bot 私聊真实测试，App 设备行为仍待验证。
- 本机以虚构无效凭据请求 getMe，严格校验证书。直连超时，显式本地 HTTP CONNECT 代理返回 HTTP 404 和 Bot API JSON 错误。环境 HTTPS/ALL_PROXY 未配置。对照站直连与显式代理均返回 200。未读取真实凭据或发送消息。
- 用户已授权专用 Bot 身份、webhook 检查、测试私聊接收，以及仅向该私聊回发测试文字、引文和自制样例文件。无群、频道、模型或其他外发授权。只读检查使用 getMe 和 getWebhookInfo。存在 webhook 时停止。私聊测试使用本地掩码输入和一次性口令，限定向发送口令的同一私聊回复合成内容。探针不推进更新 offset，不改 webhook，不清空队列，发送结果未知时不重试。
- 本轮后续授权允许保留本人单条私聊 /start。确认无 webhook 后读取该条基线，仅保留更新编号和发送者标识。收到同一私聊的新口令后才回发。多条积压、其他来源或不匹配时停止。无需重复输入凭据，关闭窗口或私聊验证成功后清除掩码输入。探针不将凭据、口令或消息写入状态文件。用户可将口令复制至系统剪贴板。
- 2026-12-20 专用 Bot 私聊实测完成。服务端确认 Bot 身份及无 webhook，单条 /start 基线与新口令来自同一私聊。文字原生引文与目标消息 ID 回执一致。自制 73 B PNG 上传后经 getFile 下载，字节一致，随后以同一 file_id 回传并核对原位回执。用户截图确认手机私聊收到引用文字和两份 73 B PNG 文档。未重复发送。

### 验证

| Checklist 项 | 方法或命令 | 环境及版本 | 实际结果与证据等级 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T04.36 | 查阅官方文档，核对无凭据 HTTPS 错误响应 | Windows 本机，Bot API 文档所列 10.5 | 静态资料及真实服务错误响应。直连超时，显式本地代理返回 404、ok=false；不证明有效身份或收发 | 本节 |
| T04.36 | 设备代理执行设备 shell HTTPS 对照 | Android 16，默认 Wi-Fi | 设备网络证据。Telegram DNS 成功，TCP/TLS 未建立，连接超时。对照站 TLS 校验成功并返回 200。系统未配置全局 HTTP 代理或 PAC。未测 App 网络栈 | 本节 |
| T04.36 | 一次性探针第 4 版无凭据自检 | Python 标准库，TLS 默认校验 | 自动化合成测试 7 项通过。覆盖预检、口令、回执、样例文件、单条 /start 成功、多条积压及其他发送者和群消息拒绝、无授权和超时零发送 | 本节 |
| T04.36 | 专用 Bot 私聊验证 | 本机显式代理，严格 TLS，2026-12-20 | 真实服务证据。身份、webhook、单条基线、新口令、原位文字引文、文件上传下载及 file_id 回传均通过。用户截图佐证手机端收到文字及两份文件 | 本节 |

### 身份与接收

- [BotFather 教程](https://core.telegram.org/bots/tutorial)说明通过 /newbot 创建独立 Bot，Token 用于 Bot 身份认证。getMe 可验证身份。用户须先开启 Bot 私聊，或以平台支持的方式授予写入权限。Bot 不能据手机号任意联系用户。
- [Bot API 更新机制](https://core.telegram.org/bots/api#getting-updates)中长轮询与 webhook 互斥，更新最多保留 24 小时。getWebhookInfo 为只读检查。getUpdates 的较高 offset 会确认旧更新，负 offset 会遗忘之前的更新。专用测试 Bot 无其他消费者才可开展轮询，冲突时停止。无通用历史读取接口，可用上下文限于已授权接收并保存的消息。
- [群隐私模式](https://core.telegram.org/bots/features#privacy-mode)默认限制可见范围，包括针对 Bot 的命令、经 Bot 发送的消息和相关回复。普通提及的实际可见性需实测。管理员或关闭隐私模式会扩大范围，调整后可能需重新加入群。识别提及应核对消息实体及 Bot 身份。群成员查询对其他用户仅在 Bot 为管理员时有保证。
- 频道成员可收到频道帖子，发布需要相应权限。频道或匿名管理员消息可能只有 sender_chat，不能据此认定个人身份。频道讨论组与频道本身需分别识别。群、频道、提及及权限均未获本轮真实测试授权。
- [Business Bot](https://core.telegram.org/api/bots/connected-business-bots)需要用户连接 Bot 并选择聊天范围与权利。[can_reply](https://core.telegram.org/bots/api#businessbotrights)限定在最近 24 小时有入站消息的私聊中发送和编辑。business_connection_id 标识独立业务连接，不能替代个人号的全部群、频道能力。该路径尚未测试。

### 回复与工具

- [sendMessage](https://core.telegram.org/bots/api#sendmessage)使用 chat_id、适用时的 message_thread_id 和 [ReplyParameters](https://core.telegram.org/bots/api#replyparameters)中的 message_id 定位原位回复。论坛超级群及启用话题的 Bot 私聊支持话题标识，频道私信使用 direct_messages_topic_id。原消息不可用时禁止自动转发至其他目标。业务消息的允许无引用行为需由宿主额外核对。
- 成功响应返回 Message 和消息 ID，可核对目标与引用。该回执不证明对端已读。主动发送依赖实际可达的聊天和权限，须独立授权。getChat、getChatMember 可查询已授权目标，发送与文件工具均需宿主当轮授权及执行前复查。
- [文件接口](https://core.telegram.org/bots/api#sending-files)支持 file_id、URL 和 multipart。云端 getFile 下载上限 20 MB，multipart 图片上限 10 MB、其他文件通常 50 MB，URL 图片 5 MB、其他内容 20 MB。file_id 属于对应 Bot，不能跨 Bot 使用。sendMediaGroup 返回消息数组，媒体原位回传须核对原目标和消息 ID。下载 URL 含 Token，禁止写入日志和模型上下文。
- [FAQ](https://core.telegram.org/bots/faq#broadcasting-to-users)建议单聊约每秒一条，群每分钟 20 条，批量广播约每秒 30 条。429 时按 retry_after 等待，禁止自动重试结果未知的外发。付费广播涉及 Stars，本轮不启用。
- [Bot 间通信](https://core.telegram.org/bots/features#bot-to-bot-communication)仅在特定设置和场景下可用，需防循环。当前验证不依赖该模式。

### 数据使用边界

- [Bot 开发者条款](https://telegram.org/tos/bot-developers)规定 Bot 数据使用义务。用户主动提交的数据用于 AI 处理需核对条款中的告知及明确同意要求。[API 条款](https://core.telegram.org/api/terms)和[内容许可条款](https://telegram.org/tos/content-licensing)另有约束。群、频道和历史内容不得默认送入模型。本次仅验证无模型合成内容。
- API 条款对使用平台数据部署 AI 有专门限制。内容许可例外须逐一核实相关用户的明确、主动、持续知情同意及内容和会话范围，不能默认取得豁免。个人号方案需另行评估条款与实际授权。
- [个人号认证](https://core.telegram.org/api/auth)需验证码、邮箱或二步密码等流程，短信不保证向第三方开放。[二维码登录](https://core.telegram.org/api/qr-login)需已登录客户端确认。[TDLib](https://core.telegram.org/tdlib/getting-started)需独立数据库目录，等待 Ready 后接收更新。保库关闭与注销不同，注销会清除本地数据。发送结果与发送成功更新需分别核对，限频按 [FLOOD_WAIT](https://core.telegram.org/api/errors) 等待。个人号未实测。
- [Android TDLib 示例](https://github.com/tdlib/td/blob/master/example/android/README.md)涉及 NDK 和原生依赖。现有 `PluginRuntimeLoader.kt` 的 DexClassLoader 未提供原生库搜索路径，需核实签名插件内 ABI 库提取、加载及清理。Bot API 无此原生依赖要求。
- `ToolPermissionsPage.kt` 当前平台入口限既有平台。接入需核对权限中心、资料空间与工具授权接线；`PlatformAdmissionPolicy.kt` 核对实际来源，`AppToolAccessPolicy.kt` 限制工具范围，`ElymBotSessionService.kt` 管理主人绑定。独装插件不自带定时任务插件。`MessageContracts.kt` 已有 threadId，仍需验证话题映射和独装实际入口。

### 限制与待验

- 本机专用 Bot 私聊身份、引文、媒体上传下载和回传已验证。App 正式入口的断网恢复、停止、显式退出和工具调用尚待验证。设备 shell 网络结果不能证明 App 的代理路由。
- 群与频道权限、提及可见性、话题定位、主动发送和限频未实测。需获准目标后分别验证。无真实群、频道及模型调用授权。
- T04.36 的 A02 保持未完成，后续实施和用户验收仍待证据。
