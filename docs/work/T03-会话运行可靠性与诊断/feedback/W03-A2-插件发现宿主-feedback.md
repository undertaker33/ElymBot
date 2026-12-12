# W03 A2-04/05/06 · 插件发现宿主与定时任务 Feedback

## 实际结果

### 2026-12-12 · App 插件目录、授权状态与自然语言定时任务

- `PluginRuntimeManager` 从已核验插件注册中保留精确 `ToolDefinition`，并将当前安装的只读发现信息写入同一 App 私有安装状态记录。启用插件在新进程恢复时继续从活动 runtime 重建定义；停用插件只恢复目录元数据，不加载或运行插件代码，保留原安装身份并报告 `DISABLED`。启用、安装替换和卸载均刷新状态；卸载后目录只在当前 runtime 生命周期内保留旧名称以回答精确查询，卸载记录从持久状态删除，下一次进程恢复不会保存卸载历史。发现条目不创建 `ToolSource`、注册收据或执行权。
- `AppToolAccessPolicy` 始终支持插件目录查询，从 PluginRuntimeManager 获取宿主持有的目录与实时安装身份。生命周期拒绝区分主动停用、卸载、重装替换、安装不可用；定时任务插件仍限 App 主会话、可信 `APP_MAIN` 来源和声明作用域。授权顺序先检查生命周期、会话和来源，再检查时间感知前提；来源不符时不返回用途或前提详情。时间感知关闭时，ScheduledTasks source 不进入本轮注册，但准确目录仍可被无参 `ToolQuery` 查询并报告 `precondition_missing`，不会被误报为未安装。
- `ElymBotApplication` 将同一 `TimeAwarenessPreferences` 实例注入会话服务与 App 授权策略，避免开关状态被重复实例缓存。手动任务 UI 流程未改动。
- 新增 Android 正式宿主集成用例，使用签名定时插件夹具、隔离文件与内存 Room，沿 `ElymBotSessionService`、`ReActAgentRuntime`、Core `ToolQuery` 和实际 `ScheduledTaskHost` 走自然语言创建及修改流程。脚本模型请求先无参枚举，再按准确名称/Schema 执行，检查时间、时区、重复规则、提示和修订；关闭时间感知后查询明确报告缺前提、无可执行 Schema，且任务未被误建或误改。用例还覆盖停用后同版本签名包替换时保留旧工具名作为仅禁用的查名映射、映射绑定新安装身份、旧身份替换拒绝、冷启动只恢复禁用目录，以及重新启用后由实际 runtime 定义替换目录。该替换测试只验证同版本包的替换安装流程，不证明跨版本定义变化；卸载后精确名称 `ToolQuery` 返回 `uninstalled` 且不含描述或 Schema。
- `runNowPersistsOnceAndWaitsForTheBusyMainSession` 的历史卡片检查改读 JSONL 正文，并检查 Room 中的 `POSITION_ANCHOR` 投影；执行回执与用户/助手内容继续按 JSONL 核对，App 会话投影和真实 reply delivery 状态仍保留断言。RunNow 用例在主会话首轮已启动、任务入队后关闭时间感知，验证排队的后台执行不依赖当前时间工具或任务管理工具。
- 变更文件：`app/src/main/kotlin/com/elymbot/android/runtime/pluginpackage/PluginRuntimeManager.kt`、`app/src/main/kotlin/com/elymbot/android/session/AppToolAccessPolicy.kt`、`app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`、`app/src/main/kotlin/com/elymbot/android/ElymBotApplication.kt`、`app/src/androidTest/kotlin/com/elymbot/android/session/ScheduledTaskHostIntegrationTest.kt`。

## 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| A2-04/05/06 App 与 AndroidTest 编译、打包 | `gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1；普通 `debug` variant；Android SDK | int4 对应构建 BUILD SUCCESSFUL，77 项任务，6 项执行、71 项最新。`compileDebugKotlin`、`compileDebugAndroidTestKotlin`、`assembleDebug`、`assembleDebugAndroidTest` 均通过；包含禁用状态查询及局部 Markdown 复制用例。int5 最新 APK 后续已实际在 Android 16 API 36 执行签名仪器测试，Gradle 任务明细未在本记录中提供。 | App 与 AndroidTest 源码及 Gradle 输出 |
| A2-04/05/06 签名 Android 集成复验 | `ScheduledTaskHostIntegrationTest#appMainNaturalLanguageTaskDiscoveryCreateUpdateAndMissingTimePrerequisite`；`ScheduledTaskHostIntegrationTest#runNowPersistsOnceAndWaitsForTheBusyMainSession`；启动参数 `t02ScheduleProbe=true` | Android 16 API 36；签名 `scheduled-tasks-probe.elymbot-plugin` 夹具；脚本 `ModelGateway` 与真实 App/Core/插件宿主链路 | int5 `OK (2 tests)`，无失败、错误或跳过；独立复审通过。覆盖自然语言创建/修改、关闭时间感知时前提状态、同版本签名包停用替换、冷启动停用目录、卸载后精确名称 `uninstalled` 查询，以及主会话忙碌时 RunNow 入队、JSONL/APP transcript 回复、平台目标失效回执、成功运行 receipt、禁用撤权和重新启用后新 run。 | `app/src/androidTest/kotlin/com/elymbot/android/session/ScheduledTaskHostIntegrationTest.kt` |

