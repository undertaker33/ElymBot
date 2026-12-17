# W05 A3 · 无人格首次启动保活状态

## 改动

- `ElymBotSessionService.observePlatformRuntime()` 提供独立于主会话和 UI 授权的只读进程平台快照。快照从插件恢复状态、已安装平台状态及真实运行 phase 投影，不调用 UI 平台操作。
- Application 前台服务控制器与诊断快照读取同一进程观察流。恢复未完成或平台运行状态不可观测时保持 `UNKNOWN`；恢复完成且无活动运行时投影 `NOT_REQUIRED`；任一平台处于保活 phase（包括 `STOPPING`）即投影 `REQUIRED`。
- UI `platformConnections(sessionId)` 原有主会话授权判断保持不变。
- 两个已有 Android 后台集成用例改为等待进程观察恢复完成。新增首次启动无人格的真实 Application 仪器用例，断言无 persona、无主会话、平台恢复后服务状态为 `STOPPED`，且没有启动前台服务。用例不发布合成运行状态，也不启动假服务。
- JVM 用例覆盖恢复前未知、恢复后空平台集已知停止、真实活动 phase、未知平台与已知活动并存，以及诊断的无人格空集与不可观测状态。

## 验证与限制

- 本轮未运行构建、自动化测试或 ADB。新增 JVM 与仪器测试仅为源码交付，尚无执行结果。
- 首次无人格向量需要在全新的 Android 临时用户中运行；本轮未执行设备验收。

## 2026-12-14 · 集成复验

- 总控在主树最终映射合并后执行 `:app:assembleDebug`、`:app:assembleDebugAndroidTest` 与定向 JVM 测试；Stable Debug 为 `0.2.0-debug`。`DiagnosticSnapshotProjectionTest` 6 项与 `PlatformForegroundRuntimeTest` 12 项通过。
- Android 16 / API 36 独立临时用户运行 `PlatformForegroundServiceLifecycleTest#firstLaunchWithoutPersonaSettlesToStoppedWithoutStartingForegroundService` 两次，均通过。用例核对无 persona、无主会话、Application 平台恢复完成后投影 `NOT_REQUIRED` / 服务 `STOPPED`，且没有启动前台服务。
- 原 3 项生命周期用例与 `A2BackgroundNotificationDeviceTest#syntheticPlatformForegroundServiceSurvivesOptionalObservationThenStopsWithoutRestart` 共 4 项在平台映射合并前通过；该结果不记作最终 helper 合并后的复验。
- 临时用户测试完成后已卸载候选包、恢复原用户并删除临时用户。Checklist 未修改；本段记录构建、JVM 和仪器测试证据，不代表正式版或用户验收。
