# W05 · Android后台与诊断 Feedback

## 实际结果

- 新增事件码限定的运行日志存储，只接受固定级别、组件与事件枚举；当前日志与一份轮转日志各自有 256 KiB 上限，不记录异常文本、会话正文、工具内容、凭据或路径。
- 新增显式用户现象的有界脱敏，覆盖常见凭据、邮箱、手机号、IP、坐标、标注地址、街道地址、URL 和私有路径格式。诊断快照只含状态码、聚合计数、构建版本和缓存量；报告生成器与智能诊断输入构造器本身不调用模型。
- 新增大小受限的诊断 ZIP，内含脱敏 Markdown 报告与固定事件码日志。Android 导出服务仅经 `.diagnostics` FileProvider 暴露 `cache/diagnostics/exports/`，提供受授权的 URI 分享、SAF 保存和 GitHub 新 Issue 预填 URI。
- 新增统一缓存清理协调器，以同一互斥锁串行化资源租约与各缓存持有者清理；诊断导出缓存持有者只识别本模块生成的 ZIP 和临时文件。
- 本里程碑为独立诊断底座。W02 的会话快照、W01/W02 运行状态聚合、W03 缓存持有者及 W06 页面尚未接线；`AndroidDiagnosticExportService` 需要调用方注册 `DiagnosticExportCacheOwner` 后使用。

## 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.13 / A09` | 编写定向 JVM 测试；执行 `gradlew.bat :app:testDebugUnitTest --tests com.elymbot.android.diagnostics.DiagnosticPipelineTest --console=plain` | Windows PowerShell、仓库 Gradle Wrapper、Android SDK；未使用设备 | 未进入测试执行。`compileDebugKotlin` 被同一工作区 W02 改动阻断：`JsonlSessionHistoryStore.kt` 缺少 `kotlinx.serialization.json` 可解析依赖；`ElymBotSessionService.kt:3488` 未处理 W01 新增的 `AgentEvent.Snapshot`。编译输出没有指向 W05 文件的错误。 | `app/src/test/kotlin/com/elymbot/android/diagnostics/DiagnosticPipelineTest.kt` |
| `T03.13 / A09` | `git diff --check` | 本地静态检查 | 通过；检查时工作区包含其他 Worker 的并行改动。 | W05 源码与测试文件 |

测试覆盖已编写：凭据与常见地址脱敏、日志轮转与非法行忽略、报告和 ZIP 内容检查、缓存租约保护及清理并发。测试因上述 App 编译错误未运行，Checklist 项保持未验。

## 限制与待验

- 待 W02 完成 Kotlin Serialization 依赖与 `AgentEvent.Snapshot` 消费分支后，重跑上述定向测试；随后按 W02/W03/W04 最终接口在 `ElymBotApplication` 和实际持有者处接入。
- 目前没有 PRoot 输出采集、前台服务、通知路由、Android FileProvider 分享/SAF 真正调用、智能诊断模型请求或设备验收。无模型时本地预检和导出数据构造不依赖模型。
- 脱敏面向已知格式；自由文本地址等非典型输入需要后续合成敏感标记验证，并按实际发现扩充规则。运行日志接口本身不接收自由文本。

## 复核修复与定向复验（2026-12-05）

以下结果更新并覆盖此前“未进入测试执行”的状态；初次受并行 W02 编译问题阻断的记录保留作为过程证据。

