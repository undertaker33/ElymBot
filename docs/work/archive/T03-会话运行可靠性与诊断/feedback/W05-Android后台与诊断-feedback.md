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

## 2026-12-06 独立智能诊断服务基础

### 改动

- 新增 `AndroidDiagnosticService` 与窄接口 `DiagnosticTextModelProvider`、`DiagnosticExportOperations`。`refreshLocalSnapshot()`、`hasConfiguredTextModel()` 和导出操作只读本地状态/配置或委托本地导出；不会调用模型。只有显式调用 `runSmartDiagnostics()` 才读取一次新快照并调用一次 `ModelGateway.complete`，请求固定为系统排障提示和限长动态输入，`tools` 为空，输出限 240 tokens。
- 智能诊断输入由聚合状态和用户自愿填写的现象构成，不读取日志、消息、Agent 历史或工具数据。现象先脱敏并限制 600 字符，合并输入最多 4,000 字符；输出脱敏并限制 600 字符。缺少模型返回 `UNAVAILABLE`，异常映射为固定失败类别，取消发布 `CANCELLED` 后继续向调用方传播；并发重复操作不会再发起第二个请求。
- 暴露 `StateFlow<AndroidDiagnosticServiceState>`，其中含最近的只读 `DiagnosticSnapshot` 和智能诊断阶段/短结论/安全失败类别，供 W06 绑定。`DiagnosticReportBuilder.appVersionSummary()` 按频道处理版本：Alpha 包含 versionCode，Stable 仅主版本。补充了静态排障知识提示，信息不足时要求模型说明无法判断。
- `AndroidDiagnosticExportService` 实现导出操作接口，继续委托既有本地导出、分享、保存、Issue 和缓存注册实现；没有新增模型调用路径。没有修改 `Application`、W02 会话/Repository、界面或资源。

### 接线契约与未接入项

- App 装配时创建 `AndroidDiagnosticExportService` 并注入真实只读 `snapshotProvider`；该提供者需从实际权限、平台、会话和缓存状态聚合 `DiagnosticSnapshot`，不得使用示例状态。W02 当前的只读诊断投影可作为会话数据来源；缺少的检查项由各自实际持有者提供，无法读取时标为 `UNKNOWN`。
- 注入 `DiagnosticTextModelProvider`，从当前已配置的文本模型选择返回 `ModelReference?`；这是配置读取，不做额外网络探测。再注入现有 `ModelGateway`。页面只需收集 `state`，调用 `refreshLocalSnapshot()`、`hasConfiguredTextModel()`、`runSmartDiagnostics(symptom)` 和导出动作；运行期间重复点击会返回当前阶段。
- 真实快照聚合与 Application 装配尚未完成；本批不接 W02/W06。没有真实模型请求、Android 导出分享/SAF 操作或设备验收，不能据此声明 A09 整项闭合。

### 验证