## 限制与待验

- 脚本模型提供固定的自然语言样例解析结果；该测试验证正式宿主调用链、插件权限、持久化和投影，不代表外部模型对任意自然语言解析准确率的真实服务验收。
- int5 签名 Android 16 API 36 仪器复验由集成负责人执行：上述两个 selector 2/2 通过，无跳过；独立复审通过。此前 int4 后发现的“停用后同版本签名包替换”查名问题已在 int5 覆盖。该测试仅验证同版本替换包的名称映射、当前安装身份与停用状态，未验证跨版本工具定义变化。本 Worker 未执行 ADB 或仪器测试。

### A2-04/05/06 剩余缺口（int5 验收快照）

- **A2-04：**int5 的签名正式宿主链路覆盖任务创建/修改和 RunNow 执行/回执；RunNow 排队操作由集成用例直接调用 App 主会话动作入口。签名 `ReActAgentRuntime → ToolQuery → ScheduledTasks` 路径尚未逐项实测 pause、resume、delete；既有插件单测与 host 直连接口覆盖不能替代这三项的完整生产工具调用验收。手动任务界面的原有确认交互也未做 UI 手工复验。
- **A2-05：**签名宿主用例通过脚本 `ModelGateway` 提供固定解析动作，证明正式调用、持久化和字段映射；它本身不验证真实模型解析。独立真实模型选择器已实际运行，模型主动调用了三个工具，但达到 8 次请求上限；完整自然语言创建、修改及持久化链路仍未证实。缺少时间、对象或动作信息时通过 AskUser 追问且不误建/误改的路径也尚未验收。详细证据见 `W03-A2-真实模型-feedback.md`。
- **A2-06：**int5 覆盖无参发现、精确名称调用、缺前提、停用/替换、未安装及聊天历史不落发现结果；Core JVM 与 fixture-free 路径另有来源拒绝和 ToolQuery 门槛覆盖。当前签名用例没有用生产 `AppToolAccessPolicy` 经真实 `ToolQuery` 重放一次被拒绝来源的完整设备链路；停用期间同版本替换没有证明跨版本工具名/Schema 的演进处理。来源拒绝的描述/前提不泄漏已由 Core 及 App policy 级测试验证，生产签名路径仍待此项补验。
- UI 手动确认保护未在本轮手工设备操作中复验；本次没有修改相关界面入口或操作行为。

### 2026-12-13 · signed-int8 后续复核

- 总控完成 signed-int8 复验。`appMainNaturalLanguageTaskDiscoveryCreateUpdateAndMissingTimePrerequisite` 现经正式 App 主会话的 ReAct→ToolQuery→签名 ScheduledTasks 插件调用创建、修改、暂停、恢复和删除任务；断言更新后的精确 wake、pause/resume 的 `REPLACE` 以及删除后清除 wake。先前 int6 的 revision 2/4 比较错误已改为比较 pause/resume 后的快照，int7 删除后改为读取任务列表；signed-int8 通过。
- **A2-04 仍待完成。** `runNowPersistsOnceAndWaitsForTheBusyMainSession` 的入队仍通过 `service.requestScheduledTaskAction` 直接调用 App 服务，后续任务执行与回执通过；目前没有签名 ReAct→ToolQuery→ScheduledTasks `run_now` 工具调用。A2-04 Checklist 明确要求通过工具立即执行，因此只关闭了其余 Agent 工具生命周期路径，整项不能勾选。手动任务 UI 确认交互本轮未手工复验。
- **A2-06 通过分层证据验收。** Core ToolRegistry/Runtime 的 108 项与 ToolRegistry 授权详情保护 15 项 JVM 回归通过；int5/int8 签名宿主覆盖准确名称与 Schema、查询后调用、缺前提、停用、未安装、生命周期变化和聊天历史不落发现结果。来源拒绝由 Core ToolQuery/ToolRegistry 拒绝语义、fixture-free ReAct 宿主用例和签名宿主对生产 `AppToolAccessPolicy` 的拒绝授权断言分别覆盖。仍没有单一的签名插件 + 生产 AppToolAccessPolicy + ToolQuery source-denied 组合设备用例；当前分层用例覆盖了各层契约，本项按验收条件关闭。跨版本工具定义演进不是本项要求，留作未覆盖范围说明。
