# W14 · QQ 官方机器人接入 Feedback

## T04.40 QQ 官方机器人接口核实

### 实际结果

- 截至 2026-12-26 首轮公开资料核实时，现行官方指南仍提供 WebSocket 和 Webhook，明确将 WebSocket 用于不依赖公网服务器的个人单机。个人主体可创建机器人，但公开使用、群权限、事件和主动发送均有限制。当时真实账号、凭据、收发及设备行为未验证，T04.40 A02 待验；后续实测结果见本节第五轮。
- 按 [T04 原任务书](../T04-多平台接入与联网能力.md) 第 3～6 节与[增补](../T04-多平台接入与联网能力-spec.md)核对：固定 Bot 专属账号，独立于 NapCat；按真实来源绑定主人和授权。公开资料中的数据用途和删除约束仍需核对其对现有主会话、资料空间和模型请求的适用范围。本轮用户明确决定不增加逐平台模型授权确认，默认复用现有模型配置与权限中心，既有来源控制不变，见下文。

### 创建与连接

1. 打开 [QQ 开放平台](https://q.qq.com/)，本人用手机 QQ 扫码登录。按提示创建机器人，填写昵称、简介和头像。官方[快速创建指引](https://bot.q.qq.com/wiki/agent-qqbot/)说明可直接创建；完整管理按[接入指南](https://bot.q.qq.com/wiki/)完成主体认证。个人主体需按提示实名，可建 5 个机器人，暂不支持公开使用，进群上限 2000；企业、个体户另有资质要求。具体账号是否可创建须本人在控制台确认。
2. 在机器人开发设置取得 AppID 与 AppSecret，首次生成时保存在本人控制的安全位置。不要发送给聊天、截图或日志；重置会影响使用旧 Secret 的连接。此后由用户在应用的专用凭据入口本地输入。当前插件入口尚未实现。
3. 在「事件订阅与回调地址」选择 WebSocket；切换立即生效，会改变现有连接的事件接收方式。优先以创建者本人私聊验证；其他测试者按需添加至「内部体验号码」，官方上限 20 个。群聊须有获准的群并将机器人加入，群主单独设置仅收 @ 或接收全量，以及是否允许群主动消息。频道需有对应权限。旧版「沙箱配置」教程不能代替现行控制台；内部体验和正式公开范围须分别确认。
4. 官方指南的 IP 白名单为可选：未设置时允许所有来源；设置后仅允许所列单个 IPv4，最多 50 个。移动网络和家庭出口会变化，配置了白名单须复核实际公网出口；无固定出口时可能需要用户更新。WebSocket 不要求入站公网地址、域名或 HTTPS 回调。官方 Webhook 文档要求可达的 HTTPS 回调，端口限 80、443、8080、8443，并要求签名校验和地址验证；需要部署可访问的服务与证书。当前文档未证实所有场景统一要求域名备案，具体部署须另核平台和当地要求。

### 协议与行为

| 项目 | 官方说明与实施边界 |
| --- | --- |
| 凭据 | [访问凭证](https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/access-token.html)：POST `https://api.bot.qq.com/app/getAppAccessToken`，JSON `appId`、`clientSecret`；响应 `access_token`、`expires_in`，默认约 7200 秒，按返回值刷新。失败可为 HTTP 200 且有业务 `code`。请求头 `Authorization: QQBot <access_token>`。旧 Token 鉴权已废弃。 [2026-08-10 变更](https://bot.q.qq.com/wiki/develop/api-v2/changelog.html)统一接口域名为 `api.bot.qq.com`；以现行文档和网关返回地址为准。 |
| 网关 | [WebSocket](https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/event-emit/websocket.html)：先 GET `/gateway` 或 `/gateway/bot` 获取 WSS 地址，连接后接收 Hello，Identify 传 `QQBot` 凭证、必要 intents 和分片；按服务端周期心跳并检查 ACK。短断线按 session 和已处理序号 Resume，失效按关闭码重新 Identify；遵守网关返回的会话创建频率及分片限制。无权限 intents 会断开，封禁或下架不无限重连。Resume 可补发短时缺口，不保证长期历史。 |
| 接入方式争议 | 第三方旧资料曾转述 2024 年拟停用 WebSocket；[现行接入指南](https://bot.q.qq.com/wiki/)标注 2026-12-08 更新，仍明确推荐个人单机 WebSocket，2026-12-18 的[事件结构](https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/event-emit/payload.html)仍列其协议。本轮未发现现行官方全面停用公告。不能据此保证具体账号获权或长期可用。 |
| 扫码绑定 | 官方[第三方 Agent 接入](https://bot.q.qq.com/wiki/agent-qqbot/#第三方-agent-接入)提供 Node.js 18+ 的 `@tencent-connect/qqbot-connector`。扫码后返回单个机器人的 AppID 和 AppSecret，支持取消和过期刷新，默认显示「第三方机器人」。展示平台名称需联系官方。[OpenClaw 示例](https://github.com/tencent-connect/openclaw-qqbot/blob/main/README.zh.md)也提供手工输入。公开 [OpenClaw 锁文件](https://github.com/tencent-connect/openclaw-qqbot/blob/main/package-lock.json)将 connector 1.2.0 标为 `UNLICENSED`，公开获取不能证明可随 APK 再分发。优先采用用户输入本人专用凭据。 |
| 凭据边界 | 官方凭证页要求避免在应用前端使用凭证，由应用服务端请求。Android 本地受控运行部分直接为本人机器人发 HTTPS/WSS 请求是候选，需验证平台接入接受程度；不代表官方批准移动端保存。凭据由用户输入，建议使用应用私有存储及 Android Keystore 加密，排除备份、日志、模型与消息。进程需要短时解密并刷新令牌；泄露时由用户在平台重置。无须自建服务只是官方 WebSocket 架构允许，端侧后台存活及网络恢复仍待验。 |

### 消息、权限与工具

| 场景 | 官方能力与限制 |
| --- | --- |
| 私聊 | [C2C 事件](https://bot.q.qq.com/wiki/develop/api-v2/autogen/event/c2c_message_create.html)使用 `C2C_MESSAGE_CREATE`，发送者取 `author.user_openid`；`POST /v2/users/{user_openid}/messages` 按入站 `id` 原位被动回复。单条有效 60 分钟，最多 4 次。用户添加或删除 Bot、主动推送开关有独立事件。只有可达且允许主动接收的关系才能主动发，不能按 QQ 号任意私聊。 |
| 群 | [群 @ 事件](https://bot.q.qq.com/wiki/develop/api-v2/autogen/event/group_at_message_create.html)为 `GROUP_AT_MESSAGE_CREATE`，正文已去 Bot 的 @ 前缀；[全量事件](https://bot.q.qq.com/wiki/develop/api-v2/autogen/event/group_message_create.html)为 `GROUP_MESSAGE_CREATE`，需群授权。使用 `group_openid`、`author.member_openid`、消息 ID 和实际提及信息。`POST /v2/groups/{group_openid}/messages` 被动回复 60 分钟，通常 5 次；开发者为该群主或管理员时 50 次。以 Bot 的真实权限和群设置为准，不把非 @ 群消息自动当触发。 |
| 频道 | [频道事件](https://bot.q.qq.com/wiki/develop/api-v2/server-inter/channel/message/event.html)公域接收 `AT_MESSAGE_CREATE`（@ 或回复 Bot），全量 `MESSAGE_CREATE` 仅私域有权限；事件可能乱序。[发送子频道消息](https://bot.q.qq.com/wiki/develop/api-v2/server-inter/channel/message/send.html)需目标子频道发言权限，回复窗口 5 分钟，默认主动每子频道每日 20 条、每频道每日最多 2 个子频道，子频道每秒最多 5 条。频道私信通过[单独 DMS 流程](https://bot.q.qq.com/wiki/develop/api-v2/server-inter/channel/message/dms.html)创建，共同频道为前提；不可当作 QQ C2C。频道事件、权限和回发待实测。 |
| 触发与引用 | [消息概述](https://bot.q.qq.com/wiki/develop/api-v2/server-inter/message/overview.html)区分 `msg_id` 被动回复、`event_id` 事件回复、无两者的主动发送。`msg_seq` 与 `msg_id` 组成回复去重键，多段共用受限序号和次数。原位被动回复与原生引用是两个能力；`message_reference.message_id` 用入站 `message_scene.ext` 中 `msg_idx` 或出站 `ext_info.ref_idx`，引用内容可见 `msg_elements`。缺失时不得猜测或跨会话借用。群消息可私聊回复同一发送者，但须为好友且共用群消息次数；本插件默认回原群，不自动改投私聊。 |
| 媒体 | [类型矩阵](https://bot.q.qq.com/wiki/develop/api-v2/server-inter/message/type/overview.html)列单聊和群图、音、视频、文件收发，频道不支持文件；入站 `attachments` 带 URL、类型、大小等，语音可能有 WAV URL 与识别参考。引用和结构化卡片单独解析。 [富媒体流程](https://bot.q.qq.com/wiki/develop/api-v2/server-inter/message/rich-media.html)：先上传取 `file_info`，再以 `msg_type=7` 发送；单聊与群上传隔离，`ttl` 到期重传。图片软限 20 MB、视频 30 MB、语音 20 MB，文件和硬限 200 MB；超软限可能降级文件。二进制直传限 5M，较大本地文件走预上传、分片 PUT、完成确认及合并，无须自建公网 CDN。具体格式、大小和原生展示须实测；频道接口单独核实。 |
| 主动与限频 | [单聊发送](https://bot.q.qq.com/wiki/develop/api-v2/autogen/api/v2_users_user_openid_messages.post.html)及[群发送](https://bot.q.qq.com/wiki/develop/api-v2/autogen/api/v2_groups_group_openid_messages.post.html)：个人认证单聊 Bot 10 QPS、关系 20 QPM、每日每用户 1000；群 Bot 60 QPM、关系 20 QPM、每日每群 1000。用户可关闭主动推送；群由群主或管理员打开群主动开关。`is_wakeup` 与 `msg_id`、`event_id` 互斥，用户主动对话后的当天、1～3、3～7、7～30 天各可发一条互动召回。各限额和权限均为上限，不能保证可发送。 |
| 回执与恢复 | 发送成功响应包含 `id`、时间，可能有 `ext_info.ref_idx`；这不证明客户端已读。按[错误处理](https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/api-call-guide.html)检查 HTTP 和业务错误码，记录脱敏 trace；仅对明确可重试错误有限退避。回复过期、无权限、拒收与限额须停止。超时或回执未知先核查，禁止盲目重发；重试沿用相同 `msg_id + msg_seq`。按需订阅审核事件，区分接口受理、审核和实际可见。 |

### 宿主接线与数据边界

- AppID 及平台身份与每次安装实例共同确定作用域。不同 Bot 的用户、群、成员 OpenID 不同，不能用昵称或 QQ 号关联 NapCat；[身份机制](https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/api-call-guide.html)仅描述特定应用关联标识，不应跨插件自动绑定。READY 身份、凭据归属和消息发送者分别核对。切换 AppID 必须清理旧运行态和授权；同一 AppID 更换 Secret 须复核身份。主人由用户明确绑定，扫码取得凭据不等于取得扫码者身份。
- 依据现有[消息契约](../../../../core/src/main/kotlin/com/elymbot/core/contract/MessageContracts.kt)、[平台契约](../../../../core/src/main/kotlin/com/elymbot/core/contract/PlatformPluginContracts.kt)和[凭据核验契约](../../../../core/src/main/kotlin/com/elymbot/core/contract/PlatformDirectoryContracts.kt)，使用独立 `BOT` 身份与场景能力，目标含安装、账号、场景和群或频道。群默认 @ 触发，授权全量时仅获准消息可作背景。按事件 ID、消息 ID 及存在时的 `msg_idx` 做有界去重，识别 Bot 自身回传，保留原目标与引用。回执未知不当成功；网络恢复不补触发已暂停或历史消息。
- 探索时的只读查询候选为当前用户资料、群资料和机器人群状态，对应[用户信息](https://bot.q.qq.com/wiki/develop/api-v2/autogen/api/v2_users_user_openid_info.get.html)、[群信息](https://bot.q.qq.com/wiki/develop/api-v2/autogen/api/v2_groups_group_openid_info.get.html)和[群机器人状态](https://bot.q.qq.com/wiki/develop/api-v2/autogen/api/v2_groups_group_openid_bot_state.get.html)。这只是接口候选，不是已确认原型或任务书中的群工具承诺。原型只显示通用工具授权项，W14 任务书也未指定群查询工具。群成员查询虽有[接口](https://bot.q.qq.com/wiki/develop/api-v2/autogen/api/v2_groups_group_openid_members.get.html)，官方标注内邀接入，未确认可用前不承诺。只对已观察且获准的目标查询；不提供任意 QQ 号搜索或全量好友导入。主动发送与定时任务须独立授权并在执行前复核当前身份、目标和平台开关，失败不降级投递。
- 暂未发现现行公开 C2C 或群消息批量历史拉取接口。可用历史限本插件获准接收并由宿主保存的内容；短时 Resume 不等于任意补拉。附件 URL、`auth_token`、`file_info` 等按账号和会话限定，保护临时数据并在失效时明确报告，不将密钥、签名 URL 或原始扩展放入模型或日志。已有媒体先核对归属和授权，再上传到当前目标；上传成功不等于消息送达。
- 独立签名插件通过 W01 契约提供能力、消息、媒体和回执；权限中心按插件安装身份及账号控制工具，执行前复核。资料空间仅处理允许归档的来源和范围；定时任务只向明确授权且仍可达的目标发送。与 NapCat 同时启用时，账号、目标、事件去重、工具、授权、资源和回执均按安装及 Bot 身份隔离。插件卸载、停止、注销和凭据替换的生命周期分别处理。
- [运营规范](https://bot.q.qq.com/wiki/business/)第 5.10 项要求按用户请求删除其数据，法律法规允许保留的情况除外。该项还要求终止使用机器人时立即删除从 QQ 和 QQ 机器人接收的所有用户数据。第 11 项另规定未经许可不得向第三方提供用户数据，特定 QQ 机器人收集的数据仅用于该机器人。该项规定终止或被终止服务后 24 小时内彻底删除，并列出事先获得书面明确留存同意的例外。两项的适用关系待核，不能将后一项的期限和例外扩展至前一项。该页标注 2023 年更新，现由官方接入指南链接。个人自用或未认证创建均未找到明确豁免。以上仅作为外部数据用途与删除边界风险。其对现有宿主模型请求、主会话共享和资料归档的适用性待核，未据此推定额外授权或界面要求。
- 腾讯[AI 框架安全使用须知](https://rule.tencent.com/rule/202603270003)标注 2026-07-09 生效，描述用户在个人部署环境接入自行选择的 AI 框架，要求使用合法且在中国境内完成算法模型备案的相关模型，具备数据授权并审慎管理外部群友。其对独立实现的 ElymBot 接入及具体模型的适用范围仍需核实。无模型协议验证不涉及模型调用。进入 AI 托管前应核对适用要求，不能从模型名称推断合规。
- [接入指南](https://bot.q.qq.com/wiki/)区分未认证、个人认证和企业认证。未认证创建者可添加本人担任群主或管理员的群，个人认证暂不支持公开使用。创建入口可见仅证明可进入创建流程，实际创建结果、私聊与体验范围以该账号控制台为准。当前计划仅限个人专用测试机器人，不包含公开发布。

### SDK 与后续验证

- 2026-12-26 查阅腾讯公开仓库。官方 [Node SDK](https://github.com/tencent-connect/qqbot-nodejs)要求 Node.js 20 及以上，许可为 MIT。[Python Agent SDK](https://github.com/tencent-connect/qqbot-agent-sdk)标注 MIT，依赖 Python 的 HTTP、WebSocket 和加密库，扫码示例返回应用凭据及扫码用户标识。该标识的授权语义仍需验证。[botgo](https://github.com/tencent-connect/botgo)为 Apache-2.0，[botpy](https://github.com/tencent-connect/botpy)为 MIT。
- 官方[开发文档](https://bot.q.qq.com/wiki/develop/api-v2/)公开 HTTPS、WebSocket、认证和消息协议。未在官方文档及腾讯公开仓库中找到 Android 或 Kotlin SDK。可用 Android 的 HTTP 和 WebSocket 实现文档所述协议，无需引入 Node 运行时。此为架构可行性判断，尚无 Android 实测证据。扫码接入另有 SDK 依赖和许可问题，首轮可使用手工输入。
- 最小无模型验证方案供后续授权使用。由用户在本地专用掩码入口输入凭据，验证令牌和网关身份，由本人向专用机器人发一条合成私聊，获准后原位发送一次固定文本并核对回执与 QQ 客户端可见性。仅记录脱敏状态，停止连接并清理临时数据。此为首轮预案；实际第五轮通过本人确认的官方扫码在本机短时内存中完成凭据交付和私聊、群 @ 验证。群、频道、媒体及获准主动发送另按各自范围记录。本次探针未调用模型，回复均为固定文本。
- QQ 官方机器人原型中，主人和私聊白名单从该机器人收到过私聊的用户中点选，群成员白名单从对应群的已知成员中点选。见[任务书](../T04-多平台接入与联网能力.md)“直接绑定主人”增补。QQ 数据在共享主会话、资料空间和模型请求中的运营规则适用性仍需按外部规则核实。模型授权决策已确定为复用现有模型配置与权限中心、不增加逐平台确认，并保持来源控制不变。T04.41 正式实现与验证状态见下文；T04.43 用户验收仍待做。

### 验证

| Checklist 项 | 方法或命令 | 环境及版本 | 实际结果与证据等级 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| App JVM 单测 | 最新宿主批次 | 382/382 通过。 | 总控构建测试结果 |
| 登录提示与退出权限回归 | `qqOfficialPreviousLoginHintIsVerifiedScopedAndDoesNotChangePermissions`、`qqOfficialExplicitLogoutRetiresOwnerPermissionsAndAccountPause` | 隔离 App/Test 测试 2/2 通过。新提示由合成 Android/JVM 场景验证，修改文案后未对真实账号重新扫码。 | 总控测试结果 |
| T04.40 / A02 | 打开官方接入、协议、事件、消息、媒体、变更和运营规则页面 | 2026-12-26，官方文档现行页面 | 静态资料核实；创建、连接、权限和频控均未以真实账号验证 | 本节官方链接 |
| T04.40 / A02 | 公开 HTTP 读取官方 Agent 指南及第三方扫码说明，交叉查看腾讯官方 SDK 文档 | 2026-12-26，公开页面 HTTP 200 | 证实扫码绑定方案有官方文档；未安装或运行 SDK，未获取真实凭据 | 本节 Agent 指南与官方 OpenClaw 示例 |
| T04.40 / A02 | 静态核对 Core 平台、消息、凭据契约 | 当前 T04 工作区 | 核对接口边界；无产品实现、自动化、设备、真实服务或用户验收证据 | 本节宿主接线与数据边界 |
| T04.40 / A02 | 总控观察开放平台创建与开发设置 | 2026-12-26，用户本人登录 | 总控按用户授权创建一只专用测试机器人。采用默认头像，取消附加官方好友，跳过第三方 AI。页面显示未认证主体创建成功，机器人离线，当前接收方式为 WebSocket。公开私聊、任意群、任意频道和搜索开关显示关闭。总控在开发体验号码设置中添加用户指定的唯一测试账号，名单从 0/20 变为 1/20，现场核对匹配。公开开关与 IP 设置未修改。此记录不证明真实连接或收发。 | 总控页面观察 |
| T04.40 / A02 | 本机一次性表单和网关探针合成自验 | Python 3.12.7，websockets 17.4 | 回环表单验证 Host、Origin、一次性令牌、长度限制、拒绝重复提交和无凭据回显。模拟请求核对 HTTPS 与 WSS 显式直连及 TLS 校验。模拟网关核对身份一致性、零 intents、心跳确认和关闭。输入窗口为启动后 20 分钟。未启动真实连接。 | 仓库外临时探针，合成证据 |
| T04.40 / A02 | 第五轮：本机专用验证页、指定私聊和群 @ 原位回复 | 2026-12-27，北京时间；Windows，Python 3.12.7，websockets 17.4，官方 QQ 客户端 | 总控与设备代理报告凭据、身份、网关、WSS、Hello、READY、心跳和在线保持通过。C2C 与 GROUP_AT 事件各 1，挑战匹配、有效时间、bot=false 和可回复候选各 2，冲突与重复为 0。两条被动回复 API 均有回执；手机端私聊原位回复可见，群回复位于本轮群气泡下方，发送者标签一致，正文以固定测试句结尾并带原生 @ 前缀。未测 Android 宿主、媒体、历史、主动发送、专属工具和断网重连。 | 本反馈第五轮及设备代理现场结果，无截图或日志落盘 |

### 限制与待验

- 首轮真实验证前的原始准备条件是本人可创建或管理的专用 QQ 官方机器人、AppID/AppSecret、本人私聊账号及可授权群；频道和其他目标需另有权限。实际第五轮由本人在 QQ 官方扫码页选择目标机器人，凭据仅在本机短时进程内存使用，不经聊天传递、不写入仓库。未获准账号或目标不做收发；不做压测、批量或未授权外发。真实身份和目标编号不写入仓库。
- 首轮公开核实时没有登录 QQ。首次补充时用户已登录，机器人创建尚未提交。之后总控按授权创建专用测试机器人，并添加用户指定测试账号。查看 AppSecret 的入口提示会重置 Secret，随后已取消，没有确认重置、读取或提交凭据。前序一次性输入服务短暂监听后关闭，当时没有获取令牌或连接平台。这些是 2026-12-26 及前序扫码轮次的历史记录，不表示第五轮状态；第五轮扫码和实时结果见下文。
- 前序方案要求在授权目标中使用私聊和群 @ 不同随机挑战，按真实事件来源分别核对；QQ 号码不能直接代替 OpenID，其他来源应丢弃。第五轮已在获准私聊和群 @ 各完成一条挑战与一次被动原位回复，具体设备角色和可见结果见第五轮实测。此前关闭的公开开关未改变。全量群消息、频道、主动发送、媒体及历史仍未验证。
- [官方接入指南](https://bot.q.qq.com/wiki/)说明未认证创建者仅可添加本人担任群主或管理员的群。群主可在最新版手机 QQ 的群成员列表点机器人设置消息范围和主动发言。官方页面未列出逐按钮的添加路径。[AstrBot 接入说明](https://github.com/AstrBotDevs/AstrBot/blob/master/docs/zh/platform/qqofficial/websockets.md)提供参考路径，从手机 QQ 联系人进入机器人页签，打开该机器人资料页，点添加到群聊并选择有管理权限的目标群。该路径需在现场确认。体验号码名单不自动证明群已加入。后续验证可保持仅接收 @，关闭群主动发言。
- T04.40 的公开资料核实不等同于 Android 插件验收。当前插件和设备验证状态见 T04.41；AI 框架须知及 QQ 运营规范的适用范围仍待核，未据此更改模型授权流程。T04.43 用户验收仍待做。
- 腾讯公开的 [Python Agent SDK 1.2.2](https://github.com/tencent-connect/qqbot-agent-sdk) 高层扫码流程可由本人用手机 QQ 扫码并选择已有机器人，返回凭据和扫码者 OpenID。没有预选 AppID 的参数。实际使用先在本机内存比对预期 AppID，仅完全匹配后可进入凭据验证，不匹配即丢弃。官方公开资料未说明扫码是否轮换已存在 Secret。页面若提示重置、创建机器人或选择其他应用，应由用户取消，不能承诺扫码绝不触发密钥轮换。
- SDK 的 MIT wheel 与 PyPI SHA256 及腾讯仓库源文件核对通过，依赖只下载到原临时目录。官方扫码代码默认允许 HTTP 重定向并遵循进程代理设置，完成版在隔离进程中将请求限制到官方 HTTPS 主机和两个公开扫码端点，禁用代理与重定向并校验证书，省略扫码来源参数并关闭 SDK 日志。二维码由本机生成。离线模拟覆盖扫码任务、AES-GCM 解密、预期 AppID 匹配、令牌与网关零意图握手、消息挑战与来源歧义，未向平台发起请求。
- 定向消息的临时浏览器页仅显示精确匹配挑战、QQ 返回名称、北京时间秒级时间和必要的 OpenID 尾部。用户核对 QQ 原生客户端中的原消息、发言人和指定群后，才可单独确认最多一条原位固定回复。该人机核对不证明 QQ 号码与 OpenID 存在一一映射。未收到消息、来源不符、发生冲突、时间过旧、字段缺失或无法核实时，只能接收或丢弃，不发送。Message ID 保留原文作为 JSON 值，不用 OpenID 路径字段校验规则限制它。消息外发失败、超时或关闭时均视为结果未知，不重发。
- 2026-12-26 续验核对官方 Python Agent SDK 1.2.2 `dto.py` 第 419 行会把缺失的 `bot` 解析为 `false`。本机探针在 DTO 转换前读取原始事件，缺失字段保留为人工核对候选并禁用回复；仅 JSON 布尔值 `false` 允许进入人工核对和一次性回复流程。`true`、非布尔值和无效来源 OpenID 均拒绝。JSON 消息 ID 按不透明字段保留，合成样例含 `!`。
- 续验修复了断线、验证窗口结束和手动收尾路径。连接任务结束前取消并等待所有在途发送退出，结果未知时禁止重试，清理挑战和候选身份。页面在活动、结束与手动取消状态分别显示在途、未知或平台回执并明确禁止重复发送。离线合成检查覆盖 `run()` 断线和短窗口超时下的在途请求退出，以及手动取消后的无身份结果快照；`python -B .\\qr_session.py --self-check` 通过，未调用外部接口。该合成检查阶段结束后仍未运行真实平台验证。
- 2026-12-27（北京时间）本人完成官方手机 QQ 扫码，页面与预先在本机输入的 AppID 比对后显示目标匹配。随后真实凭据阶段显示通过；机器人身份接口阶段未通过，网关、WSS READY、心跳及关闭均未尝试。未订阅消息、未发送消息，连接页由总控结束并清理，监听确认关闭。该轮页面只提供阶段布尔结果，没有保留 HTTP、业务码或字段状态，故身份失败原因无法进一步分流。先前查看 AppSecret 时平台明确提示重置，已取消；不能据此声称扫码不会轮换密钥。
- 为下一次经总控另行启动的核查，临时探针已准备固定枚举诊断。合成自验覆盖非 2xx 限长 JSON、HTTP 状态、仅安全整数业务码、响应结构与 JSON 错误、字段存在和类型、AppID 目标匹配后的同 Token 身份交叉核对、网关官方主机与路径、额度、TLS/WSS、READY、心跳及取消。READY `s` 必须是非负整数，缺失、布尔、其他类型或负值均在心跳前停止；消息探针已按相同边界处理。输出不含响应正文、URL、标识符、密钥或消息，未自动重试；本次仍未使用这些新诊断代码对平台重试。GET 请求补齐 `Content-Type: application/json`，这仅对齐官方公开 SDK 头部，不构成上次失败原因的结论。
- 2026-12-27（北京时间）第二次受控扫码目标匹配，凭据阶段真实通过；身份接口只进入等待 READY 补证，网关返回地址字段、分片及会话额度的存在和类型检查通过，地址被当时探针的 WSS 允许列表拒绝。WSS、Hello、READY、心跳和关闭均未执行。手机端显示机器人离线、连接中。无消息订阅和收发。总控结束本机会话，监听已关闭。原始网关地址未保留，不能据此判断具体主机、路径、端口或查询条件。
- 后续临时修正依据腾讯 [网关分片获取接口](https://bot.q.qq.com/wiki/develop/api-v2/openapi/wss/shard_url_get.html) 确认 `api.bot.qq.com` 已在探针允许列表中。`api.sgroup.qq.com` 见于腾讯 [Agent SDK 仓库](https://github.com/tencent-connect/qqbot-agent-sdk)旧版实现，仅作公开资料旁证。探针原已允许 `api.bot.qq.com`，本次仅增加 `api.sgroup.qq.com`，仍限 WSS、默认或 443 端口、公开 `/websocket` 路径，拒绝其它主机、userinfo、query 和 fragment，不跟随重定向。失败诊断只显示固定协议、主机类别、端口类别、路径类别及查询有无，不保留参数名和值或完整地址。
- 2026-12-27（北京时间）第三次受控扫码仍使用 `intents=0`。目标匹配、凭据通过、身份接口等待 READY 补证、网关/WSS/Hello 通过；READY 阶段被判为结构异常，心跳和安全关闭未执行。无收发，手机仍显示连接中，总控已结束会话并清理监听。静态复核发现旧 parser 对非 READY 帧丢弃正文和序号，页面的 id/bot/s 类型状态不证明 READY 字段真实缺失；没有记录原始帧，不能推断实际 op。修正版最小意图尚未真实连接。
- 为减少手机等待，预期 AppID 精确匹配后自动启动凭据与身份核对。随后只在同一 socket 使用私聊和群 @ 的最小事件意图 `1<<25` Identify 一次，核对 READY 身份与非负整数序号，完成心跳确认后保持在线。只有总控另行点击开始定向验证才打开挑战时间窗；此前非 READY 和非挑战事件在内存最早处丢弃，不保存正文或标识符。op 7 和 9、未知结构、心跳失败及连接关闭均作固定分类，未自动重连。READY `bot` 缺失时仅允许同一 Token 的 `/users/@me.bot=true` 且两端 ID 完全匹配补证，false、异常类型和 ID 冲突停止。令牌有效期接受 JSON 整数或有界 ASCII 正整数字符串，缺失、类型异常或余量不足时禁止消息验证。昵称缺失只显示“未提供名称”，不参与挑战或身份判定。
- 上述单连接修正只通过本机合成检查，`probe.py --self-check` 与 `qr_session.py --self-check` 通过，未向平台发起复测。覆盖非 READY 帧跳过、op 7/9、READY 序号、初始与在线心跳、消息门控、在线取消、连接异常时在途发送清理及结果未知禁止重试。用户确认指定 QQ 客户端可打开本人私聊并可在指定群 @机器人，这只证明客户端入口可用，不证明 API 收发成功。
- 2026-12-27（北京时间）第四轮单连接实测的凭据、身份接口、网关、WSS、Hello、READY、心跳和在线保持均通过。用户本人在手机 QQ 原生客户端先后两轮向指定私聊和指定群 @机器人发送测试内容，首轮附带标签，第二轮发送纯挑战串；总控只查看验证页。页面没有产生私聊或群候选，未出现冲突、发送尝试或回执，未发出回复。挑战窗到期后连接仍在线，总控随后结束会话并清理，监听已确认关闭。该结果表示没有匹配候选，不能据此断言平台没有投递事件。
- 本轮为减少重复扫码，在仓库外临时探针增加固定脱敏计数并补贯通合成检查。页面分别计收帧、opcode、C2C、群 @、全量群消息和其他事件，以及消息门状态；消息级计数区分字段、挑战、时间、机器人标记、候选和回复条件。计数不携带正文、原始帧或身份。`GROUP_MESSAGE_CREATE` 只计数并丢弃，不进入消息处理。活动验证页不自动刷新。仅在没有候选、冲突或发送尝试时可手动刷新挑战，旧挑战随即失效；一次发送尝试后不可重发。窗口最多 20 分钟并受令牌剩余期限约束，人工停止、令牌到期、会话退出或连接失败均收尾并清除临时状态。
- `python -B .\probe.py --self-check` 与 `python -B .\qr_session.py --self-check` 通过，未调用外部接口。`probe.py` 的离线用例使用模拟 API 和 WebSocket，将合成官方形态 JSON 帧经 `verify_bot → serve_online → MessageCheck` 送入候选，覆盖 UTC `Z` 和群聊 `+08:00` 时间、人工确认及模拟回执。`qr_session.py` 的离线用例让实际 `Session.check` 成功进入在线保持，再从 `Session.command("messages")` 挂接消息门，同一模拟 socket 输入两类 JSON，并调用真实 `Handler.do_GET` 生成含两类候选的页面。模拟回复不连接平台。这些用例未执行真实 HTTP 页面表单提交，也不构成真实 API 消息收发验证。
- 2026-12-27（北京时间）第五轮受控实测在 Windows 本机使用指定专用机器人、获准账号和群。总控报告凭据、身份接口、网关、WSS、Hello、READY、心跳及在线保持通过，并观察到 18 次心跳确认。电脑端收到 `C2C_MESSAGE_CREATE` 1 和 `GROUP_AT_MESSAGE_CREATE` 1；挑战匹配、时间有效、`bot=false`、可回复候选各 2，冲突与重复均为 0。魅族设备上的用户已登录指定 QQ 账号。设备代理核对当前账号及唯一对应的机器人私聊后输入并发送一条私聊合成串。确认群号后，用户本人从 QQ 原生 @ 菜单选择同一机器人，设备代理追加合成文本并核对、发送一次。总控分别只对两条原消息确认一次原位被动回复，平台均有回执。设备代理报告私聊原位固定回复在测试气泡下方可见一次；群聊目标机器人发送者标签一致的回复在测试气泡下方可见一次，回复正文以固定测试句结尾并带原生 @ 前缀。不能据此称整条回复气泡逐字等于固定句或使用原生引用字段。总控停止消息验证和会话，页面确认结束，本机探针进程退出且监听为 0。设备侧无截图、日志或脚本落盘。
- T04.40 A02 能力分级：本机 Windows 官方 HTTP/WSS 登录、令牌和身份、网关、单连接心跳、指定 C2C 与群 @ 入站、消息 ID 原位被动回复、平台回执、QQ 客户端可见性，以及本机探针停止与会话退出均已实测。官方资料已核实但未真实调用或压力验证的能力包括资料读取接口、速率限制、引用和富媒体协议。Android 宿主及后台恢复、断网重连与补历史、QQ 频道、媒体实际收发、专属工具读取、主动发送与定时任务、限频压测、模型运行和跨插件隔离仍未验。本轮不是 T04.43 用户验收，未改变公开权限开关或测试目标范围。

## T04.41 QQ 官方机器人接入与独立打包

- 2026-12-27 用户确认两版 QQ 官方机器人原型并授权开始 T04.41 正式开发。独立插件标识为 `qq-official`，不更改 NapCat QQ 身份或入口。
- 已确认的交互原型按原文件归档至 [ElymBot-T04-QQ官方机器人.html](../ElymBot-T04-QQ官方机器人.html)，与确认源文件 SHA-256 相同。样例为合成演示数据。该文件只记录原型，不表示产品功能已实现。
- 从已确认原型到当前正式 UI，包含扫码登录及连接状态、人格选择、主人绑定、私聊准入和私聊白名单、已发现群的启用与仅 @ 触发、同群已观察成员白名单、群回复位置及现有托管时段/等待/暂停设置。候选通过已观察私聊者或同群成员点选，不提供 QQ 号或 OpenID 输入框。该边界已有正式 UI 实现。

### 插件模块实施

- 新增独立 Android 插件模块 [qq-official](../../../../plugins/qq-official/)，入口为 `QqOfficialPluginEntrypoint`，发行使用模块自己的 `package-plugin.ps1`。插件通过运行时公共契约装载，App 不直接依赖插件实现。
- 模块包含官方二维码登录、账号凭据加密存储、短时令牌、当前 Bot 与 READY 身份核验、受限 WSS 地址校验、最小私聊和群 @ 事件订阅、心跳确认及受控恢复。新凭据仅在身份和首个心跳确认后提交；关闭、注销和替换时清理运行态。
- 只实现 C2C 私聊及 GROUP_AT 群消息。事件先更新已观察来源目录，再交宿主准入；未获准消息正文不进入会话。插件仅注册私聊来源只读工具 `qq_official_user_info`。群资料与群机器人状态工具不暴露。后者的官方 API 保留在插件内部，只用于执行前核验群主动发送资格。按宿主权限矩阵，群路由对该工具的 ToolQuery 应返回 `source_denied`；直接误调用时插件返回 `invalid_target`，且不访问 API。频道与全量群消息不支持。
- C2C 与 GROUP_AT 入站按官方字段解析文字、媒体附件、引用和消息元素，并保留未知元素。群 @ 事件保留机器人触发语义及官方 `mentions` 中的成员提及。两种场景对外声明的 `segmentTypes` 仅含 TEXT、IMAGE、AUDIO、VIDEO、FILE；因当前官方资料没有可据以验证的出站人类 @ 编码，插件拒绝出站 MENTION，不拼接 OpenID 文本降级。媒体原位回复和已有有效引用分开处理；自动携带的当前被动上下文不会转为原生引用。引用映射只依据同安装、同账号、同目标路由的已观察原始消息 ID 与 `msg_idx`，或已发送回执的 `ext_info.ref_idx`；未知、冲突、过期和跨目标引用保留为不可用，不猜测或转投其它消息。引用索引缓存饱和时，反查和新建索引映射 fail closed；禁用期间每次有效索引观察都会延长保护至该观察的 TTL，同索引冲突会清除对应双向映射并阻止原生引用关联。该保护不影响正常被动 `msg_id` 回复；错开时钟、禁用期冲突、TTL 边界及到期恢复已纳入最终插件 JVM 测试。私聊 60 分钟最多 4 次、群聊 60 分钟最多 5 次；过期、目标不符、引用索引缺失、主动资格未知、限频或发送结果未知时均不降级或盲目重试。已实测一张自制图片的私聊原位回传；其他媒体类型、附言效果、主动推送和定时任务尚未设备验证。原生引用仅通过协议测试，尚未设备验证。
- 引用修订版经固定发布者验签、独立 PluginRuntimeManager 安装和生命周期验证；同版签名更新保留登录状态与原主人。设备上的图片回传证据来自此前已装版本，原生引用仍仅有协议测试。
- 2026-12-27 用户资料读取对照腾讯[用户信息接口](https://bot.q.qq.com/wiki/develop/api-v2/autogen/api/v2_users_user_openid_info.get.html)，工具仅保留 string `username`、boolean `allow_proactive_msg`，不向模型传递 avatar URL、union/openid 等字段。该接口文档列出 10 QPS，错误码 `40184001` 表示无好友关系无法查询。群机器人状态 API 不作为模型工具，仅内部读取 `allow_proactive_msg` 核验主动发送资格；不暴露群资料或群状态信息。群接口页未列额外白名单或管理员限制，不能据此推定任意账号都有权限。

### 模块验证

| 检查 | 命令或范围 | 实际结果 | 证据 |
| --- | --- | --- | --- |
| App JVM 单测 | 最新宿主批次 | 382/382 通过。 | 总控构建测试结果 |
| 登录提示与退出权限回归 | `qqOfficialPreviousLoginHintIsVerifiedScopedAndDoesNotChangePermissions`、`qqOfficialExplicitLogoutRetiresOwnerPermissionsAndAccountPause` | 隔离 App/Test 测试 2/2 通过。新提示由合成 Android/JVM 场景验证，修改文案后未对真实账号重新扫码。 | 总控测试结果 |
| 插件 JVM 单测 | `.gradlew.bat :plugins:qq-official:testDebugUnitTest` | 最新引用修订输入 65/65 通过，失败、错误、跳过均为 0，包含引用反查、容量保护、冲突及 TTL 边界恢复回归。 | [模块测试](../../../../plugins/qq-official/src/test/kotlin/com/elymbot/android/plugins/qqofficial/) |
| 独立签名包 | `.gradlew.bat :plugins:qq-official:packagePluginDex` | 最新引用修订包通过固定发布者 RSA/SHA-256 验签，清单、payload、API/ABI、入口匹配及单 DEX 核对通过。 | [打包脚本](../../../../plugins/qq-official/package-plugin.ps1) |
| MuMu 宿主与设备夹具 | 最新签名包及正式 UI | PluginRuntimeManager 独立安装、启用、停用和卸载通过。同版签名更新保留已登录状态与原主人。文案更新前，正式 UI 登录入口曾以已保存凭据直接连接，未要求扫码；新提示尚未用真实账号重验。当前规则为首次登录或退出后显示“扫码登录”，同一稳定安装有通过新增登录核验的记录且手工停止后无当前运行账号时显示“启动”。界面记忆不承担认证或扩权。手工停止保留登录，启动后同主人保持；再次停止并确认退出后本地凭据、主人绑定清理，资料读取授权撤销，待发为 0；退出和新装均清理，插件仍安装。lifecycle JUnit 1/1。 | 总控设备复验 |

正式私聊实测：已绑定主人在私聊触发 `qq_official_user_info`，实际资料读取成功，错误请求参数被拒绝；原位被动回复获平台 `Delivered`，QQ 客户端中原消息和回执各可见一次。正式群实测：UI 已启用指定群并保存唯一成员白名单，真实 @ 进入独立群回合；群侧 ACCOUNT_READ 返回 `GROUP_ACCOUNT_READ_UNAVAILABLE`，未调用资料接口，单条原位回复获 `Delivered` 并在 QQ 客户端可见。较早未适配 @ 投影的夹具曾静默，未计为通过；后续独立群夹具验证通过。另在此前已装版本中，主人私聊请求触发一张自制 PNG 原位回传，附件字节与样图核对一致，手机图像分区 4/4、图案点 64/64 匹配，历史图片 JUnit 1/1；附言效果未确认。

网络恢复实测：早期版本在默认网络恢复后仍停留连接失败，最新版在 MuMu 无默认网络后自动恢复到 CONNECTED，无需手动重启或扫码，主人和群规则保留。该结果是设备连接恢复证据，不代表额外的 TLS 抓包验证。

连接恢复实现将短时 HTTP、DNS 和超时纳入已有退避，并订阅宿主网络恢复信号；合成测试覆盖同账号唤醒、重复通知合并及停止后不重连。认证失败、永久协议错误、手动停用、注销和卸载不会自动重启。较早扫码身份失败与未适配投影的静默结果属于修订前记录，不代表当前已验证的连接、私聊和群流程。

## 2026-12-27 用户决定 · 撤销 T04.42 双 QQ 联验

用户决定「T04.42不测了，准备alpha.5发布产物」。T04.42 原要求的 napcatqq 与 QQ 官方机器人同时在线联验不再要求实施。此前 T04.40、T04.41 的平台资料、单平台实测、App JVM、插件 JVM、签名包及生命周期证据继续保留为各自范围的记录，不能合并解释为双 QQ 联验通过。本次未执行该联验，也不将 T04.42 标记通过。

Checklist 已将这 1 项从有效统计中撤销，原 A01、A02、A03、A04、A05、A06、A07、A09、A15、A16、A17、A18 判据保留在对应条目。T04.43 仍是独立的 QQ 官方机器人用户验收，保持未勾选，等用户本人明确结论。Telegram、资料空间及其他用户待验项不变，也不启动小黑盒或 B 站。

按 `0.4.0-alpha.5` / `versionCode=13` 准备发行文案。App 与 `qq-official` 签名插件的实际文件和核验记录见 [W10 Alpha.5 核验记录](W10-集成与交付-feedback.md#2026-12-27-alpha5-本地发行核验)。本次决定不授权公开发布或双源索引更新。