| Checklist 项 | 方法或命令 | 验证级别 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.13 / A09` | `gradlew.bat :app:testDebugUnitTest --offline --no-daemon --console=plain --tests com.elymbot.android.diagnostics.DiagnosticPipelineTest` | JVM 定向测试；App 与单测 Kotlin 编译 | `BUILD SUCCESSFUL`；诊断流水线 23/23 通过。XML 报告列出模型调用隔离、请求脱敏与边界、无模型、异常、取消、重复调用，以及既有脱敏、导出和缓存租约测试。 | `app/src/test/kotlin/com/elymbot/android/diagnostics/DiagnosticPipelineTest.kt`；`app/build/test-results/testDebugUnitTest/TEST-com.elymbot.android.diagnostics.DiagnosticPipelineTest.xml` |

本次由 Windows PowerShell 使用仓库 Gradle Wrapper（Gradle 9.9.1）执行；Android SDK 环境变量仅在当前进程临时设置。验证使用合成快照、模型配置与 Fake `ModelGateway`，不访问账号或网络。App 编译和目标 JVM 测试通过；没有构建 APK、运行 Android instrumentation 或执行 ADB。此前并行 W02 首轮 App 编译曾因其数据层未定义的状态常量失败；W02 修正后本次完整目标命令通过，未修改 W02 文件。

## 2026-12-06 智能诊断分类与 ZIP 保存并发返工

### 修复

- 智能诊断现在对 `ApiRejected` 的 HTTP 401/403、`authentication_error`、`invalid_api_key`、`permission_denied`、`permission_error`、`unauthorized`、`forbidden` 稳定返回 `AUTHENTICATION`；`service_not_configured` 返回 `MODEL_CONFIGURATION`。错误详情不进入面向页面的状态。可用性检查与显式运行共用非空校验，空白 service/model ID 返回不可用且不调用 Gateway。
- SAF ZIP 保存新增源文件读租约：先通过诊断导出缓存 owner 对文件名获取租约，再打开并核实 ZIP 源，之后才创建目标 URI 输出流。另一个调用同时释放导出句柄或清理缓存时，正在进行的读取仍受保护；源句柄已过期时在触碰用户选定目标前失败。
- 未被精简排障知识明确覆盖的问题只回答无法判断，不给通用建议。单次请求 token 上限调为 512；对用户显示的结论字符上限不变。症状凭据规则在有限输入（8,192 字符）内完整消费带标签值，再应用输出长度限制，避免超长值超过原 256 字符匹配范围后残留。
- `DiagnosticExportHandle.release()` 文档注明：分享 URI 可能在 Intent 返回后仍被其他应用异步读取，调用方须保留句柄租约到接收方完成读取，不能在发送分享 Intent 后立即释放。

### 回归用例

新增/扩展 `DiagnosticPipelineTest`：`longSymptomCredentialIsRedactedBeforeTheOutputBoundIsApplied`、`blankModelReferenceIsUnavailableForBothAvailabilityAndExplicitRun`、`apiRejectedAuthenticationAndConfigurationErrorsUseSafeFailureCategories`、`smartDiagnosisKnowledgeBaseDoesNotAddGenericAdviceForUnknownIssues`、`saveDoesNotOpenSafDestinationWhenTheExportSourceIsMissing`、`savePinsAndOpensExportBeforeDestinationWhileTheHandleIsReleased`。成功模型请求同时断言 token 额度为 512。

| Checklist 项 | 方法或命令 | 验证级别 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.13 / A09` | `gradlew.bat :app:testDebugUnitTest --offline --no-daemon --console=plain --tests com.elymbot.android.diagnostics.DiagnosticPipelineTest` | 隔离检出的 JVM 定向测试；App 与单测 Kotlin 编译 | 首轮隔离集成候选在 App 编译阶段失败；按总控指示只移动了 `pluginRuntimeManager` lazy 声明后复验通过，29/29，0 failures/errors，`BUILD SUCCESSFUL`。 | `app/src/test/kotlin/com/elymbot/android/diagnostics/DiagnosticPipelineTest.kt`；集成问题见下文 |

### 隔离构建首次失败与定向复验

- 首轮在诊断隔离检出执行目标命令时，`compileDebugKotlin` 于测试前失败。该组合候选的 `ElymBotApplication.kt` 把 `pluginRuntimeManager` 的 `by lazy` 声明留在 FGS 成员前，Kotlin 将后续成员解析为 local declarations，因而出现注解/修饰符目标错误及 `PlatformForegroundService` 找不到 Application 回调。该错误来自隔离集成时遗漏一行位置调整，不是本轮诊断文件错误。
- 经总控授权，仅在隔离检出把该 lazy 声明移动到 `PluginRuntimeManager(applicationContext)` 表达式之前；声明表达式与其他 App 源码均保持原样。`git diff --unified=1 -- app/src/main/kotlin/com/elymbot/android/ElymBotApplication.kt` 显示只删除和新增该声明行。根目录只修正文末空行并记录结果，没有改写 Application。
- 复验命令：`gradlew.bat :app:testDebugUnitTest --offline --no-daemon --console=plain --tests com.elymbot.android.diagnostics.DiagnosticPipelineTest`。Android SDK 环境仅为当前 PowerShell 进程临时设置，未写 `local.properties`。
- 结果：`BUILD SUCCESSFUL`（1 分 1 秒）；App 与单测 Kotlin 编译通过，`TEST-com.elymbot.android.diagnostics.DiagnosticPipelineTest.xml` 为 29 项、0 failures、0 errors、0 skipped。六个新增回归全部列入 XML 并通过。此为隔离 JVM 验证，不含 Android 设备或真实模型/SAF Provider 操作。

### 2026-12-06 原始输入截断边界脱敏返工

