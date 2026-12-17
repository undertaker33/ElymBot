# ElymBot 重构前功能盘点

盘点日期 2026-11-07。旧版源码基线为提交 `4b19ba47236cdb5c40477f40ec5657c3e69bc2be`；本盘点记录当时可见的源码行为与状态。

按文件范围扫描 `app`、`app-integration`、`core`、`feature`、`download` 的 `src/main`，覆盖 759 个 Kotlin、Java、Shell、Python 文件和 27 个 XML，另核对 Gradle 接线、运行资产入口、Room schema 和打包辅助脚本。功能定级使用生产导航、Manifest、启动绑定、调用点和执行分支。README、测试夹具、仓库治理脚本、构建脚本及二进制模型不会单独成为产品能力证据。

**状态口径。**「已实现且已接入」表示源码中能从生产入口追到执行分支。「已实现但未接入」表示具体实现存在，尚未找到可达入口。「部分实现」表示可见入口或完整能力缺少环节。「仅有设计/接口」表示只有契约或描述。「遗留或疑似废弃」表示有旧实现或兼容痕迹，缺乏当前使用路径。混合行分开标注子项。「待核实」表示证据不足。本报告没有运行 APK 或连接外部服务，QQ 登录、定位转场、后台交付、云模型及插件包等均未做实机验收。

## 一、完整功能清单

以下 ID 对应产品能力或值得决定去留的设置/扩展项。选中状态、DI、锁、数据库、密钥、前台服务等技术机制只在能解释用户体验、兼容或可靠性时列入。

### 对话、机器人与人格

