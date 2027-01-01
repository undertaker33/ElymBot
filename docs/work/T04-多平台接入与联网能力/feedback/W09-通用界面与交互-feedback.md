# W09 · 通用界面与交互 Feedback

## 实际结果

- T04.23 已接账号设置和工具权限页。按平台声明显示账号类型，切换保留原规则，恢复默认值另行确认。主人取自可核验私聊，支持人格、白名单、托管时段、延迟与人工接管时长。公开完整上下文单独确认。工具按安装、账号、来源与声明读写，默认拒绝的工具使用明确授权选项。
- T04.25 面板、筛选、编辑、卡片和详情读取任务状态。完成任务通过新计划重新启用。编辑既有监控可改触发模式和助手完成条件，保留目标及授权。详情和确认层展示绑定，运行记录显示逐项结果。
- 主要入口在 `app/src/main/kotlin/com/elymbot/android/ui/` 下的 `ElymBotPlatforms.kt`、`PlatformAccountSheet.kt`、`ToolPermissionsPage.kt`、`ElymBotScheduledTasks.kt`、`ScheduledTaskEditor.kt` 和 `ElymBotChat.kt`。

## 验证

| Checklist 项 | 方法或命令 | 环境及版本 | 实际结果与证据等级 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T04.23 | XML 解析、键集与占位符数量比较，`git diff --cached --check` | 基线 `4f036e7` 与集成前增量 | 静态通过，账号与工具权限分别 58、30 个双语键 | `app/src/main/res/values/platform_account.xml`、`app/src/main/res/values/tool_permissions.xml` |
| T04.25 | 同上，核对任务契约 | 同上 | 静态通过，监控 21 个双语键 | `app/src/main/res/values/task_monitor.xml` |

## 增量复验

- T04.23 移除 `PlatformAccountSheet.kt` 在内联组合函数中的带标签返回，改用显式条件。静态检查确认没有剩余的带标签返回。D8 结果由总控集成复验。
- 平台页 `PlatformPerformanceSheet.kt` 使用 W08 设备估算、已选组合权重和独立三项偏好。保存及恢复估算不改启动选择。双语 XML 解析后对比资源名和位置占位符，58 项一致，`git diff --check` 通过。未验证实际并发执行、设备性能、后台存活和人工验收，未勾选对应项。

### W04 契约接入

- T04.23 已安装插件详情接入配置状态、密钥录入与清除。秘密字段仅在弹层内短时持有，取消或提交清空。平台页设备建议和偏好改由宿主服务读取与保存，完整公开上下文使用原文警告。横屏权限入口测试在点击前滚动至视口中部再定位。
- T04.24 `ManualReplySheet.kt` 使用绑定消息的单独草稿，宿主重新核验目标。普通输入沿用原入口。可用时按会话暂停、恢复托管。人工回执展示身份，明确失败且可重试才开放只读会话的原目标重试。未知结果不提供重试。复用 `MainActivity.kt` 和 `ElymBotApp.kt` 的通知目标与会话归属核验。新增 `ManualReplySheetTest.kt` 覆盖切换目标、拒绝及取消，待总控运行。
- T04.25 `MonitorFields.kt` 使用服务提供的账号、场景与工具组合，填写作者及具体位置，提交前通过真实监控接口核验。监控限重复检查，草稿不附加额外发送目标。既有监控保留绑定并可调整模式与完成条件。
- 静态检查通过。严格 UTF-8 读取本树相对 HEAD 的变更，修复两个 Kotlin 文件中的中点编码。解析两套 XML 并对比键与位置占位符，新增代回复 12 项、监控字段 13 项、插件配置和接管 8 项一致。运行 `git diff HEAD --check`。构建、设备和用户核验由总控另行安排，未据此勾选 Checklist。

## 限制与待验

- 由总控合入宿主和定时任务契约后统一编译与调度设备。尚未确认构建、真机、真实服务或用户验收。复验 `ToolPermissionsPageTest` 的主界面设置入口、账号隔离与失败回读，`ScheduledTaskChatCardTest` 的四态更新和返回路径。
- 通用登录仅调用既有启停、刷新和退出端口，专用身份验证依赖插件。QQ 保留原登录页。账号设置需复验登录前选择、账号切换、规则保存、主人变更与公开风险确认。
- 未联机确认真实平台授权、监控源和目标、首个插件认证与投递。通知复用既有主会话和专属会话入口，需要设备验证跳转及前后台恢复。

## 独立复审（2026-12-17）

静态复审账号、权限、插件配置、人工回复与监控编辑入口及宿主接口，未发现可确认的新增阻断。该结论不代替界面操作、设备、真实服务或用户验收；本次未运行测试。

## T04.23 空平台列表复查

- 基线 `262c182`。性能建议行和弹层按授权、恢复完成、主会话和模型对象是否存在显示。只有启停按钮继续要求已装平台。空列表隐藏平台组合与“可全开”判断，保留设备档位、三项预算编辑、保存与恢复建议。
- 静态核对 `ElymBotPlatforms.kt`、`PlatformPerformanceSheet.kt` 和宿主偏好接口。`git diff --check` 通过。新增 `QqPlatformUiTest.emptyPlatformListAllowsPerformanceChangesWithoutLaunchControls`，模拟空列表核对启动选择器隐藏、三项预算写入和清除覆盖。尚未编译或运行此用例，待总控验证。

## 第五轮独立复审（2026-12-17）

对照 d8d3b20 静态复审：无已安装平台时性能建议入口仍可显示，空组合不再标示全部平台；未发现确信的新阻断。设备界面和真实平台操作仍待验证。本次未运行构建或设备测试。

## T04.23–25 合成界面用例设计

新增 `app/src/androidTest/kotlin/com/elymbot/android/T04PlatformUiTest.kt`。在 MainActivity 内以合成状态驱动正式 Compose 页面，替换相关宿主读写。以下为用例断言，尚未编译或执行。

- T04.23 单类型不可切换。完整模式取消后不写入，确认后校验身份、版本和确认标识。切换到共享账号并取消应用默认值后保存，断言原用户与群白名单保留。中文和英文分别渲染低、中、高三档估算，检查三项输入的无障碍描述、可编辑语义及值。
- T04.24 评论回复首次拒绝后草稿保留，再次提交仍绑定原目标。模拟发送结果未知后按钮禁用。该测试不发送真实平台消息。
- T04.25 四个不同状态任务均无下次运行时间。切换筛选后逐项核对选中语义及列表，进入已完成任务检查旧失败记录。复启时核对目标、修订及未来时间，模拟宿主返回运行中后再次检查旧失败记录。
- 静态核对六个测试方法、UTF-8、行尾和测试引用的双语资源名。设备执行、真实服务和 Checklist 结论由实际验证者记录。

## 独立审查补充（2026-12-17）

独立静态复审新增 T04PlatformUiTest：覆盖账号类型及公开确认、人工回复失败与未知、四态筛选及恢复、双语建议；界面服务为合成实现，须执行设备测试后才能作为通过证据。本次未运行测试，未勾选条目。

## T04.23–25 界面验收复核（2026-12-17）

本节更新上文“待运行”的结论。核对提交 `0a9f0f7` 的测试与页面，合并[W10 设备记录](W10-集成与交付-feedback.md)前五轮及本轮第六、七轮已完成的记录。第七轮在魅族 20 Pro、Android 16 临时用户上使用 Debug 9，[T04PlatformUiTest](../../../../app/src/androidTest/kotlin/com/elymbot/android/T04PlatformUiTest.kt) 6/6。测试把正式 Compose 页面挂到 MainActivity，以受控服务返回状态并记录调用。用例实现见 `29f89a8`，仪器命令和制品摘要见 W10。此次复核未另行操作设备。

### T04.23 平台配置和权限入口

