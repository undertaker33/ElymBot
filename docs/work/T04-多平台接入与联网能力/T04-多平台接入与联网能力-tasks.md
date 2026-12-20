# T04-多平台接入与联网能力 Tasks

[任务书](T04-多平台接入与联网能力.md) · [Spec 与 P01](T04-多平台接入与联网能力-spec.md) · [Checklist](T04-多平台接入与联网能力-checklist.md) · [协作规则](../../rules/子代理协作规则.md)

## 分组与实施顺序

仅在用户授权实施后启动。编号为 T04 内的任务号，前置栏中两位数字均指同号任务。分组是职责分配，实际并行度取决于下表交接和写入范围。

**本包分工**

- 用户已通知 Gemini 额度恢复，按[常规分工](../../rules/子代理协作规则.md#模型分工)执行。后续如再遇额度不足，按[临时分工](../../rules/子代理协作规则.md#gemini-额度不足时)执行。
- 总控负责分派、协调、跟踪与汇总，Git 和工作树按仓库规则管理。单条或少量命令即可完成的同类事项先累计，再统一分派。所有编码交 Worker。进度查询、读取 Checklist 和用户明确指定的简单文档改动可由总控直接处理。
- ADB 由同一名[专职设备子代理](../../rules/子代理协作规则.md#模型分工)串行执行各轮设备操作，向总控回传证据。总控调度与汇总，其他 Worker 不自行操作 ADB。此职责独立于 Gemini 额度调整，与页面实施和排查代理分开。按[验证与交付](../../../AGENTS.md#验证与交付)在真机使用临时用户，模拟器使用当前用户，结束后恢复并清理。对外发送与发布按用户授权办理。

| 负责人及执行指令 | 任务顺序 | 前置与交接 |
| --- | --- | --- |
| [W01 契约与运行核心](prompt/W01-契约与运行核心-prompt.md) | 01 → 02 → 03 | 先交 01、02，再完成 03。首批契约交 W02–W08。 |
| [W02 独立打包与插件生命周期](prompt/W02-独立打包与插件生命周期-prompt.md) | 04 → 05 → 06 | 04 可先行，05 等 04，06 等 02。负责必要的 app/build.gradle.kts 构建装配，向 W06 和各平台交付按模块出包的用法。 |
| [W03 身份与托管规则](prompt/W03-身份与托管规则-prompt.md) | 07 → 08 → 09 | 07 等 02，08、09 用 07。先交策略输入和输出，再与 W04 接入。 |
| [W04 会话与投递](prompt/W04-会话与投递-prompt.md) | 10 → 11 → 12 → 13 | 10 在 02、06、07 后先交存储和 UI 操作定义，11–13 按条目接入上游规则与任务目标。 |
| [W05 工具授权与公开上下文](prompt/W05-工具授权与公开上下文-prompt.md) | 14 → 15 | 14 在 02、06、07 后，15 联用 03、10、14，交 W04、W07、W09。 |
| [W06 联网搜索（Web Search）](prompt/W06-联网插件-prompt.md) | 16 → 17 | 16 依赖 02、05，17 联用 06、14。W02 登记模块，W09 接配置。 |
| [W07 定时任务与监控](prompt/W07-定时任务与监控-prompt.md) | 18 → 19 → 20 | 18 在 02、05 后先交目标与运行事实，19、20 接入宿主、活跃实例与回执。 |
| [W08 后台运行与设备建议](prompt/W08-后台运行与设备建议-prompt.md) | 21 → 22 | 21 依赖 02、06、10，22 清理旧估算实现，建议表入口交 W09。 |
| [W09 通用界面与交互](prompt/W09-通用界面与交互-prompt.md) | 23 → 24 → 25 | 23–25 分别等真实状态和操作可用，在总控指定的页面工作树完成。 |
| [W10 集成与交付](prompt/W10-集成与交付-prompt.md) | 26 → 27 → 53 | 26、27 基座自测后逐轮集成 W11–W16。51 后准备汇总供 W17 核验，52 通过再关闭 53。 |
| [W11 NapCat QQ接入](prompt/W11-NapCat%20QQ接入-prompt.md) | 28 → 29 → 30 → 31 | 27 基座自测通过后启动探索。 |
| [W12 微信接入](prompt/W12-微信接入-prompt.md) | 32 → 33 → 34 → 35 | [微信先行验证](T04-多平台接入与联网能力.md#实施顺序与逐平台验收)涵盖登录、本人单聊图文收发与引用，按实测绘制配置原型。T04.31 保持待验。 |
| [W13 Telegram接入](prompt/W13-Telegram接入-prompt.md) | 36 → 37 → 38 → 39 | 用户明确通过上一轮验收（T04.35，微信）后才能探索。 |
| [W14 QQ 官方机器人接入](prompt/W14-QQ%20官方机器人接入-prompt.md) | 40 → 41 → 42 → 43 | 用户明确通过上一轮验收（T04.39，Telegram）后才能探索。 |
| [W15 小黑盒接入](prompt/W15-小黑盒接入-prompt.md) | 44 → 45 → 46 → 47 | 用户明确通过上一轮验收（T04.43，QQ 官方机器人）后才能探索。 |
| [W16 B 站接入](prompt/W16-B%20站接入-prompt.md) | 48 → 49 → 50 → 51 | 用户明确通过上一轮验收（T04.47，小黑盒）后才能探索。 |
| [W18 权限中心与三插件配置增补](prompt/W18-权限中心与三插件配置-prompt.md) | 54 → 55 | 组织 W05、W06、W07 运行时和 W09 页面交接，W10 在 56 集成。 |
| [W17 独立包级审核](prompt/W17-独立包级审核-prompt.md) | 52 | 51 通过且 W10 备齐整包候选与证据后只读审核，返工后复核。 |

### 共享文件与接线

- **首批交接**　W01 与 W02 可并行。01、02 先给出最小可编译接口和行为测试，04、05 同批切换脚本和调用方。保留仓库已有模块可构建，在首个平台开始前不接入其新协议。W02 在相应模块实际加入时串行修改构建注册，禁止预建空壳。
- **接线顺序**　W04 先交 10 的数据和 UI 操作定义。W07 先交 18 的显式目标与状态，W04 在 12 接线，W07 再用真实回执完成 19、20。W03 交判定，W04 负责持久化与调用。W05 交授权结果，W04 负责注入运行入口。W08 提供通知目标，W09 负责导航。实现可用本职责的测试替身验证，正式接入与基座自测必须走生产路径。
- **文件归属**　`core/` 在下表指 `core/src/main/kotlin/com/elymbot/core/`，`app/` 指 `app/src/main/kotlin/com/elymbot/android/`。文件按 Kotlin 类型或文件主名定位。各自包括同职责的单元及仪器测试。跨职责接口由唯一文件负责人修改并交接。分派、审核与设备职责按[本包分工](#分组与实施顺序)执行。W10 负责集成、Git、工作树与 Checklist，设备操作交专职设备子代理。多个负责人不得同时修改同一文件。
- **逐轮交付**　27 通过即启动 28。31、35、39、43、47、51 是六个单独的用户结论。除[微信先行验证](T04-多平台接入与联网能力.md#实施顺序与逐平台验收)外，未通过时禁止下一轮探索、建模块或开发。后续平台先跑通真实链路，再画高保真配置原型，最后开发。各平台负责人提交模块、测试、能力表和主反馈，W10 组织出包、调度专职设备代理实测并汇总交付。专用页面在所属插件范围独立交接，通用页交 W09。若需改公共能力，由原文件负责人在本轮修正并回归已验路径。
- **收尾**　W10 随轮维护交付说明、使用入口和回归结果，在 52 前备齐待审核文档与制品。W17 只读复核。W10 登记结论及复验，53 收口。工作包结项不自动授权 PR、合并、发布或归档。

| 负责人 | 独占写入范围 |
| --- | --- |
| W01 | `core/contract` 中消息、平台、插件、工具、回复、历史、执行与定时契约，`core/context`、`core/agent`、`core/tool` 的通用实现。 |
| W02 | 根 `build.gradle.kts`、`settings.gradle.kts`、`gradle/` 构建约定与版本目录、旧 `scripts/package-plugin.ps1`、必要的通用打包函数、现有 qq 和 scheduled-tasks 的独立脚本与两个模块首次拆分所需的构建修改、`app/build.gradle.kts` 的必要构建装配、`app/runtime/pluginpackage` 及发布规则中的出包入口。 |
| W03 | `app/session` 的 PlatformAccountGate、QqOwnerBindingAccess、QqHistoryScopeResolver、QqObservedCandidateScope、QqPlatformSettingsProjection 和新增通用准入、托管规则文件。 |
| W04 | `app/session` 的 ElymBotSessionService、AppPlatformRuntimeHost、AppReplyTargetSnapshotProvider、RoomReplySubmitter、ExternalConversationTimeline、平台队列及媒体桥，`app/data` 的会话、平台、历史、投递、Room 总库与仓储，ElymBotApplication、ElymBotUiService。 |
| W05 | `app/session/AppToolAccessPolicy.kt`、AuthorizedHistoryImages，`app/data` 的 AppToolPermissionMatrix、AppToolPermissionStore、AppMainWorkspaceAccess、只读根与 ToolResultFileStore。 |
| W06 | 新 `plugins/web-search/` 的构建、脚本、资源、认证、读取、服务适配、Tool 与测试。 |
| W07 | `plugins/scheduled-tasks/` 实现与构建，`app/session` 的 ScheduledTaskHost、ScheduledTaskSystemScheduler 和 `app/data/ScheduledTaskRunStorage.kt`。05 交接后接管模块构建和独立脚本。 |
| W08 | `app/runtime/background`、`app/diagnostics`、`app/session` 中 PlatformProcessRestart、PlatformBatchActions、PlatformLaunchSelection、AppPlatformNetworkRecoveryEvents，以及旧设备估算与偏好实现的清理。 |
| W09 | `app/ui` 除 ElymBotUiService 外与本包相关页面、MainActivity 导航和 `app/src/main/res/values*/` 对应资源。 |
| W10 | 总控负责 Git、工作树、制品与验收记录、README、docs 产品与架构、状态、工作记录和更新说明，分派并汇总编码工作。ADB 由专职设备子代理执行。 |
| W11 | `plugins/qq/` 的协议、认证、事件、媒体、工具、构建、测试、专用资源和独立脚本。05 已交脚本，本轮接管该模块。专用页面按界面分工在该模块内独占交接。 |
| W12 | `plugins/wechat/` 的协议、认证、事件、媒体、工具、构建、测试、专用资源和独立脚本。模块从本轮开始建立，W02 负责登记。专用页面按界面分工在该模块内独占交接。 |
| W13 | `plugins/telegram/` 的协议、认证、事件、媒体、工具、构建、测试、专用资源和独立脚本。模块从本轮开始建立，W02 负责登记。专用页面按界面分工在该模块内独占交接。 |
| W14 | `plugins/qq-official/` 的协议、认证、事件、媒体、工具、构建、测试、专用资源和独立脚本。模块从本轮开始建立，W02 负责登记。专用页面按界面分工在该模块内独占交接。 |
| W15 | `plugins/heybox/` 的协议、认证、事件、媒体、工具、构建、测试、专用资源和独立脚本。模块从本轮开始建立，W02 负责登记。专用页面按界面分工在该模块内独占交接。 |
| W16 | `plugins/bilibili/` 的协议、认证、事件、媒体、工具、构建、测试、专用资源和独立脚本。模块从本轮开始建立，W02 负责登记。专用页面按界面分工在该模块内独占交接。 |
| W17 | 只读核对整合版本、独立制品、差异、测试、交付文档和各轮记录。不得改文件、执行 Git 写操作或操作设备。 |

### 接口交接与拒绝条件

| 提供方 → 使用方 | 交接内容 | 必须拒绝或保留待核实的情形 |
| --- | --- | --- |
| W01、W02 → 宿主和插件 | 沿用 PluginHandle、ToolInstallationIdentity 和注册来源，区分本次安装、运行实例、账号与具体动作能力。 | 失效句柄、缺失能力、身份未证实、重装后仅插件名相同。 |
| 平台 → W03、W04 | 消息来源及场景、稳定发送者、内容或会话范围、消息及父子关系、回传依据、实时或历史标志。W04 保存原始有序段、回复位置与宿主判定。 | 假提及、补拉触发、同名冒认、回传无法区分时取得主人权限。 |
| W03、W04 → W01、W05 | 当前执行与发起者、会话范围、账号绑定、公开模式及允许的材料。待执行前按新授权再核实。 | 仅因属于主会话就读取私有材料，普通开关扩大来源上限，重试复用已失效授权。 |
| W04、W07 ↔ 平台 | 任务、内容和动作标识，指定账号、来源和动态目标约束，已送达、失败或未知及可核查回执。 | 换号代发、目标不符、工具已发又由 reply 重发。未知先核查，无法查实时保留未知。 |
| W04、W06–W08 → W09 | 状态、缺失依赖、脱敏配置及可用操作由宿主交接，界面显示真实结果。 | 通过 UI 直接访问凭据、猜测可用能力、将入队或空调度时间显示为完成。 |

### 跨轮验证

| 就绪条件 | 本轮必须补齐的证据 |
| --- | --- |
| 首个平台可用 | 在 NapCat QQ 上复验基座的签名安装、授权、代回复、监控依赖与无指定目标提醒。实际工具结果与合成结果分开。 |
| 第二个平台可用 | 两个平台同时在线，核对多个本人入口、不同账号人格、单主队列、任一停用和原路回复。以后每轮都回归受影响部分。 |
| 两种 QQ 就绪 | 分别实测相同来源编号、异账号、异工具、异回执和独立启停。 |
| 首个具备社区能力的平台可用 | 核对真实提及、同人续问、第三人接楼、本人公开两种模式及授权收紧。若前一轮已有对应能力，当轮即验。 |
| B 站可用 | 以 App、B 站、QQ 三入口补齐视频与回复，连同 A13、A19–A21 和其余跨平台场景同轮交付。 |

### P01 独立打包

每一行都是独立 PowerShell 入口，路径以仓库为根。新增模块标识为拆包时约定的目录名，不代表外部账号类型或接入方案已选定。发行版号、签名材料和频道按[发布与签名规则](../../rules/发布与签名规则.md)执行。

| 插件 | 自有脚本 | 首次交接和验包 |
| --- | --- | --- |
| 定时任务 | `plugins/scheduled-tasks/package-plugin.ps1` | W02 拆出，W07 接管，05、18、26 |
| 联网搜索 | `plugins/web-search/package-plugin.ps1` | W06 创建，16、17、26 |
| NapCat QQ | `plugins/qq/package-plugin.ps1` | W02 在 05 拆出，W11 接管，29、30 |
| 微信 | `plugins/wechat/package-plugin.ps1` | W12 创建，33、34 |
| Telegram | `plugins/telegram/package-plugin.ps1` | W13 创建，37、38 |
| QQ 官方机器人 | `plugins/qq-official/package-plugin.ps1` | W14 创建，41、42 |
| 小黑盒 | `plugins/heybox/package-plugin.ps1` | W15 创建，45、46 |
| B 站 | `plugins/bilibili/package-plugin.ps1` | W16 创建，49、50 |

独立执行时，模块自身声明插件 ID、入口类、所需 ABI、专用依赖和资源校验。共同函数只做无平台分支的构建辅助、签名、归档和验签。禁止从插件脚本调用另一个插件的打包脚本。QQ 的 rootfs 不得成为其他插件的构建输入。每次登记调用方法、模块任务图、实际制品身份、签名和资源检查，绝不记录密钥或个人路径。

## 实施任务

每项到其列出的验收条件满足为止。涉及正式界面、签名插件或用户确认的验证不能用 JVM 替代。测试类为回归入口，按条目增加缺失的正反用例。

### T04.01 通用消息与目标

W01 · 前置 用户授权实施 · [验收 A03](T04-多平台接入与联网能力-checklist.md#t0401-通用消息与目标)

- 负责 MessageContracts、PlatformPluginContracts。
- 在原路由、引用和五类段上补齐提及、表情、链接、卡片、位置、转发和未知段。表达私群、频道、内容、讨论串及根评、父评、资源作用域。
- 参考与验证入口为 CoreContractsTest。

### T04.02 插件能力与任务接口

W01 · 前置 01 · [验收 A01 A03 A12 A15](T04-多平台接入与联网能力-checklist.md#t0402-插件能力与任务接口)

- 负责 PluginContracts、PlatformPluginContracts、ToolContracts、ScheduledTaskContracts、ReplyContracts。
- 对接按场景收发、历史、监控、人工识别、账号类型与工具声明。交付来源、授权目标、动作结果、任务状态及受限配置的最小公共接口。
- 参考与验证入口为 PluginContractsTest、ToolRegistryTest。

### T04.03 公开轮的上下文编译

W01 · 前置 02 · [验收 A05 A09](T04-多平台接入与联网能力-checklist.md#t0403-公开轮的上下文编译)

- 负责 ContextCompiler、ReActAgentRuntime、HistoryReadToolSource、ToolResultReadToolSource。
- 让宿主限定的可用材料贯穿首请求、压缩、补读、问答、恢复和重试。保留顺序调用、逐项结果、取消与执行上限。
- 参考与验证入口为 ContextCompilerTest、ReActAgentRuntimeTest。

### T04.04 按模块独立构建与封包

W02 · 前置 用户授权实施 · [验收 P01 A01](T04-多平台接入与联网能力-checklist.md#t0404-按模块独立构建与封包)

- 负责 根 build.gradle.kts、settings.gradle.kts、scripts/package-plugin.ps1、发布与签名规则。按模块实际接入时，负责必要的 app/build.gradle.kts 构建装配。
- 把 DEX 目标落到所属插件模块，取消根级插件名枚举和全局选插件参数。抽出无插件判断的必要共用函数。与 05 一起切换调用方、移除统一入口，保持验签链。
- 参考与验证入口为 根 packagePluginDex、PluginPackageStagerTest。

### T04.05 现有两款插件脚本分拆

W02 · 前置 04 同批切换 · [验收 P01 A01 A18](T04-多平台接入与联网能力-checklist.md#t0405-现有两款插件脚本分拆)

- 负责 plugins/qq/package-plugin.ps1、plugins/scheduled-tasks/package-plugin.ps1、各模块 build.gradle.kts。
- 分别固化入口、资源要求和模块目标，按发布规则保留版本、签名输入及离线模式。只有 QQ 接收并校验专属 rootfs。当前只拆构建，协议适配留到 QQ 轮。
- 参考与验证入口为 QqRuntimeAssets、发布与签名规则、create-official-plugin-directory.ps1。

### T04.06 实例失效与升级隔离

W02 · 前置 02 · [验收 A01 A15 A18](T04-多平台接入与联网能力-checklist.md#t0406-实例失效与升级隔离)

- 负责 PluginRuntimeLoader、PluginRuntimeManager、PluginPackageStager、OfficialPluginDistributionConfiguration。
- 区分同次安装与运行句柄，替换、退出、停用及卸载及时撤销。核对安装、恢复、更新与旧宿主协议的拒绝路径，清理被替代的兼容测试。
- 参考与验证入口为 PluginPackageStagerTest、ActiveLegacyQqPluginCompatibilityTest。

### T04.07 账号类型与主人核验

W03 · 前置 02 · [验收 A04 A05 A06 A15](T04-多平台接入与联网能力-checklist.md#t0407-账号类型与主人核验)

- 负责 PlatformAccountGate、QqOwnerBindingAccess、QqPlatformSettingsProjection。
- 建立账号类型、稳定登录身份、主人绑定与群管理员的独立判定。按后续用户增补覆盖首次选型默认配置、后续单次切换确认、保留自设规则、公开上下文收紧、换号撤权与账号人格选择。
- 参考与验证入口为 QqPlatformSettingsProjectionTest、ScheduledTaskRoutePolicyTest。

### T04.08 私群和社区触发规则

W03 · 前置 07 · [验收 A07 A08](T04-多平台接入与联网能力-checklist.md#t0408-私群和社区触发规则)

- 负责 QqHistoryScopeResolver、QqObservedCandidateScope、场景准入规则。
- 分用户、私聊、群、群成员和社区白名单。判定触发、仅背景或拒绝。保留群唤醒、公共历史与补拉边界。社区续问逐次核验作者、内容、父评和被回复者。
- 参考与验证入口为 QqHistoryScopeResolverTest、QqHistoryRecoveryPolicyTest。

### T04.09 托管计时和人工接管

W03 · 前置 07、08 · [验收 A06 A10 A16](T04-多平台接入与联网能力-checklist.md#t0409-托管计时和人工接管)

- 负责 会话托管判定与暂停期限，向 W04 交接持久化事实。
- QQ 共享和 Bot 专属均使用自动回复开关及始终回复、指定时段、等待后回复三个模式。关闭保留模式参数，按会话保留首条时间与暂停截止。区分共享、专属、App 人工和自身回传，发送前可重查。其他平台按各自已确认规则执行。
- 参考与验证入口为 PlatformAccountGate、新增可控时钟测试。

### T04.10 安装身份与会话归属

W04 · 前置 02、07，接 06 的安装事实 · [验收 A04 A05 A18](T04-多平台接入与联网能力-checklist.md#t0410-安装身份与会话归属)

- 负责 PlatformStorage、ElymBotDatabase、SessionStorage、ElymBotSessionService、ElymBotUiService。
- 先交接存储和操作契约，再替换仅 QQ 的准入。核对绑定、去重键、专属人格初值和历史作用域。只调整必要 App 结构，隔离旧绑定。
- 参考与验证入口为 AppSessionIntegrationTest、ElymBotStorageTest。

### T04.11 排队与发起者控制

W04 · 前置 08–10 · [验收 A04 A05 A07 A08 A10](T04-多平台接入与联网能力-checklist.md#t0411-排队与发起者控制)

- 负责 ElymBotSessionService、QqGroupExecutionQueue、SessionContinuationStorage、JsonlSessionHistoryStore。
- 接入等候、问答、取消、转向、限流和接管。明确公开与私人批次、历史补拉和已送达片段。重启保持暂停与去重。
- 参考与验证入口为 AppTurnControlIntegrationTest、QqGroupQueueHostIntegrationTest。

### T04.12 回复目标与外发恢复

W04 · 前置 10、11、14、18 的显式目标 · [验收 A04 A13 A16](T04-多平台接入与联网能力-checklist.md#t0412-回复目标与外发恢复)

- 负责 AppReplyTargetSnapshotProvider、RoomReplySubmitter、ReplyDeliveryStorage、ElymBotApplication 的宿主装配。
- 移除定时默认追加 QQ。固定原账号、位置和讨论串，复查多段、重试和恢复目标。主动动作与 reply 区分，外发结果未知先查证。
- 参考与验证入口为 ReplyHostIntegrationTest、OutboundRestartConsistencyTest。

### T04.13 人工代回复闭环

W04 · 前置 09、12 · [验收 A06 A10 A16](T04-多平台接入与联网能力-checklist.md#t0413-人工代回复闭环)

- 负责 ElymBotSessionService、ExternalConversationTimeline、ElymBotUiService、持久回执。
- 专属会话只开放有目标的人工发送。主会话从具体消息带出一次性目标，人工接管影响未发片段。核对平台送达与回传，其他只读限制不变。
- 参考与验证入口为 ExternalConversationTimelineTest、RoomReplySubmitterTest。

### T04.14 发现与执行双重授权

W05 · 前置 02、06、07 · [验收 A01 A09 A15](T04-多平台接入与联网能力-checklist.md#t0414-发现与执行双重授权)

- 负责 AppToolAccessPolicy、AppToolPermissionMatrix、AppToolPermissionStore。
- 把 QQ 来源特判替换为宿主认证的来源、工具、动作、目标和账号约束。发现与执行复核，区分一般公开读取、账号私有读取和主动外发。
- 参考与验证入口为 ToolPermissionSourceTest、ToolPermissionHostIntegrationTest。

### T04.15 私有材料与工作区隔离

W05 · 前置 03、10、14 · [验收 A09](T04-多平台接入与联网能力-checklist.md#t0415-私有材料与工作区隔离)

- 负责 AppMainWorkspaceAccess、AppReadOnlyTextFileRootResolver、AuthorizedHistoryImages、ToolResultFileStore。
- 联用 W04 的当轮核验限制工作区、附件、摘要、检查点、历史和旧产物读取，覆盖重试和收紧授权。
- 参考与验证入口为 FileToolSessionServiceIntegrationTest、ToolResultRestoreIntegrationTest。

### T04.16 设备网页读取

W06 · 前置 02、05 · [验收 P01 A01 A11](T04-多平台接入与联网能力-checklist.md#t0416-设备网页读取)

- 负责 plugins/web-search 模块、web_fetch 与独立 package-plugin.ps1。
- 指定网址优先设备 HTTP 读取和本地正文提取。限制公开目标、重定向、时间与体积，返回来源、定位与状态，长文本按需回读。
- 参考与验证入口为 NetworkSecurityPolicyTest、ToolResultMaterializerTest、受控响应测试。

### T04.17 搜索与云端提取

W06 · 前置 06、14、16 · [验收 A01 A09 A11](T04-多平台接入与联网能力-checklist.md#t0417-搜索与云端提取)

- 负责 plugins/web-search 的认证、Search 与 Extract 适配、配置状态。
- 共用用户 Tavily Key，分别授权 web_search、web_extract。区分摘要、全文及部分成功，Agent 依据 ToolQuery 决定下一步。
- 参考与验证入口为 Spec 中两份服务文档、授权测试及真实公开 URL。

### T04.18 任务状态与明确目标

W07 · 前置 02、05 · [验收 P01 A14 A15](T04-多平台接入与联网能力-checklist.md#t0418-任务状态与明确目标)

- 负责 ScheduledTasksPluginHandleImpl、TaskModels、FileScheduledTaskRepository、ScheduledTaskHost。
- 存四态、完成时间与原因、运行结果、动作和显式外发目标。保留时间感知、原发起者、请求去重、修订冲突与确认规则。整理独立脚本调用。
- 参考与验证入口为 ScheduledTasksHandleTest、ScheduledTaskOwnerAuthorizationTest。

### T04.19 事件与轮询监控

W07 · 前置 06、12、14、18 · [验收 A12 A13 A15 A16](T04-多平台接入与联网能力-checklist.md#t0419-事件与轮询监控)

- 负责 ScheduledTaskScheduler、ScheduledTaskSystemScheduler、ScheduledTaskRunStorage、ScheduledTaskHost。
- 建立初始游标，区分下次和每次，可靠事件与计划查询共享去重。限定作者与动态目标，逐内容、动作、运行和回执持久化。
- 参考与验证入口为 ScheduledTaskSchedulerTest、ScheduledTaskHostIntegrationTest、ScheduledTaskNaturalWakeTest。

### T04.20 终止、复启与依赖恢复

W07 · 前置 18、19 · [验收 A14 A15](T04-多平台接入与联网能力-checklist.md#t0420-终止复启与依赖恢复)

- 负责 ScheduleCalculator、TaskDraftValidator、定时仓储与宿主恢复入口。
- 落实第 8 节六类规则。依赖停用、撤权、换号或重装阻止动作，恢复逐项复查。运行结果与终止判据分别记录。
- 参考与验证入口为 ScheduleCalculatorTest、FileScheduledTaskRepositoryTest、ScheduledTaskRoutePolicyTest。

### T04.21 前台、通知与诊断隔离

W08 · 前置 02、06，联用 10 · [验收 A01 A16 A17](T04-多平台接入与联网能力-checklist.md#t0421-前台通知与诊断隔离)

- 负责 PlatformForegroundRuntime、PlatformProcessRestart、通知路由与 AndroidDiagnosticService。
- 逐实例处理前台、网络恢复、显式退出和通知。异常、资源不足与失败可定位，敏感载荷不过诊断导出。
- 参考与验证入口为 PlatformProcessRestartTest、PlatformForegroundRuntimeTest、PlatformNotificationActivityRouteTest。

### T04.22 设备并发建议

W08 · 前置 02，联用 21 的状态 · [验收 A17](T04-多平台接入与联网能力-checklist.md#t0422-设备并发建议)

- 按 2026-12-17 增补清理设备档位计算、权重、并发预算及其不可达的偏好、状态与测试。保留平台启停意图和实际状态。
- 向 W09 交接静态性能建议表的清理边界。表格列为处理器型号、内存容量和建议同时开启的平台数，不读取、估算、调节或限制实际性能。
- 参考与验证入口为 PlatformLaunchSelectionTest、PlatformBatchActionsTest，以及旧估算引用与调用链检查。保留启停和状态回归。

### T04.23 平台配置和权限入口

W09 · 前置 06–09、14、16、17、22，W04 可用状态 · [验收 A01 A06 A09 A10 A11 A17](T04-多平台接入与联网能力-checklist.md#t0423-平台配置和权限入口)

- 负责 ElymBotPlatforms、ElymBotPlugins、ToolPermissionsPage、QqPolicyEditor、QqDirectoryPicker、配置页。
- 按真实能力呈现登录前选型、主人、人格、启停、白名单、托管、公开模式及各工具配置和独立授权。保留单类型展示与受限反馈。
- 平台页右上角提供三列表格，列为处理器型号、内存容量和建议同时开启的平台数，移除旧预算编辑入口。NapCat QQ 启动和重连使用同一张加载卡，首帧显示「正在启动 QQ 服务」和进度条。收到真实百分比后原位更新，卡片可取消，不出现空白前置加载或伪造百分比。与 W11 核对 QQ 实际状态。
- 参考与验证入口为 原型账号、授权与插件入口，PlatformUiLogicTest、ToolPermissionsPageTest，以及三列表格和 QQ 加载卡的正式入口操作。
- 按 2026-12-18 增补，QQ 托管提供当前账号的「暂停托管」按钮，核对时长选择、确认立即生效、截止时间、立即恢复和重启后的到期恢复。核对暂停范围及不补答旧消息。
- 按 2026-12-20 增补，主人账号在本机直接输入并一次绑定或更换。移除绑定专用的私聊候选、观察依赖和二次确认，保留白名单、管理员和真实消息来源判断。
- 按后续用户增补，QQ 类型仅含共享与 Bot 专属。首次点选应用该类型默认配置并进入登录，后续切换单次确认，取消不变，确认保留白名单、消息规则和托管等配置，提示完整公开上下文收紧。移除保存及应用新类型默认值按钮。两类托管共用自动回复开关和三个互斥模式，关闭收起并保留参数，修改立即生效。保留独立账号暂停与单会话控制。

### T04.24 消息身份和代回复交互

W09 · 前置 13、21 · [验收 A03 A04 A06 A16 A17](T04-多平台接入与联网能力-checklist.md#t0424-消息身份和代回复交互)

- 负责 ElymBotChat、ChatComposer、ChatMessages、ChatStatusReceipt、PersonaSessions、MainActivity。
- 从对应会话和主会话选中消息进入人工回复，显示平台账号、对象与评论位置。接通接管、状态与通知跳转。
- 参考与验证入口为 ChatStatusReceiptUiTest、ChatCombinationHostUiTest、NavigationTransitionTest。

### T04.25 任务四态与监控操作

W09 · 前置 18–20，W04 可用状态 · [验收 A12 A14 A15 A17](T04-多平台接入与联网能力-checklist.md#t0425-任务四态与监控操作)

- 负责 ElymBotScheduledTasks、ScheduledTaskEditor、聊天任务卡和 FAQ 资源。
- 在原面板、筛选、编辑、卡片、详情映射相同四态。展示监控条件、账号、动作、位置、结束条件、运行结果、缺失依赖及恢复操作。
- 参考与验证入口为 ScheduledTaskChatCardTest、ScheduledTasksAvailabilityTest、任务页仪器测试。

### T04.26 基座入口和制品集成

W10 · 前置 01–25 完成并互查 · [验收 P01 A01 A11 A14 A18](T04-多平台接入与联网能力-checklist.md#t0426-基座入口和制品集成)

- 核对 App 正式入口、依赖图、APK、联网及定时插件、既有出包路径。必要的 App 构建装配交 W02，宿主装配交 W04，其他代码变更交原文件负责人。
- 核实生产装配、离线 Wrapper 测试、签名独立装卸、授权和故障路径。汇总 P01 首批证据，被替代入口和旧测试交原文件负责人清理。
- 参考与验证入口为 README 构建与测试、发布与签名规则、AppSessionIntegrationTest。

### T04.27 基座自测放行

W10 · 前置 26 · [验收 A03 A04 A05 A06 A07 A08 A09 A10 A12 A15 A16 A17](T04-多平台接入与联网能力-checklist.md#t0427-基座自测放行)

- 汇总基座集成记录、测试源与跨职责反馈，测试代码变更交对应 Worker。
- 用非平台专属测试源覆盖跨模块行为，不预建后续平台。明确受控证据的边界，已确认缺陷修复复验。
- 参考与验证入口为 正式 App 与插件入口、各职责 Feedback。

### T04.28 NapCat QQ接口核实

W11 · 前置 27 基座自测通过 · [验收 A02](T04-多平台接入与联网能力-checklist.md#t0428-napcat-qq接口核实)

- 负责 NapCat QQ当轮能力表与主反馈，先核对真实接口。
- 核对单账号登录与退出、掉线恢复、好友私聊、群聊真实提及、QQ 客户端发言识别限制与自身回传、分享卡片、目录查询和媒体。按 2026-12-18 增补核对 OneBot 标记限制、账号定时暂停与回声去重。
- 参考与验证入口为 既有 QqPluginEntrypoint、OneBotMessageParser、QqOneBotInboundAdapter、QqOneBotHistory 与运行附件。

### T04.29 NapCat QQ接入与独立打包

W11 · 前置 28 的已核实能力 · [验收 P01 A01 A02 A03](T04-多平台接入与联网能力-checklist.md#t0429-napcat-qq接入与独立打包)

- 负责 plugins/qq/、模块 package-plugin.ps1 与对应测试。
- 迁入公共契约，保留 QQ 唤醒和白名单、历史补拉、图片、分段回执与登录恢复。将好友、群成员、发送、分享解析和可用资源读取接成专属 Tool，复用 05 的脚本。
- 参考与验证入口为 01–06、28 的接口证据。

### T04.30 NapCat QQ联验与交付

W11 · 前置 29，W10 集成与作者互查 · [验收 A01 A02 A03 A04 A05 A06 A07 A09 A10 A11 A14 A15 A16 A17 A18](T04-多平台接入与联网能力-checklist.md#t0430-napcat-qq联验与交付)

- 负责 NapCat QQ插件与测试、当轮交付材料及已验入口回归。
- 从安装到正式收发、重连、停止、显式退出，检查工具随登录和装卸变化。核对启动首帧的状态文案和进度条、真实百分比原位更新、重连和取消均使用 T04.23 的单张加载卡。同步验证本轮已具备依赖的跨平台场景。交付可安装组合。
- 参考与验证入口为 28 能力表、29 制品及原文适用场景。

### T04.31 NapCat QQ用户验收

W11 · 前置 30 交付 · [验收 A02](T04-多平台接入与联网能力-checklist.md#t0431-napcat-qq用户验收)

- 负责 本轮主反馈的用户结论与复验记录。
- W10 记录用户对本版的明确结论。未通过时由原负责人修复、重交和复验。微信仅按[用户增补](T04-多平台接入与联网能力.md#实施顺序与逐平台验收)先行验证。
- 参考与验证入口为 30 的验收组合与适用场景。

### T04.32 微信接口核实

W12 · 前置 31 通过或用户另行放行，仅[微信先行验证](T04-多平台接入与联网能力.md#实施顺序与逐平台验收)已获特许 · [验收 A02](T04-多平台接入与联网能力-checklist.md#t0432-微信接口核实)

- 负责 微信当轮能力表与主反馈，先核对真实接口。
- 实查微信 ClawBot 本人单聊，按[图文范围](T04-多平台接入与联网能力.md#微信-clawbot-图文范围)分别记录文字和图片收发、入站引用解析、出站引用显示、消息回传与重连限制。无关用户、群聊和缺失回复上下文不得成为投递目标。
- 参考与验证入口为 第 6 节微信行、当轮核实的账号与接入方式。

### T04.33 微信接入与独立打包

W12 · 前置 32 的已核实能力 · [验收 P01 A01 A02 A03](T04-多平台接入与联网能力-checklist.md#t0433-微信接入与独立打包)

- 负责 plugins/wechat/、模块 package-plugin.ps1 与对应测试。
- 只接收扫码者在 ClawBot 中发送的消息。按[最新决定](T04-多平台接入与联网能力.md#2026-12-20-用户增补--clawbot-自动回复)验证图文输入、引用、自动文字回复及越权拒绝，移除手动发送链路，不增加微信专属工具。按账号与会话隔离被引消息和图片，覆盖引用缺失、图片不可用和发送结果未知。文件、语音及视频列入[后续待办](../../重构待办清单.md#微信-clawbot-后续待办)。
- 参考与验证入口为 01–06、32 的接口证据。

### T04.34 微信联验与交付

W12 · 前置 33，W10 集成与作者互查 · [验收 A01 A02 A03 A04 A05 A06 A07 A09 A10 A15 A16 A17 A18](T04-多平台接入与联网能力-checklist.md#t0434-微信联验与交付)

- 负责 微信插件与测试、当轮交付材料及已验入口回归。
- 从安装到正式收发、重连、停止、显式退出，检查工具随登录和装卸变化。同步验证本轮已具备依赖的跨平台场景。交付可安装组合。
- 参考与验证入口为 32 能力表、33 制品及原文适用场景。

### T04.35 微信用户验收

W12 · 前置 34 交付 · [验收 A02](T04-多平台接入与联网能力-checklist.md#t0435-微信用户验收)

- 负责 本轮主反馈的用户结论与复验记录。
- W10 记录用户对本版的明确结论。未通过留在本轮，原负责人修复、重交和复验。通过后才可启动下一轮探索。
- 参考与验证入口为 34 的验收组合与适用场景。

### T04.36 Telegram接口核实

W13 · 前置 35 微信 用户明确通过 · [验收 A02](T04-多平台接入与联网能力-checklist.md#t0436-telegram接口核实)

- 负责 Telegram当轮能力表与主反馈，先核对真实接口。
- 实查账号身份、私聊、群权限、可见提及、频道可读性、话题定位、文件与回传。
- 参考与验证入口为 第 6 节 Telegram 行、当轮账号与群权限证据。

### T04.37 Telegram接入与独立打包

W13 · 前置 36 的已核实能力 · [验收 P01 A01 A02 A03](T04-多平台接入与联网能力-checklist.md#t0437-telegram接入与独立打包)

- 负责 plugins/telegram/、模块 package-plugin.ps1 与对应测试。
- 按已验证身份接入私聊、群、提及、可用频道读取、消息和文件工具，保留原话题与文件作用域。
- 参考与验证入口为 01–06、36 的接口证据。

### T04.38 Telegram联验与交付

W13 · 前置 37，W10 集成与作者互查 · [验收 A01 A02 A03 A04 A05 A06 A07 A09 A10 A15 A16 A17 A18](T04-多平台接入与联网能力-checklist.md#t0438-telegram联验与交付)

- 负责 Telegram插件与测试、当轮交付材料及已验入口回归。
- 从安装到正式收发、重连、停止、显式退出，检查工具随登录和装卸变化。同步验证本轮已具备依赖的跨平台场景。交付可安装组合。
- 参考与验证入口为 36 能力表、37 制品及原文适用场景。

### T04.39 Telegram用户验收

W13 · 前置 38 交付 · [验收 A02](T04-多平台接入与联网能力-checklist.md#t0439-telegram用户验收)

- 负责 本轮主反馈的用户结论与复验记录。
- W10 记录用户对本版的明确结论。未通过留在本轮，原负责人修复、重交和复验。通过后才可启动下一轮探索。
- 参考与验证入口为 38 的验收组合与适用场景。

### T04.40 QQ 官方机器人接口核实

W14 · 前置 39 Telegram 用户明确通过 · [验收 A02](T04-多平台接入与联网能力-checklist.md#t0440-qq-官方机器人接口核实)

- 负责 QQ 官方机器人当轮能力表与主反馈，先核对真实接口。
- 独立确认凭据、资质、事件、可用私聊、群或频道、原回复与可主动发送条件。核对与 NapCat 并行的身份差异。
- 参考与验证入口为 第 6 节 QQ 官方机器人行、当轮官方账号和接口限制。

### T04.41 QQ 官方机器人接入与独立打包

W14 · 前置 40 的已核实能力 · [验收 P01 A01 A02 A03](T04-多平台接入与联网能力-checklist.md#t0441-qq-官方机器人接入与独立打包)

- 负责 plugins/qq-official/、模块 package-plugin.ps1 与对应测试。
- 单独实现官方认证、事件、回复与专属工具，独立入口和存储。按接口提供获准主动发送，不复用 NapCat 的插件身份与登录环境。
- 参考与验证入口为 01–06、40 的接口证据。

### T04.42 QQ 官方机器人联验与交付

W14 · 前置 41，W10 集成与作者互查 · [验收 A01 A02 A03 A04 A05 A06 A07 A09 A15 A16 A17 A18](T04-多平台接入与联网能力-checklist.md#t0442-qq-官方机器人联验与交付)

- 负责 QQ 官方机器人插件与测试、当轮交付材料及已验入口回归。
- 从安装到正式收发、重连、停止、显式退出，检查工具随登录和装卸变化。同步验证本轮已具备依赖的跨平台场景。交付可安装组合。
- 参考与验证入口为 40 能力表、41 制品及原文适用场景。

### T04.43 QQ 官方机器人用户验收

W14 · 前置 42 交付 · [验收 A02](T04-多平台接入与联网能力-checklist.md#t0443-qq-官方机器人用户验收)

- 负责 本轮主反馈的用户结论与复验记录。
- W10 记录用户对本版的明确结论。未通过留在本轮，原负责人修复、重交和复验。通过后才可启动下一轮探索。
- 参考与验证入口为 42 的验收组合与适用场景。

### T04.44 小黑盒接口核实

W15 · 前置 43 QQ 官方机器人 用户明确通过 · [验收 A02](T04-多平台接入与联网能力-checklist.md#t0444-小黑盒接口核实)

- 负责 小黑盒当轮能力表与主反馈，先核对真实接口。
- 核实登录、公私边界、帖子与作者定位、游戏资讯、更新事件或轮询、真实 @、父子评论和可写范围。
- 参考与验证入口为 第 6 节小黑盒行、当轮帖子、用户和评论定位证据。

### T04.45 小黑盒接入与独立打包

W15 · 前置 44 的已核实能力 · [验收 P01 A01 A02 A03](T04-多平台接入与联网能力-checklist.md#t0445-小黑盒接入与独立打包)

- 负责 plugins/heybox/、模块 package-plugin.ps1 与对应测试。
- 接入搜索、帖子正文及图片、评论与资讯读取、更新检查、发评及回复，保留内容、交互者、根评、父评与回传关系。
- 参考与验证入口为 01–06、44 的接口证据。

### T04.46 小黑盒联验与交付

W15 · 前置 45，W10 集成与作者互查 · [验收 A01 A02 A03 A04 A05 A06 A08 A09 A10 A12 A14 A15 A16 A17 A18](T04-多平台接入与联网能力-checklist.md#t0446-小黑盒联验与交付)

- 负责 小黑盒插件与测试、当轮交付材料及已验入口回归。
- 从安装到正式收发、重连、停止、显式退出，检查工具随登录和装卸变化。同步验证本轮已具备依赖的跨平台场景。交付可安装组合。
- 参考与验证入口为 44 能力表、45 制品及原文适用场景。

### T04.47 小黑盒用户验收

W15 · 前置 46 交付 · [验收 A02](T04-多平台接入与联网能力-checklist.md#t0447-小黑盒用户验收)

- 负责 本轮主反馈的用户结论与复验记录。
- W10 记录用户对本版的明确结论。未通过留在本轮，原负责人修复、重交和复验。通过后才可启动下一轮探索。
- 参考与验证入口为 46 的验收组合与适用场景。

### T04.48 B 站接口核实

W16 · 前置 47 小黑盒 用户明确通过 · [验收 A02](T04-多平台接入与联网能力-checklist.md#t0448-b-站接口核实)

- 负责 B 站当轮能力表与主反馈，先核对真实接口。
- 实查身份、视频或动态的 @ 与回复、UP 主更新、真实提及、父子评、字幕、授权媒体、转写与视觉模型条件，核实 App、B 站和 QQ 三入口。
- 参考与验证入口为 第 6 节 D11、目标场景、第 8 节及 30 的 QQ 分享引用。

### T04.49 B 站接入与独立打包

W16 · 前置 48 的已核实能力 · [验收 P01 A01 A02 A03](T04-多平台接入与联网能力-checklist.md#t0449-b-站接入与独立打包)

- 负责 plugins/bilibili/、模块 package-plugin.ps1 与对应测试。
- 接入搜索、视频资料、字幕、动态、评论、更新与真实 @。同插件完成本地限量下载、无字幕音轨提取与转写、按需抽帧、片段定位和原路回答。用现有 Agent 与获准模型，支持取消和清理。
- 参考与验证入口为 01–06、48 的接口证据。

### T04.50 B 站联验与交付

W16 · 前置 49，W10 集成与作者互查 · [验收 A01 A02 A03 A04 A05 A06 A08 A09 A10 A12 A13 A14 A15 A16 A17 A18 A19 A20 A21](T04-多平台接入与联网能力-checklist.md#t0450-b-站联验与交付)

- 负责 B 站插件与测试、当轮交付材料及已验入口回归。
- 从安装到正式收发、重连、停止、显式退出，检查工具随登录和装卸变化。一起完成视频理解与剩余多平台联验。交付可安装组合。
- 参考与验证入口为 48 能力表、49 制品及原文适用场景。

### T04.51 B 站用户验收

W16 · 前置 50 交付 · [验收 A02 A13 A19 A20 A21](T04-多平台接入与联网能力-checklist.md#t0451-b-站用户验收)

- 负责 本轮主反馈的用户结论与复验记录。
- W10 记录用户对本版的明确结论。未通过留在本轮，原负责人修复、重交和复验。视频和跨平台结果合并提交，不追加轮次。
- 参考与验证入口为 50 的验收组合与适用场景。

### T04.52 整包独立审核

W17 · 前置 51、W10 汇总候选和文档 · [验收 P01 A01 A02 A09 A13 A15 A16 A19 A20 A21](T04-多平台接入与联网能力-checklist.md#t0452-整包独立审核)

- 只读审查整包差异、正式入口、制品与证据。
- 追踪原文规则和 P01，核对平台顺序、授权、公开隐私、实例替换、完成与去重。抽查制品和脚本。返工交原责任人。
- 参考与验证入口为 各轮主反馈、候选组合、原任务书与当前 Checklist。

### T04.53 交付汇总与状态同步

W10 · 前置 52 通过，前 51 项均闭合 · [验收 P01 A01 A02 A03 A04 A05 A06 A07 A08 A09 A10 A11 A12 A13 A14 A15 A16 A17 A18 A19 A20 A21](T04-多平台接入与联网能力-checklist.md#t0453-交付汇总与状态同步)

- 负责 README、产品、架构、FAQ、重构待办、升级说明、状态索引、能力欠账与工作记录。
- 核对 App 与八款独立插件、工具权限表、性能建议表、六轮结论和版本。更新使用及升级文档，清理失效链接和被替代路径。
- 参考与验证入口为 原文交付物、工作包规则第 8 节、W17 结论。

## 2026-12-20 增补实施顺序

本批并行推进 W18 与 W12 的获准部分。W18 协调 W05、W06、W07 各自运行时改动，W09 独占通用页面和资源，按总控安排交接共享文件。W12 的模块由 W02 登记，W04 接入宿主，W09 接入页面。W10 集成后复验受影响路径。T04.31 未通过，QQ 真实扫码、登录、收发暂停。T04.32–34 获用户明确放行，复用 Windows 证据，不新增微信真实外发授权。T04.35 待用户验收。后续平台继续等待。

### T04.54 权限中心与来源配置

W18 · 前置现有授权契约 · [验收](T04-多平台接入与联网能力-checklist.md#t0454-权限中心与来源配置)

- 按安装能力动态呈现 App 主会话、专属会话、QQ、微信、定时执行授权入口。QQ 五个账号总开关仅在中心配置，与本人、其他用户授权分开。微信只本人，平台快捷入口导航到中心。W05 复核各层权限交集和原上限，W09 接页面与资源。
- 覆盖安装、停用、卸载、撤权和跨来源拒绝。保留 QQ 手动暂停及托管规则。

### T04.55 联网与定时配置收敛

W18 · 前置 54 的页面和授权契约 · [验收](T04-多平台接入与联网能力-checklist.md#t0455-联网与定时配置收敛)

- W06 实现 Tavily GET /usage 探测、套餐与 Key 分列及基础搜索约可用次数，错误隔离，保留无 Key 网页读取。W09 联接服务配置页。
- W07 统一运行中、已暂停、已完成三态，缺依赖禁止执行，恢复前复核权限与目标，安全读取旧数据。W09 使定时平台直达列表，移除依赖缺失独立状态及原因展示，无监控来源时隐藏入口。

### T04.56 增补集成与交付

W10 · 前置 54、55 和 33，按授权完成 34 · [验收](T04-多平台接入与联网能力-checklist.md#t0456-增补集成与交付)

- 串行集成 W18、W05–W07、W09、W12、W02、W04 的交付，核对独立插件和基础 APK 边界、权限和三态回归、微信安装与正式入口。按授权区分自动化、设备和真实服务证据，列出待验项及最短步骤。不得将已有 Windows 证据计作 Android 真实收发通过。
- 更新受影响的产品、架构和使用说明，保留 31、35 用户验收及后续平台门槛。PR、发布仍须另行授权。

### 增补文件交接

W18 协调和验收，不独占产品代码。W01 审核可选 Core 契约，W12 负责 PlatformPeerContracts，W06 负责 PluginUsageProvider；W02 将微信 settings 登记交 W12，W04 负责宿主服务和运行时装配，W09 负责界面。W07 兼容旧四态存储，对外将依赖缺失映射已暂停，隐藏原因，禁止自动恢复。显式恢复和执行前复核授权及原目标，拒绝仅显示操作结果。W18 交接各方证据，W10 集成。
