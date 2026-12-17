# W02 A3 挂起恢复

- App 启用共享的 Room 续接存储。启动时校验槽、检查点和运行中的原 Turn，保留有效的暂停及等待回答状态，其他运行按既有中断规则处理。
- 从原消息、会话绑定和平台入站重建发起者。App 主会话的定时任务管理权限按当前唯一主会话记录重新核定。平台恢复等待实际安装实例、账号和策略校验，未就绪时保留原队列和挂起槽。
- 按原 Turn 模型配置重新取得凭据租约，校验原快照标识并拒绝覆盖活跃租约。冻结输入保留原模型选择和图片引用，工具按当前注册与权限重新检查。恢复前重新登记输入，支持再次挂起。挂起期间从启动开始保护会话工具结果，停止与终结清除对应槽。
- 新增 `AppTurnControlIntegrationTest#restoredPauseCanResumeAndCommitAnotherPauseOnTheSameTurn`，使用宿主暂停和取消作用域模拟进程结束，验证保留原轮、恢复后再次暂停及停止清槽。
- 新增 `AppTurnControlIntegrationTest#restoredModelLeaseRejectsConcurrentOwnersAndClearsOnClose`，覆盖快照标识校验、凭据校验、并发租约互斥和释放后旧映射清理。测试凭据使用现有凭据库并在结束时删除。
- 本次执行静态调用链核对及 `git diff --check`。构建与 Android 测试由总控统一执行，设备进程重启和本人 QQ 接管仍需对应验收。

## 审查返修

- 非停止的作用域取消保留精确挂起槽与工具结果保护，停止仍清除对应槽。允许待 AskUser 投递状态交 Core 核对现有回执，未知外部结果不重发。
- 专属会话本地重试重建 App 发起者。原视觉模型服务删除时提前报告模型缺失。定时插件恢复为可用后主动唤醒挂起与排队任务。
- 增加专属重试挂起恢复、待投递问答恢复、固定视觉服务删除的宿主测试。新增 `ScheduledTaskHostIntegrationTest#deferredContinuationWakesWhenTheSameInstallationBecomesActive`，使用签名探针和合成检查点验证同一安装实例从未就绪变为启用后唤醒原轮。
- 总控报告返修前魅族 API 36 独立临时用户测试通过，`AppTurnControlIntegrationTest` 5/5、`QqGroupQueueHostIntegrationTest` 4/4。测试用户已清理。对应 Debug SHA-256 为 `BDB8978F5E75EAA831A9C0A75D3F0A4B7827669FF615B7CC5486EB1A5785EFFA`，AndroidTest SHA-256 为 `5AA90C18B3D536F3B10DC8B16587B5CA5C0B38F6ADC9381F94538B8739FB3AB2`。返修后的构建与设备复验待总控执行。
- 恢复轮启动失败和启动兜底统一核对执行键与挂起状态，非停止取消保留有效槽、运行状态及工具结果保护。扩展 `restoredPauseCanResumeAndCommitAnotherPauseOnTheSameTurn`，在宿主作用域关闭后触发恢复，检查原槽及运行状态，再由新宿主继续并停止。后续验证见下。

## 验证结果

- 首轮设备验证 16/16，包括 AppTurnControlIntegrationTest 8/8、调度恢复 1/1、Cleaner 3/3、QQ 群 4/4。
- 后续一次数据库关闭后的 AppTurnControl 重试 8/8。夹具的 scope 已在后续接管改动中调整为等待取消完成。
- 最终在魅族 API 36 临时用户下复验，AppTurnControlIntegrationTest 9/9（包含另阶段接管）、QQ 群 4/4、结果恢复 1/1、清理 4/4。设备临时用户已清理。
- JVM 定向测试 TurnStartupTest 2/2、QqGroupExecutionQueueTest 3/3。
- Debug SHA-256 为 `45B19DEF8BAEB33A458D6748BA49E221396D23033B9A57015D7D72CD4DE396BD`，AndroidTest SHA-256 为 `30668308EDC3827B15FBD0FC3E2FE1AA6BDAEEBE355473A9D6776F79780BFAC2`。

## 群问答与本地重试补验

- 总控报告魅族 API 36 隔离用户中，`RoomJsonlPositionLedgerTest#retryServiceRestoresOriginalAppInitiatorAndAskUserDeliveryCapability` 1/1、`QqGroupAskUserRestartIntegrationTest#restoredGroupQuestionAcceptsOnlyItsInitiatorAndStopRejectsLateAnswer` 1/1 通过。前者核对本地重试恢复 App 原消息身份和问答查询能力，后者使用合成 QQ 平台和真实宿主核对群问答恢复。
- 本批锁序与过期轮选择器通过，临时用户及测试数据已清理。真实 QQ 在线送达仍待独立验收。会话缺失的预检分类新增测试待复验。
