# W07 · 定时任务与监控 Feedback

## T04.18 任务状态与明确目标

- 定时插件持久化四态、完成时间与原因、明确目标、监控、工具授权、运行结果及动作回执。文件格式升至 3，旧格式读取时补算已接纳的计划次数。
- 工具支持查询四态与回执、提出带目标和监控的草案、完成与复启。扩展草案进入原任务确认流程，原来源确认须经宿主核实用户授权。普通已授权操作保持直接执行。
- App 任务运行收件箱保留目标与授权的结构化数据及动作回执。损坏的载荷返回空结果供宿主阻止执行。
- 定时插件继续使用 `plugins/scheduled-tasks/package-plugin.ps1`。独立签名打包证据见 [W02](W02-独立打包与插件生命周期-feedback.md)。

## T04.19 事件与轮询监控

- 宿主在到期时读取监控检查请求，调用授权检查回调。可用的事件流作为重新检查信号，取消订阅后释放监听。事件和轮询经同一持久化入口处理。
- 初始检查只建立游标。按来源、账号、安装身份和作者筛选新内容，按任务与内容去重。保存解析后的目标和逐动作回执。已送达和未知结果不自动重发，明确可重试的失败可在后续检查重试。
- 宿主须装配检查与订阅回调，核对当前工具授权、安装身份、账号和来源，并在实际发送前再次核验。

## T04.20 终止、复启与依赖恢复

- 单次任务在动作成功后完成。限次按接纳的计划运行计数，手动运行和空检查不计。到期与限次保留最后运行结果。持续监控在命中后继续。
- 手动完成及具有已保存授权条件的 Agent 完成操作校验任务修订。复启已完成任务须提供有效的新触发条件，保留旧回执。依赖恢复仅作用于依赖缺失状态。

## 验证

| 条目 | 方法 | 结果与证据 |
| --- | --- | --- |
| T04.18～20 | `:plugins:scheduled-tasks:testDebugUnitTest --offline --console=plain`，Gradle 9.9.1、JDK 17 | 25 项通过。`ScheduledTaskMonitorLifecycleTest` 覆盖初始游标、作者拒绝、事件与轮询去重、未知回执核实、限次失败计数、暂停不复活和带新条件复启。原有时间、权限、修订、去重及文件迁移测试通过。 |
| T04.18 | `:app:compileDebugKotlin --offline --console=plain` | 独立树编译受旧界面 `ScheduledTaskActionKind.COMPLETE` 穷举分支阻断，待 W09 合入复验。宿主与 codec 未出现编译错误。 |
| T04.18～20 | `ScheduledTaskRunCodecTest` | 已编写载荷、损坏数据与各类回执往返测试，待合入后运行。 |

## 限制与交接

- W04 需接入收件箱编解码、逐动作持久化、真实用户确认、授权检查与事件订阅回调。数据库需增加 `taskPayloadJson`、`actionReceiptsJson` 两个可空 `TEXT` 列。
- 真实平台事件、断网恢复、账号变更与设备自然唤醒尚未联验。当前证据为 JVM 合成测试，未进行设备、真实服务或用户验收。

## 2026-12-17 批次与逐动作重试复验

- 修复超出 100 条的检查页推进游标问题。超限页保留原游标并记录原因，合法页全部持久化后才推进。
- 重试仅选择具有唯一稳定动作 ID、已确认失败且允许重试的动作。成功、未知和不可重试结果保留。缺少稳定 ID 时不自动重试。运行请求携带重试动作集合，宿主须在实际调用前核对。
- 插件文件格式升至 4，兼容格式 1～3。App 运行载荷格式升至 2，保留旧格式读取。
- 新增超限与分页、混合回执跨重启重试、单次任务实际送达后完成测试。构建复验待运行。

## 授权来源与复验结果

- 创建、更新及复启草案的授权来源由宿主调用身份盖章。本人私聊授权绑定原平台安装、账号和交互者。工具输入拒绝授权来源字段，自动任务来源无权管理任务。旧授权缺少来源时阻止运行，须重新授权。
- 插件文件格式最终为 5，App 载荷格式为 3。旧格式缺少来源时保留空值，执行前拒绝使用。
- `:plugins:scheduled-tasks:testDebugUnitTest --offline --console=plain` 通过，29 项零失败。覆盖 101 条超限页与分页、混合回执重启、单次成功判据、面板与本人私聊盖章、原来源不匹配和模型伪造授权字段拒绝。
- App codec 的授权来源与重试范围往返测试已补，待宿主集成构建执行。T04.18～20 的正式入口、设备自然唤醒及真实平台授权仍需集成验收，当前保持 Checklist 未勾选。

## T04.18～20 正式宿主合成设备测试设计

- `T04ScheduleMonitorIntegrationTest` 使用临时签名的正式定时插件、内存 Room 数据库和隔离目录，经过 `ScheduledTaskHost` 的创建、收集、认领、回执、完成与复启入口。
- 受控事件触发和计划检查复用同一内容。测试检查无更新不产生运行、作者过滤、目标解析、混合回执只重试指定动作，以及依赖失效和恢复。
- 普通提醒与明确外发分别检查目标。手动运行和模拟 Worker 回调分别检查来源及调度模式。真实自然唤醒需单独的设备阶段证据。
- 使用 `t04ScheduleProbe` 和临时用户缓存中的签名插件、公钥。此轮仅编写测试，尚未执行构建或设备测试，待总控组合验证。

