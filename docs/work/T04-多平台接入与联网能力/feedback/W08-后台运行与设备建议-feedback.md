# W08 · 后台运行与设备建议 Feedback

## 实际结果

- T04.21 复用现有前台服务、按平台运行意图、网络恢复、通知目标与诊断链路。批量启停按实例并发处理，普通失败独立返回，调用方取消继续传播，结果按插件排序。诊断新增固定失败类型计数，未知平台不掩盖已知失败类型。报告不包含账号、正文、登录码或凭据。
- 启动意图按安装实例保存，显式停止清除该实例的恢复意图。系统重建时依据退出记录与安装身份恢复；恢复入口再次核对运行意图。消息通知携带原会话目标，Activity 导航接线由 W09 负责。
- T04.22 根据处理器核心数、总内存、可用内存和系统内存压力估算档位。NapCat 权重为 3，普通平台为 1。分别提供在线权重、会话并行数、模型请求并发建议。手动覆盖可保存或清除，建议不限制平台启停。

## 验证

| Checklist 项 | 方法或命令 | 环境及版本 | 实际结果与证据等级 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| T04.21 | `PlatformBatchActionsTest`、`PlatformProcessRestartTest`、`PlatformForegroundRuntimeTest`、`PlatformMessageNotificationTest`、`PlatformNotificationRouteStateTest`、`DiagnosticSnapshotProjectionTest`、`DiagnosticPipelineTest` | JVM 单测 | 通过。覆盖独立失败、恢复意图、前台状态、通知路由与诊断脱敏 | 对应 `app/src/test` 测试 |
| T04.21 | `:app:assembleDebug :app:assembleDebugAndroidTest --offline` | Android 构建 | 两个 APK 编译成功。`PlatformNotificationActivityRouteTest`、`PlatformForegroundServiceLifecycleTest` 未在设备执行 | 对应 `app/src/androidTest` 测试 |
| T04.22 | `PlatformDeviceRecommendationTest`、`PlatformLaunchSelectionTest` | JVM 合成输入 | 通过。覆盖三档、内存压力、NapCat 权重、用户预算及异常偏好 | 对应 `app/src/test` 测试 |

以上 JVM 测试使用 `:app:testDebugUnitTest --offline` 按上述测试类过滤执行，共 86 项通过，失败与跳过均为 0。构建与测试在同一工作树执行。

## 设备验证矩阵

以下为合成输入的推算，供设备代理按实际设备能力验证。内存单位为 GiB。

| 输入 | 建议 | 平台组合 | 会话 / 模型请求 | 后台存活、响应与异常 |
| --- | --- | --- | --- | --- |
| 8 核，总内存 8，可用 4，无内存压力 | 高档，可全开，权重 8 | 六个平台含 NapCat | 4 / 3 | 未实测 |
| 4 核，总内存 4，可用 2，无内存压力 | 中档，权重 3 | 三个普通平台，或 NapCat 单开 | 3 / 2 | 未实测 |
| 2 核，总内存 4，可用 1 | 低档，建议单开 | 普通平台单开，或 NapCat 单开 | 1 / 1 | 未实测 |
| 手动覆盖权重 8、会话 5、请求 4 | 保留用户配置 | 可自行选择组合 | 5 / 4 | 未实测 |

设备验证分别记录前台主动启动、锁屏后自然唤醒、网络恢复、显式退出、失败实例及其他实例状态，检查冷暖启动通知是否进入原会话。真实平台登录与收发另由对应平台轮次验证。

## 限制与待验

- 核心数仅用于处理器能力的粗略估计。各档阈值和权重尚未经多档真机性能测量校准。
- 自然唤醒、内存压力下的实际存活与平台真实登录需设备及服务证据。用户验收由总控汇总。

## 独立复审（2026-12-17）

复审设备估算、配置与诊断的静态实现及现有 Feedback；现有数据为合成验证，性能档位、后台存活与设备通知仍待真机验证。本次未运行测试。