- 导出事务在取消时以 `NonCancellable` 完成租约释放和孤立归档删除；取消不记录 ERROR。`cleanAll` 继续传播 `CancellationException` 并停止清理后续持有者。导出缓存持有者通过 `AndroidDiagnosticExportService.registerCacheOwner()` 从实际导出目录注册，清理会删除全部已完成且未受租约保护的本模块导出。
- 脱敏回归覆盖 JSON 引号凭据、Basic 与常见前缀令牌、`ws`/`wss` URL、正斜杠 Windows 路径和 Android 私有路径。GitHub Issue 预填只接受无用户信息、端口、查询或片段的规范 HTTPS 仓库新建 Issue URL；标题与正文有界，Issue 正文压缩，复制报告仍保留完整脱敏 Markdown。
- 定向 JVM 用例验证导出写入/交付取消后的清理与租约释放、清理取消传播、缓存保护/清理、报告长度与 Issue 链接校验。无 ADB 或设备操作。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.13 / A09` | `gradlew.bat :app:testDebugUnitTest --offline --console=plain --tests com.elymbot.android.diagnostics.DiagnosticPipelineTest` | Windows PowerShell、仓库 Gradle Wrapper、Android SDK；JVM 单元测试 | 通过，14 项测试，`BUILD SUCCESSFUL`（2026-12-05）。 | `app/src/test/kotlin/com/elymbot/android/diagnostics/DiagnosticPipelineTest.kt` |

尚待 W02/W03/W04/W06 最终接口完成后的 App 接线与整包验证；调用方还需在服务初始化阶段调用一次 `registerCacheOwner()`。本次验证未覆盖 PRoot 输出采集、前台服务、通知路由、FileProvider/SAF 的 Android 运行时调用或设备行为。未知格式的自由文本地址仍可能超出当前合成脱敏规则；运行事件接口不接收自由文本。

上段限制记录的是诊断独立底座首批；下方记录覆盖其后的后台首批及 Application 装配状态。

## 2026-12-05 后台与容器首批（冻结待验证）

### 改动

- `ElymBotApplication` 的后台 hunk 按主会话的 `platformConnections` 实际状态启停 `PlatformForegroundService`；平台恢复未完成或状态未知时不改变服务，`STOPPING` 保持到平台报告停止。Activity 恢复时按最近已知状态重试受后台启动限制拒绝的前台服务请求。
- Manifest 声明 `specialUse` 静默前台服务、通知/唤醒锁权限和 Android 专用 subtype。服务使用独立低重要度静默通知渠道；通知权限被拒时记录固定事件但继续服务。唤醒锁在服务停止/销毁时释放。
- PRoot 启动使用打包 `libproot.so` 中可见的 `--kill-on-exit` 选项。为避免把协议输出写入诊断，只采集 stderr；每行先限长、脱敏后进入双文件有界轮转。进程实际退出后记录固定事件、释放临时目录租约并清理专属目录。清理不跟随目录内符号链接；活动目录由 OS 文件锁保护，目录租约不暴露给 guest `/dev/shm`。
- 诊断导出会附带有界脱敏的 `container.log`，并注册容器日志、PRoot 临时目录和导出 ZIP 的缓存持有者。`ElymBotApplication.uiService` 中另一处独立 hunk 改为同一 `JsonlSessionHistoryStore` 注入 Repository、ContextCompiler、ReActAgentRuntime 和 SessionService；目录在 Repository 首次初始化前创建。该切换依赖 W02 同批完成的历史迁移和活动读写。

### 验证状态

| 范围 | 验证方法或命令 | 实际结果 | 状态 |
| --- | --- | --- | --- |
| W05 诊断 | `DiagnosticPipelineTest`、`ProotGuestProcessTest`、`PlatformForegroundRuntimeTest` 定向 JVM 用例 | 已加入取消/清理、stderr 脱敏与长度、临时目录租约/实际退出、平台状态投影回归；本冻结快照尚未运行 Gradle。 | 待 W02 唯一 Gradle owner 合并验证 |
| Application | `:app:compileDebugKotlin`、`:app:assembleDebug`、`:app:assembleDebugAndroidTest` | 与 W02 JSONL 迁移/活动读写同批验证；尚无本轮结果。 | 待 W02 稳定 Core 后运行 |
| PRoot 开关 | 静态读取 App 打包的 arm64-v8a `libproot.so` | 找到 `--kill-on-exit` 选项字符串；静态证据不证明设备上的运行结果。 | 静态核对完成，运行待验 |
| Android 运行 | 临时 Android 用户中的启动、锁屏、主动停止和系统通知权限拒绝场景 | 未执行；本轮未使用 ADB 或设备。 | 待总控设备验证 |

设备最短验证：在隔离 Android 临时用户安装候选 App，前台启动已配置的平台并等到已连接；锁屏检查静默服务通知仍在，回到 App 主动停止并确认通知消失、状态不自动重启。分别在允许和拒绝通知权限时检查服务行为；让 guest 正常退出后确认临时目录清理。消息通知及冷/热启动目标路由依赖 W02 真实送达事件，当前未接线；网络恢复事件留待 W04 heartbeat 合约批次。

## 2026-12-05 后台与容器审查返工

### 修复

- Activity 恢复回调只向单一 conflated IO 队列发出“重试最新状态”；平台状态流更新同一队列并立即发布当前投影。队列串行调用服务启停，旧状态在执行前会被丢弃。Service 收到启动后、调用 `startForeground` 前及持有唤醒锁前再次核对最新状态；过期请求安全停止并释放锁。系统拒绝或启动失败仍记录固定事件，日志写入走应用 IO scope，不在主线程写文件。
- PRoot 私有临时目录创建、活动 FileLock 获取和过期目录清理现在共用缓存根锁，清理无法进入创建到持锁的窗口；进程实际退出后仍释放 FileLock 并清理目录。
- 敏感信息脱敏先完整遮盖 URL，再处理其余字段；Android `/data/app/...` 安装路径补入私有路径规则。
- 运行事件日志作为实际缓存 owner 注册；诊断 ZIP 读取轮转日志时持有 read lease，清理只删除未受保护的当前/轮转文件。

### 验证

| Checklist 项 | 方法或命令 | 验证级别 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.12 / A08` | `:app:testDebugUnitTest --offline --console=plain --tests com.elymbot.android.runtime.background.PlatformForegroundRuntimeTest` | JVM 合成竞态测试；编译了 App Kotlin | 3/3 通过。覆盖串行队列在处理中收到 STOPPED 后的重试，以及 Service 应立即拒绝过期 REQUIRED 状态。 | `app/src/test/kotlin/com/elymbot/android/runtime/background/PlatformForegroundRuntimeTest.kt` |
| `T03.12 / A08` | 同一 Gradle 运行中的 `--tests com.elymbot.android.runtime.container.ProotGuestProcessTest` | JVM 合成进程与文件锁测试 | 3/3 通过。覆盖 guest 实际退出、临时资源释放、日志脱敏，以及目录创建到 FileLock 获取期间清理等待共享锁。 | `app/src/test/kotlin/com/elymbot/android/runtime/container/ProotGuestProcessTest.kt` |
| `T03.13 / A09` | 同一 Gradle 运行中的 `--tests com.elymbot.android.diagnostics.DiagnosticPipelineTest` | JVM 合成文本、缓存和导出保护测试 | 16/16 通过。覆盖 `/data/app/...`、IPv4 加端口 URL 完整脱敏，以及两个轮转运行日志受读租约保护并在释放后清理。 | `app/src/test/kotlin/com/elymbot/android/diagnostics/DiagnosticPipelineTest.kt` |

