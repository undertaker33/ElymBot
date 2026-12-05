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