- 第三轮工具权限、人工回复弹层及任务卡合计 6/6，权限入口前两轮的超时未再出现。第五轮配置就绪和空平台性能调整合计 2/2。第六轮正式入口修改在线权重后重开仍为 4，未配 Key 时普通网页读取可用，搜索与提取提示前置条件未满足。旧版定时工具曾错误显示前置条件未满足，不能用任务面板的可操作性证明工具就绪。
- 第七轮界面用例覆盖单类型静态展示、切换类型并取消默认值后保留用户和群白名单、完整模式原文警告、取消无写入与确认后选中。中英文三档估算核对三项输入的可编辑语义、描述和值。签名 web 插件探针 1/1 验证模拟配置与逐工具撤权、重装隔离。该探针直接驱动宿主，未验证界面撤权后的全部显示变化。
- **待验。** 账号用例从已连接的账号弹层开始。需从插件详情和平台页分别进入，核对受控账号登录前选型、登录、主人与人格、白名单及托管设置回读，串联配置、撤权和界面同步。真实账号认证留首个平台轮。

### T04.24 消息身份和代回复交互

- 第二轮前台及通知相关仪器 8/8，含通知冷暖跳转和无效路由。第三轮 [ManualReplySheetTest](../../../../app/src/androidTest/kotlin/com/elymbot/android/ManualReplySheetTest.kt) 覆盖目标改变禁发、拒绝后保留草稿及取消。第七轮指定评论回复拒绝后再次提交仍绑定相同引用，未知结果禁用提交。第六轮正式主聊天保存本地消息及缺少模型的失败回执。
- 第五轮受控平台宿主 7/7 覆盖人工发送、接管与恢复、主会话本地回复和去重。第七轮宿主首次 8/10，两个超时用例清数据后单跑 2/2，未证明整组连续稳定。宿主收到回执与手机界面展示送达分别取证。
- **待验。** 需从主会话和对应只读会话选中消息，核对账号、对象、评论位置、人工身份、送达和回传不重复，取消后普通输入无外发目标，其余只读操作仍禁用。补同链路通知返回、中英文、无障碍与减少动效验证。第七轮双语估算不能覆盖回复界面。真实平台收发与回传留平台轮。

### T04.25 任务四态与监控操作

- 第三轮 [ScheduledTaskChatCardTest](../../../../app/src/androidTest/kotlin/com/elymbot/android/ScheduledTaskChatCardTest.kt) 验证任务卡状态、匹配详情及返回。第六轮正式页面新建、暂停，升级并冷启后仍保留暂停状态和计划，标记完成后显示用户已结束，补计划重新启用后显示运行中和新时间，随后再次暂停。
- 第七轮四态筛选用例让四条记录的下次运行时间都为空，按状态断言筛选按钮角色、选中语义和行可见性。进入已完成记录，核对旧失败、复启目标、修订及未来触发时间，合成服务回写运行中后仍可见旧失败。签名定时插件 `0.3.0-t04.3` 的 `T04ScheduleMonitorIntegrationTest` 3/3 覆盖依赖恢复、部分失败、完成及复启。另见 [W07 生命周期验证](W07-定时任务与监控-feedback.md)。
- **待验。** 第六轮冷启发生在复启前，第七轮在同一详情页回写。需复启后重新打开，对照面板、编辑、卡片、详情与工具查询的状态和历史。工具序列化读取 `state.name` 仅有静态核对。监控用例走宿主，需补页面选择条件、账号、动作与位置、缺失依赖及恢复操作，并核对中英文任务界面与可访问性。该部分可使用受控来源。

以上三项均有未覆盖的基座操作，保留未勾选。平台真实账号和用户验收单独记录。

## T04.23–25 入口补测编译

在 `0a9f0f7` 基线上新增 [T04EntryFlowUiTest](../../../../app/src/androidTest/kotlin/com/elymbot/android/T04EntryFlowUiTest.kt) 四项。用受控服务驱动平台页选型、保存、启动与登录状态变化，再由插件详情进入账号设置核对选型。分别在只读聊天页提交指定回复、查看人工回执，在主聊天页取消指定回复后发送普通消息。英文任务详情复启后返回列表，再次打开时从服务重新读取修订和旧失败记录。服务返回合成数据，未调用外部平台。

执行 `gradlew.bat :app:compileDebugAndroidTestKotlin --offline --console=plain` 成功，Gradle 9.9.1 执行 35 项，耗时 4 分 36 秒。此处仅确认编译，四项设备结果待执行者记录。

## T04.24 第八轮同名节点修正与构建

第八轮入口用例 3/4，只读聊天用例单跑仍在人工身份断言处匹配到两个节点。中文下代回复按钮和人工气泡作者均为“人工代回复”。修正后的 `T04EntryFlowUiTest` 用点击语义定位操作，用无点击语义唯一定位作者，先核对编辑框消失，再检查正文、作者、只读限制及投递目标。未改生产代码。

主树 `0b17a7d` 加本轮工作区增量，首次未定位 SDK，在当前进程设置 `ANDROID_HOME` 后重跑 `gradlew.bat :app:assembleDebugAndroidTest --offline --console=plain` 成功。Gradle 9.9.1、JDK 17，60 项中执行 5 项，其余 55 项已是最新。仪器包 `com.elymbot.android.debug.test`，SHA-256 `3927E8BB4B058D6C788966A6D4DD33CEBE76F912BAD4A22FB8F1B86FB56FCE30`。本次只验证重新打包，修正后设备结果待复验。

## 第九轮基座界面综合验收（2026-12-17）

