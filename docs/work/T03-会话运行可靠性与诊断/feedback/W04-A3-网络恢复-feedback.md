# W04 A3 · QQ 网络恢复 Feedback

## 实际结果

- **2026-12-14，宿主网络恢复信号接线。** Core 新增可选 `PlatformNetworkRecoveryProvider`；`PlatformRuntimeHost` 原接口未变。App 宿主在每次收集时注册 Android 默认网络回调，仅默认网络从不可用转为可用时发出事件；初始可用不发事件，Flow 取消时注销回调。Manifest 增加普通 `ACCESS_NETWORK_STATE` 权限。
- `AppPlatformRuntimeHost` 的网络上下文参数可空且位于原构造参数末尾，旧构造方式仍可用。正式会话入口创建宿主时传入 App Context。
- QQ 只在当前启动代次、宿主实例、OneBot 连接代次和连接状态仍一致时接受信号；收到后走既有 NapCat 状态与 OneBot 账号复核。网络事件监听随运行停止或宿主重绑定取消；未改变自动登录偏好或登录语义。
- 新增定向 JVM 合成用例，覆盖一次恢复事件仅触发一次状态与账号核验、稳定连接无后续轮询，以及停止后不再响应网络事件。未执行真实 QQ 登录或设备操作。

## 改动文件

- `core/src/main/kotlin/com/elymbot/core/contract/PlatformPluginContracts.kt`
- `app/src/main/AndroidManifest.xml`
- `app/src/main/kotlin/com/elymbot/android/session/AppPlatformRuntimeHost.kt`
- `app/src/main/kotlin/com/elymbot/android/session/AppPlatformNetworkRecoveryEvents.kt`
- `app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`
- `plugins/qq/src/main/kotlin/com/elymbot/android/plugins/qq/QqPluginEntrypoint.kt`
- `plugins/qq/src/test/kotlin/com/elymbot/android/plugins/qq/QqPlatformRuntimeMonitorTest.kt`

## 验证与限制

- 对照源代码检查了可选契约未改旧 host ABI、Android 回调按 Flow 生命周期注册/撤销，以及 QQ 事件的启动和连接代次围栏。
- 定向 JVM 测试已补充，按当前执行指令未运行 Gradle；因此尚无编译或自动化通过证据。Android 网络回调及正式 App/QQ 联动也未在设备验证。

## 复验调整

- **2026-12-14，guest 退出恢复夹具修正。** 当前自动登录默认开启，guest 退出后会进入自动恢复，不再以 `FAILED` 作为成功条件。`QqPlatformRuntimeMonitorTest` 用 `recoveryDelayOverride` 闸控首次退避；放行前确认旧网络事件订阅已撤销、旧 OneBot 监听端口实际关闭且未提前启动替代 guest。放行后连接恢复的合成 OneBot 客户端，确认只启动一个替代 guest，稳定观察期间不重复启动。按执行边界未运行 Gradle，等待总控定向复验。

## 总控复验结果

- 总控执行 `:plugins:qq:testDebugUnitTest`（筛选 `QqPlatformRuntimeMonitorTest` 与 `QqPlatformPluginHandleRetryTest`）及 `:plugins:qq:assembleDebug`，构建成功；两个测试类共 15 项，15/15 通过，无失败或跳过。前两轮在 guest 退出断言处的超时已复验通过。
- 总控执行 `:app:assembleDebug` 与 `:app:assembleDebugAndroidTest`，均成功。
- 未做设备切网或真实 QQ 账号测试；Checklist 不勾选。