实际命令：`gradlew.bat :app:testDebugUnitTest --offline --console=plain --tests com.elymbot.android.diagnostics.DiagnosticPipelineTest --tests com.elymbot.android.runtime.background.PlatformForegroundRuntimeTest --tests com.elymbot.android.runtime.container.ProotGuestProcessTest`。Windows PowerShell 当前进程临时设置了 Android SDK 环境变量，没有写入仓库或持久化环境变量。结果 `BUILD SUCCESSFUL`，三类合计 22 项通过，App Kotlin 和单测源码编译通过。日志中还包含 W02 等其他范围的既有 opt-in/命名告警。

Application 中 `JsonlSessionHistoryStore` 单实例装配 hunk 保持原样；本轮未改 W02/W03/W04 归属文件，没有执行 ADB 或设备操作。此验证不证明 Android 运行时的 FGS 后台启动限制、通知权限拒绝、WakeLock 实际释放、PRoot 二进制选项运行支持或设备上的退出清理。此前 Android 16 操作为 W02 合成迁移验证，不覆盖本轮后台/容器行为。消息通知真实送达路由和网络恢复通知仍待 W02/W04 接口与设备验收。

## 2026-12-06 前台服务 promotion 握手复审

### 修复

- 每次 `startForegroundService` 带有独立 request ID；控制器将其标记为 pending，并在 Service 确认 promotion 前不调用 `stopService`。4 秒握手未确认时只清理内部 pending 状态并记录固定拒绝事件，不对尚未 promotion 的 Service 发停止命令。系统 API 立即拒绝或 Service promotion 抛错时也会清理 pending；Activity 恢复时可解除重试门禁。
- 每条有效 `ACTION_START` 在 `onStartCommand` 都先调用 `startForegroundCompat()`，然后在同一状态锁内读取最新平台态。当前为 `NOT_REQUIRED` 时才在 promotion 后用 `stopSelfResult(startId)` 收尾；`REQUIRED` 或尚未知时保留服务并获得 WakeLock。状态更新与 stale stop 临界区串行化；stop 后到达的新 `REQUIRED` 会重新提交启动请求。
- 只有已确认 promotion 的运行态可由控制器 `stopService`；Service promotion/失败/销毁回调会唤醒同一个 latest-state 队列。

### 验证