本节更新前述待验结论。按 [Checklist 共同取证条件](../T04-多平台接入与联网能力-checklist.md#共同取证条件) 复核 [W10 第九轮及前序设备记录](W10-集成与交付-feedback.md)。魅族 20 Pro、Flyme Android 16 临时用户，Debug 9，主包与仪器包摘要前缀分别为 `836A6F4EEFEE`、`3927E8BB4B05`。第九轮 28/28，无跳过。入口 4 项、界面 6 项、代回复弹层 1 项、工具权限 4 项和宿主 13 项各计一次。下列映射复用同一批结果。此处为证据复核，未另跑构建或设备。

### T04.23 平台配置和权限入口 · 基座通过

- A01、A06、A09。第九轮 [入口测试](../../../../app/src/androidTest/kotlin/com/elymbot/android/T04EntryFlowUiTest.kt) 从平台页验证未选型时禁用启动，保存共享账号后经受控启动、等待登录、已连接状态，再从插件详情读回同一账号、类型和手动托管。界面测试覆盖单类型、换身份保留白名单、采用默认值前弹窗及取消。完整模式按原文显示风险，取消无写入，确认后写入并读回。宿主组覆盖换号、重装及人格绑定隔离。
- A10、A11、A17。第九轮权限页 4/4 核对来源限制、账号隔离、插件只读、保存失败回读和撤权。第六轮实际插件未配置 Key 时普通抓取可用，搜索和提取受限。第七轮签名 web 探针验证模拟配置、逐工具撤权及旧安装隔离。第五、六轮验证无平台仍可调整预算并重开，九轮核对中英文三档及编辑语义。真实网页服务、平台认证和多平台负载另行取证。

### T04.24 消息身份和代回复交互 · 基座通过

- A03、A04、A06。第九轮从主聊天取消指定回复后仅提交普通文本。只读聊天向准确评论引用提交一次，显示人工作者和正文，无普通输入框或编辑菜单。第八轮中文同名节点歧义已复验通过。弹层和界面测试验证目标改变时禁发、拒绝保留草稿、未知时禁重发。宿主 13/13 验证人工送达、确认失败后按原目标重试、接管及回传去重，早到与晚到回传均有受控证据。
- A16、A17。第二轮通知路由仪器覆盖冷暖启动及无效路由。第九轮在减少动效模式下使用按钮、作者文本及输入框无障碍描述定位。中文操作与英文资源分开核验，静态逐键核对代回复页中英文及位置参数。未在英文系统上重跑完整发送链，未做读屏用户体验验收。

### T04.25 任务四态与监控操作 · 基座通过

- A12、A14、A15。第三轮任务卡核对状态、详情及返回。第六轮正式面板验证升级后保留暂停与计划、手动完成、补计划复启。第九轮四条记录下次时间均为空，仍可按四态正确筛选。英文详情重新启用后返回列表并重开，服务读取修订从 4 变为 5，仍显示旧失败。结合 [W07 的 33 项 JVM 验证](W07-定时任务与监控-feedback.md) 中重开文件后面板与查询相同、Core 工具查询及生命周期断言，以及第七轮签名定时插件宿主 3/3，覆盖依赖恢复、未成功不误判、持续监控和动作回执。页面重开与持久层重开为两组证据。
- A17。第九轮验证筛选按钮角色、选中状态、日期输入描述、中文四态和英文运行及失败历史。静态核对任务面板、编辑和监控字段双语资源。监控工具和位置核验使用受控宿主，真实平台上的监控源、授权变化、动作送达及自然唤醒不由本项证明。

三项只确认基座界面条件。W11 起按实际插件和授权账号验证登录、真实收发、回传、通知及平台限制，后续平台逐轮补同类实测。未替代真实平台、长期稳定性或用户验收。

## T04.23–24 主动发送确认增量

- 基线 `d92c7d3`。聊天页按当前可写会话匹配宿主待决动作。展示平台、账号、工具名称、目标会话与实际存在的对象、内容和评论位置、待发送原文。确认时重新比对队列中的动作和有效期，取消、关闭或过期均不批准。只将宿主签发的确认编号和决定传回服务。
- [T04PlatformActionUiTest](../../../../app/src/androidTest/kotlin/com/elymbot/android/T04PlatformActionUiTest.kt) 通过合成队列驱动 ChatPage，设计两项断言，覆盖跨会话隔离、完整目标与内容、确认、取消和过期请求不批准下一项。
- 已核对主树服务契约，双语 XML 七项键名与位置参数一致，相关 Kotlin 文件严格 UTF-8 可读。该增量未纳入前述第九轮设备结果，尚待集成编译、宿主授权与设备复验，未实际发送。

## 主动操作确认独立静态审查（2026-12-17）

确认界面按会话筛选并展示账号、操作、目标和原文；取消、到期与重复点击以单次决定处理。新增 Compose 测试以合成队列覆盖展示、确认、取消和过期，尚需运行；实际权限撤销、换号及外发以宿主链路测试为准。本次静态审查发现宿主调用参数与函数签名不一致，已交总控修复，未运行构建或设备测试。

## W11 首轮 QQ 界面接线

基于 `4086acc` 与主树新增的宿主规则字段。QQ 启动、登录、重连及二维码显示依赖已保存且仍受支持的类型。批启动由宿主逐项复核，界面反馈未保存类型。账号设置负责类型、主人、人格和托管，QQ 规则页继续使用原目录选择器，白名单、群历史、管理员、唤醒规则统一写入同一宿主策略，群号采用宿主路由格式。共享账号沿用手动关闭的默认值。平台能力不支持识别客户端人工发言时显示状态，QQ 消息代回复入口标出托管操作。

已调整 `QqPlatformUiTest` 的账号和规则夹具，新增未保存类型禁止启动断言。双语 XML 解析和差异检查通过。未编译或联机，需集成宿主新字段后复验。限频和全体提及以 W03 后续确认的有效规则复核。未作真实登录或收发判断。

## W11 QQ 限频和命令设置增量

恢复原私聊与群聊限频、命令别名编辑入口。规则读写通过宿主账号策略，限频校验使用宿主范围，列表和别名变化保留命令开关。命令响应、仅主人与管理员使用会话命令、发送拒绝提示按当前安装、账号及修订保存。拒绝提示采用 W04 确认的 `replyWhenPermissionDenied`，默认关闭。登录前必须先保存账号类型。管理操作的执行权限由宿主复查。

补充 `QqPlatformUiTest` 夹具，覆盖限频、别名与白名单互不覆盖、保存冲突后按新修订重试以及关闭命令后的控件状态。静态检查 `QqPolicyEditor.kt`、`ElymBotPlatforms.kt` 和 `PlatformAccountSheet.kt` 引用的两种语言资源与位置参数一致，`git diff HEAD --check` 通过。待 W04 合入命令回执契约并统一编译。尚未执行本增量的设备、真实登录或外发验证。

## T04.23 用户反馈与返工（2026-12-17）

用户指出 QQ 界面与[本地原型](../ElymBot-T04.html)不符。此前实机从 QQ 详情打开「账号与托管」底部弹窗，选型、人格和托管集中在一处，登录嵌在详情页。原型将首次登录、平台登录、账号类型、默认人格、托管设置和消息规则分为不同页面。此前合成用例验证了操作与状态，未逐页核对层级和布局。T04.23 回退待复验，真实联验暂停。

返工后在独立临时用户中仅安装普通 Debug 与仪器包，用合成服务驱动正式入口，以虚构账号、空名单和静态登录占位覆盖首次登录、详情及各设置页。禁用真实连接，不加载真实登录码。按同一视口、语言、主题和状态与本地 HTML 逐页对照，核验导航、控件层级、选中状态与返回路径。仅截取合成应用窗口，排除系统栏和通知，核查后交付对照结果并清理临时数据。本次未运行截图或设备测试。
## W11 平台账号界面复核

对照交互原型的列表、账号与连接、身份与会话、消息与工具分组，首次登录、切换类型、我的账号、默认人格和托管设置均改用独立页面。登录使用插件真实进度与挑战。已保存类型时保留停止状态的设置入口。通用平台列表和插件详情复用账号页。配置变更继续交给宿主核对安装身份、账号和版本，绑定候选仅显示本账号已观察的私聊对象。

- 静态核对了默认与英文资源引用、交互原型及宿主服务入口。
- 仪器用例 `QqPlatformUiTest#syntheticAccountPages` 使用合成账号和不可登录的点阵，按顺序检查首次登录、扫码、连接后详情及各子页返回。可选仪器参数 `accountScreen` 取 `detail`、`first`、`login`、`online`、`type`、`owner`、`persona` 或 `hosting`，在对应页停留六秒供观察。`accountDark=true` 核对深色。请勿采集真实登录挑战。
- `T04EntryFlowUiTest#platformRequiresSelectionBeforeStartAndPluginDetailsReadBackSamePolicy` 复核通用平台和插件详情。主动停止后，设置保存使用宿主给出的可编辑账号。该标识不用于在线身份、主人绑定或私有工具权限。

### 2026-12-17 首轮集成自测

- 执行 `./gradlew --offline --continue :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest --tests "*PlatformUiLogicTest" --tests "*PlatformHostingPolicyTest"`。普通 Debug 和仪器 APK 构建通过。核对 JVM 测试报告，平台界面逻辑 12 项、托管策略 6 项全部通过。此轮构建早于通用条件监控界面最后一次修改。
- `QqPlatformUiTest#changingFromLoginToConnectedRemovesTheQr` 增加等待扫码、连接中出现账号、连接完成的顺序断言，连接中移除二维码并保留登录页。`QqPlatformUiTest#stoppedQqOpensRulesFromTheExistingSubscriptionAndSavesAManualId` 核对停止后的编辑账号、工具入口和保存目标。两项已纳入仪器包，以上 JVM 结果不覆盖设备交互、真实登录或用户验收。

## W11 消息规则、工具权限与配置入口

消息规则按准入、唤醒、历史、频率限制分组。名单支持目录、手动输入及群内选择。命令开关与名单按同一策略修订保存，停止时使用宿主给出的可编辑账号。工具权限仅按在线账号、安装身份和真实来源显示。配置页工具分类及插件详情共用配置页面，密钥只显示配置状态，插件工具按宿主核实的工具标识及来源逐项授权。

- 原型差异。自身回传由宿主过滤，界面固定显示。公共历史按群选择，私聊和群聊各自配置窗口、条数与暂存。宿主无补拉上限和最短回复间隔的独立设置。联网工具名称随插件声明回退到工具标识，缺少读取方式展示声明，未添加推断的设备或云端选项。
- 静态核对了原型、双语资源、位置参数和差异空白。未自行编译或执行设备测试，统一验证由总控安排。未读取真实密钥或执行联网请求。
- 合成仪器入口为 `RuleAndToolPagesTest#syntheticRulesAndTools`，参数 `accountScreen` 可选 `access`、`members`、`wake`、`history`、`rate`、`permissions`。另用 `RuleAndToolPagesTest#syntheticConfiguration` 与 `accountScreen=configuration` 核对缺少密钥时的工具权限。可选 `accountDark=true`。匹配页面停留六秒。导航保存恢复见 `NavigationTransitionTest#toolRoutesRestoreTheOriginalEntryAndPlatformPermissionMode`。

### 通用条件监控原型复核

- 对照原型 19–21，在有可用监控账号时提供新建条件监控入口。编辑弹层沿用任务表单，按内容来源、触发条件、检查方式、触发频率、执行动作和任务详情分组。下一次变化与每次变化直接切换。已完成监控重新启用时展示上次任务名称、已有完成时间与可编辑的检查起点，保留原授权复核和版本校验。
- 通用接口支持按日、按周和按小时间隔，保留真实账号、工具、场景和目标输入。未添加平台专属事件、分钟调度或模拟回执。无可用账号时不显示快捷入口。
- 自检通过双语 XML 解析、键名对应与差异空白检查。编译和设备验证由总控统一安排。

### 独立静态审核（2026-12-17）

核对了平台账号页、停止后编辑、身份切换、权限目录、工具配置与入口返回、通用条件监控及新增合成仪器用例。账号与工具权限由宿主按安装身份及账号复查，首次账号与后续账号策略分离；合成页面测试不能替代真实插件、设备和用户验收。

发现待修复问题：停止后编辑已保存账号时，保存其他设置会以空的在线主人身份调用 `restrictPublicContextForIdentity`，将既有完整公共上下文降为受限，界面没有提示。需核对停止后保存、重连和换号时的权限行为及测试。此前指出的登录页状态键变化也需用合成状态序列验证。此轮未运行构建、仪器或设备测试，未完成视觉对照，不能作为 T04.23 验收结论。

### T04.23 返工首轮隔离仪器与合成画面对照（2026-12-17）

魅族 20 Pro、Flyme Android 16，独立临时用户竖屏。普通 Debug 与仪器包 SHA-256 前缀 E1F78A8C86C4、EB73499B8B30。按 W10 分用户命令逐类运行，包名前缀 com.elymbot.android。合计 44/53，无真实平台登录或外发。

- QqPlatformUiTest 17/19。aliasesAndRateUseHostRevisionAndPreserveDisabledCommands 第 539 行找不到内容描述「私聊限频」，stoppedQqOpensRulesFromTheExistingSubscriptionAndSavesAManualId 第 494 行「添加」命中两个节点。两项单独重跑均复现。
- RuleAndToolPagesTest 2/2、T04PlatformUiTest 6/6、T04EntryFlowUiTest 4/4、ToolPermissionsPageTest 4/4。
- session.T04PlatformHostTest 两轮均为 11/18。pauseSurvivesServiceRestartAndBackfillDoesNotTrigger、manualEchoBeforeAndAfterReceiptProjectsOnlyOnce、manualReplyHasNoModelAndOnlyConfirmedFailureCanBeRetried、communityContinuationAndGroupHistoryStayInsideTheirScope、backfillCannotAnswerPrivateQuestionAndRetriesKeepTheirOriginalTargets 和 humanTakeoverPausesOnlyItsConversationAndResumeDoesNotReplay 在保存策略时返回 SettingsConflict。newAccountDoesNotInheritPrivateRulesOwnerOrToolGrants 在第 1072 行等待换号后首条消息，返回 UNAUTHORIZED_ROUTE。

取图使用 `-e accountScreen 页面名`，只在普通 Debug 合成页处于前台、目标状态可见且无额外遮挡时保留裁去系统栏的画面。QqPlatformUiTest#syntheticAccountPages 覆盖 detail、first、online、hosting，RuleAndToolPagesTest#syntheticRulesAndTools 覆盖 access、members、wake、history、rate、permissions，另以 syntheticConfiguration 覆盖 configuration。未使用真实登录画面。已清除普通测试双包及数据，受限包与回环保持。

对照[原型](../ElymBot-T04.html)，在线详情已分账号与连接、身份与会话、消息与工具，规则已分准入、唤醒、历史、频率限制。账号合成容器未避开系统栏，裁后标题不完整，待修正容器再取证。历史页只见群聊名单，未见原型的补拉上限及上下文截断。频率限制按私聊和群聊显示窗口、数量及暂存，需与原型最短间隔及每分钟上限核对。配置页末个来源标签首屏未完全显示。上述为真机合成画面及语义证据，T04.23 保持待复验。

### 2026-12-17 界面第二轮构建

- 首次登录按支持类型预选共享账号，用户确认下一步时才保存。默认规则值右对齐。工具名称按目录返回的 QQ 工具标识本地化。合成用例增加安全边距、互动范围、工具目录、账号与安装范围、自动登录及授权状态。使用 `accountScreen=sharedHosting` 查看共享账号四种托管策略。
- 历史页显示固定补拉上限 50 条及本人最近发言边界。实际补拉还核对已知的本人回复序号或消息标识，取较晚边界。界面值与插件分别测试，未改插件协议。权限来源标签换行，目录弹层使用不透明表面。别名添加后清除焦点，目录测试仅点击可用的添加动作。
- 执行 `./gradlew --offline --continue :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest --tests "*PlatformUiLogicTest" --tests "*PlatformHostingPolicyTest" --tests "*NavigationTransitionTest" --tests "*ScheduledTaskRoutePolicyTest" --tests "*ScheduledTaskRunCodecTest" :plugins:qq:testDebugUnitTest --tests "*QqOneBotHistoryTest"`。普通 Debug 和仪器包构建成功，SHA-256 前缀分别为 A1720F435C59 和 A6967F96A3EF。依次核对六类 JVM 报告，13、7、5、3、2、11 项全部通过，共 41 项。含最新监控界面编译。上轮设备失败项需用本轮包复验。

### T04.23 返工第二轮隔离仪器与画面复验（2026-12-17）

沿用首轮临时用户、竖屏和分用户仪器命令。核对本节上方第二轮双包摘要后安装，普通 Debug 合成界面及宿主 49/49，另加监控探针 3/3，合计 52/52，无跳过。QqPlatformUiTest 19/19、session.T04PlatformHostTest 18/18、RuleAndToolPagesTest 2/2、T04EntryFlowUiTest 4/4、T04PlatformUiTest 6/6。首轮九项失败未再现。按 W10 第七轮定时探针方法，仅向普通 Debug 私有缓存注入摘要匹配的定时 0.3.0-t04.3 及公钥，用 `-e t04ScheduleVersion 0.3.0-t04.3 -e t04ScheduleProbe true` 跑 session.T04ScheduleMonitorIntegrationTest。此为合成监控链路，未验证自然唤醒。

沿用首轮取图保护，核对 detail、first、login、online、sharedHosting、type、owner、persona、history、members、configuration、permissions 共 12 张。登录图为测试代码生成的静态点阵。顶栏完整，首次登录预选共享账号，在线详情显示工具授权计数，托管页有四种共享策略。历史页显示补拉上限和上下文边界，成员选择弹层背景不透明，配置页来源标签已换行，权限页使用本地化名称。准入、唤醒和限频沿用首轮对照，本轮未重拍。

**T04.23 仍待复验。** 入口、身份切换、完整模式风险确认及取消、工具配置和权限读回已有合成证据，但在线切换时夹具未同步 editingAccountId，账号类型及我的账号页仍显示未登录。需修正夹具后复核同一在线身份的子页面及共享托管，不能只凭测试通过恢复勾选。未操作真实账号。按总控安排保留普通双包供下一版覆盖，结束后统一清理。

### T04.23 最终合成复验与设备清理（2026-12-17）

普通 Debug 应用摘要前缀 A1720F435C59 未变，仅覆盖仪器包 5E7C35E2C218。按分用户命令运行 `QqPlatformUiTest#syntheticAccountPages`，分别传入 `-e accountScreen` 的 platform、type、owner、sharedHosting、online、persona，六次均通过。平台列表经合成宿主正式底栏进入。编辑身份随在线账号更新后，账号类型、我的账号、共享托管和详情均显示对应合成身份，子页未再错误显示未登录。共享托管可选超时策略，默认人格保留跟随主会话及指定人格入口。六张画面均来自隔离普通应用，已核对不含系统栏或通知。

**T04.23 合成验收通过。** 本轮修正在线身份，结合第二轮选型、模拟登录、账号切换、默认值提示与取消、完整模式风险原文和明确确认、插件和平台入口策略回读、按来源修改及撤销权限的测试，及 W10 第六轮性能建议保存和无 Key 实包状态，已覆盖本项。QQ 限频仍按真实私聊与群聊策略展示，本结论不包含真实账号联验或用户最终验收。

按用户暂停要求停止并清除本轮普通应用、仪器包及受限候选，分别卸载，移除专用回环转发，切回原用户后删除临时用户。复查无该用户或所属进程，用户数恢复为 2，原有 Stable 4、Alpha 8 记录及安装状态不变。

### 独立静态与视觉审核（2026-12-17）

静态核对账号入口、策略保存、权限目录及 QQ 插件声明。QQ 工具名称对应真实声明，自动登录来自插件设置流；离线编辑保留同账号既有完整上下文，重连重新核验身份。合成测试注入目录、权限及登录状态，不能证明真实 QQ 装配或收发。

查看平台一级页、未登录详情、首次登录、登录、在线详情、账号类型、我的账号、默认人格和共享账号托管合成截图，并与原型对应页面对照。主路径分组和导航未见必须修正的布局阻断。最终补拍中账号类型及我的账号均显示合成账号，先前夹具漏设编辑账号造成的未登录显示已修正。平台列表仅含合成 QQ；登录图使用模拟二维码，截图不代表真实登录。消息规则的唤醒、限频字段与原型存在差异，沿用宿主实际规则，不能称逐项一致。本审核未自行运行构建或设备测试，不替代真实设备、平台和用户验收。

## T04.23 登录加载与性能建议复验

按用户本轮决定，平台页通过右上角「性能建议」打开静态场景表，取消设备估算、权重、并发编辑和回写。首次登录、启动与重连复用登录卡的进度位置。详情重入与登录共用内联进度组件，保留 QQ 前台、网络提醒与实际启动阶段。状态尚未同步时不插入账号卡和禁用启动按钮。启动请求成功后若投影仍为空或停止，最多等待 2 秒再恢复可重试状态。准备、启动、连接阶段按真实状态持续显示。取消时先取消并等待在途请求退出，再请求宿主停止。

合成入口为 `QqPlatformUiTest#syntheticAccountPages`，用 `accountScreen` 的 `loading`、`starting`、`login` 分别观察等待、阶段进度和模拟扫码。`QqPlatformUiTest#emptyPlatformListShowsAdviceWithoutLaunchControls` 用 `accountScreen=performance` 观察建议表。`cancelDuringStartupStopsBeforeReturningToDetail` 和 `completedStartWithoutRuntimeUpdateRestoresRetry` 覆盖取消和状态迟到。`T04PlatformUiTest#adviceInChinese`、`adviceInEnglish` 覆盖双语表格。合成状态不能证明真实 QQ 登录、收发或用户验收。

运行 `gradlew.bat --offline :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest --tests "*PlatformUiLogicTest" --tests "*PlatformRateLimitPolicyTest" --tests "*PlatformLaunchSelectionTest"`，Debug 与仪器测试 APK 构建通过。JVM 页面逻辑 13 项、平台限频 3 项、启动选择 3 项均通过。仪器测试编译通过不代表设备执行通过。

### R5 登录与性能表真机合成验收（2026-12-17）

沿用 W08 同轮双包和隔离条件，QqPlatformUiTest 21/21、T04PlatformUiTest 6/6、T04EntryFlowUiTest 4/4。启动中取消、请求结束后投影未更新时恢复重试均通过。syntheticAccountPages 检查等待、准备、启动与连接阶段，加载时取消可用，无重复账号类型卡和启动按钮，进入合成扫码状态后进度消失。

通过 `-e accountScreen` 的 loading、starting、platform 定向运行 QqPlatformUiTest#syntheticAccountPages，另以 performance 运行 QqPlatformUiTest#emptyPlatformListShowsAdviceWithoutLaunchControls。仅在普通 Debug 合成窗口可见且无额外遮挡时保留去除系统栏的预览。实图显示等待及 45% 启动进度位于登录卡内，平台首页保留已连接状态、启停入口及右上角建议图标。性能表只有场景和建议，首轮空平台测试容器的背景标题上缘裁切，待补图。未启动真实 QQ，未取登录码画面。详情与登录共用内联组件由 W08 静态核对，不能据此推断真实进程停止或重连成功。

T04.23 保持合成验收通过。选型、默认值与完整模式风险确认、权限撤销和缺少配置状态结合前轮证据。静态核对重连操作调用 launchPlatform 的重连分支，与启动共用登录状态及卡片；本轮真机验证状态转换、单卡与取消，未执行真实 QQ 重连。背景标题裁切限于空平台合成容器，正式平台入口标题完整。

性能表补图已完成。仪器包 76D44DF2DE6B 为合成空平台容器增加系统栏安全边距后，按 performance 参数复验通过，重拍确认背景平台标题完整，建议表仍仅展示场景和建议。

## T04.23 R6 首帧与性能建议表

R5 在尚无启动投影时提前返回，仅画进度条和取消。R6 启动及重连从首帧显示「正在启动 QQ 服务」和前台提醒，沿用同一条进度，百分比按运行态原位更新。准备、连接阶段显示各自状态，其他平台使用通用文案。右上角性能建议改为处理器、内存与建议同时开启的平台数，取代 R5 场景表。四行是静态建议，未实测设备容量，不读取硬件或限制并发。

合成取证沿用 `QqPlatformUiTest#syntheticAccountPages` 的 `accountScreen=loading` 和 `accountScreen=starting`，比较进度及取消按钮位置。重连等待见 `reconnectShowsFullServiceCardBeforeProgressArrives`。性能表由 `QqPlatformUiTest#emptyPlatformListShowsAdviceWithoutLaunchControls` 的 `accountScreen=performance` 打开。截图参数可加 `accountDark=true`。中英文表头和行值由 `T04PlatformUiTest#adviceInChinese`、`adviceInEnglish` 核对。

离线执行 `gradlew.bat --offline :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest --tests "*PlatformUiLogicTest"`，双包构建通过，JVM 页面逻辑 13/13 通过。双语资源键一致，文档链接、围栏及改动空白检查通过。设备和真实服务另行验收。

### R6 首次加载与重连复验（2026-12-18）

魅族 20 Pro、Flyme Android 16，新建独立次用户后仅对其关闭自动旋转并固定竖屏，切入回读两项为 0、窗口 ROTATION_0。普通 Debug 和仪器 APK 的 SHA-256 前缀为 B3872DA3217B、64493C1BA2C0。沿用 W10 分用户仪器命令。中断恢复时复用原临时用户及已装双包。恢复后首跑 QQ 22 项中 8 项失败，发现锁屏遮挡且 Compose 层级不可见。解除临时用户锁屏后整组复跑 QqPlatformUiTest 22/22，T04PlatformUiTest 6/6，均无跳过。

T04.23 合成验收保持通过。reconnectShowsFullServiceCardBeforeProgressArrives 覆盖重连早期状态。syntheticAccountPages 的 loading 和 starting 分别取图复核，等待阶段已有「正在启动 QQ 服务」、前台提醒和可用的取消按钮，进度为不确定状态，无百分比。注入 45% 后在同一卡片原位更新，测试断言进度条中心与取消按钮边界一致。性能表结果见 W08。本轮仅在合成普通应用前台保留裁去系统栏的预览，未操作真实 QQ，未取扫码画面。

已清除并卸载两个测试包，切回原用户并等待删除临时用户成功。复查用户总数恢复为 2，无临时用户或所属进程，原用户未安装 ElymBot，系统仅保留原有 Stable 4 和 Alpha 8 记录。

## T04.23 R7 账号导航、托管与绑定

原页面只按当前子页替换内容，外层导航目的地没有变化。现在平台账号子页复用根导航的前进、返回、预测手势及减少动效设置。子页和返回过渡期间由内部处理返回。离场内容屏蔽操作和无障碍节点，保留详情滚动位置，离场后销毁编辑草稿。

按原型与 T04.09，Bot 专属账号人工发言后继续托管，仅在帮助内解释 QQ 客户端识别限制和应用内手动接管。共享账号保留限制提示及暂停时长。首次绑定、换绑、解绑分别说明主人私聊身份变化。

仪器测试入口均在 `QqPlatformUiTest`。标准动效用 `hostingAndTypeMoveOnEnterAndReturn` 对照导航后 64 毫秒、144 毫秒和结束时返回按钮的横坐标。可分别设置 `accountScreen` 为 `hostingEnter`、`hostingReturn`、`typeEnter`、`typeReturn` 停留在早期帧。用 `accountNavigationReturnsLocallyAndDiscardsEdits` 核对页面返回与草稿销毁，`botHostingKeepsClientLimitationInHelp` 核对减少动效与帮助。绑定确认用 `ownerUnlinkAndReplacementExplainDifferentEffects`，参数 `unbind`、`replace`。仅使用合成数据。编译、设备和用户验收由总控安排。

## T04.23 R7 名单刷新与工具权限反馈

全局白名单和管理员从当前账号已观察的私聊与群成员中选择，私聊白名单只读私聊候选，绑定证明的来源不变。名单打开后订阅候选变化，刷新期间保留当前列表和勾选。切换账号、群或选择器时隔离查询结果。空记录、筛选无匹配、离线和读取失败沿用独立状态，支持手动输入。

来源权限开关按工具、账号和来源分别处理写入。点击后保留最新选择，等待持久化结果和权限流确认，失败仅恢复对应开关并反馈。平台工具按当前安装和在线账号筛选宿主声明，当前 QQ 为五项。单列表逐工具读写独立总开关，摘要按启用数统计。全局工具权限保留按来源设置，显示平台开关状态并可跳转到开关页。关闭总开关后保留原有来源选择，重新开启不会增加来源授权。

合成仪器入口为 `RuleAndToolPagesTest#syntheticRulesAndTools`，覆盖打开期间新增候选、搜索无结果、刷新失败、离线、管理员和私聊范围、同一成员跨群隔离、连续反向操作及失败重试。切号用例在旧账号写入挂起并有反向操作排队时更换账号，核对新账号开关及写入次数。可选参数 `accountScreen=permissions`、`accountDark=true`。全局设置入口和来源隔离见 `ToolPermissionsPageTest#platformSwitchStatusAndSourceGrantRemainIndependent`，导航保存恢复见 `NavigationTransitionTest#toolRoutesRestoreTheOriginalEntryAndPlatformPermissionMode`。默认与英文资源引用、差异空白已核对。仪器和真实账号验证由总控安排。


R7 联合复验使用 Gradle Wrapper，命令为 `./gradlew --offline :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest --tests "*.PlatformUiLogicTest" --tests "*.NavigationTransitionTest" --tests "*.AppToolPermissionStoreTest" --tests "*.PlatformActionPolicyChainTest" --tests "*.ToolPermissionSourceTest" --tests "*.QqObservedCandidateScopeTest"`。修复 Compose 开关参数及测试断言导入后，两个 APK 构建成功。上述六类 JVM 测试依次通过 13、5、8、3、6、2 项，共 37 项，未跳过。仪器用例此处仅确认编译通过。

### R7 真机隔离仪器及界面复验（2026-12-18）

魅族 20 Pro、Flyme Android 16，新建独立完整次用户，仅在该用户禁用自动旋转、指定竖屏后切入，回读两个设置值均为 0、窗口为 ROTATION_0。未修改系统全局动画。普通 Debug 与仪器包 SHA-256 前缀分别为 52324F5D15D6、D761732C10C1。沿用 W10 分用户仪器命令，类相对 com.elymbot.android。QqPlatformUiTest 26/26、RuleAndToolPagesTest 2/2、ToolPermissionsPageTest 5/5、T04PlatformUiTest 6/6、T04EntryFlowUiTest 4/4，另见 W04 宿主 20/20，共 63/63。

按本节 accountScreen 参数核对解绑确认、群成员选择、工具开关、在线详情、Bot 专属托管与账号类型及托管的进出早期帧。仅保留普通合成窗口去除系统栏后的预览。permissions 展示主动关闭好友查询后的状态，其余四项开启。Bot 托管页显示人工发言后继续托管，客户端限制仅在帮助内显示。进出坐标断言及本地返回销毁草稿通过。botDetail 合成容器未加安全边距，部分过渡帧及弹窗背景标题上缘裁切；正式布局的稳定托管页标题完整。仅限合成证据，无真实账号或消息。

最终权限写入修正后 ToolPermissionsPageTest 5/5、RuleAndToolPagesTest 2/2，均在上述独立用户内完成。其余未改界面沿用首轮证据。最终包摘要和清理结果见 W05 的 R7 真机复验。

## T04.23 QQ 接管与绑定

平台设置在主会话启用期间持续收集账号状态。R7 私聊观察只更新名单版本，单独返回账号页不会重建订阅。绑定弹窗直接使用宿主账号投影中的同安装、同账号私聊路由。保留搜索内容，区分暂无候选和搜索无匹配。搜索不提供手输绑定，身份切换时销毁选择与确认。

QQ 托管设置提供独立的账号临时暂停操作，覆盖当前账号所有会话。点击暂停托管后可选 15 分钟、30 分钟、1 小时或自定义正整数分钟，确认后直接请求宿主，按实际截止日期和时间显示暂停状态。可立即恢复，暂停和恢复均不保存编辑中的自动回复方式。会话级手动接管与恢复入口保留。

合成测试入口为 `QqPlatformUiTest`。用 `ownerPickerTracksIncomingPrivateRoutesAndDropsStaleSelection` 的 `accountScreen=ownerCandidates` 检查正式入口中已打开弹窗随投影刷新、搜索、候选过滤、切号丢弃与选择提交。用 `temporaryPauseIsImmediateAndIndependentOfReplySettings` 的 `pausePicker`、`pauseCustom`、`pauseActive` 检查预设时长、手输和实际截止状态。用 `syntheticAccountPages` 的 `hosting` 和 `sharedHosting` 查看默认状态。合成投影不证明真实 QQ 私聊或实际发送。静态检查覆盖双语资源、旧提示引用、文档链接及围栏。

本轮离线执行 `gradlew.bat --offline :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest`，Debug 与仪器包构建通过，App JVM 283/283 通过，无跳过。设备验证另记。

共享账号的「自动回复方式」直接展开所选模式的控制项，手动控制显示开关状态，指定时段显示时区与起止时间，等待后自动回复显示等待时长。修改后显示待保存，保存后回读。用 `syntheticAccountPages` 的 `sharedManual`、`sharedWindow`、`sharedHosting` 依次核对手动关闭、时段与等待。

### 主人绑定候选真机合成复验（2026-12-18）

魅族 20 Pro、Android 16，独立临时用户仅对该用户关闭自动旋转，切换后确认竖屏。普通 Debug 应用与首版仪器包摘要前缀分别为 1AFC4B526240、3E15B86031DD。按 W10 分用户命令运行 QqPlatformUiTest 28/28、T04EntryFlowUiTest 4/4、T04PlatformUiTest 6/6、ManualReplySheetTest 1/1。此处仅将绑定相关断言用于验收。

QqPlatformUiTest#ownerPickerTracksIncomingPrivateRoutesAndDropsStaleSelection 使用 accountScreen=ownerCandidates，从平台页进入我的账号并打开绑定弹窗。新私聊候选到达后原弹窗刷新，去重并排除群、其他账号和旧安装。搜索无结果后清空搜索恢复候选，换号清除旧选择，确认提交通过。合成图在键盘收起、普通测试应用前台且无遮挡时取得。未读取真实联系人、登录或发送。旧暂停方案画面已单独归为中间版，不作为后续暂停行为的验收证据。本轮已清除测试包、恢复原用户并删除临时用户。

### 手动暂停与绑定设备验收（2026-12-18）

在 W04 同轮魅族隔离用户上使用普通 Debug 应用及仪器包（摘要前缀 CDBAB2FFA514、FD6DB27E10B2），QqPlatformUiTest 27/27、T04EntryFlowUiTest 4/4、T04PlatformUiTest 6/6、ManualReplySheetTest 1/1。加上 W04 宿主 22/22，合计 60/60，未跳过。

- temporaryPauseIsImmediateAndIndependentOfReplySettings 从托管设置点击「暂停托管」。范围为当前账号全部会话，可选 15 分钟、30 分钟、1 小时或自定义分钟数。取消不提交，0、负数和溢出输入不可确认。输入 7 分钟确认后立即显示截止时间及「立即恢复」，恢复后原手动开关仍关闭。unsavedIdentityBlocksQqStartAndOfflinePauseIsDisabled 验证离线保护。代回复不触发账号暂停。
- ownerPickerTracksIncomingPrivateRoutesAndDropsStaleSelection 复验打开绑定弹窗后收到新候选，换号清除旧选择。共享账号和 Bot 专属托管页均有独立暂停入口。通过 accountScreen 参数 sharedManual、hosting、pausePicker、pauseCustom、pauseActive、ownerCandidates 核对合成画面，未读取真实账号、聊天或登录码。
- 首批弹层存在底字透出。应用覆盖至 F57673B35D7F、仪器包摘要不变，QqPlatformUiTest 全组复跑 27/27。重拍预设、自定义及候选三图，均无底字透出，键盘和系统栏未纳入画面。仅为真机合成结果，真实 QQ 联验仍暂停。

### QQ 自动回复与账号类型即时生效（2026-12-18）

- 正式入口由 QqPlatformPage 进入账号类型、首次登录及托管设置。首次点选类型即应用对应默认配置并启动登录。后续切换仅确认一次，取消不写入，原有完整主会话公开回复权限将回到受限时在确认框提示。单类型平台仍只展示当前类型。
- QQ 共享和 Bot 专属均以「自动回复」控制三个互斥选项。关闭后收起并保留策略，时段输入无效或起止相同不可确认。托管变更按版本串行写入，写入期间合并后续点选，失败撤回未提交状态。账号暂停和立即恢复仍为独立操作。
- 静态核对双语资源键一致。执行 `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest --offline`，JVM 284/284 通过，含 PlatformHostingPolicyTest 9/9，无跳过。对齐专属账号的三项交互后增量构建 Debug 应用及仪器包通过，SHA-256 前缀依次为 2DC51F9062D9、EF55EB40C0FD。
- 更新 QqPlatformUiTest、T04PlatformUiTest 和 T04EntryFlowUiTest，覆盖延迟写入期间切换策略、拒绝后重试、暂停与策略独立、首次选择、取消及确认切换。此处仅记录编译与 JVM 结果，仪器执行、真实 QQ 和用户验收另计。

### QQ 自动回复与账号类型 · 真机合成复验（2026-12-18）

沿用 W04 本轮双包及临时用户。QqPlatformUiTest 27/27、T04PlatformUiTest 6/6、T04EntryFlowUiTest 首轮 3/4。最后一组的 platformRequiresSelectionBeforeStartAndPluginDetailsReadBackSamePolicy 第 96 行将非 QQ 共享平台按 QQ 的自动回复文字查找，单跑复现。应用不变，仅更新仪器包至 C95725654DE3，恢复非 QQ 手动模式及关闭状态检查后单项 1/1。含 W04 宿主组首轮 59/60，复验后所选 60 项均通过。

QqPlatformUiTest#syntheticAccountPages 分别使用 accountScreen 的 first、type、typeConfirm、sharedManual、sharedAlways、sharedWindow、sharedHosting、hosting 运行并取图，八次均通过。首次点选类型进入合成登录流程，后续切换单次确认，取消保留原类型。共享账号关闭时收起策略，开启后始终回复、指定时段和等待后回复互斥。关闭重开保留原选择，Bot 专属也显示同组策略。结合延迟保存、失败回退和权限收紧提示断言，T04.23 本轮增补在合成界面范围通过。未登录真实账号，未执行外部发送。仅在普通合成应用前台留存不含系统栏的预览。已清除并卸载普通测试双包，临时用户短时保留供后续隔离验证。

### napcatqq 展示名

平台与插件入口共用 napcatqq 展示名，聊天渠道保留 QQ，技术标识仍为 `qq`。同步中英文帮助、风险提示与首次登录 FAQ。平台和插件列表仪器断言改为核对精确小写名称。PlatformUiLogicTest 13/13，`:app:compileDebugAndroidTestKotlin` 通过，FAQ 最终文案经 `:app:processDebugResources` 验证。以上未运行设备断言。

### 联网搜索展示名

插件市场、已安装列表、详情、卸载确认与配置标题将 `web-search` 显示为「联网搜索」或「Web Search」。市场和已安装列表同时匹配本地化名称和插件 ID，输入 `web` 可匹配 `web-search`。详情保留实际 ID，配置按安装身份读取，沿用通用插件图标。工具名保持不变。

静态核对显示、搜索和配置引用，中英文资源 XML 解析通过。

### 直接绑定主人 · 模拟器合成复验（2026-12-20）

MuMu Android 15。按本轮验收要求在模拟器原用户运行合成仪器用例。最终 Debug 应用和仪器包的 SHA-256 前缀分别为 `F85851107FAA`、`88D06B5D2BB0`。12 个定向用例各有通过记录。

- 数据迁移和宿主同批通过 8 项。`Room21To22MigrationTest` 验证 Room 21→22。六项 `T04PlatformHostTest` 和一项 `PlatformHostSafetyTest` 覆盖无私聊记录直绑、旧主人权限撤销、旧回合拒绝、候选来源限定，以及账号和安装切换后的身份与规则隔离。
- QQ 和通用平台四项界面用例分别通过。覆盖经「平台」→ QQ →「我的账号」直绑、编号校验、换绑与失败保留、解绑确认和取消、通用 Bot 用户 ID、共享账号不另绑、账号类型切换保留白名单。直绑首次在点击「平台」标签前未获得 Compose 语义树，使用同一 APK 单项复跑通过。
- 首轮临时用户已切回并删除，最终复验结束后卸载两份测试包及其数据。复查无 Debug 或仪器包残留，原 Alpha 版本、更新时间及安装范围一致，本轮启动的模拟器已关闭。证据限合成 UI、宿主及本地数据库迁移，真实平台登录、收发和真机验收未执行。

## 2026-12-20 权限中心、三插件配置和微信平台页

- 「设置」进入权限中心。App 主会话与专属会话独立，按安装情况增加平台和定时执行入口。QQ 账号的 5 项工具开关与本人和其他用户授权分开，QQ、微信的快捷入口打开同一来源设置。微信仅本人单聊。文件权限用底部弹层选择范围，其余开关在行内操作。离线来源禁用，QQ 状态取实际连接阶段。
- 从平台和插件详情进入微信，支持扫码、微信要求时的验证码、重扫、恢复、停止和移除本机连接。微信不显示主人绑定、托管与引用设置。图片代回复使用系统选择器。仅有微信且没有主会话时，平台页显示激活人格入口，不显示 QQ。
- 联网搜索配置提供「探测」和「剩余额度」。未配置时进入密钥设置，用量不可用时保留网页读取。定时任务直达列表，筛选、详情、卡片仅呈现三态，当前无真实监控来源。
- GPT-6.1 Terra High 复查离线权限、连接徽标、单插件入口和页面操作。Android 15 模拟器实测发现文件范围弹层内外重复纵向滚动导致崩溃，已保留通用弹层的滚动。联网服务行与分组同名导致旧断言重复匹配，改为同时匹配同行的密钥状态。初次微信等待页没有取得 Compose 树，同版单跑和后续合跑均通过。
- 修复后 `ToolPermissionsPageTest` 7 项、`PluginUsageAndWechatTest` 5 项、`RuleAndToolPagesTest` 2 项合跑全部通过。另有 `T04PlatformUiTest` 原 7 项及新增微信单装无主会话场景、`T04PlatformActionUiTest` 2 项、`ScheduledTaskChatCardTest` 和 `ScheduledTasksAvailabilityTest` 各 1 项通过。均为 Compose 合成数据，新增场景模拟主会话状态变化。签名插件装卸和真实服务的证据另见 [W10](W10-集成与交付-feedback.md)。

### 2026-12-20 批量启动失败提示与微信单装复验

批量启动失败按实际来源显示。微信使用微信提示，未关联平台的失败使用通用文案，QQ 保留账号类型与原有提示。微信停止状态使用通用文案。GPT-6.1 Terra High 复审指出并复核无来源失败分支。

Android 16 隔离用户上用不预置插件的最终调试包运行 `T04PlatformUiTest` 的微信列表与详情运行状态、微信单装未启用人格、批量失败提示三项合成测试。前两项首跑通过。批量失败提示首次读取不到 Compose 树，同版单独复跑通过。未再扫码或外发。制品及清理结果见 [W10](W10-集成与交付-feedback.md)。

### 2026-12-20 ClawBot 入口与权限中心

平台、连接页、权限中心和会话渠道统一显示 ClawBot。移除微信人工代回复和手动选图。保留 QQ 人工代回复。

MuMu API 35 使用 Alpha Debug 代码 10，人工代回复 2 项、插件使用与微信 5 项、权限中心 7 项、平台界面 10 项、宿主定向 4 项共 28 项通过。首轮一项在 Compose 树就绪前失败，同包单独复跑通过。宿主覆盖微信自动回复与人工请求拒绝、换绑后的权限复查，以及 QQ 托管和人工重试。均为离线用例。

## T04.45 社区账号入口

- 平台列表、插件详情和「配置 → 工具」复用同一社区账号页。App 按当前安装提供的 `CommunitySettingsPresenter` 分流，站点名称及翻译随独立插件加载。登录只由前台点击发起。账号管理内二次确认退出，取消后返回账号管理。共享账号不提供主人入口，配置页不提供即时读帖和人工接管。
- 首审发现账号搜索字段与显示内容不一致、错误提示过于笼统、通用账号页可能误分流。现按明确的社区页面接口识别并区分状态。该接口当前使用方仅在系统 WebView 不可用时返回启动受限，连接和登录失败分别反馈。首次 JVM 测试还发现 Compose 内联返回导致生成类无法加载，已改为结构化条件分支并补测。
- 本批账号页完成独立静态复审。尚未交付真实主人候选、评论规则和任务编辑，不以页面入口代替这些能力或设备验收。
- 用户在魅族复现未选账号类型时点击「一键启动」误报「无法绑定此私聊」。批量启动在插件启动前就因缺少账号类型被拒绝，现对已识别的社区平台复用「请先选择账号类型」及对应英文。保留微信专用提示、QQ 既有处理和其他操作的错误映射，不自动选择类型或弹出网页登录。独审通过，`PlatformUiLogicTest` 15 项、`PlatformLaunchSelectionTest` 3 项、`CommunityPlatformPageTest` 7 项全部通过。尚未在真机复测新文案，元数据未加载时的通用回退另验。

### 2027-01-01 社区账号初始值与选择保存

- 用户要求首次一键启动无需手选类型，取代上轮仅调整报错的处理。页面与宿主共用插件支持的初始类型，小黑盒首次默认共享账号，自动回复关闭。已有选择优先，网页登录仍由前台用户发起。
- 复审补齐选择 Bot 后直接返回的问题。类型点选后按当前修订保存，保存期间拦截页面返回、系统返回与返回手势，结束或失败后恢复操作。实现已独立复审。定向 JVM 测试通过 43 项，其中社区页 11 项、界面逻辑 15 项、启动选择 3 项、启动设置 5 项、托管策略 9 项。实机交互与安装恢复另验。

### 2027-01-01 无主会话的平台入口

- [平台入口](../../../../app/src/main/kotlin/com/elymbot/android/ui/ElymBotApp.kt) 在未创建主会话时也识别已启用的动态平台，复用「启用主会话人格」。原有四个平台的处理保持不变。启用人格后仍按主会话授权加载平台列表。
- 独审通过。`PlatformUiLogicTest` 16 项和 `PluginUpdateAvailabilityTest` 6 项通过，无失败或跳过。覆盖仅动态平台、仅普通工具、无插件、原有平台和主会话已存在时的入口判断，以及更新信息对平台标记的保留。魅族安装的是修正前版本，这次没有更新手机或做页面复测。

## 2027-01-01 T04.45 任务中心及社区配置

- 按[用户决定](../T04-多平台接入与联网能力.md#2027-01-01-用户决定--任务中心与-alpha6)，保留原任务、编辑、详情、条件监控及入口。主会话右上角展开菜单和设置页可进入同一任务中心，按来源返回。手动创建不向聊天追加委托消息。新建时从定时任务和可用阅读平台中选择。
- [即时读帖与委托字段](../../../../app/src/main/kotlin/com/elymbot/android/ui/ReadingFields.kt) 复用正式工具授权和当前账号。主会话和专属会话可分别按获准来源请求即时读帖。即时阅读只向当前会话发出请求，不创建委托。分区按实取名称选择，主题和近似标签至少填一项，指定用户使用主页链接。
- 小黑盒配置分别进入日常浏览、委托管理。每次阅读帖数独立于计划和总次数。提醒需显式选择；无可用公开提及能力时不显示不可执行的发送选项。详情展示实际读取数、匹配数和日常摘要。配置界面不再增设权限管理、评论会话查看或人工接管。
- [账号与评论设置](../../../../app/src/main/kotlin/com/elymbot/android/ui/CommunitySettings.kt) 提供人格、白名单与开放回复、自动回复总开关、始终或指定时段和跨午夜设置。开放回复启用前需填写正整数上限。Bot 专属账号可手输主人用户 ID，候选只用于辅助选择。共享账号无主人配置。
- 主会话右上角展开菜单同时保留「定时任务」与「任务中心」。两者复用同一份数据，原页面仍可直接管理定时任务和条件监控。设置页新增独立入口，沿用原页面退出搜索的行为。
- Android 15 模拟器首轮验证通过主会话菜单、原任务卡片与返回路径、阅读来源与提醒选择、共享账号下的任务入口、开放回复上限拦截及保存、账号管理内取消退出。使用合成账号和假服务，公开提及的测试选项仅来自支持该能力的测试夹具。
- 设置页搜索可进入任务中心并返回。初版测试随后要求保留搜索输入框，和[一级页面](../../../../app/src/main/kotlin/com/elymbot/android/ui/PrimaryPage.kt)离开时结束搜索的既有逻辑冲突。修订为验证进入前过滤生效，返回后恢复完整设置和任务中心入口。未更改正式页面行为。
- 原位更新仪器包，宿主保持不变。仅复跑 `taskCenterOpensFromSearchAndReturnsToSettings`，单项通过，无跳过。以上 9 项界面与宿主用例最终全部通过，另有 2 项签名插件联验通过。已卸载两份调试测试包并确认没有包、进程及仪器登记。
