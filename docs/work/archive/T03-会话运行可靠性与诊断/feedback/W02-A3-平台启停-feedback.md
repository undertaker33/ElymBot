# W02 · Alpha.3 平台启停与投影

## 实施

- 对应 W07 第 14 项的平台恢复投影，以及平台明确退出后的手动启动边界。复用已有 App `/status`、`/compact` 集成证据和 QQ 插件登录测试。
- `ElymBotSessionService.kt` 将显式启停意愿与批量勾选分离。启动和重连成功后记录安装实例，停止先持久化意愿并停止运行。恢复在同一平台操作锁内复核停止状态和安装实例，避免旧恢复抢启或继承重装前的意愿。
- `PlatformProcessRestart.kt` 在 API 30 及以上读取本应用主进程退出记录，过滤旧记录与包更新附近的退出记录。用户请求退出后清除运行意愿，系统回收可恢复。API 26–29 无法可靠区分强停与系统回收，进程冷启动要求手动启动。旧版本缺少实例绑定时也要求手动启动。
- QQ 退出账号继续交由插件处理。QQ 自动登录设置的独立版本、安装身份和可选能力通过 `QqPlatformSettingsProjection.kt` 投影，旧插件无此能力时保持空值。

## 验证

- Windows JVM，Gradle Wrapper 离线执行 `.\gradlew.bat :app:testDebugUnitTest --tests '*PlatformProcessRestartTest' --tests '*QqPlatformSettingsProjectionTest' --tests '*QqAutoLoginSettingsBridgeTest' --tests '*PlatformBatchActionsTest' :app:assembleDebug :app:assembleDebugAndroidTest --offline --console=plain`，临时设置 Android SDK 环境变量。
- 增量复验 BUILD SUCCESSFUL，8 项通过，0 失败、错误或跳过。覆盖退出原因与时间边界、勾选和意愿独立、设置变更及旧能力投影、批量操作。Debug 与 AndroidTest 构建成功。
- 上述为 JVM 合成策略和投影测试及构建。尚未获得设备强停、系统回收和跨进程平台恢复的实际运行证据。真实 QQ 登录由 Stable 验收。

## 复审返修

- 检查上次初始化进程启动后可取得的全部本应用主进程退出记录。任一用户退出记录均清除意愿，API 30–33 的 `USER_REQUESTED` 与包更新时间相邻时允许更新例外。缺少退出证据时要求手动启动。
- 启动意愿保存失败时尝试清除意愿并停止运行，始终观察实际状态和发送变更。停止操作即使保存失败也执行实际停止并通知状态。
- 增加锁内恢复意愿复核测试与退出原因边界测试。设备探针 `PlatformProcessRestartInstrumentedTest` 需通过 `platformRestartProbe=arm` 启动，外部确认测试首选项的 `ready` 后强停，再以 `platformRestartProbe=verify-user` 验证。探针仅使用独立测试首选项，验证完成后清理。该探针可验证真实退出记录和初始化幂等，系统回收仍需独立设备证据。
- 返修后的编译、JVM 与设备验证待总控执行。

## 启停失败复审返修

- 启动和重连区分插件不可用与运行失败。保存意愿失败时恢复原意愿，仅停止本次新启动的运行；已经运行的平台保留运行状态。
- 重连后始终更新状态投影并观察实际账号。取消传播至调用方，已完成的启动或重连按原状态回滚。
- 本轮未运行 Gradle，编译和定向验证由总控执行。
- 重连回滚与启动共用运行中阶段判定，覆盖从 `FAILED` 重新启动后的保存失败和取消。

## 总控设备验证

- API 35 标准 AOSP，独立临时 Android 用户。运行探针 `arm` 写入独立测试首选项后执行 `am force-stop`。通过 `dumpsys activity exit-info` 确认退出原因 `reason=10 USER REQUESTED`、`subreason=21 FORCE STOP`。
- 随后运行 `verify-user`，1 项测试通过。确认旧运行意愿清除，同进程再次初始化保留新写入的意愿。探针在最后两行 `FAILED` 重连修改前执行，退出处理文件在此后未变化。
- Hydrogen 提出的失败回滚与通知问题已修复。停止失败时保留停止意愿，符合用户已确认的行为。该设备证据覆盖退出记录与初始化探针，尚未验证真实插件启停、系统回收或真实 QQ 登录。

## 最终复验

- 前述 4 个 JVM 测试类合计 9/9 通过。Gradle Wrapper 的 `:app:assembleDebug` 和 `:app:assembleDebugAndroidTest` 均构建成功。
- API 35 标准 AOSP 隔离用户中，`PlatformHostSafetyTest#qqAutoLoginActionRequiresMainSessionAndReportsUnavailableRuntime` 通过，1/1。该测试验证宿主会话授权和运行不可用时的结果。

## 魅族 API 36 正式入口与补测