- 当输入达到 8,192 字符原始处理上限时，现在只保留该上限内以 CR/LF 结束的完整行，再附加固定 `[TRUNCATED]` 标记；原始上限末尾的未完成行整体丢弃。因此跨上限的 Bearer、前缀令牌、邮箱或凭据字段不会把未匹配的片段送入模型或报告，短于上限的普通症状仍完整保留。保留行中的凭据值仍在输出长度截断前按完整有限输入脱敏。
- 新增 `smartModelInputDropsAnIncompleteSensitiveLineAtTheRawRedactionLimit`，构造可压缩的长凭据行和恰在原始阈值跨界的 `sk-` 合成令牌，经过真实 `runSmartDiagnostics` 请求组装检查实际用户消息不含令牌片段并含截断标记。

| Checklist 项 | 方法或命令 | 验证级别 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.13 / A09` | `gradlew.bat :app:testDebugUnitTest --offline --no-daemon --console=plain --tests com.elymbot.android.diagnostics.DiagnosticPipelineTest` | 隔离检出的 JVM 定向测试；App 与单测 Kotlin 编译 | Redactor 修订后通过，30/30，0 failures/errors/skipped，`BUILD SUCCESSFUL`（33 秒）；新跨阈值模型输入回归通过。 | `app/src/main/kotlin/com/elymbot/android/diagnostics/DiagnosticTextRedactor.kt`；`app/src/test/kotlin/com/elymbot/android/diagnostics/DiagnosticPipelineTest.kt`；隔离 XML 测试报告 |

## 2026-12-06 Android 后台权限与设置宿主

### 改动

- 新增 `AndroidBackgroundSettingsHost`，给同模块页面提供 `refresh()`、`resolveAction(BackgroundSettingsAction)` 和 `setWakeLockEnabled(Boolean)`。快照包括通知运行时权限、应用通知开关、既有静默前台服务渠道、电池优化豁免、系统后台限制、运行要求、前台服务和唤醒锁观测、持久化唤醒锁偏好。系统读取失败保留为 `UNKNOWN`；本平台没有可用公开 API 的厂商自启动和 guest 子进程限制报告为 `UNAVAILABLE`。
- 设置动作返回运行时权限请求、经 `resolveActivity` 确认可启动的系统设置 Intent、无需操作或明确不可用结果。频道已存在时直达 `platform_foreground`；频道尚未创建时回退应用通知设置。电池动作只打开系统电池优化列表，不自动请求豁免或修改设置；通用应用详情页单独提供。通知权限拒绝不作为启动前台服务的门禁。
- 新增 app 私有 SharedPreferences 唤醒锁偏好，默认启用以维持既有运行行为。服务仅在平台服务实例处于活动态且偏好启用时持有部分唤醒锁；偏好更改即时作用于正在运行的服务，停机仍释放锁。若平台对 `isHeld` 的读取失败，观测保留 `UNKNOWN`，不伪报已释放。
- 新增纯 JVM 状态与 Intent 规划测试，并扩展 `PlatformForegroundServiceLifecycleTest`，通过真实 Service 启停和合成运行态检查偏好写入、运行中开关锁及停机释放。
- 未改 Manifest、Application、MainActivity、界面或资源。Manifest 已有 `POST_NOTIFICATIONS`、`WAKE_LOCK` 权限，通知渠道复用现有静默渠道。页面与首次引导尚未接入。

### W06 接口

- `AndroidBackgroundSettingsHost(context).refresh()` 返回 `AndroidBackgroundSettingsSnapshot`，用于页面刷新权限和系统状态；`foregroundRuntimeRequirement` 与 `foregroundService` 分开表示平台当前是否需要宿主以及服务生命周期观测。
- `resolveAction(...)` 返回 `RequestRuntimePermission`、`OpenSystemSettings`、`NotNeeded` 或 `Unavailable`。页面自行使用 Activity Result API 请求权限、启动返回的 Intent，并在回到页面时调用 `refresh()`；首次权限步骤可跳过。不要把 `UNAVAILABLE` 显示成系统已拒绝。
- `setWakeLockEnabled(enabled)` 是唯一唤醒锁设置写入口，返回持久化结果；随后刷新快照。该偏好只控制本应用平台前台服务的唤醒锁，不改变平台运行状态。

### 验证

| Checklist 项 | 方法或命令 | 验证级别 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.12 / A08` | `gradlew.bat :app:testDebugUnitTest --offline --no-daemon --console=plain --tests com.elymbot.android.runtime.background.PlatformForegroundRuntimeTest --tests com.elymbot.android.runtime.background.AndroidBackgroundSettingsHostTest` | 隔离检出 JVM 定向测试；App 与单测 Kotlin 编译 | `BUILD SUCCESSFUL`，16/16 通过；分别 10/10 与 6/6。覆盖 API 门槛、未知状态、真实设置 Intent 规划、运行态/锁状态、默认开关语义。 | `app/src/test/kotlin/com/elymbot/android/runtime/background/PlatformForegroundRuntimeTest.kt`；`app/src/test/kotlin/com/elymbot/android/runtime/background/AndroidBackgroundSettingsHostTest.kt` |
| `T03.12 / A08` | `gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | 隔离检出 App 与 AndroidTest APK 构建 | `BUILD SUCCESSFUL`；新增生命周期仪器测试 Kotlin 编译通过。唯一新增方法随后在 Android 16 ARM64 真机通过，见下文。 | `app/src/androidTest/kotlin/com/elymbot/android/runtime/background/PlatformForegroundServiceLifecycleTest.kt` |

本批唯一新增设备方法：`com.elymbot.android.runtime.background.PlatformForegroundServiceLifecycleTest#persistedWakeLockPreferenceChangesTheActiveServiceLockAndStopReleasesIt`。厂商自启动、guest 子进程限制、首次引导、系统返回后的页面刷新与通知点击路由仍待宿主/UI 接线和设备验收。