| ID | 功能 | 实际用途 | 实现状态 | 主要源码证据 | 初步建议 |
| --- | --- | --- | --- | --- | --- |
| F001 | App 文本对话 | 启动默认进聊天页。输入文本后按当前机器人、会话和配置调用模型，追加消息和回复。 | 已实现且已接入 | ElymBotAppScaffoldParts.kt · startDestination → ChatViewModel.kt · fun sendMessage → AppChatRuntimeService.kt · override fun send | 保留 |
| F002 | 会话管理与 QQ 历史查看 | 历史抽屉切换 App 与 QQ 会话视图，支持新建、切换、置顶、重命名、删除及批量删除。QQ 记录来自接入链路，App 输入仍按本地会话发送。 | 已实现且已接入 | ChatScreen.kt · fun ChatDrawerContent、ChatSessionController.kt · class ChatSessionController、FeatureConversationRepository.kt · fun createSession | 保留会话能力，主会话与外部会话按 D02 区分 |
| F003 | 机器人档案与路由绑定 | 创建和管理机器人，关联 QQ 账号、默认人格和配置，控制自动回复、历史落盘和触发词。机器人既有聊天中的选择入口，也参与 QQ 入站路由。 | 已实现且已接入 | BotScreen.kt · fun BotScreen → BotViewModel.kt · fun saveWithConfigModel、FeatureBotRepository.kt · class FeatureBotRepository、QqMessageRuntimeService.kt · override suspend fun handleIncomingMessage | 合并 |
| F004 | 人格库与提示词 | 创建、编辑、启停和切换人格，管理名称、标签和系统提示词。删除有 ViewModel 和仓储实现，当前目录与编辑页未找到删除操作。人格工具授权能从已存数据进入运行时。当前编辑器无工具授权或人格默认模型编辑控件，普通模型解析也未见采用人格默认模型。 | 已实现且已接入，删除入口和部分字段编辑有缺口 | PersonaEditorUi.kt · fun PersonaEditorRoute、PersonaViewModel.kt · fun delete、ChatViewModel.kt · fun selectPersona、PromptAssembler.kt · PromptAssembler、PluginV2ToolRegistry.kt · normalizedEnabledTools | 保留独立人格管理与会话内切换 |
| F005 | 人格浏览与封面 | 沉浸卡和方形卡浏览、搜索与标签筛选，支持导入封面并分别裁切竖图和方图。包含当前工作区的封面草稿与提交改动。 | 已实现且已接入，设备显示待核实 | PersonaCatalogState.kt · fun filterPersonas、PersonaCatalogUi.kt · PersonaGlobalTopBarActions、PersonaEditorUi.kt · fun PersonaEditorRoute → PersonaCoverAssetManager.kt · commitProvisional | 保留为主要视觉展示，具体交互待定 |
| F006 | 可复用配置档案 | 搜索、新建、编辑和删除配置，供机器人复用。档案汇集模型默认值、语音、输出、上下文、资源、自动化和 QQ 专属策略。 | 已实现且已接入 | ConfigScreen.kt · fun ConfigScreen → ConfigDetailScreen.kt · fun ConfigDetailScreen → ConfigViewModel.kt · fun saveWithResourceProjections、RoomPhase3DataTransactionService.kt · class RoomPhase3DataTransactionService | 合并 |
| F007 | 对话指令与远程管理 | App 聊天和 QQ 共用内置指令，涵盖帮助、会话列表/切换/创建/删除/改名/重置/ID、模型与人格选择、语音开关、机器人启停及管理员/白名单操作。两端适用范围随平台与权限变化。 | 已实现且已接入 | BotCommandCatalog.kt · val sections、BotCommandRouter.kt · fun handle(、ChatViewModel.kt · private fun handleSessionCommand、QqBotCommandRuntimeService.kt · fun handle | 保留现有指令与平台权限，配置引导重构后再议 |
| F008 | 会话落盘与数据引用保护 | 机器人可控制对话是否保留到本机。已绑定的模型、人格有删除保护，机器人或配置删除涉及关联状态清理。 | 已实现且已接入 | FeatureConversationRepository.kt · fun syncPersistenceForBot、ReferenceGuardStartupChain.kt · class ReferenceGuardStartupChain、RoomPhase3DataTransactionService.kt · class RoomPhase3DataTransactionService | 保留 |
| F009 | 历史窗口与摘要压缩 | 配置可限制传入模型的历史窗口。LLM 压缩模式可挂载压缩工具，并由插件 API 执行摘要。人格页也保存历史条数，但普通入口当前窗口由配置计算，未证实所有配置项都能自动触发出队或压缩。 | 部分实现 | ConfigDetailScreen.kt · ConfigSection.ContextStrategy.name → RuntimeContextResolver.kt · private fun resolveContextWindow、ContextStrategyToolSourceProvider.kt · compress_context → PluginV2ContextCompressApi.kt · fun compress | 留待 Minimal Core 讨论，见 D08 |
| F010 | 实时时间提示 | 配置开启后，把本地实时时间加入模型提示词，改善对相对时间的理解。 | 已实现且已接入 | ConfigDetailScreen.kt · onCheckedChange = { realWorldTimeAwarenessEnabled → RuntimeContextResolver.kt · realWorldTimeAwarenessEnabled = → SystemPromptBuilder.kt · realWorldTimeAwarenessEnabled | 保留提示用途的建议，注入规则见 D08 |

### 模型、工具与上下文资源

| ID | 功能 | 实际用途 | 实现状态 | 主要源码证据 | 初步建议 |
| --- | --- | --- | --- | --- | --- |
| F011 | 模型与服务连接管理 | 添加、搜索、编辑、启停和删除服务/模型档案，管理地址、密钥、模型名与能力。支持拉取模型列表和执行多模态、原生流式、STT、TTS 探测。当前档案把连接参数和一个模型名存为一条。 | 已实现且已接入 | ProviderProfile.kt · data class ProviderProfile、ProviderScreen.kt · fun ProviderScreen → ProviderViewModel.kt · fun fetchModels → DefaultProviderRuntimePort.kt · class DefaultProviderRuntimePort | 合并 |
| F012 | 对话模型调用 | 支持 OpenAI 兼容家族（含 DeepSeek、Qwen、Zhipu、xAI）、Gemini 和 Ollama 的对话路径。Gemini/Ollama 当前工具请求走纯文本回退。Anthropic/Custom 为隐藏目录类型，未找到相应对话分支。 | 已实现且已接入，支持范围因类型而异 | ProviderCatalog.kt · fun ProviderType.usesOpenAiStyleChatApi、ChatCompletionService.kt · fun sendChatWithTools、AppChatProviderInvocationService.kt · class AppChatProviderInvocationService | 保留 |
| F013 | 多模态图片理解 | App 选择图片发送，QQ 入站解析图片。具备直接视觉输入及先调用独立视觉模型生成描述的配置路径。App 消息区主要显示附件标识。 | 已实现且已接入 | ChatScreen.kt · pickImageLauncher、OneBotPayloadParser.kt · OneBotPayloadParser、ChatCompletionService.kt · fun prepareMessagesForConfig、ConfigDetailScreen.kt · ConfigSection.ModelSettings.name | 保留 |
| F014 | 流式文本交付 | 可开关流式并设间隔。按模型支持选择原生增量或伪流式，App 更新消息，QQ 分段发送；平台交付行为不同。 | 已实现且已接入 | StreamingModeResolver.kt · object StreamingModeResolver、AppChatRuntimeService.kt · override suspend fun invokeProvider、QqStreamingReplyService.kt · class QqStreamingReplyService | 保留 |
| F015 | 外部 Agent Executor 连接项 | 模型页可以录入 Dify / 百炼 App 的地址和应用 ID。仅找到配置与目录，未找到能执行这两类应用的生产调用链。 | 部分实现 | ProviderCatalog.kt · -> ProviderCapability.AGENT_EXECUTOR、ProviderScreen.kt · ProviderType.DIFY ->、ChatCompletionService.kt · fun sendChatWithTools | 暂缓 |
| F016 | 宿主对话多轮工具调用 | App、QQ、计划任务及围栏的模型流程进入共用编排。模型返回工具调用，宿主执行、回填结果并继续调用模型，设有轮数上限。能力受模型、工具可用范围和入口约束。 | 已实现且已接入 | DefaultRuntimeLlmOrchestrator.kt · override suspend fun dispatchLlm → PluginV2LlmPipelineCoordinator.kt · toolLoopCoordinator.runToolLoop → PluginV2ToolLoopCoordinator.kt · fun reinjectToolRound | 保留，作为单一宿主 Agent 的已有基础 |
| F017 | 插件声明的 Agent 与私有工具 | 已启用的 v2 插件可注册 Agent 和工具。插件可在授权上下文内发起独立调用，按允许工具、轮数及用量约束完成执行。 | 已实现且已接入，需兼容插件 | PluginV2RuntimeLoader.kt · fun createAgentInvoker、PluginV2BootstrapHostApi.kt · agentInvokerProvider、PluginV2AgentRuntime.kt · fun runInternal | 旧插件退出；相关工具用途按宿主调用方式重新实现 |
| F018 | 联网搜索、新闻与来源 | 通过配置开启搜索后，模型可调 web_search。优先使用启用的 Tavily、Brave、博查、百度 AI，支持本地网页聚合兜底、天气/新闻检索策略和正文提取。QQ 有新闻/来源格式化。 | 已实现且已接入，外部结果待实测 | SearchRuntimeModule.kt · SearchRuntimeModule、UnifiedSearchCoordinator.kt · override suspend fun search、LocalMetaSearchFallbackProvider.kt · class LocalMetaSearchFallbackProvider、WebSearchToolSourceProvider.kt · web_search、QqNewsReplyFormatter.kt · QqNewsReplyFormatter | 删除现有 Web Search，后续接入 Tavily，见 D16 |
| F019 | MCP 工具接入 | 资源中心添加远端 MCP 服务器并绑定配置，发现和调用工具。当前接入 transport 为 Streamable HTTP，包含 HTTP 响应的 SSE 处理。独立旧 SSE 初始化代码未发现入口。 | 已实现且已接入，限当前 transport | ResourceCenterScreen.kt · fun RemoteMcpServerDialog → FeatureResourceCenterRepository.kt · fun setProjection → McpToolSourceProvider.kt · override suspend fun invoke → McpRuntime.kt · Only streamable_http is supported | 保留 |
| F020 | Prompt Skill 与 Tool Skill | 资源中心管理提示模板。Prompt Skill 注入系统提示词，Tool Skill 以参数化模板执行并返回文本。配置投影控制可用范围。 | 已实现且已接入 | ResourceCenterScreen.kt · fun SkillResourceDialog → RuntimeContextResolver.kt · val resourceProjection → PromptAssembler.kt · promptSkills、SkillToolSourceProvider.kt · fun renderTemplate | 删除独立 Skill 功能，普通提示词继续保留 |
| F021 | 宿主工具目录与可用范围 | 资源中心有 Host Tool 列表。运行时汇集插件工具、MCP、Tool Skill 与宿主搜索、任务、上下文能力，按配置、人格、来源和入口筛选。 | 已实现且已接入 | ResourceCenterScreen.kt · fun HostToolListScreen、FutureToolSourceRegistry.kt · class FutureToolSourceRegistry、PluginV2ToolRegistry.kt · normalizedEnabledTools | 合并 |
| F022 | “知识库”设置入口 | 当前入口通向 MCP、Skill 与宿主工具资源。未找到此入口下独立的文档导入、索引或检索链路。 | 部分实现，已接入的是资源绑定 | ConfigDetailScreen.kt · ConfigSection.KnowledgeBase.name → ResourceCenterScreen.kt · fun ResourceCenterScreen | 合并 |

### QQ、后台运行与消息策略

| ID | 功能 | 实际用途 | 实现状态 | 主要源码证据 | 初步建议 |
| --- | --- | --- | --- | --- | --- |
| F023 | QQ 账号中心与登录 | 扫码刷新、保存账号快捷登录、密码、验证码和新设备扫码验证，展示状态并可退出。保存的是快捷登录所需状态，成功依赖本地 NapCat 及 QQ 当前验证。多账号列表表示可记住并选择账号，同时在线多实例待核实。 | 已实现且已接入，登录各分支待真机核实 | QQLoginScreens.kt · fun QQAccountCenterScreen、QqLoginComponents.kt · getNewDeviceQRCode → QQLoginViewModel.kt · fun passwordLogin → NapCatLoginRepository.kt · fun quickLoginSavedAccount → NapCatLoginService.kt · fun captchaLogin | 保留 |
| F024 | 本机 NapCat 运行环境 | 准备 Ubuntu rootfs 与离线覆盖资源，在设备上启动 NapCat。包括环境兼容探测、安装脚本、状态和健康检查。 | 已实现且已接入，安装及运行待真机核实 | ContainerBridgeService.kt · fun handleStartBridge → ContainerRuntimeInstaller.kt · ContainerRuntimeInstaller、RuntimeCompatibilityProbe.kt · RuntimeCompatibilityProbe、start_napcat.sh · #!/ | 保留并采用优化后的原组合，见 D06 |
| F025 | QQ 运行控制 | “我 → 设置 → 运行环境”可改桥接地址/健康地址、启动/停止/状态命令与自动启动，查看状态。主 Activity 条件启动，登录也会请求启动，Android 前台服务负责运行。 | 已实现且已接入 | SettingsScreen.kt · fun SettingsScreen → BridgeViewModel.kt · fun startBridge、MainActivity.kt · fun maybeAutoStartBridge → ContainerBridgeService.kt · override fun onStartCommand | 合并 |
| F026 | QQ 消息连接与收发 | 应用启动注册本机 OneBot 反向 WebSocket，校验路径和授权，接收群聊/私聊，解码消息并发送回复。当前确认的是本机接入，不能由此推断另有可用远端接入。 | 已实现且已接入，端到端待核实 | RuntimeLaunchStartupChain.kt · qqStartupPort.start() → QqOneBotBridgeServer.kt · override fun start() → OneBotReverseWebSocketTransport.kt · invalid authorization header、QqOneBotPayloadCodec.kt · fun buildReplyPayload | 保留 |
| F027 | QQ 分流与上下文隔离 | 按接收账号及机器人配置路由。区分群聊、私聊和群内按发送者隔离；保有面向插件的公共群历史，和模型隔离会话的作用不同。 | 已实现且已接入 | QqMessageRuntimeService.kt · fun depositPublicGroupMessage、QqSessionKeyFactory.kt · fun build、QqRuntimeProfileResolver.kt · fun availableBots、PluginV2ConversationHistoryApi.kt · PluginV2ConversationHistoryApi | 保留完整分流、会话隔离及群历史，本人在私聊和群内的交互归属见 D02 |
| F028 | QQ 准入、唤醒与回复规则 | 支持管理员、插件指令权限、群/人白名单与管理员绕过，私聊唤醒词、群 @、忽略自身/@全体、拒绝提示，以及输出前缀、引用、@发件人。 | 已实现且已接入 | ConfigDetailScreen.kt · ConfigSection.Whitelist.name → QqReplyPolicyEvaluator.kt · fun evaluate、QqSlashCommandPermissionPolicy.kt · QqSlashCommandPermissionPolicy、QqReplyFormatter.kt · fun buildDecoration | 保留全部规则，配置引导重构后再议 |
| F029 | QQ 限频、去重与关键词处理 | 按来源限频，支持丢弃或暂存后重放。防重复事件，按配置匹配入站关键词及处理回复命中。 | 已实现且已接入 | QqMessageRuntimeService.kt · fun isDuplicateIncomingMessage、QqRateLimiter.kt · fun tryAcquire、QqOneBotBridgeServer.kt · private fun scheduleStashReplay、QqStreamingReplyService.kt · QqKeywordDetector | 保留全部策略，配置引导重构后再议 |
| F030 | QQ 语音及附件交付 | 解析消息中的图片、语音等支持段，语音可转写，回复可组装媒体段，发送语音需要按 OneBot/NapCat 路径处理音频和 SILK。 | 已实现且已接入，媒体链需真机核实 | QqOneBotPayloadCodec.kt · fun buildReplyPayload、QqMessageRuntimeService.kt · transcribeAudio、QqMediaAttachmentMapper.kt · fun materializeAudioForOneBot、SilkAudioEncoder.kt · SilkAudioEncoder | 保留 |

### 语音、媒体与本机资源

| ID | 功能 | 实际用途 | 实现状态 | 主要源码证据 | 初步建议 |
| --- | --- | --- | --- | --- | --- |
| F031 | STT 转写 | 配置识别模型，支持 Whisper API、Xinference、百炼和端侧 Sherpa ONNX。QQ 语音进入转写，App ViewModel 具备处理音频附件的调用，模型页可用样本探测。 | 已实现且已接入，App 输入端见 F033 | ProviderViewModel.kt · fun probeSttSupport、QqMessageRuntimeService.kt · transcribeAudio、ChatCompletionService.kt · ProviderType.WHISPER_API, → SherpaOnnxBridge.kt · fun transcribeAudio | 保留现有云端转写，端侧本轮暂缓 |
| F032 | TTS 语音生成与试听 | 支持 OpenAI、百炼 Qwen、MiniMax 和 Sherpa ONNX。配置或会话控制启用，选择音色，支持试听、总是语音、用尾部 ~ 请求语音及括号文本处理。QQ 有语音发送和流式策略，App 能生成附件。百炼 CosyVoice/Sambert 路由未实现。 | 已实现且已接入，App 播放见 F033 | ConfigDetailScreen.kt · ConfigSection.SpeechSettings.name、ChatCompletionService.kt · fun synthesizeWithBailianTts、AppChatPreparedReplyService.kt · synthesizeSpeech、QqStreamingReplyService.kt · QqStreamingReplyService | 保留现有云端合成，新增 MiMo TTS，端侧本轮暂缓 |
| F033 | App 聊天录音与播放 | 长按语音键有计时和动效，UI 选择器只选择图片。未找到麦克风录制、提交录音或消息气泡播放。模型/配置页试听可用，和聊天播放是两条链路。 | 部分实现 | ChatInputComponents.kt · isVoiceRecording = true、ChatScreen.kt · pickImageLauncher.launch("image/*")、ChatScreen.kt · fun MessageBubble、ConfigDetailScreen.kt · val player = MediaPlayer | 待定 |
| F034 | 端侧语音模型与运行资产 | 资产页查看、下载、清理端侧语音框架、STT 模型、Kokoro/Matcha 等合成资源。可实现端侧识别或合成。资源有随包和下载路径。 | 已实现且已接入，设备与模型包待核实 | AssetScreens.kt · fun AssetDetailScreen → RuntimeAssetViewModel.kt · fun downloadOnDeviceTtsModel → RuntimeAssetRepository.kt · fun downloadOnDeviceStt、SherpaOnnxBridge.kt · fun buildKokoroConfig | 本轮暂缓，见 D09 |
| F035 | 参考音频与音色绑定 | 导入和管理参考音频/片段，管理音色的服务和模型绑定，支持改名、删除，并供 TTS 选用。 | 已实现且已接入 | AssetScreens.kt · val referenceAudioPicker → AssetScreens.kt · fun saveVoiceBinding、TtsVoiceAssetRepository.kt · TtsVoiceAssetRepository、DefaultProviderRuntimePort.kt · listVoiceChoicesFor | 合并 |
| F036 | 云端声音克隆 | 从参考音频创建百炼 Qwen 或 MiniMax 克隆音色，保存绑定并供支持的 TTS 选择。依赖服务、密钥和模型，绑定记录与远端音色是两种资产。 | 已实现且已接入，云服务结果待核实 | AssetScreens.kt · fun cloneVoice → VoiceCloneService.kt · fun cloneQwenVoice、VoiceCloneService.kt · fun cloneMiniMaxVoice | 保留云端克隆，统一并简化应用内流程 |
| F037 | Android 系统 TTS 适配 | 存在调用系统 TextToSpeech 生成文件的桥接实现，未找到已接入的 Provider 类型或调用方。 | 已实现但未接入 | AndroidSystemTtsBridge.kt · fun synthesize、ChatCompletionService.kt · ProviderType.OPENAI_TTS -> | 暂缓 |

### 插件、扩展分发与治理

| ID | 功能 | 实际用途 | 实现状态 | 主要源码证据 | 初步建议 |
| --- | --- | --- | --- | --- | --- |
| F038 | 本地插件管理与包安装 | 插件工作区查看本地列表及详情、启停、卸载和恢复。支持本地包导入、直链下载、包校验和兼容性判断。 | 已实现且已接入，需实际兼容包 | PluginScreen.kt · fun PluginScreen、PluginViewModel.kt · fun installFromLocalPackageUri → PluginInstaller.kt · fun installFromLocalPackage → PluginPackageValidator.kt · class PluginPackageValidator | 新版插件可独立下载、安装和删除，旧包按 D05 退出 |
| F039 | 插件市场、订阅与更新 | 市场有默认目录订阅、手动订阅、刷新、搜索、版本选择和更新。Android 深链接能进入订阅或安装。可用目录、包与版本需另验。 | 已实现且已接入 | PluginViewModel.kt · fun ensureOfficialMarketCatalogSubscribed、PluginRepositorySubscriptionManager.kt · PluginRepositorySubscriptionManager、PluginInstaller.kt · fun upgrade、MainActivity.kt · fun parsePluginDeepLinkInstallRequest | 暂缓 |
| F040 | v2 插件执行与事件扩展 | 应用启动观察已安装记录并加载启用且兼容的 v2 JS 插件。注册消息、指令、生命周期、LLM 和工具等处理，通过相应入口派发。 | 已实现且已接入 | PluginRuntimeObservationStartupChain.kt · startObserving() → PluginRuntimeObservationPortAdapter.kt · pluginRuntimeLoader.sync(records) → PluginV2RuntimeLoader.kt · fun isEligibleForLoad、PluginV2BootstrapHostApi.kt · registrationType = "llm_hook" | 不继承旧插件执行契约，新插件遵循 D01 与 D05 |
| F041 | 插件访问宿主能力 | 已接线的能力包括当前会话历史、消息/消息流、网络、模型信息/调用、上下文压缩与状态。受声明、授权和会话范围约束；各能力的可用平台不同，未发现面向任意目标的通用发送接线。 | 已实现且已接入，限受授权范围 | PluginHostCapabilityModule.kt · providePluginV2HostApiAsyncBridge、PluginV2BootstrapHostApi.kt · fun requireRegistrationPermission、PluginV2MessageSendApi.kt · fun send、PluginV2ConversationHistoryApi.kt · PluginV2ConversationHistoryApi、PluginV2HostNetworkApi.kt · PluginV2HostNetworkApi、PluginStateStore.kt · PluginStateStore | 旧宿主 API 不继承，实现具体新插件时按需开放所需 API |
| F042 | 插件设置与治理 | 详情/配置页支持声明式设置、核心与扩展配置、权限和兼容状态查看、失败保护与恢复、插件运行日志。安装记录和配置快照持久化。 | 已实现且已接入 | PluginDetailScreen.kt · fun PluginDetailManageSection → PluginConfigScreen.kt · PluginConfigScreenRoute、PluginSchemaRenderer.kt · PluginSchemaRenderer、PluginFailureGuard.kt · PluginFailureGuard、PluginRuntimeLogScreen.kt · PluginRuntimeLogScreenRoute | 不继承旧插件管理契约，新工具所需设置与权限按实际用途决定 |
| F043 | 插件文件工作区和触发管理页面 | 存在文件导入/删除及工作区设置页面，也有触发管理页面，导航图声明两条路由。未在常规插件详情或列表找到跳转动作。运行时文件状态、触发与定时能力另见 F041、F047。 | 已实现但未接入常规导航，其他入口待核实 | ElymBotAppScaffoldParts.kt · composable(AppDestination.PluginWorkspace.route)、ElymBotAppScaffoldParts.kt · composable(AppDestination.PluginTriggers.route)、PluginWorkspaceScreen.kt · fun PluginWorkspaceScreenRoute、PluginTriggerManagementScreen.kt · fun PluginTriggerManagementScreenRoute | 暂缓 |
| F044 | 旧插件协议与开发者契约 | 生产实际运行的是 v2 包和宿主契约。v1 适配器、旧执行文件解析/兼容路径不能证明旧包仍能运行。仓库有单独的包发布校验实现，未找到其生产调用或独立第三方 SDK/开发发布产品入口。 | v2 契约已接入；v1 遗留或疑似废弃；第三方 SDK 待核实 | PluginV2RuntimeLoader.kt · fun isEligibleForLoad、PluginPackageValidator.kt · LEGACY_EXECUTION_FILE_NAME、PluginV1DispatchAdapter.kt · class PluginV1DispatchAdapter、PluginPublishValidator.kt · PluginPublishValidator | 删除旧插件与兼容目标，新 API 随具体插件需求开放 |

### 计划任务、系统事件与主动交付

| ID | 功能 | 实际用途 | 实现状态 | 主要源码证据 | 初步建议 |
| --- | --- | --- | --- | --- | --- |
| F045 | 手动计划任务 | “我 → 定时任务”管理一次性和周期任务，支持 Cron 表达式、按设备默认时区设置、编辑、暂停/恢复、删除与历史。后台调度调用模型并向 App 会话或 QQ 投递；可选择是否带原会话上下文。 | 已实现且已接入，定时精度和后台可靠性待核实 | CronJobsScreen.kt · onCreateJob = → CronJobsViewModel.kt · fun createJob → CronJobScheduler.kt · fun scheduleJob → CronJobWorker.kt · override suspend fun doWork → ScheduledTaskRuntimeExecutor.kt · fun execute → DefaultScheduledMessageDeliveryPortAdapter.kt · fun deliverToQq | 保留 |
| F046 | 对话中创建和管理计划任务 | 开启主动能力后，模型可调用工具创建、查改、暂停、恢复和删除任务，查看运行记录、立即执行。对可识别的自然语言提醒有兜底解析。与手动页共享任务数据和交付。 | 已实现且已接入，入口、工具集及识别条件有限 | ConfigDetailScreen.kt · onCheckedChange = { proactiveEnabled、ActiveCapabilityToolSourceProvider.kt · fun handleCreateFutureTask、ActiveCapabilityToolSourceProvider.kt · fun handleRunFutureTaskNow、ScheduledTaskIntentGuard.kt · fun tryCreateFallback | 合并 |
| F047 | 插件计划回调与运行记录 | v2 插件可注册授权计划处理器。调度器执行时分派插件回调，有失败记录和恢复路径；通用任务页的立即执行入口未在当前页面找到。 | 已实现且已接入，依赖插件 | PluginV2BootstrapHostApi.kt · registerScheduledHandler、PluginV2ScheduledHandlers.kt · class PluginV2ScheduledDispatchEngine、CronJobRunCoordinator.kt · pluginScheduledTaskDispatchPort、PluginV2ScheduledTaskDispatchPortAdapter.kt · PluginV2ScheduledTaskDispatchPortAdapter | 旧插件回调退出，定时任务与投递按 D11 保留 |
| F048 | 地理围栏管理、地图与授权 | “我”可管理围栏、地图选点/坐标、半径、区域、进入/离开/停留、冷却、运行记录；配置档案独立绑定规则。 | 已实现且已接入，地图及权限待真机核实 | GeofenceRulesScreen.kt · fun GeofenceRulesScreen、GeofenceRulesViewModel.kt · GeofenceRulesViewModel、ConfigDetailScreen.kt · ConfigSection.Geofence.name → FeatureGeofenceRuleRepositoryStore.kt · FeatureGeofenceRuleRepositoryStore | 本轮暂缓，重构后作为插件重新设计，见 D12 |
| F049 | 围栏系统触发、动作及 Agent 管理 | 应用对账注册围栏。系统事件进入 Receiver 和 Worker，记录执行并向 App/QQ 投递；有直接发消息、Agent Prompt、天气/新闻提示分支。通用 host capability 动作显式不支持。模型可管理规则，围栏事件会限制变更工具。 | 部分实现，主要生产链已接入；真实转场待核实 | GeofenceRegistrationCoordinator.kt · fun registerActiveGeofences → GeofenceTransitionReceiver.kt · override fun onReceive → GeofenceTransitionWorker.kt · override suspend fun doWork → GeofenceActionExecutor.kt · when (context.rule.actionType)、ActiveCapabilityToolSourceProvider.kt · fun handleCreateGeofenceRule | 本轮暂缓，重构后作为插件重新设计，见 D12 |

### 数据、诊断与应用维护

| ID | 功能 | 实际用途 | 实现状态 | 主要源码证据 | 初步建议 |
| --- | --- | --- | --- | --- | --- |
| F050 | 应用语言与外观 | 设置页选择语言与主题，主 Activity 读取持久化设置并更新应用外观和本地化。 | 已实现且已接入 | SettingsHubScreen.kt · fun SettingsHubScreen → AppPreferencesRepository.kt · AppPreferencesRepository → MainActivity.kt · val appSettings by | 保留 |
| F051 | 运行日志、会话上下文预览 | “我 → 日志”查看和复制运行日志或当前会话上下文。日志可清理并设置自动清理；上下文页的清除会清空所选会话的消息。插件另有按插件查看和清理的入口。 | 已实现且已接入 | LogScreen.kt · fun LogScreen → RuntimeLogViewModel.kt · fun updateCleanupSettings、DefaultRuntimeLogStore.kt · class DefaultRuntimeLogStore、PluginRuntimeLogScreen.kt · PluginRuntimeLogScreenRoute | 运行状态与诊断按 D15 汇总，会话操作按 D08 处理 |
| F052 | 安全清理运行缓存 | “我 → 设置”可清理固定的下载/容器缓存目标并反馈释放空间，另有语音资产自己的清理入口。 | 已实现且已接入 | SettingsHubScreen.kt · RuntimeCacheCleanupCard( → RuntimeCacheViewModel.kt · RuntimeCacheViewModel → DefaultRuntimeCacheMaintenanceService.kt · fun clearSafeRuntimeCaches | 合并 |
| F053 | 会话备份、导出与导入 | 会话备份页手动创建、删除、导入导出 JSON，查看冲突并选择导入策略。支持在配置时点之后由仓库就绪、会话变化或设置变更触发每日备份检查。未发现独立精确闹钟。 | 已实现且已接入，自动备份依赖数据事件 | BackupScreen.kt · fun ConversationBackupScreen → ConversationBackupRepository.kt · fun maybeRunAutoBackup、ConversationBackupJsonCodec.kt · maxContextMessages、FeatureConversationRepository.kt · fun importSessionsDurable | 新版备份和导入范围按 D14 决定 |
| F054 | 全量与按类别备份恢复 | ZIP 覆盖 Bot、Provider、Persona、Config、会话、QQ 快捷登录状态、TTS 资产及选中状态，含适用的封面/语音文件。界面提供若干按类别入口、冲突策略和可选 API 密钥；恢复分阶段执行并尝试回滚。实际 ZIP 不含独立插件、资源中心、Cron 和围栏的完整数据。 | 已实现且已接入，所谓全量的覆盖有限 | BackupScreen.kt · fun FullBackupScreen → AppBackupRepository.kt · fun buildManifest、AppBackupRepository.kt · fun restoreFromManifest、AppBackupImportPlanner.kt · AppBackupImportPlanner、BackupModule.kt · fun metadataParticipant | 新版备份和导入范围按 D14 决定 |
| F055 | 本地配置与旧数据兼容 | Room 保存已接入的数据。配置、模型、会话、机器人/账号绑定和资源存在旧存储导入或映射，产品价值是升级后接续既有资料。 | 已实现且已接入，旧数据组合待实测 | DatabaseModule.kt · addMigrations、FeatureConfigRepository.kt · FeatureConfigRepository、FeatureConversationRepository.kt · fun importLegacySessionsIfNeeded、FeatureResourceCenterRepository.kt · fun seedFromLegacyConfigTablesIfNeeded、LegacyBotBindingImport.kt · LegacyBotBinding | 新版定义自身数据持久化和恢复，旧版数据兼容退出范围 |
| F056 | 应用内检查更新与安装 | 启动检查 GitHub Release，匹配构建轨道和 APK，可稍后提示、忽略、下载、重试，交系统安装器确认，更新后清理文件。 | 已实现且已接入，远端发布与安装待核实 | MainActivity.kt · checkForUpdateOnce() → AppUpdateViewModel.kt · fun checkForUpdateOnce → AppUpdateRepository.kt · fun buildInstallIntent、AppUpdateCleanupReceiver.kt · override fun onReceive | 保留 |
| F057 | 下载进度、断点与恢复 | 供应用更新、插件包等流程复用，具备任务落盘、前台通知、进度、续传和取消接口。使用者经各功能页面操作。 | 已实现且已接入，基础设施 | DownloadForegroundService.kt · fun start(context: Context)、DefaultDownloadManager.kt · fun processQueue、DownloadForegroundService.kt · override fun onStartCommand、ResumableHttpDownloader.kt · ResumableHttpDownloader | 保留用户可见的进度与恢复体验 |
| F058 | 旧的全局 QQ、容器与首选模型设置 | 偏好仓库仍有全局 QQ 开关、容器开关、首选模型字段及写入函数。当前界面、QQ 启动和模型选择未找到消费这些字段的生产路径。实际开关与默认值见 F003、F006、F025。 | 遗留或疑似废弃 | AppPreferencesRepository.kt · val qqEnabled = booleanPreferencesKey、SettingsHubScreen.kt · fun SettingsHubScreen、MainActivity.kt · fun maybeAutoStartBridge、RuntimeContextResolver.kt · val provider = chatProviders | 删除旧的重复设置 |
| F059 | 通用系统通知、打开应用页面动作 | 宿主工具目录列出这两种动作，存在权限声明与转发代码。可见的 QQ 生产回调只记录日志，未找到从这些通用动作触发系统通知或页面导航的完整链路。容器和下载自己的系统通知另见 F025、F057。 | 部分实现 | ResourceCenterPresentation.kt · HostToolCardPresentation(HostToolKind.SEND_NOTIFICATION)、ExternalPluginHostActionExecutor.kt · PluginHostAction.SendNotification ->、QqMessageRuntimeService.kt · sendNotificationHandler = | 删除当前占位入口 |

### 容易误判的边界

- **模型选择存在作用范围重叠。** 当前共享解析优先考虑配置默认模型，随后考虑入口传来的覆盖值和机器人默认值。App 的显式模型选择会同时保存配置和机器人默认值，并同步会话绑定。若配置被多个机器人共用，一次“选模型”的影响可能超出当前对话。人格默认模型字段未见进入这条解析链。证据见 RuntimeContextResolver.kt · val effectiveProviderId、ChatSessionController.kt · fun selectProvider、BotViewModel.kt · fun saveWithConfigModel。
- **聊天入口、投递目标与机器人身份是三种信息。** App 查看 QQ 历史后输入会新建 App 会话。计划任务可向指定目标投递。插件发消息和读历史各自按会话范围授权。证据见 ChatViewModel.kt · Prevent sending app input into a QQ session、DefaultScheduledMessageDeliveryPortAdapter.kt · override suspend fun deliver、PluginV2MessageSendApi.kt · fun send、PluginV2ConversationHistoryApi.kt · PluginV2ConversationHistoryApi。
- **本轮采用单一宿主 Agent。** F016 是现有宿主对话的工具调用闭环，F017 的独立插件 Agent 仅作现状记录。新版由同一个宿主 Agent 负责模型决策、调用工具、观察结果和继续决策。工具插件按调用返回结果，QQ 接入插件把平台消息交给宿主并投递回复。App、QQ 与计划任务各有会话、权限与任务上下文。多 Agent 在本轮重构完成后再评估。Re-UthCode 控制台仍是未来可选方向。

## 二、功能合并候选

以下按建议优先级排列。产品名词、设置归属和入口可以分别统一。

| 候选组 | 涉及功能 ID | 合并理由 | 建议合并方式 | 潜在损失 |
| --- | --- | --- | --- | --- |
| M01 机器人、人格、配置与会话 | F001–F004、F006、F008、F027 | 机器人决定服务身份与默认配置；人格负责说话方式；会话保存历史与临时选择；配置承载可复用行为。 | **集中机器人设置，保留独立人格入口。** Bot 可选择默认人格并查看所用配置。人格展示、创建和编辑集中在人格主界面，可供多个 Bot 复用。会话可以单独切换人格。通用配置档案的入口待定，模型上下文与 Prompt 的处理移至 D08。 | 把四者做成单一档案会丢失跨机器人复用、临时换人格、历史隔离或多账号服务能力。 |
| M02 模型服务、模型与用途 | F003–F004、F006、F011–F015、F031–F032、F058 | 服务连接保存 URL 和凭证；模型是实际调用对象；机器人和配置在选默认模型；语音、视觉和搜索需要不同能力。当前一个模型条目重复保存连接参数。 | **内部区分连接与模型。** 同一连接可供多个模型复用，保留不同地址、凭证及能力的独立配置。模型页是否调整、会话切换与默认模型的作用范围按 D03 单独决定。 | 若把原本独立编辑的模型强制关联，编辑一个连接会连带改变其他模型。只在保持现有编辑效果时复用连接参数。 |
| M03 插件、工具与资源中心 | F016–F022、F038、F040–F042、F044、F059 | 插件可以注册工具；宿主、MCP 和 Tool Skill 也能提供工具；现有插件页、资源中心和配置投影分别管理启用和可用范围。 | **统一工具目录作为建议。** 内置工具、新插件工具和远端 MCP 按来源区分，由同一个宿主 Agent 决定是否调用。独立 Skill 功能退出，原有普通提示词入口可继续承载提示内容。工具管理入口是否合并仍待定。 | 旧插件的主动监听、钩子、定时回调和独立 Agent 无法直接转换成被调用工具。若某个用途仍重要，单独判断是否保留为宿主能力。 |
| M04 语音入口 | F030–F037 | Provider 负责引擎选择与探测，配置负责语音行为，资产页负责端侧文件、参考音频及克隆绑定，QQ 和 App 各管交付。 | **统一语音入口作为建议。** 本轮覆盖现有云端识别与合成，增加 MiMo TTS。统一并简化应用内的参考音频导入、云端克隆和音色选用流程。保留 STT/TTS 独立启停和通道投递方式。端侧引擎与模型资源本轮暂缓。 | 用一个“语音引擎”取代全部项，会失去分别选取识别和合成提供方的自由。 |
| M05 QQ 消息接入与规则 | F003、F007、F023–F030 | 账号中心管登录，运行环境管 NapCat，机器人管账号绑定，配置档案分散设置唤醒、准入、限频及输出。配置唤醒词与机器人触发词在运行时共同参与判断。 | **统一 UI 归属。** QQ 下集中账号、连接状态、路由与通道策略。登录、连接、路由、消息规则分开呈现；现有规则全量保留。规则的配置引导及呈现由用户在重构后另行提出。 | 如果把运行开关、机器人自动回复和过滤规则压成一个开关，用户会失去只停某个机器人的能力。将所有群历史放进模型上下文会破坏隔离。 |
| M06 会话指令与管理入口 | F002、F007、F027–F029 | 图形操作与斜杠指令都能修改会话或绑定；QQ 还用指令处理远程权限。相同指令名称可能写入会话、机器人或配置。 | **统一操作语义，保留两种入口。** 同一操作明确标出会话或档案范围。App 图形入口优先，QQ 保留有实际远程价值的指令及权限控制。 | 删除 QQ 管理指令会失去在手机 App 以外管理的能力；保留全部别名会增加学习和维护成本。 |
| M07 自动化与任务运行历史 | F045–F049、F053 | 手动和自然语言管理的是同一批计划任务。插件回调和围栏有不同触发与授权。备份也是自动发生的，但处理的是应用数据维护。 | **由定时任务插件统一会话创建、编辑和执行。** 对话与面板的确认规则见 [D11](#d11-会话内定时任务)。自动触发提示词进入模型但不产生用户气泡，手动立即运行在主会话显示。围栏本轮暂缓，备份继续从数据维护查看。 | 若编辑面板和对话各维护一份任务，用户会看到不同的执行时间或任务内容。 |
| M08 运行状态与诊断 | F024–F026、F042、F045、F051–F052、F056–F057 | 桥接、任务、应用更新和下载分别产生状态、失败和日志，目前从各功能入口查看。 | **按 D15 汇总运行状态。** 显示状态、失败及来源，启动、停止、重试和清理从所属功能处理。保留应用内更新以及下载进度与恢复。 | 汇总状态需要保留各功能的状态含义和操作范围。 |
| M09 文件、媒体与占用 | F005、F013、F030、F034–F035、F043、F052–F054、F057 | 人格封面、消息附件、参考音频、插件文件、下载包和缓存各有自己的生命周期，但都涉及导入、空间、删除。 | **只统一占用与清理体验。** 本机资源页区分可重新下载、临时缓存和用户内容，导入与编辑继续靠近所属功能。MCP 等工具资源与媒体文件分开展示。 | 如果套用同一清理规则，可能删除用户音频、封面或插件工作数据。 |
| M10 备份与恢复 | F008、F053–F055 | 旧版有会话 JSON、分类 ZIP、全量 ZIP 和旧数据导入，各自覆盖的数据不同。 | **按新版确定备份范围。** 待新版功能和数据边界明确后，再决定用户需要备份、导出和恢复哪些内容，以及相应管理入口。 | 备份范围决定换设备或重装后哪些数据可以恢复。 |

## 三、删减与暂缓候选

### 建议永久删除的旧入口、旧契约或重复能力

这里的“删除”指新版产品边界建议。已安装插件与既有用户数据的处置另见 D05、D14。

| 功能 ID | 建议 | 原因 | 删除影响 | 恢复成本 |
| --- | --- | --- | --- | --- |
| F017、F038、F040–F044、F047 | 删除旧插件及其 API/协议兼容目标 | D05 已确认，新插件随实际需要实现并开放所需 API。 | 旧插件包、旧宿主 API 和插件自主回调退出。旧插件的具体用途如仍有需要，可单独实现为新工具。 | 高。恢复旧兼容需重建运行边界、权限和生命周期。 |
| F058 | 永久删除旧全局 QQ、容器与首选模型设置 | 只有偏好和备份字段残留，实际控制点已在机器人、配置和运行环境。 | 对应控制点见 F003、F006、F025。 | 低。可重新提供所需开关。 |
| F022 | 永久删除“知识库”这一旧入口命名 | 点击后管理的是 MCP、Skill 和宿主工具。 | 去掉旧命名，保留 F019、F021 对应能力；入口归属待 D04 确认。未来若确有文档知识库需求，应另行决策。 | 低。只恢复名称很容易，做成实际文档检索则是独立能力。 |
| F020 | 取消独立 Skill 功能 | D04 已确认，普通提示内容通过提示词管理。 | 失去专门的 Skill 列表、绑定，以及可调用的参数化文本模板。普通提示词功能保留。 | 中。恢复独立模板能力需要重新定义模板、参数和适用范围。 |
| F018 | 删除现有 Web Search | D16 已确认，后续单独接入 Tavily。 | 现有多搜索服务、网页聚合及兜底链路退出。Tavily 接入后提供联网搜索。 | 恢复旧搜索组合需重新接入各服务和网页兜底。 |
| F059 | 永久删除把通知和打开页面标为已支持的旧工具入口 | 动作声明、权限和日志回调形成了可配置外观，未见产生对应系统动作。 | 失去两个目录项和相关日志行为。F025、F057 的工作状态通知不受影响，F045 可投递 App/QQ 会话。 | 中。实际恢复需补平台执行、权限及授权边界。 |

### 建议本轮暂缓的能力

| 功能 ID | 建议 | 原因 | 删除影响 | 恢复成本 |
| --- | --- | --- | --- | --- |
| F039、F044（SDK） | 本轮暂缓市场、目录订阅、公共分发、第三方 SDK | 市场已形成可达安装和更新链，但版本、来源、兼容和长期运营要单独承担。独立 SDK 未找到可用交付。 | 暂失搜索、订阅、版本更新和一键安装。若仍要导入自用扩展，可单独选择 F038，旧包受 F044 决策约束。 | 市场高，涉及来源、版本、发现和升级；对外 SDK 高，涉及稳定承诺。 |
| F048–F049 | 本轮暂缓，重构完成后作为插件重新设计 | D12 已确认。 | 本轮暂缺按进入、离开或停留触发的自动化及对应规则管理。 | 高。后续需结合插件用途核对地图、定位权限、事件触发和投递。 |
| F015 | 本轮暂缓外部 Agent Executor | 当前 Dify/百炼 App 仅形成配置能力。 | 暂不提供录入和运行这类外部 App 的产品入口。普通模型走 F012，工具外接走 F019，不能替代完整远端工作流。 | 中至高，取决于所需厂商、会话和工具行为。 |
| F031–F032、F034 | 本轮暂缓端侧 STT/TTS 和配套运行资产 | D09 确认本轮先覆盖云端。 | 本轮暂缺离线识别和离线合成，以及端侧框架和模型包管理。已有云端 STT/TTS 保留。 | 中至高，需要重新验证本机引擎、模型资产和设备兼容。 |
| F037 | 本轮暂缓 Android 系统 TTS | 存在具体桥接，但没有现行接线。D09 本轮先覆盖云端。 | 当前使用链路无可见损失。未来若用户重视系统已装音色，可单独决定。 | 低至中，适配代码存在，仍需选项接入和设备验证。 |
| F043 | 本轮暂缓独立插件文件工作区、触发管理 UI | 两条路由缺少常规导航入口，且收益依赖首批所选扩展。 | 暂失潜在的插件文件导入/删除和按插件查看触发详情。已有配置、日志、任务历史能覆盖部分检查需求。 | 中，取决于保留的扩展和数据兼容范围。 |
| F017、F040（自主执行部分） | 本轮暂缓插件独立 Agent、主动监听、指令处理器及 LLM 钩子 | 本轮由单一宿主 Agent 决策，插件通过被调用工具提供能力。独立执行和事件拦截有额外的触发与授权语义。 | 插件工具可保留。旧插件主动拦截或改写消息、处理指令或自行跑模型的用途需逐项判断；关键用途可考虑由宿主承担。 | 中至高，取决于触发、权限和执行顺序。 |
| F047 | 新版暂缓面向其他插件的通用计划回调 | 定时任务插件提供手动和对话管理，到期后调用宿主 Agent，覆盖常见提醒。 | 暂缺通用插件计划回调。普通任务、运行记录及 App/QQ 投递继续按 D11 决定。 | 中至高，涉及回调权限、生命周期和重复执行语义。 |
| F005 | 人格视觉展示保留，具体浏览和裁剪形式待定 | 人格入口承担新版主要视觉展示。旧版沉浸卡、双比例裁剪及过渡是可单独取舍的交互。 | 如果暂缓双比例裁剪，会失去两种构图的独立控制；人格展示和封面仍可保留。 | 低至中。若要复用旧裁切，需保留封面原图和元数据。 |

## 四、重构后功能目录草案

括号内为现有能力 ID 或待决项。树表示产品能力归属，页面、技术模块与扩展边界另行决定。

```text
ElymBot
├─ Agent 与对话
│  ├─ 单一宿主 Agent 的 ReAct 对话与工具调用（新版目标，现有基础 F016）
│  ├─ 文本、图片与流式回复（F001、F013–F014）
│  ├─ 全局主会话、人格专属会话与外部会话只读查看（F002、F004、F007–F008，见 D02）
│  └─ 模型上下文与 Prompt 组装（F009–F010，留待 Minimal Core 讨论）
├─ 人格（独立主界面入口，主要视觉展示）
│  └─ 人格浏览、封面、创建与编辑（F004–F005）
├─ 机器人
│  └─ 机器人身份、默认人格、通用行为与设置（F003、F006）
├─ 模型服务
│  ├─ 服务连接、可用模型与能力探测（F011–F012）
│  └─ 聊天、视觉、识别和合成的用途分配（F006、F011、F013、F031–F032）
├─ 能力管理
│  ├─ 工具与 MCP（F019、F021–F022，Tavily 联网搜索后续接入，见 D16）
│  ├─ 独立下载、安装和删除各插件，按能力提供设置与权限（D01、D05，QQ 与定时任务使用官方签名目录）
│  ├─ 云端语音识别与合成（F031–F032，新增 MiMo TTS，聊天录音/播放待定）
│  └─ 应用内参考音频、云端音色克隆和音色选用（F035–F036）
├─ QQ 消息接入
│  ├─ 账号、连接和机器人绑定（F023–F027，采用优化后的 Ubuntu/proot + NapCat + Linux QQ + OneBot）
│  └─ 群与私聊的全量规则、远程管理、回复和媒体（F007、F027–F030）
├─ 自动化任务
│  └─ 会话内创建、编辑及触发回复的定时任务插件（F045–F046、D11）
└─ 应用设置与维护
   ├─ 语言、外观和应用更新（F050、F056）
   ├─ 运行状态汇总、诊断、资源占用与下载进度（F025、F042、F051–F052、F057，见 D15）
   └─ 新版数据备份与恢复（F053–F055、D14，内容和范围待定）
```

地理围栏留待重构完成后作为插件重新设计。插件市场本轮暂缓。ElymBot 独立运行是产品前提，Re-UthCode 控制台作为未来可选方向单列。

## 五、需要用户决策的事项

本节保留重构时的原决定和待定事项。后续已确认的变更按相应任务书及增补执行。内部优化可沿用不改变用户行为、设置范围和数据含义的建议。

| 编号 | 涉及功能 ID | 当前情况 | 可选方案 | 推荐及理由 | 不同选择的主要影响 |
| --- | --- | --- | --- | --- | --- |
| D01 | F016–F017、F021、F040–F041、F045–F047 | 旧版宿主对话有工具闭环，插件另有独立 Agent、事件处理和定时回调。 | 已确认本轮保留一个宿主 Agent。工具插件由 Agent 调用，QQ 接入插件负责平台入站与回复投递。重构完成后再评估多 Agent。 | App、QQ 接入插件和定时任务插件都使用同一个 Agent，由宿主按会话和当前请求装配上下文。 | 工具执行结果回到宿主。QQ 插件转交统一消息，宿主负责模型决策。 |
| D02 | F002–F006、F008、F027 | 人格页已有独立的视觉展示与编辑能力。Bot 可选择默认人格，会话也可选择人格。 | App 保留一个可切换人格的全局主会话，并支持从对应人格入口创建和打开固定归属的专属会话。 | 主会话切换人格后接续原历史。专属会话使用创建时绑定的人格，各会话单独保存历史和检查点。 | QQ 接入后，手动绑定的本人私聊接续主会话。其他私聊和群聊隔离，在 App 内只读。 |
| D03 | F003–F004、F011–F015、F031–F032、F058 | 一模型一档案，聊天选择可写共享默认值，部分目录类型不可调用。 | 原决定将模型配置与文本、视觉协议归入核心能力。视觉以外的多模态模型由插件提供。 | [当前分工](../architecture/ElymBot-Minimal-Core设计.md#当前代码接线)由 App 管理配置、用途、编辑与凭据，Core 定义契约并执行协议。外部 Agent Executor 待定。 | 内部可复用连接参数。插件维护自身能力的接入协议和专用参数。 |
| D04 | F018–F022、F041、F059 | Prompt Skill 注入提示词，Tool Skill 执行参数化文本模板。 | 已确认新版取消独立 Skill 功能。工具管理入口是否合并仍待定。 | 普通提示词继续通过人格等提示词入口管理。MCP 与其他工具各按自身用途处理，联网搜索见 D16。 | 去掉 Skill 的专门管理、绑定和作为工具调用的模板行为。普通提示词用途仍可保留。 |
| D05 | F017、F038–F047 | 当前有 v2 包安装、运行、权限和市场。 | 已确认旧插件和旧 API 退出。所有新插件均可由用户单独下载、安装和删除。 | QQ、定时任务、视觉以外的多模态能力及插件工具可分别安装。新 API 随实际插件需求开放。第三方 SDK 和市场本轮暂缓。 | QQ 和定时任务发布制品通过 App 共享签名索引分发，按[发布与签名规则](../rules/发布与签名规则.md)执行。其他插件的来源、入口和数据保留按实际功能确定。 |
| D06 | F023–F030 | 旧版经 Ubuntu/proot 运行 NapCat 和 Linux QQ，使用 OneBot 接入。用户反馈不少人在首次下载或安装阶段失败。 | 验证后采用优化的 Ubuntu/proot + NapCat + Linux QQ + OneBot。QQ 相关能力归 QQ 接入插件。 | 插件负责安装、登录、收发、去重及 D07 的 QQ 平台规则。宿主使用统一消息处理会话和模型调用。 | 优化明细和候选实测结果以验证记录为准。 |
| D07 | F007、F027–F029 | QQ 有隔离、历史、管理指令、细粒度准入、关键词和两种限频策略。 | 已确认 B，保留全套。配置引导由用户在重构完成后另行提供方案。 | 保留原有命令与别名、群与私聊规则、管理员绕过、关键词、限频与暂存重放、隔离和公共群历史。接入规则可在 QQ 停止时编辑；发送者候选基于已收到的主动消息记录或手动输入，不拉取好友列表。 | 原功能范围保留；F028/F029 当前暂缓实施。新插件能力按 D05 单独决定，配置引导留到重构后。 |
| D08 | F004、F009、F010、F027、F051 | 旧版按配置取历史窗口，有摘要工具。人格提示词、时间等内容进入 Prompt 组装。日志页的上下文清除操作会清空会话消息。 | 按当前会话装配历史。每个 App 会话有独立的检查点和历史摘要。 | 在完整轮次建点，回退会删除该会话内检查点之后的消息和检查点，以及覆盖被删内容的摘要。 | 压缩保留原文。HistoryRead 读取当前会话仍保留的记录。长期记忆在重构完成后另议。 |
| D09 | F030–F034、F037 | QQ 已有语音，App 有生成与试听但缺录音及消息播放。旧版另有 Sherpa ONNX 端侧识别和合成。 | 已确认通过插件保留原有云端 STT/TTS，新增 MiMo TTS，端侧引擎及模型资产本轮暂缓。App 聊天录音与播放仍待定。 | 云端语音插件负责识别与合成。应用保留试听与语音交付流程，QQ 插件负责 QQ 消息投递。 | 本轮暂缺端侧离线识别和合成。使用云端模型的 App 录音与播放可独立取舍。 |
| D10 | F035–F036 | 旧版从应用内选择参考音频和服务，向百炼 Qwen 或 MiniMax 提交克隆请求，成功后保存音色 ID 与服务和模型的绑定。 | 已确认通过插件保留云端音色克隆，由应用内发起并简化操作入口。 | 把参考音频导入、选择服务、提交克隆、保存音色和后续选用连成一个流程。插件向云端服务提交克隆请求。 | 保留应用内新建与使用克隆音色的体验。服务和模型适用范围以支持克隆的提供方为准。 |
| D11 | F045–F047 | 旧版有手动任务页和对话管理入口，也能指定投递目标。 | 已确认由独立的定时任务插件提供。T02 任务仅在 App 主会话创建和使用，到期由插件发起执行，复用宿主 Agent；结果归入主会话并发送到所有已接入且可投递的平台。 | 主会话 Agent Create 直接保存并保留可打开详情的任务卡片；Update、Pause、Resume、Delete 与 RunNow 仍需确认。自动到期提示词进入模型但不显示用户气泡，手动立即运行在主会话显示。 | 对话与编辑面板操作同一任务。默认开启的时间感知为 Agent 使用定时任务工具提供时间及时区。后续授权与确认规则见 [D11 补充](#d11-会话内定时任务)；后台触发精度按设备验收记录。 |
| D12 | F048–F049 | 旧版有围栏地图、规则、绑定、事件和动作代码。 | 已确认本轮暂缓地理围栏，重构完成后作为插件重新设计。 | 围栏的规则、触发行为及所需 API 留到具体插件设计时确定。 | 本轮暂缺围栏管理、位置事件触发及相关工具。 |
| D13 | F005、F013、F034–F035、F043、F052 | 多处可导入或管理文件。人格入口承担主要视觉展示，旧版有两套浏览和裁剪。 | 文件管理可保留各功能入口并汇总占用，或集中管理。人格页的双模式浏览、裁剪和展示形式单独取舍。 | 导入与编辑留在所属功能，统一占用分类。人格展示优先保留，具体交互留待视觉方案确定。 | 汇总占用可方便清理。统一文件操作需要区分用户素材与可重新下载的缓存。 |
| D14 | F008、F053–F055 | 旧版有分类和全量 ZIP、会话 JSON、可选密钥、旧格式导入和事件触发备份。 | 已确认无需兼容原 ElymBot 的备份格式与旧数据导入。新版备份内容及范围由新版决定。 | 等新版功能和数据边界明确后，再确定备份覆盖、导入恢复方式和自动备份需求。 | 新版以自己的数据范围定义备份能力。旧版覆盖清单保留为现状记录。 |
| D15 | F025、F042、F045、F051–F052、F056–F057 | 状态分散，应用更新、下载和缓存已有使用路径。 | 已确认选 A，集中汇总状态，保留原功能的操作入口、应用内更新以及下载进度与恢复。 | 汇总显示状态、失败及来源，用户可回到所属功能处理。 | 用户可以集中查看运行问题，并在原功能中启动、停止、重试或清理。 |
| D16 | F012–F014、F018–F019 | 多家模型能对话，部分只能走纯文本工具回退。旧版搜索有多服务 API 和网页聚合两条路径。 | 已确认删除现有 Web Search，后续单独接入 Tavily。哪些模型支持完整 Agent 工具调用仍待决定。 | 联网搜索以未来的 Tavily 接入为准。模型支持范围可按文本、视觉和工具调用能力决定。 | 旧版多搜索服务和网页兜底退出。Tavily 上线前暂缺这项内置联网搜索能力。 |

### D02 / D08 会话归属与检查点

- **主会话与人格专属会话。** 全局主会话固定存在，可切换人格并继续同一段历史。专属会话从所属人格入口创建和打开，创建时确定人格归属。QQ 接入后，手动绑定的本人私聊接续主会话。
- **外部会话自动隔离。** 所有 QQ 群聊和其他私聊按接收账号和 D07 规则分开保存，在原渠道正常交互，在 App 内只读。群聊消息保留来源和可见范围，回复回到触发它的渠道。
- **会话上下文与检查点。** 应用先确定会话，再按会话与渠道范围选取历史。生成结束后可在当前会话建点或回退。回退删除该点后的聊天内容、后续检查点及相交摘要。压缩保留原文，HistoryRead 可以读取当前会话仍保留的记录。 [Minimal Core 设计](../architecture/ElymBot-Minimal-Core设计.md)

### D11 会话内定时任务

T02 的原规则见上表。[T03 A06 与 A2-04](../work/archive/T03-会话运行可靠性与诊断/T03-会话运行可靠性与诊断-checklist.md) 将已授权的 App 主会话及绑定本人 QQ 私聊对话操作改为免二次确认，手动面板保留原有确认。本人 QQ 定时管理使用合成入站和发送句柄验证。真实登录和历史边界的现场证据见 [W04](../work/archive/T03-会话运行可靠性与诊断/feedback/W04-Stable-登录恢复-feedback.md)。当前行为见 [定时任务插件](../architecture/ElymBot-Minimal-Core设计.md#定时任务插件)。

App 主会话的任务面板提供任务标题、提示词、重复频率、间隔、重复结束条件，以及保存和暂停操作。主会话对话工具与面板编辑作用于同一个任务。一个主会话允许的任务数量和后台触发精度按后续设备验收确认。宿主复用 D08 的上下文装配规则。

### 可直接采用的内部优化

以下仅记录各项中可复用的内部处理。已有共用链路可继续沿用，具体实现留待后续。对应产品决策仍按上表处理。

- **D04 工具处理。** 沿用现有工具汇集链路，复用内置工具、新插件工具和 MCP 的通用调用与结果处理。保留能力的权限、可用范围和触发条件各自核对。独立 Skill 功能退出，工具管理入口是否合并仍待定。
- **D07 命令解析。** 可沿用 App 和 QQ 共有的命令解析，保留各平台权限、会话隔离及命令作用范围。模型实际使用的上下文与 Prompt 组装留到 D08 的 Minimal Core 专题讨论。
- **D09–D10 语音与文件处理。** 可复用已有的音频读取、解码和必要的格式转换，保持保留能力的音色、试听与平台发送行为。本轮保留原有云端引擎和应用内发起的云端音色克隆，加入 MiMo TTS，暂缓端侧。App 聊天录音与播放仍单独确认。
- **D11 计划任务。** 定时任务插件统一处理对话与编辑面板使用的任务记录、调度和运行记录。任务归属与投递以所属会话为准，后台触发精度仍待确认。
- **D13、D15 资源与诊断。** 可共用资源大小统计、进度格式化和状态读取逻辑。按 D15 汇总状态并保留原功能操作。清理目标和人格视觉交互按 D13 另行决定。
- **D14 数据导入恢复。** 备份覆盖与导入行为由新版确定。若新版提供多个备份入口，可复用文件校验与恢复处理。

### D06 QQ 首次使用资料核对

保留旧版作为对照，并记录文档能确认的安装或接入门槛。

- **旧版 Ubuntu/proot + NapCat + Linux QQ + OneBot。** 以现有 ElymBot APK 的首次使用为对照，重点记录用户反馈的下载与安装失败在哪一步出现。
- **Ubuntu/proot + Yogurt Linux ARM64 + Milky。** 上游提供 Linux ARM64 包。沿用容器的组合仍要验证手机端的下载、解包和启动，同时需要可用的签名服务。 [Yogurt 安装文档](https://acidify.ntqqrev.org/docs/yogurt/start)
- **Acidify Core 直接接入 Android APK。** 官方列出的库目标包含 Kotlin/JVM 和 Linux ARM64，未列出 Android 构建目标。直接接入有机会省去用户另行安装协议端，需先验证 Android 构建、登录、签名及实际收发。 [Acidify Kotlin 接入文档](https://acidify.ntqqrev.org/docs/core/kotlin)
- **LLBot 纯协议 + OneBot 11。** 官方说明纯协议模式可省掉 QQ 客户端，LLBot 仍需要运行。若部署在另一台设备，首次使用会多出配置地址、连通性及登录步骤。能否手机本机运行，以及授权和登录流程需要验证。 [LLBot 模式说明](https://luckylillia.com/guide/introduction)、[LLBot 安装文档](https://luckylillia.com/guide/choice_install)
- **Lagrange V2 + Lagrange.Milky。** 单独运行协议端。若使用上游签名服务，需要完成白名单申请、GPG 验证和绑定实际使用的 QQ 号，这些步骤应计入用户首次配置成本。 [Lagrange.Milky](https://github.com/LagrangeDev/Lagrange.Core#providing-web-service-to-bot-applications)、[签名申请指南](https://github.com/LagrangeDev/SignApiGuide#自助申请)

验证的比较起点为全新环境，终点为完成登录并收到第一条 QQ 回复。2026-11-08 的资料核对未连接 ADB 设备。2026-11-11 用户确认后续验证完成，采用优化后的 Ubuntu/proot + NapCat + Linux QQ + OneBot。候选清单保留为调研记录。
