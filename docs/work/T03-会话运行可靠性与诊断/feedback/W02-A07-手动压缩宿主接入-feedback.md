# W02-A07 手动压缩宿主接入 Feedback

## 实现

- Core 增加可选 `/compact` 命令名和参数校验；App 将它接入现有 `send` 命令入口，并支持保存的自定义别名。
- 手动压缩先在会话串行门外完成历史就绪，再于门内检查可写、无运行 turn、无待投影的历史可见回复，并原子登记本会话预留。Core 请求和摘要模型调用在释放串行门后执行；预留期间 App 新 turn、retry、计划任务、checkpoint/restore、persona 切换和历史投影遵守同一门并拒绝或等待，避免历史快照并发变化。
- 会话读取在压缩预留期间跳过会改写历史的就绪协调，使新开的 `Conversation` collector、`/status` 与既有 `stop(sessionId)` 可响应。停止或调用方取消都会等待压缩退出并清除预留；完成后重新唤醒本会话的计划任务和平台入站队列。
- 平台命令解析仍不接收 App 专属 `/status`、`/compact` 名称；没有新增 QQ 命令权限。
- 结果、无变化、不可用、失败和停止文案均来自中英文资源。

## 定向覆盖

新增 AndroidTest `AppCompactCommandIntegrationTest`，通过真实 `ElymBotSessionService`、Room 和 JSONL 历史存储覆盖：

1. 自定义别名完成压缩并提交覆盖第 1–3 轮的摘要；通过 `HistoryReader.read(HistoryReadRequest)` 读取原始 turn，确认压缩保留原始历史。再次压缩时 Core 会把既有摘要作为候选输入；相同模型输出不能严格降低估算，因此应返回 `NO_STRICT_REDUCTION`，且保留原摘要的 ID、范围和内容。
2. 没有安全前缀时返回明确的无变化结果，不调用摘要模型。
3. 已有 Agent turn 时拒绝压缩，不调用摘要模型。
4. 压缩中重新收集 `Conversation` 可观测压缩状态；普通 App turn 和 retry 返回 Busy，`/status` 仍报告压缩阶段，既有 `stop` 能取消压缩并正常返回。
5. 调用方取消时，`send` 等待后台压缩退出并清除进行状态后再返回，不遗留摘要。

Core parser 定向测试覆盖可配置别名、无参数限制，以及默认别名没有在未配置时暴露。

## 验证状态与限制

首轮 `:core:test` 的新增 parser selector 通过，`:app:assembleDebug` 和 `:app:assembleDebugAndroidTest` 均成功。代码审查随后发现 completion 发布与压缩状态清理之间存在竞态，以及调用方取消时 join 可能提前退出；已补上收尾等待和非取消清理，并在正向 AndroidTest 中增加紧接着的第二次压缩调用。先前 Android16 定向批次在 150 秒后超时；复核定位到历史就绪协调重入同一 `Mutex` 导致死锁。已将历史就绪移到会话门外，压缩模型请求移到短时预留门之外，并为普通 send、stop、调用方取消及新 collector 增加有界等待覆盖。死锁修复后的 Android16 批次在 7.633 秒内结束，5/6 selectors 通过；唯一失败是正向 selector 仍把第二次压缩误判为无安全前缀并期望仅一次模型调用。实际 Core 选择逻辑会把首个摘要再次纳入候选；相同摘要输出按设计返回 `NO_STRICT_REDUCTION`。已修正该 AndroidTest，保留单独的无安全前缀零调用检查；修正后复验结果见下。

最终复验构建使用冻结的 A07 改动，并包含同一候选中独立审查后复制进来的五个 W05-A09 媒体缓存文件；本 Feedback 只记录 A07 行为和 selector，不包含 A09 实现结论。第一次组合构建被 A09 `PrivateAssetStore.kt:178` 和 `:269` 的编译错误阻断；owner 修复后组合构建成功。正向 AndroidTest 的夹具断言已更正，需重建 AndroidTest 并复验该 selector。

更正后的 `:app:assembleDebugAndroidTest --offline --no-daemon --console=plain` 构建成功，24 秒，60 tasks 中 5 个执行、55 个 up-to-date。App APK 未变：19,864,951 bytes，SHA-256 `4173DE79C4325FC5B2669DEA268F52E7E53F80812AF468FFC9FC1096EA0EB5F5`；新 AndroidTest APK：3,125,042 bytes，SHA-256 `CDC61F41E4D1F6788D4D86AD719C4935DB66B7146598A8B5036ABC4F9C62EDCC`。已使用新测试包复验正向 selector，结果见下。

Android16 API 36 设备验收已完成。先前 5/6 批次使用相同 App APK（19,864,951 bytes，SHA-256 `4173DE79C4325FC5B2669DEA268F52E7E53F80812AF468FFC9FC1096EA0EB5F5`）和旧 AndroidTest APK（3,125,042 bytes，SHA-256 `506E54825D151C6016E5EA395A7D4EA078532F6B76CF1AF0E8C3441982533311`），历时 7.633 秒；唯一失败为上述正向 selector 对第二次压缩的旧断言。新 AndroidTest APK 对同一目标 selector 返回 `OK (1 test)`，2.037 秒。合并两批证据后，五个 A07 selectors 与独立 `/status` 回归共 6/6 通过；其他四个 A07 selectors 和 `/status` 使用相同 App 与未变更的测试方法通过，修正后的 selector 使用新 AndroidTest APK 通过。已恢复原设备用户并删除 QA 临时用户。

Hydrogen 仓库要求审查因 `RESOURCE_EXHAUSTED` / HTTP 429 未能完成；A07 生产改动仍在工作区待该项独立审查。没有覆盖 Compose UI 上的压缩控件或状态卡，也没有验证真实模型服务。

- `:core:test --tests com.elymbot.core.command.DefaultSlashCommandParserTest.parsesOnlyConfiguredCompactNameWithoutArguments`
- AndroidTest selectors:
  - `AppCompactCommandIntegrationTest#appCompactCommitsStrictReductionAndHistoryReadRetainsOriginalTurns`
  - `AppCompactCommandIntegrationTest#appCompactReturnsSuccessfulNoChangeWhenNoSafePrefixExists`
  - `AppCompactCommandIntegrationTest#appCompactRejectsRunningTurnBeforeCallingSummaryModel`
  - `AppCompactCommandIntegrationTest#stopCancelsCompactionWithoutLockDeadlockAndStatusReportsCompacting`
  - `AppCompactCommandIntegrationTest#callerCancellationJoinsCompactionBeforeReturning`

AndroidTest 使用假的模型网关和 Agent Runtime，不访问真实模型或网络。原始历史检查直接通过 Core `HistoryReader` 契约读取同一个 JSONL 存储，没有替代或覆盖正式的工具插件运行验证。Android16 设备验收只覆盖上述定向 selectors，不覆盖真实模型或网络。

Compose 尚未展示压缩状态或专用停止按钮；服务已经在 `Conversation.compacting`、`Conversation.canStopCompaction` 和现有 `stop(sessionId)` 中提供状态及动作，页面改动不属于本范围。
