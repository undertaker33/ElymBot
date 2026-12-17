# W02 群队列与成员控制反馈

## 范围与实现

- 对应 T03.01、T03.05、T03.06 的 A04 及相关 A03/A11。按用户确认的 D07/A04，公共群只共享执行顺序，成员会话、历史、授权和投递保持隔离。
- `PlatformStorage.kt` 增加按安装实例、账号、群读取待处理及运行中触发的查询，并提供按 ID 查询入站记录。使用 SQLite 宿主插入顺序，避免使用平台提供的时间排序执行。
- `QqGroupExecutionQueue.kt` 校验已认证账号、安装实例、规范成员路由和公共群名单，提供队头判定与原成员控制身份核对。群历史的 `CONTEXT_ONLY` 不参与队列或控制。
- 队头读取与启动认领须在同一 Room 事务内完成。调用方须在执行和控制前复核当前绑定、账号和策略，并在运行结束或队头失效时唤醒其他成员队列。跨进程 continuation 持久化另阶段处理。

## 验证与限制

- 新增 `QqGroupExecutionQueueTest` 覆盖同群隔离、账号与安装实例变化、名单撤销、队头与控制身份。
- 新增 `QqGroupExecutionQueueDaoTest` 使用内存 Room 验证插入顺序及排除其他群、账号、实例和历史记录。
- 当前只完成静态检查，尚未运行 Gradle 或设备验证。正式服务入口与真实宿主控制联验需在共享服务文件交接后完成。

## 宿主接入

- `ElymBotSessionService.kt` 已在成员队列中按当前账号、安装实例和策略复核，启用群的队头与启动认领在同一事务核对。原轮结束后唤醒全部等待会话。
- 同成员输入经原始执行身份和实时绑定复核后可提交回答或转向。控制意图和入站状态先持久化，接受后投影，拒绝后回队，结果未知及进程中断时停留为未知，避免重复执行。
- 新增 `QqGroupQueueHostIntegrationTest` 使用真实 SessionService、Room、JSONL 和可控 Runtime，覆盖运行中转向、等待回答、其他成员排队及独立群执行。该测试使用合成 Runtime，不能代替真实 QQ 登录和投递验收。
- 共享句柄仅在有效回调内用于启动认领；已接受控制的恢复投影核对原轮平台路由。构建与设备结果由总控统一记录。

## 设备验证与复审返修

- 魅族 Android 16 / API 36 上，`QqGroupExecutionQueueDaoTest` 1/1、`QqGroupQueueHostIntegrationTest` 3/3 通过。测试使用 Room 和可控 Runtime，设备未登录真实 QQ。测试结束后用户已删除临时测试环境。
- Debug APK SHA-256 为 `5D4341E970DB11828346DE31358BF9ACCF743DC05B10B8B2165CE4B9125C2CC4`，测试 APK SHA-256 为 `465A9B84D26A681C063CA2432BF5979C7738DAAF548C2B5E77D780BF797CF42B`。
- 复审发现派发在退役部分入站后发生异常时可能遗漏唤醒。现仍核对实际离队记录并唤醒其他队列。未消费的队头保留原位，避免历史 I/O 失败时越序。
- 轮次结束提交失败时，中断恢复在同一事务将匹配的运行中入站标为未知。新增 `failedTurnFinishRetiresInboxAndUnblocksNextMember`，通过 Room 触发器注入结束提交失败，检查原轮中断、入站未知及下一成员执行。此返修与新增测试尚待总控重新构建和设备复验。

## 最终设备复验与原始清单闭合

- 魅族 Android 16 / API 36 对最终候选复验通过。`QqGroupExecutionQueueDaoTest` 1/1，`QqGroupQueueHostIntegrationTest` 4/4，包含结束提交失败后入站标为未知并唤醒下一成员的用例。群队列 JVM 3/3 通过。临时测试用户已清理。
- Debug APK SHA-256 为 `242ED9FAD68C6DD6385BFA05D713D844E0A1D3E9D3F48C3FCF9F2EE5BA9AE72B`，AndroidTest APK SHA-256 为 `A9C8B969E5C5C96B43DDC22B174CDFCDA5FBF74C5F57C364C36FDBC59787B87A`。Hydrogen 对返修的复审通过。
- 原始第 1 项结合 [W01 多来源契约](W01-A3-多来源契约-feedback.md) 的 Core JVM 126/126、[W04 合成契约](W04-QQ登录与离线恢复-feedback.md) 的 canonical route 与 BACKFILL 验证，以及本轮正式宿主入口的成员隔离、原成员控制和 DAO 顺序验证。暂停恢复保留原轮的 Core 契约已有覆盖。原始第 1 项勾选。
- 原始第 9 项结合 [W02 A01](W02-A01-MainActivity重试权威历史-feedback.md) 的三输入持久化、单个错误块、重试及新输入接续各一次，[W02 集成证据](W02-Android会话与持久化-feedback.md) 中 A2-08 的独立会话推进，以及本轮 Host 的其他成员排队、原成员转向和独立群先完成。原始第 9 项勾选。群成员的会话和历史独立，共享群执行顺序。
- 本轮使用合成平台输入和可控 Runtime，未登录真实 QQ。真实账号、在线消息与投递仍按后续验收范围处理。