### Android 16 ARM64 唤醒锁仪器复验

- 总控使用本节所列成对 Debug APK 在隔离临时 Android 用户运行上述唯一新增方法：`OK (1 test)`，2.783 秒，wrapper exit code 0；验证结束后已恢复原用户并删除临时测试用户。
- 设备候选身份：App `com.elymbot.android.debug`，versionCode `2`、versionName `0.2.0-debug`，17,633,964 bytes，SHA-256 `AF6E2F758E20B31A633F3AEF03CC7DFA59455742743C554324AD6BCCD61F50F2`；AndroidTest `com.elymbot.android.debug.test`，2,032,979 bytes，SHA-256 `73B60C584D0DE46479B2B406B463F0A6A2E65F400727C86D7A37BE3B1D56CA1F`。
- 该用例观察真实 `PlatformForegroundService` 前台实例，持久化开关关闭时服务仍成功晋升且不持锁，打开后实际持有锁，再关闭时释放；服务停止清理也通过。状态输入为合成平台要求，不使用 QQ、账户或真实消息。
- 该设备结果只证明唤醒锁偏好和服务行为，不证明通知/电池/OEM 页面已从 UI 接线，也不证明首次权限引导、系统 Intent 返回刷新、通知提醒路由、QQ/PRoot、网络恢复或锁屏后台链路。诊断与设置页面尚未接线。

## 2026-12-08 会话新消息通知宿主

### 实现