- 总控在独立临时用户使用正式市场签名旧版 QQ，未登录账号。候选 APK SHA-256 为 `242ED9FAD68C6DD6385BFA05D713D844E0A1D3E9D3F48C3FCF9F2EE5BA9AE72B`，测试 APK SHA-256 为 `A9C8B969E5C5C96B43DDC22B174CDFCDA5FBF74C5F57C364C36FDBC59787B87A`。
- Setup 通过。拒绝通知权限后手动启动，系统信息确认前台服务运行且唤醒锁持有。强停后两者均消失，重新进入保持停止。允许通知权限后手动重启，服务和锁恢复。主动停止后服务消失、锁释放。
- 当次卸载返回 `UninstallCleanupPending`，临时用户已删除。该次结果不证明插件卸载清理成功。真实 QQ 登录、登录态续用与过期扫码仍留 Stable。
- 新增的补测选择器待总控验证。沿用 `PlatformManualStartIntegrationTest#manualPlatformLifecycle`、相同 UUID 的 `platformManualRunId` 和 `platformManualStage`。先执行 `setup`，再按需执行以下步骤，最后执行 `cleanup` 并删除临时用户。
  - 主动停止后的跨宿主检查运行 `after-stop`。先用 `restart-hold` 启动，出现 ready 后写入对应 command 文件，内容为 `stop`。总控模拟结束进程并正常打开 MainActivity，检查系统服务仍未运行。支持时使用 `--no-restart` 执行 `after-stop`，核对持久停止意愿、停止状态和勾选。普通 instrumentation 会强停进程，单独执行只能证明停止投影与持久值。
  - 模拟系统回收运行 `system-kill-hold`，传入 `platformManualNotifications=granted` 或 `denied`。ready 后由总控终止进程，正常打开 MainActivity，核对退出记录为非用户强停以及前台服务恢复。设备支持时用 `am instrument --no-restart` 执行 `after-system-kill`，并传入 `platformManualNoRestart=true`。此阶段核对退出原因、恢复后的等待登录与运行意愿，并主动停止。模拟进程终止不代表真实低内存回收。

## 当前 QQ 插件自动登录设置补测

- 待设备验证。独立临时用户中使用当前源码和一次性测试签名。用 PowerShell 7 调用 `scripts/package-plugin.ps1`，指定 `-PluginId qq -PublisherId synthetic.elymbot.tests -Version 0.0.1-autologin -HostApi elymbot-plugin-api-v1 -Abis @('arm64-v8a','armeabi-v7a','x86','x86_64') -EntryClass com.elymbot.android.plugins.qq.QqPluginEntrypoint`，通过 `-SigningPrivateKeyPath` 指定临时 RSA 私钥。打包后清除临时私钥，只向目标应用缓存目录 `qq-auto-login-<UUID>/` 传入签名包 `qq-0.0.1-autologin.elymbot-plugin` 和对应的 X.509 SubjectPublicKeyInfo 公钥 `publisher.der`。
- 分三次普通仪器调用运行 `QqAutoLoginIntegrationTest#signedPluginSettingsSurviveHostRestart`。保持 `qqAutoLoginRunId` 为同一 UUID，`qqAutoLoginStage` 依次传入 `disable`、`enable`、`verify`，每次重启宿主进程。首次安装后核对默认开启，关闭并回读。第二次恢复同一安装，核对版本 1 已关闭，开启并回读。第三次恢复并核对版本 2 已开启，卸载并清理测试目录。无论结果如何，结束后移除临时用户和本地测试制品。
- 每次重建内存 Room 主会话及宿主服务，使用隔离的插件目录、真实插件加载器、`qqPlatformSettings` 和 `updateQqAutoLoginSettings`。仅验证设置写入与恢复。未启动 QQ 平台，未覆盖正式目录信任链、界面点击、真实账号登录与登录态恢复。

## 魅族 API 36 跨进程复验

- 魅族 20 Pro、Android API 36，独立临时用户。Debug APK SHA-256 `212B52F35976B602BDE6B0D1615E729A6D0CEB85C3F6C908C29E98B9E5DA2A0F`，AndroidTest APK SHA-256 `24CA88BA454155FD0752BE851014FFDABCF2C4D264387F539145FB5898BAD382`。
- 市场签名 QQ 未登录。拒绝通知权限后启动至 ready，强停后正常打开 MainActivity，使用 `--no-restart` 执行 `after-force-stop` 通过，平台保持停止。
- 允许通知权限后执行 `restart-hold`，ready 后写入 stop 命令。结束宿主并正常打开 MainActivity，服务保持停止；`--no-restart` 的 `after-stop` 通过且 PID 一致。
- 执行 `system-kill-hold` 至 ready，仅对临时用户进程发送 SIGKILL。正常打开 MainActivity 后新 PID 恢复前台服务和唤醒锁，`--no-restart` 的 `after-system-kill` 通过且与恢复进程 PID 一致，主动停止后资源释放。此项模拟系统回收，未观察到实际低内存回收。
- 当前 QQ 源码测试签名包使用 arm64-v8a，包与公钥设备哈希一致。Debug APK SHA-256 `56B5F951590862F547C7602D7D3807645D3612371C42851031B993CC68C9067D`，AndroidTest APK SHA-256 `3E5F131C13247937341BDB79095AB08EC6728B6CE539E4BA34844B4EDF26E923`。按同一运行 ID 分三次独立进程执行 `QqAutoLoginIntegrationTest#signedPluginSettingsSurviveHostRestart` 的 disable、enable、verify 均通过。覆盖真实插件加载及自动登录设置版本恢复，未登录真实账号。
- 复用 A2-11/12 的 App 状态与压缩命令证据。结合上述宿主恢复投影和平台启停实测，原始第 14 项满足条件。未覆盖真实 QQ 登录与在线续连。