### 主树编译复验

- `:app:assembleDebug :app:assembleDebugAndroidTest --offline --console=plain` 通过。`T04ScheduleMonitorIntegrationTest` 已编译并打入仪器测试 APK。
- 设备测试需在临时用户的目标应用缓存目录注入当前 T04 定时插件包和对应公开 DER，并传入 `t04ScheduleProbe=true`。本轮未执行设备测试。

## 2026-12-17 定时工具声明修复

- 设备发现定时工具未进入宿主目录。插件现以工具源共用的 `elymbot.scheduled-tasks` 标识声明 `TASK_MANAGEMENT`。
- Core 实际 `ToolQuery` 与工具执行测试核对声明关联、开启时间感知时创建和重放、关闭时返回 `precondition_missing` 且无变更。
- `:plugins:scheduled-tasks:testDebugUnitTest --offline --console=plain` 通过。该回归使用合成宿主策略，正式宿主的设备验证仍待新版插件。
- `T04ScheduleMonitorIntegrationTest` 通过 `t04ScheduleVersion` 参数核对 `0.3.0-t04.3`。需重新签名并注入此版本插件及对应公开 DER。

## 独立复审（2026-12-17）

复审确认监控处理已移除 100 条截断，混合回执保留已有结果并标记可重试动作；实际发送端仍须联验严格按动作标识执行，设备及端到端证据待补。本次未运行测试。

## 独立复审补充（2026-12-17）

静态复审合成仪器测试：经过签名定时插件和 ScheduledTaskHost，但监控检查、授权和动作回执由测试回调模拟；不证明真实平台授权、实际发送或自然唤醒。当前尚未执行设备测试，不勾选相关项。本次未运行构建或设备测试。

## 独立审查补充（2026-12-17）

独立静态复审：定时插件 v2 的 TASK_MANAGEMENT 声明与工具 ID 一致，沿用宿主来源、时间及执行授权；探针要求显式传入 0.3.0-t04.3 并由宿主验签。未发现阻止该插件提交的问题。探针的设备执行结果仍待记录，模拟回执不等于真实外发。本次未运行测试。

## T04.18–20 独立证据核对（2026-12-17）

合并 29 项插件 JVM、第六轮正式面板升级保留及重启、第七轮签名 .3 宿主合成测试 3/3 后，三项仍有原文场景未定位完整证据：18 的对话创建修改及重启组合；19 的错误与失权分列、实际模型零调用及动作中断恢复；20 的持续监控成功后继续、到期停止和获授权 Agent 仅结束指定任务。暂不勾选。自然唤醒尝试未唤醒，主动对照已分开记录；19 原文要求分别记录，不将某 ROM 自然唤醒成功另设为勾选条件。本次未运行测试或设备。

## T04.18–20 补验与结论（2026-12-17）

- T04.18　`ScheduledTasksHandleTest.hostStampedAppMainRunsToolQueryJsonActionsAndRequestReplayThroughCore` 经 Core 工具查询、创建、修改及重放。`ScheduledTaskAcceptanceTest.dialogueMutationsReopenToTheSamePanelStateAndRejectStaleOrUntrustedRequests` 经宿主签发的对话来源写入文件，重开后面板与查询一致。旧修订、重复请求冲突、非管理来源和关闭时间感知分别被拒绝。结合第六轮正式面板升级保留及重启、P01 独立签名包验证，满足本项。
- T04.19　`ScheduledTaskAcceptanceTest.noChangeAndQueryFailureAdmitNoModelWorkAndRevocationIsDistinct` 检查旧内容、无变化及网络失败不产生运行，合成分发器的模型网关调用为零，新增内容正例调用一次。网络失败保留原因，失权进入依赖缺失。`continuousMonitorSurvivesSuccessAndInterruptedBatchDoesNotReplayDeliveredContent` 检查成功后持续监控、批内中断重开和去重。`ScheduledTaskMonitorLifecycleTest` 检查未知回执核实、部分失败重试及超限分页。第七轮签名 .3 宿主合成设备测试 3/3 通过。自然唤醒未执行成功验证，主动触发对照单列，模拟 Worker 回调不证明自然唤醒。
- T04.20　`ScheduledTaskMonitorLifecycleTest` 覆盖单次成功判据、限次失败计数、复启保留历史和暂停不复活。`ScheduledTaskAcceptanceTest.expiryStopsSchedulingAndAgentCompletionRequiresTheSpecifiedTasksCondition` 覆盖日期截止和授权 Agent 仅完成指定任务。手动运行不计计划次数，空检查不增加计数。
- `:plugins:scheduled-tasks:testDebugUnitTest --offline --console=plain` 通过，33 项零失败。首轮日期测试错误假定下次触发为午夜，修正后核对末次计划与午夜截止，复验通过。新增实现保存网络查询失败原因，后续有效检查清除原因。上述模型网关、平台回执均为合成测试；真实平台授权和发送仍按平台工作包验收。