| Checklist 项 | 方法或命令 | 验证级别 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.12 / A08` | `:app:testDebugUnitTest --offline --console=plain --tests com.elymbot.android.runtime.background.PlatformForegroundRuntimeTest` | JVM 合成 Service 转换与并发状态测试 | 6/6 通过。明确覆盖 REQUIRED→NOT_REQUIRED 在 `onStartCommand` 前仍先 promotion 后自停，以及 promotion 前 stale stop 遇到新 REQUIRED 时保留服务；未 promotion pending 超时释放及 Activity 重试门禁也有覆盖。 | `app/src/test/kotlin/com/elymbot/android/runtime/background/PlatformForegroundRuntimeTest.kt` |
| `T03.12 / A08` | 同一 Gradle 运行中的 `--tests com.elymbot.android.diagnostics.DiagnosticPipelineTest` 与 `--tests com.elymbot.android.runtime.container.ProotGuestProcessTest` | JVM 定向回归 | 16/16 与 3/3 通过；复跑 2026-12-05 诊断、临时目录和日志缓存保护用例。 | 对应 `app/src/test/kotlin/com/elymbot/android/diagnostics/DiagnosticPipelineTest.kt`、`app/src/test/kotlin/com/elymbot/android/runtime/container/ProotGuestProcessTest.kt` |

实际命令：`gradlew.bat :app:testDebugUnitTest --offline --console=plain --tests com.elymbot.android.diagnostics.DiagnosticPipelineTest --tests com.elymbot.android.runtime.background.PlatformForegroundRuntimeTest --tests com.elymbot.android.runtime.container.ProotGuestProcessTest`。Windows PowerShell 当前进程临时设置 Android SDK 环境变量，没有持久化；结果 `BUILD SUCCESSFUL`，合计 25 项通过，App Kotlin 与单测源码编译成功。未跑 Android instrumentation 或 ADB；JVM helper 验证了生产 Service 使用的 promotion-before-decision 顺序，但不替代系统真实 startForegroundService 时序验收。Application 的 JSONL history 注入 hunk 保持未改。

## 2026-12-06 Service 实例身份复审修复

### 修复

- 前台运行态继续用 request ID 跟踪尚未被 Service 消费的启动请求；active 改为 `onCreate` 分配的 Service 实例 ID。同一 Service 收到迟到的 request 1 和 retry request 2 时，request 1 promotion 建立实例 active，request 2 的 `stopSelfResult(startId)` 真正成功后清该实例；`onDestroy` 也只清相同实例 ID，不会误清后来启动的新实例。
- `startRequestFailed` 仅清除与失败 request 匹配的 pending 状态。stale promotion 只有在 `stopSelfResult` 返回 true 时清 active；若平台仍有后续 startId，则保留该实例状态供其下一次 `onStartCommand` 决策。服务销毁通知现有串行 latest-state 队列重读最新要求。
- JVM 回归 `latestStartRequestStoppingSameServiceClearsTheEarlierActiveRequestInstance` 覆盖 request 1 超时、request 2 pending、同实例的 request 1 promotion、request 2 停止回调成功、之后可发 request 3；还验证旧实例销毁不会清新实例 active，以及新实例销毁后允许再次启动。
- 新增 Android 生命周期夹具 `PlatformForegroundServiceLifecycleTest`：`servicePromotesBeforeStoppingWhenRequirementExpiresBeforeOnStartDecision` 在前台 Activity 的主线程回调中发起真实 `startForegroundService` 并立即切换为 NOT_REQUIRED，回调返回后检查服务退出并等待超过系统 promotion deadline；`secondStartStopsSamePromotedServiceInstanceAndAllowsRetry` 实际向同一 Service 发送两个启动请求，检查首次真实 foreground 状态、第二次 promotion 后停机和 active 状态清除。两项使用前台 MainActivity 与合成运行态，不依赖 QQ 或账号。

### 验证

| Checklist 项 | 方法或命令 | 验证级别 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.12 / A08` | `:app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest --offline --no-daemon --console=plain --tests com.elymbot.android.runtime.background.PlatformForegroundRuntimeTest` | App/APK 构建与 JVM 合成 Service 状态回归 | `BUILD SUCCESSFUL`，84 actionable tasks（14 executed）；`PlatformForegroundRuntimeTest` 7/7 通过，包含上述 request 生命周期回归。AndroidTest Kotlin 源编译成功。 | `app/src/test/kotlin/com/elymbot/android/runtime/background/PlatformForegroundRuntimeTest.kt` |
| `T03.12 / A08` | 同一 Gradle 进程组装两 APK；对产物读取长度并用 `aapt dump badging` 核对包元数据 | APK 构建，不安装或执行 | 成功。`app-debug.apk` 为 18,546,621 bytes，package `com.elymbot.android.debug`，versionCode `2`、versionName `0.2.0-debug`；`app-debug-androidTest.apk` 为 2,472,462 bytes，package `com.elymbot.android.debug.test`。 | APK 名称、长度和 `aapt` 元数据已从本次构建产物读取 |