- 新增 `PlatformMessageNotificationHost`，接收 `PlatformMessageNotificationEvent` 的稳定 event ID、session ID、来源和提交/送达状态；类型不含消息正文、发送者、模型结果或凭据。仅允许 `LIVE_INBOUND + COMMITTED`、`REPLY_DELIVERY + DELIVERED`、`SCHEDULED_RESULT + DELIVERED`。`CONTEXT_ONLY`、未知来源/状态及未送达事件在入队前拒绝。
- 每个 session ID 独立合并，700ms 安静窗口内更新并去抖；持续输入最多延迟 2.5 秒。批次和总 pending 事件数有界，稳定 event ID 在通知发布或明确抑制后写入最多 512 条的本地近期记录；读取已处理记录失败时关闭发送。偏好关闭会取消已显示的消息通知和待发送批次。
- 显示前实时检查 app 开关、Android 13+ `POST_NOTIFICATIONS`、系统应用通知、独立消息渠道及 `PowerManager.isInteractive()`。权限/应用/渠道关闭或系统屏幕交互时抑制；屏幕状态无法读取时也不发送。`updateForegroundVisibility()` 提供实际前台会话；目标 session 当前可见时取消其已有提醒并抑制新提醒。
- 新增单独 `platform_messages` 通知渠道，首次创建为 `IMPORTANCE_DEFAULT` 并使用 Android 系统默认通知音；Android 渠道设置继续由用户控制。前台保活仍复用既有静默 `platform_foreground` 渠道。通知标题和内容使用通用本地化文本及合并数量，不带消息正文或会话名。
- 增加 `message_notifications_enabled` 私有偏好，默认启用。扩展唯一 `AndroidBackgroundSettingsHost` 控制面，快照报告开关与独立渠道状态，`setMessageNotificationsEnabled()` 更改 app 开关，`OPEN_MESSAGE_NOTIFICATION_CHANNEL` 打开现有系统渠道设置；渠道不存在时先建立它，无法解析系统 Activity 时按既有 unavailable 结果返回。
- 通知点击使用显式 `MainActivity` Intent、`FLAG_IMMUTABLE`、稳定 session ID extra 与唯一 data URI。新增 `decodePlatformMessageNotificationDestination(action, extra, dataUri)` 对冷启动与 `onNewIntent` 共用，要求固定 action 且 extra 与 URI 中的 ID 相同。
- 新用户可见渠道名、描述、通知标题及数量分别存放在 `values/elymbot_message_notification_strings.xml` 与 `values-en/elymbot_message_notification_strings.xml`；没有改现有主字符串资源、Manifest、Application、MainActivity 或 W02 文件。

### 最小接线合同

- App 宿主需要为进程持有一个 `PlatformMessageNotificationHost`，在真实状态变化时调用 `submit(event)`；销毁宿主时调用 `close()`。不要把聊天正文放进事件对象。
- W02 只在 inbound 持久化成功时构造 `(eventId = inboxId, sessionId, LIVE_INBOUND, COMMITTED)`；只在 reply delivery 事实确认为已送达时构造 `(deliveryId, sessionId, REPLY_DELIVERY, DELIVERED)`；定时结果仅以稳定结果 ID 和已送达状态提交。历史 `CONTEXT_ONLY` 补拉、未知回执和未送达目标不发事件。
- Activity owner 在 resumed/离开时调用 `updateForegroundVisibility(PlatformNotificationForegroundVisibility(isAppVisible, visibleSessionId))`，只能基于真实当前路由状态。冷启动读 Activity 初始 Intent；热启动在 `onNewIntent` 解码同一 action/extra/data 合同后再打开目标 session。Activity 与 W02 接线未在本批修改。
- W06 从 `AndroidBackgroundSettingsHost.refresh()` 读取 app 通知开关与 `messageNotificationChannel`，用 `setMessageNotificationsEnabled()` 写 app 开关；用 `OPEN_MESSAGE_NOTIFICATION_CHANNEL` 进入系统音效/渠道设置，权限请求仍使用既有 `REQUEST_NOTIFICATION_PERMISSION`。从系统设置返回时由页面刷新。

### 定向验证

