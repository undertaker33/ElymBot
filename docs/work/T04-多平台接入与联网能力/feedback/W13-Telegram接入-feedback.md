# W13 · Telegram 接入 Feedback

## T04.36 Telegram接口核实

### 实际结果

- 当前仅开展 T04.36 接口核实。依据 Telegram 官方 Bot API、FAQ、功能说明及 BotFather 教程，整理身份、接收、回复、媒体、工具和限制。完成本机专用 Bot 私聊真实测试，App 设备行为仍待验证。
- 本机以虚构无效凭据请求 getMe，严格校验证书。直连超时，显式本地 HTTP CONNECT 代理返回 HTTP 404 和 Bot API JSON 错误。环境 HTTPS/ALL_PROXY 未配置。对照站直连与显式代理均返回 200。未读取真实凭据或发送消息。
- 用户授权专用 Bot 的私聊、指定测试群及私有频道。私聊验证身份、原位引文及自制文件，并补验无引用的合成媒体主动发送。群内仅回应本人测试消息，频道仅接收指定标记帖。未调用模型。只读检查使用 getMe 和 getWebhookInfo。存在 webhook 时停止。探针不推进更新 offset，不改 webhook，不清空队列，发送结果未知时不重试。
- 本轮后续授权允许保留本人单条私聊 /start。确认无 webhook 后读取该条基线，仅保留更新编号和发送者标识。收到同一私聊的新口令后才回发。多条积压、其他来源或不匹配时停止。无需重复输入凭据，关闭窗口或私聊验证成功后清除掩码输入。探针不将凭据、口令或消息写入状态文件。用户可将口令复制至系统剪贴板。
- 2026-12-20 专用 Bot 私聊实测完成。服务端确认 Bot 身份及无 webhook，单条 /start 基线与新口令来自同一私聊。文字原生引文与目标消息 ID 回执一致。自制 73 B PNG 上传后经 getFile 下载，字节一致，随后以同一 file_id 回传并核对原位回执。用户截图确认手机私聊收到引用文字和两份 73 B PNG 文档。未重复发送。
- 群与频道接入时先核对本人旧测试记录和成员服务事件，严格绑定 Bot、本人、群和频道。普通群分别收到真实提及与定向命令，原位文字和 PNG 回执匹配原消息。设备端用户账号按授权发布一条频道标记帖，Bot 只接收并核对目标，未由 Bot 向频道发送。后续开启论坛话题时，原群 ID 保持不变，两个创建事件对应不同线程。Bot 对两条本人命令分别在原话题回复，回执群、线程及原消息 ID 均一致。设备逐话题确认只显示该话题对应的回复。
- 私聊主动媒体使用本地生成的纯色图片、短静音视频及合成提示音。[sendMediaGroup](https://core.telegram.org/bots/api#sendmediagroup)合并图片和视频，间隔后分别调用 [sendAudio](https://core.telegram.org/bots/api#sendaudio) 与 [sendVoice](https://core.telegram.org/bots/api#sendvoice)。3 次请求共 4 条消息，服务端回执的私聊、原生媒体类型、媒体组及唯一消息 ID 均通过核对。未附文字和引用，未重复发送。端侧已读和 App 模型多模态能力未验证。
- 配置页离线原型已覆盖 Bot Token 输入、保存并启动、机器人身份、停止、替换、统一工具权限入口和失败状态。320 与 390 宽度交互已验证，待用户确认，正式界面开发尚未启动。

### 验证

| Checklist 项 | 方法或命令 | 环境及版本 | 实际结果与证据等级 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T04.36 | 查阅官方文档，核对无凭据 HTTPS 错误响应 | Windows 本机，Bot API 文档所列 10.5 | 静态资料及真实服务错误响应。直连超时，显式本地代理返回 404、ok=false；不证明有效身份或收发 | 本节 |
| T04.36 | 设备代理执行设备 shell HTTPS 对照 | Android 16，默认 Wi-Fi | 设备网络证据。Telegram DNS 成功，TCP/TLS 未建立，连接超时。对照站 TLS 校验成功并返回 200。系统未配置全局 HTTP 代理或 PAC。未测 App 网络栈 | 本节 |
| T04.36 | 一次性探针第 4 版无凭据自检 | Python 标准库，TLS 默认校验 | 自动化合成测试 7 项通过。覆盖预检、口令、回执、样例文件、单条 /start 成功、多条积压及其他发送者和群消息拒绝、无授权和超时零发送 | 本节 |
| T04.36 | 专用 Bot 私聊验证 | 本机显式代理，严格 TLS，2026-12-20 | 真实服务证据。身份、webhook、单条基线、新口令、原位文字引文、文件上传下载及 file_id 回传均通过。用户截图佐证手机端收到文字及两份文件 | 本节 |
| T04.36 | 群与频道只读基线 | 专用 Bot，无 offset，2026-12-20 | 5 条待处理更新分别为本人 /start、旧测试口令、群 my_chat_member、群 new_chat_members、频道 my_chat_member。Bot 与本人及群、频道各唯一匹配。getMe 的 can_read_all_group_messages=false，群 Bot 为管理员。频道管理员 can_post_messages=true，仅核查，未由 Bot 发帖 | 本节 |
| T04.36 | 普通群与私有频道联验 | 专用 Bot 与设备客户端，2026-12-20 | 普通 @ 与定向命令均收到，分时观察。Bot 仅在原群消息下回文字和自制 PNG，回执目标及原消息一致，设备确认两条可见。用户从设备客户端发布频道标记帖，Bot 仅接收。无模型调用 | 本节 |
| T04.36 | 双话题联验 | 专用 Bot 与设备客户端，2026-12-20 | 原群论坛状态与两个创建事件匹配。两条本人命令各回复一次，服务端核对独立线程及原消息 ID，设备确认未串话题 | 本节 |
| T04.36 | 私聊主动媒体 | 本机合成素材及 Bot API，2026-12-20 | 离线媒体编码检查与 4 项合成自检通过。真实服务返回图片、视频组、音频及语音的原生回执，目标一致。3 次请求间隔 2 秒，未重试 | 本节 |
| T04.36 | 设备网络复核 | Android 17 shell 与官方 Telegram 客户端，2026-12-20 | API 根路径连接完成 TLS 证书校验并返回 HTTP 302。官方客户端联网后定位专用目标并完成获准的合成消息操作。根路径响应不证明 App Bot API 的网络栈行为 | 本节 |

### 身份与接收

- [BotFather 教程](https://core.telegram.org/bots/tutorial)说明通过 /newbot 创建独立 Bot，Token 用于 Bot 身份认证。getMe 可验证身份。用户须先开启 Bot 私聊，或以平台支持的方式授予写入权限。Bot 不能据手机号任意联系用户。
- [Bot API 更新机制](https://core.telegram.org/bots/api#getting-updates)中长轮询与 webhook 互斥，更新最多保留 24 小时。getWebhookInfo 为只读检查。getUpdates 的较高 offset 会确认旧更新，负 offset 会遗忘之前的更新。专用测试 Bot 无其他消费者才可开展轮询，冲突时停止。无通用历史读取接口，可用上下文限于已授权接收并保存的消息。
- [群隐私模式](https://core.telegram.org/bots/features#privacy-mode)默认限制可见范围，包括针对 Bot 的命令、经 Bot 发送的消息和相关回复。管理员或关闭隐私模式会扩大范围，调整后可能需重新加入群。本次全局隐私模式未关闭，Bot 为群管理员，分时发送的普通提及与命令均已观察到。此结果不证明非管理员群的普通提及可见。识别提及应核对消息实体及 Bot 身份。群成员查询对其他用户仅在 Bot 为管理员时有保证。
- 频道成员可收到频道帖子，发布需要相应权限。本次仅接收已授权私有频道的合成标记帖，Bot 发帖未获授权。频道或匿名管理员消息可能只有 sender_chat，不能据此认定个人身份。频道讨论组与频道本身需分别识别。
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

### 2026-12-20 产品决定

- 用户明确选用 Telegram Bot API。
- Telegram 配置页不提供单独网络设置，包括手动代理和单独连接测试。
- 首版原型仅以 Token 作为配置输入，配置覆盖不足。现有交互验证不能替代配置设计。应依据已完成的接口探索设计具体配置项及默认行为，待用户确认后实施。
- T04.36 已通过。T04.37 等待配置决定后启动。

### 限制与待验

- 本机专用 Bot 私聊身份、引文、媒体上传下载和回传已验证。App 正式入口的断网恢复、停止、显式退出和工具调用尚待验证。设备 shell 网络结果不能证明 App 的代理路由。
- 主动私聊媒体已取得服务端回执。非管理员群的提及可见性及频率上限未实测。未进行限频压测或模型调用，Bot 未向频道发帖。用户保留测试群、话题消息及本地密钥。初轮掩码凭据仅在进程内使用，测试窗口已关闭，探针、临时选择器、合成素材及临时目录已清理。
- T04.36 的 A02 接口核实可勾选。身份、事件、回复目标、回传、只读工具接口、主动媒体和限频约束均有对应证据或官方限制。正式插件工具授权、独装、App 网络恢复与停止、跨平台及用户验收由 T04.37、38、39 继续验证。

## T04.37 Telegram接入与独立打包

### 用户决定

2026-12-20 用户确认采用 Bot API，批准 T04.36 后的最终离线交互设计，配置页不提供单独网络设置。进入正式开发。主人可直接指定或更换，群组按成员、触发和话题配置，频道只读。

### 实施与证据

- 独立 Telegram 插件提供 Bot Token 写入、身份与 webhook 检查、Android Keystore 加密存储、长轮询与断线退避。验证失败保留旧凭据。同 Bot 换 Token 保留游标和目录，异 Bot 隔离目录与宿主授权。
- 按真实事件的聊天、发送者、话题和实体归一化消息。支持原位回复、媒体下载与回传，频道只读。工具包括当前聊天、成员、当前消息文件和授权发送。发送失败或结果未知时不自动重复发送。
- 独立打包入口为 `plugins/telegram/package-plugin.ps1`。合成测试覆盖私聊身份、回复、话题和定向命令、频道只读、匿名消息拒绝及输入边界。
- T04.37 正式入口启动、真实收发、插件工具调用与不支持目标拒绝仍待设备验证。T04.38 继续完整联验与交付。尚未进行本轮真实服务外发或模型调用。
- 审核后补充 HTTP 429 的有界 retry_after 解析，发送不自动重试，后续请求遵守冷却。新增合成 HTTP 错误响应测试。
- 首次连接和显式停止后启动保存时间边界，跳过此前历史命令。网络故障和进程恢复沿用持久游标与边界，按顺序接收并由宿主去重。游标仅在宿主接受、重复或明确拒绝后推进，持久化失败时保留该更新。
- 配置先验证 Bot 身份，宿主清理旧授权后提交时复核预期身份，验证失败或提交候选身份不一致时保留旧凭据。
- 定向 JVM 测试 11/11 通过，覆盖合成 HTTP 429、配置身份与候选清理、消息身份和话题、只读频道以及页面文案。宿主准入及配置测试通过。独立 D8 打包通过，载荷 SHA-256 为 `9566f998e1d4b5f8fdd7021da1416dd6899fa73f98eb59fcabe55e9a082ea85c`。
- 本地 Debug 测试包版本 `0.4.0-alpha.2.local.4-debug`，插件清单使用相同版本、Host API v2、arm64-v8a。目录根验签、目录发布者公钥验插件签名、入口和载荷摘要核对通过。测试包 SHA-256 为 `6f46244285b96514215828436e25d4080505c1d4e01f1db1ce26fee18f46a300`。仅供隔离 Debug 测试，不作公开发行或线上目录验证。

- 隔离 QA 构建中 BotPlatformPageTest 1/1 通过，覆盖群触发选项互斥与组合逻辑。StoppedOwnerProjectionTest 1/1 通过，覆盖停止后的主人绑定投影。

### T04.37 MuMu 离线复验

- 在指定 MuMu 的隔离候选上，创建本轮临时人格并建立主会话后，签名插件经宿主管理器验签安装。正式插件页可进入 Telegram 账号与连接页，输入无效凭据时显示失败反馈。关于页核对版本 `0.4.0-alpha.2.local.4-debug`，代码 10。该轮使用预置签名包，未覆盖线上目录发现和下载。
- QA 候选使用仅在隔离工作树生效的合成模型与精确标记入站过滤。合成模型只对指定标记计划只读工具和固定回复，正式主树不含此接线。离线复验未使用真实 Token，未验证真实入站、工具执行、原位回执、断网恢复与显式退出。T04.37 保持待验，后续按实际设备证据补记。

### .4 实测问题与 .5 修正

- MuMu 的 .4 隔离实测中 ToolQuery 成功，telegram_chat 执行失败。核对加载与注册链后确认，工具上下文使用运行实例身份，入站来源使用稳定身份。原实现将入站身份与运行实例直接比较，拒绝了真实来源。
- 修正后工具上下文与插件运行实例严格匹配。入站核对插件、账号、渠道及宿主确认的原始发起者，宿主复查稳定身份与当前运行实例的映射。授权发送目标须与运行实例匹配。文件范围须与已确认的原始路由一致，随后交给插件读取。
- `TelegramToolsIdentityTest` 覆盖运行身份与稳定来源不同的成功路径、错误安装/账号/渠道/发起者拒绝及授权发送目标检查。`TelegramDeliveryTest.rejectsChannelCrossAccountAndCrossTopicWithoutNetwork` 从发送及工具入口尝试频道、跨账号、跨群、跨话题和不支持的提及，确认零发送请求。`mismatchedTextAndMediaReceiptsRemainUnknownWithoutRetry` 验证文本与媒体回执目标错配时返回未知且不重试。
- 定向 JVM 14/14 通过。宿主/Core 注册链和授权复查见对应反馈。独立打包版本 `0.4.0-alpha.2.local.5-debug`，P01 清单、入口、API v2、arm64-v8a、目录发布者公钥验签及载荷摘要核对通过。载荷 SHA-256 为 `17a29ba1dc8012a763de5a7f04cc87522936012a844ffdef98dbffc21f90a2a9`，包 SHA-256 为 `b9c0c3808eab85e93b4dc7e7f3f189be0a78bafb46eda06184e636162f4077eb`。
- 构建完成时，.5 的设备正式入口、真实收发与工具调用仍待验证。后续隔离设备实测结果见下节。

### .5 设备复验（2026-12-21）

- 在 MuMu Android 15 的当前用户中核对原隔离调试包后，安装同签名的 Alpha Debug `.5` 应用和仪器包。应用包名为 `com.elymbot.android.alpha.debug`，版本为 `0.4.0-alpha.2.local.5-debug`，版本码为 10。清除两份隔离包的旧测试数据后，从正式启动器创建临时人格和主会话。本轮主人及目录候选均重新观察和保存。
- 仪器包内携带独立签名的 `.5` Telegram 包和发布者公钥，由正式插件管理器验签、装载并激活。应用和仪器 APK 分别核对 SHA-256 `1d2d8d049131a8731c893e70e91da61b4d7bc9c2401d0f634dd91c740bfc0854` 和 `d8d8a04211c4ac71a24572a988ba229c9fb384a3b633cf86935513ef509ee1d7`，签名校验通过。插件包摘要与前节独立制品一致。本轮安装证据覆盖宿主验签和装载，线上目录发现与下载仍待验。
- 从「平台 → Telegram」进入正式「验证并连接」，使用专用 Bot 完成真实连接。隔离夹具仅接收本轮两条随机合成文字，经本机短时桥送入凭据，不保留明文。realme 官方 Telegram 在核对专用 Bot 私聊和空草稿后，发送一次绑定标记。App 观察到唯一候选，经「主人 → 保存」完成绑定。夹具核对保存的主人与真实标记来源一致，将私聊收紧为仅主人并为该来源授予 `telegram_chat` 只读权限。
- realme 在同一私聊发送一次本轮新联验标记。MuMu 记录主会话入站 1 条，合成模型执行 `ToolQuery` 1 次，`telegram_chat` 成功轨迹 1 条，`Reply` 1 次，同一私聊已送达回执 1 条。修正后的插件通过实际 Bot API 完成 `telegram_chat` 读取，.4 的 `EXECUTION_FAILED` 在本次场景未复现。realme 客户端在同一私聊可见本轮唯一合成回复。`TelegramQaDeviceTest#telegramPlatformPage` 结果为 `OK (1 test)`。
- 合成模型仅用于计划工具和固定回复，真实网络请求由 Telegram 插件发出。仪器连续 10 次采样核对单条主会话入站、单条成功工具轨迹和单条送达记录，采样间隔 500 毫秒。唯一性证据限该观察窗口和 realme 当时可见的私聊。没有调用真实模型或向其他目标投递。
- 本轮仅在指定 MuMu 临时使用经本机转发的 HTTP 代理，HTTPS 保持证书校验。完成后读回原代理设置逐项一致，专用桥和代理映射均移除。卸载隔离应用和仪器包，清除测试人格及私有数据，关闭模拟器并确认移除其 ADB 连接。手机端合成测试消息保留。
- 独立覆盖待验项包括断网恢复、停止后重新启动、显式退出、权限中心操作、直接 `telegram_send`、群组与话题的 App 联验、私有频道读取、媒体、跨平台联验和用户验收。该次设备通过范围为专用 Bot 私聊连接、主人绑定、真实入站、只读工具和同一私聊回复。