本轮未运行 connected/instrumentation 测试或 ADB；两个真实 Android 生命周期方法已编译并打入 AndroidTest APK，但尚无设备运行证据。APK 构建不是设备 FGS 行为验收。`ElymBotApplication` 中 W02 JSONL 单实例装配 hunk 保持原样。本次只更改 W05 后台实现、W05 JVM/AndroidTest 和本 Feedback；未写其他 Worker 文件。

## 2026-12-06 Android 生命周期夹具修订

首轮 Android 16 ARM64 候选运行中，`servicePromotesBeforeStoppingWhenRequirementExpiresBeforeOnStartDecision` 因 `ForegroundServiceDidNotStartInTimeException` 终止测试进程，第二个用例未执行。现场复核发现夹具在测试线程持有 `PlatformForegroundRuntimeState` monitor 等待 Service foreground；Service 的 `onCreate` 同步分配实例 ID 也需要该 monitor，因此服务在 `onStartCommand` / promotion 前被测试本身阻塞。此证据指向测试夹具死锁，不是独立的生产启动失败。

仅修订 W05 instrumentation fixture：不再跨系统调用等待持有状态锁，而在前台 Activity 主线程回调中发起启动并立即发布 NOT_REQUIRED，之后等待 Service 退出并覆盖 promotion deadline；双请求用例仍从 Android 真实 foreground 状态检查首次 promotion。生产实现未改。此修订需要重建 AndroidTest APK，并由总控重跑设备用例；本轮未执行 ADB，修订后的 Android 运行结果待验。

尝试命令：`gradlew.bat :app:assembleDebugAndroidTest --offline --no-daemon --console=plain`。本次未生成包含修订夹具的新 APK；构建在 Core `ReActAgentRuntime.kt` 现有并行改动处停止：第 68 行 `onAwait` 无法解析，第 344–353 行另有 `ModelMessage` 构造参数和列表类型错误。该 Core 文件不属于 W05，等待其负责人修复并恢复编译窗口后再构建 AndroidTest APK。此前 2026-12-06 Combined 候选的 AndroidTest APK 编入的是夹具修订前版本，不能用来复跑上述两个方法。

### 修订候选重建

Core 编译阻塞解除后，单进程运行 `gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain`，`BUILD SUCCESSFUL`（29 秒，77 actionable tasks，11 executed）；新 AndroidTest Kotlin 源编译与打包通过。该候选：

- `app-debug.apk`：18,546,621 bytes；package `com.elymbot.android.debug`，versionCode `2`，versionName `0.2.0-debug`；SHA-256 `37061ED36C0F2294C08491C548FD124190B23520CF4028762E900CCBFE46DB1F`。
- `app-debug-androidTest.apk`：2,472,462 bytes；package `com.elymbot.android.debug.test`；SHA-256 `EE13901CC00FC8C9E1108462361CD33D965D40F5778A44653978773A2B230CE0`。

该对 APK 为修订 fixture 候选。W05 未执行 ADB 或 instrumentation；等待总控在 Android 16 ARM64 上重跑两个指定方法。此前 W02 9/9 的既有设备结果保留，不由本次 fixture 构建替代。

### Android 16 ARM64 修订夹具真机复验

- 使用上方 SHA-256 对应的 App 与 AndroidTest APK，在隔离临时 Android 用户中以前台 App 运行两个用例：`servicePromotesBeforeStoppingWhenRequirementExpiresBeforeOnStartDecision`、`secondStartStopsSamePromotedServiceInstanceAndAllowsRetry`。
- 结果：`OK (2 tests)`，9.775 秒。首次用例覆盖 Service 收到启动后、基于最新 NOT_REQUIRED 状态停机；第二项观察真实 foreground 状态，并覆盖同一 Service 实例连续收到两次请求后的停机与重启资格。输入平台状态为合成状态，不使用 QQ 或账号。
- 验收结束后已切回原用户并删除临时测试用户。

该真机结果只覆盖这两个 Android 前台服务生命周期路径，不代表真实 QQ/PRoot 运行、容器退出清理、网络恢复、消息送达通知、通知权限/唤醒相关设置或锁屏持续运行已验证。此前人工持锁导致的首轮 `ForegroundServiceDidNotStartInTimeException` 及夹具根因仍保留在上文；修订夹具复跑通过，不将首轮测试自身死锁归因为生产启动缺陷。