| Checklist 项 | 方法或命令 | 验证级别 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.12 / A08` | `gradlew.bat :app:testDebugUnitTest --offline --no-daemon --console=plain --tests com.elymbot.android.runtime.background.PlatformForegroundRuntimeTest --tests com.elymbot.android.runtime.background.AndroidBackgroundSettingsHostTest --tests com.elymbot.android.runtime.background.PlatformMessageNotificationTest` | 隔离检出定向 JVM 测试；App、单测 Kotlin 和新增资源编译 | `BUILD SUCCESSFUL`；33/33 通过：runtime 10、settings host 6、notification contract 7。覆盖来源/提交门禁、每会话合并与有界延迟、权限/偏好/渠道/屏幕/可见会话抑制、通知目标解码、渠道设置 Intent 与既有后台状态。 | `app/src/test/kotlin/com/elymbot/android/runtime/background/PlatformForegroundRuntimeTest.kt`；`app/src/test/kotlin/com/elymbot/android/runtime/background/AndroidBackgroundSettingsHostTest.kt`；`app/src/test/kotlin/com/elymbot/android/runtime/background/PlatformMessageNotificationTest.kt` |
| `T03.12 / A08` | `gradlew.bat :app:testDebugUnitTest --offline --no-daemon --console=plain --tests com.elymbot.android.runtime.background.PlatformMessageNotificationTest` | 隔离检出最终 event key 回归；App 与单测 Kotlin 编译 | 后续将去重键限定为 `origin + sessionId + eventId` 后，单类 `BUILD SUCCESSFUL`，7/7 通过。 | `app/src/test/kotlin/com/elymbot/android/runtime/background/PlatformMessageNotificationTest.kt` |

本批未组装 APK、未运行 Android 仪器或 ADB，也未接入真实 W02 事件流、Application 宿主生命周期、Activity 冷/热导航或页面。现有 JVM 结果证明纯 Kotlin 策略、合并与路由解析；未证明 Android 系统实际弹出通知、用户配置音效、系统权限弹窗或 real session 导航。必须完成真实 W02 事实源和 Activity 可见会话接线后，再做设备端通知与导航验证。

## 2026-12-08 通知点击 Activity 收件与一次性路由状态

### 实现

- `MainActivity` 在冷启动 `onCreate` 和热启动 `onNewIntent` 共用通知解析入口，继续调用既有 `decodePlatformMessageNotificationDestination(action, sessionIdExtra, dataUri)`；解析只接受 action、extra 与稳定 data URI 三者一致的 session ID。
- 接收通知 Intent 后，Activity 清除其保存 Intent 中的通知 action、data 和 extra，避免配置重建时重复提交旧点击。当前 Manifest 没有 `launchMode`；现有通知 PendingIntent 已设置 `CLEAR_TOP | SINGLE_TOP`，无需修改 Manifest。
- 新增 `PlatformNotificationRouteState`，由 Activity 暴露 `platformNotificationRouteState`。状态最多保存一条 typed `PlatformNotificationRouteRequest`：同一待处理目标重复送达不重复导航，新目标替换旧目标；消费者必须以匹配的 request ID 完成一次性消费，迟到的旧消费不能清除新目标。消费时还须传入已核实的 persona owner ID；空白、控制字符或超长 owner 会丢弃该请求。
- 成功消费返回 `PlatformNotificationSessionRoute(sessionId, ownerId)`，对应现有 UI 的 per-persona 会话目标。通知来源仍未启用，Activity 收件只表示点击路线入口已解析并暂存。

### 导航接线边界

- 当前 `ElymBotApp` 没有 route state 或初始目标参数，且内部 `Destination` 由 Compose 保存和控制；本批按隔离范围未修改该文件，因此还没有把 route state 接入 `navigate(...)`，也没有声称已完成会话页面跳转。
- 现有 `ElymBotUiService` 提供按 persona 查询的 `sessions(personaId)`，其 `ConversationSummary` 含 `personaId`；没有按 session ID 查询 owner 的解析端口。Compose owner 最小接线是让 `ElymBotApp` 接收 `PlatformNotificationRouteState`，对 pending request 调用 W02 提供的 `suspend fun resolveSessionOwner(sessionId): String?`（或等价且可确认查询完成的已有会话事实源），成功后调用 `consume(requestId, ownerId)` 并用 `Destination(Page.Chat, ownerId = ownerId, sessionId = sessionId)` 导航；确认会话不存在时以空 owner 消费并丢弃。不得仅凭 Intent 内容跳转。

### 定向验证

| Checklist 项 | 方法或命令 | 验证级别 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.12 / A08` | `gradlew.bat :app:testDebugUnitTest --offline --no-daemon --console=plain --tests com.elymbot.android.runtime.background.PlatformNotificationRouteStateTest --tests com.elymbot.android.runtime.background.PlatformMessageNotificationTest` | 隔离检出 JVM 定向测试；App 与单测 Kotlin 编译 | `BUILD SUCCESSFUL`；新 route state 4/4，通知解析与策略 7/7，无失败或错误。覆盖重复待处理目标、较新目标替换、过期 request ID、单次消费、无效 owner 丢弃及现有 action/extra/data 校验。 | `app/src/test/kotlin/com/elymbot/android/runtime/background/PlatformNotificationRouteStateTest.kt`；`app/src/test/kotlin/com/elymbot/android/runtime/background/PlatformMessageNotificationTest.kt` |

本批未组装 APK、未运行 Android 仪器或 ADB。定向 JVM 与 Kotlin 编译证明 Activity 和 typed route state 可编译、纯状态消费合同成立；实际系统 `onNewIntent` 生命周期、Compose 消费、真实 session owner 复核和点击后的页面跳转仍待下一批接线验证。
