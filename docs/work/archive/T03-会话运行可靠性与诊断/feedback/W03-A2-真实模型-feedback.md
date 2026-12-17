# W03 A2-05 · 自然语言定时任务真实模型验收 Feedback

## 实际结果

- 新增隔离仪器选择器 `LiveTaskDiscoveryTest#createsAndUpdatesReminderWithLiveModel`。测试仅在参数 `t03A2Live=true` 与已注入签名夹具参数 `t02ScheduleProbe=true` 同时提供时运行，否则跳过。
- 测试创建独立内存 Room、随机目录 JSONL 和媒体根目录，安装预先注入的签名合成定时插件包，使用生产 `AppToolAccessPolicy`、`ElymBotSessionService`、`ReActAgentRuntime` 与 `OpenAiCompatibleModelGateway`。模型配置为 `deepseek-flash`，Base URL 固定为 `http://127.0.0.1:18463/v1`；设备凭据只使用源码中的固定假 token。真实 API Key 不进入设备。
- 测试通过两条合成中文自然语言输入创建明日下午 3 点的薄荷浇水提醒，再将同一任务改至下午 4 点。核对任务 ID、修订号、日期时间、时区、单次规则和任务内容，并在结束时卸载测试插件、删除随机 JSONL/媒体/插件文件、移除 Room 假凭据与隔离偏好。
- 本机一次性转发器与预先注入的签名合成插件包是运行前置，不属于仓库交付；普通仓库 checkout 缺少这两项时无法独立复现 live selector。这里不链接本机脚本、插件包或其他临时材料。转发器监听 `127.0.0.1:18463` 并固定转发至 `https://api.deepseek.com/chat/completions`；只接受固定假 token、`deepseek-flash` 和合成标记。真实密钥从本机 `DEEPSEEK_API_KEY` 环境变量取入内存并从进程环境映射移除，绝不输出或发送至设备。转发器明确发送 `thinking: {type: disabled}`，并移除 `reasoning_effort`；不跟随重定向，支持 JSON/SSE 流式透传，不保留请求或响应正文，只写结构化事件、计数和状态码；硬上限为 16 个 HTTP 请求，首个请求后 240 秒无活动或运行 20 分钟自动退出。
- 修复 live1 首轮失败：服务运行快照通过 `RoomModelServiceConnectionProvider.snapshot()` 创建仅保存在该实例内的临时 service ID；模型 Gateway 原先持有另一个 Provider 实例，因此查不到该 ID 并在发送 HTTP 前失败。现在 SessionService 与生产 `OpenAiCompatibleModelGateway` 共用同一个 Provider 实例；测试模型服务类型也对齐 App 的 `openai-compatible` 标识。
- 失败诊断按创建与修改轮分开输出序号、累计及当轮 Gateway 调用数、失败类型、工具定义名和模型返回调用名，并从签名插件快照生成 task count、目标任务落库、任务身份、revision 与时间/时区/单次规则是否匹配的布尔值。诊断不保留输入、工具参数、实际任务时间、ID、模型响应正文或密钥。

## 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| A2-05 Android 与 AndroidTest 编译 | `gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --console=plain`（命令作用域设置 Android SDK 环境变量） | Gradle Wrapper 9.9.1；普通 Debug App 与 AndroidTest | 初版 `BUILD SUCCESSFUL`，77 tasks（11 executed、66 up-to-date）；provider 复修和诊断更新后再次 `BUILD SUCCESSFUL`，77 tasks（6 executed、71 up-to-date）。仪器测试均未在构建中运行。首次未设置 SDK 环境变量时依赖解析失败，设置后构建成功。上述构建早于 live3 暴露的调度刷新缺陷及本次回修，不能作为当前工作区的构建证据。 | `app/src/androidTest/kotlin/com/elymbot/android/session/LiveTaskDiscoveryTest.kt` |
| A2-05 自然语言创建与修改真实模型选择器 | `LiveTaskDiscoveryTest#createsAndUpdatesReminderWithLiveModel`；仪器参数 `t03A2Live=true`、`t02ScheduleProbe=true` | Android instrumentation；DeepSeek `deepseek-flash`；当前最多 16 次 HTTP 请求 | live1 创建回合失败且没有模型请求，静态定位并修复 Service 与 Gateway 使用不同 Provider 实例。live2 使用此前自设的 8 次测试预算：前 8 个请求上游均返回 HTTP 200，第 9 次在测试 guard 内被拦，turn 以 `FAILED / PROTOCOL` 结束；观察到的模型调用名为 `ToolQuery`、`ScheduledTasks`、`reply`。当时的 8 次门槛不是产品约束或用户设定。live3 使用 16 次门槛，上游 9 次请求均返回 HTTP 200；新建和修改同一任务至 revision 2、16:00 的持久化断言通过，但严格调度时间断言失败，详情见下文。 | `app/src/androidTest/kotlin/com/elymbot/android/session/LiveTaskDiscoveryTest.kt`；现场仪器输出与本机转发器结构化状态摘要 |
| 本机转发器语法检查 | Python 3 标准库语法检查 | Python 3 标准库 | 通过；转发器用于 live1 至 live4 设备运行，不保存模型正文。 | 本机临时转发器源码，不属于仓库文件 |

仪器选择器可用以下形式定向运行；先由总控完成临时用户隔离、签名夹具注入和 `adb reverse tcp:18463 tcp:18463`：

```sh
adb shell am instrument -w \
  -e class com.elymbot.android.session.LiveTaskDiscoveryTest#createsAndUpdatesReminderWithLiveModel \
  -e t03A2Live true \
  -e t02ScheduleProbe true \
  <debug-test-package>/androidx.test.runner.AndroidJUnitRunner
```

本机另一个 PowerShell 窗口在用户授权启动时从本地秘密管理环境设置 `DEEPSEEK_API_KEY`，再运行本机临时转发脚本。不得把密钥放入命令参数、Instrumentation 参数、设备配置或日志。

## 限制与待验

- live2 的脱敏断言能证明 8 个 HTTP 请求成功返回、测试端第 9 次尝试被本地预算拦截且模型调用过 `ToolQuery`、`ScheduledTasks` 与 `reply`；但日志没有记录失败 helper 的 turn 序号，不能严格判定预算耗尽发生于创建轮还是修改轮。
- live3 的真实模型链路完成了合成任务创建和修改：同一任务 ID、revision 2、16:00 等任务断言通过；最后的 Scheduler 状态仍是 `07:00Z`，严格预期为 `08:00Z`，因此该轮验收失败。静态定位为 App 只在 Agent 创建路径刷新系统调度，update/pause/resume/delete 等成功变更未刷新；调度器保留了创建时的旧 wake。无需更改插件时间计算。
- live4 在 Android 16 QA 主会话使用真实 DeepSeek 与签名合成插件通过 `OK (1 test)`；9 次上游请求均为 HTTP 200。15:00 创建、16:00 修改同一 ID 至 revision 2，最后记录的调度唤醒已是 16:00；没有外部投递。该结果验证了 live3 暴露的调度刷新问题已修复。
- `signed-int6` 对 `ScheduledTaskHostIntegrationTest` 运行 2 项，其中 1 项失败。失败在旧快照比较：pause/resume 已把 revision 从 2 推至 4，后续 time-awareness 前置测试仍拿 revision 2 的 `updated` 对象比较。已改为与 pause/resume 后的 revision 4 快照比较；signed-int7 确认此处断言通过。对应测试还增加 update 的准确 wake 时间断言及 pause/resume/delete 各自替换 wake 的检查。
- `signed-int7` 复验后，其余断言均通过，仅剩删除后用已删除 ID 读取快照并强转 `Visible` 的错误。已改为读取任务列表并断言为空；当时等待 signed-int8 复验，结果见下方追加记录。
- App Agent 工具包装现对成功的非 `list` 定时任务变更执行调度刷新；新建任务卡片仍仅在获准的主会话创建路径写入。真实 live4 已验证修改时间能更新调度器记录；签名插件生命周期测试的复验结果见下方追加记录。
- 当前没有保存模型请求/响应正文或用户数据。设备数据库和历史目录仅含合成测试数据，并在仪器测试 `finally` 中清理；上游密钥仅由本机转发器进程持有。
- 测试输入为一次性 App 内提醒；没有启用任何外部平台插件，调度器仅为记录型实现，不会触发提醒投递。

## 2026-12-13 · live4 与 signed-int8 复验

- **真实模型调度复验**：live3 创建和修改同一合成任务并通过任务持久化断言，但 wake 保持创建时的 `07:00Z`，严格预期为 `08:00Z`，因此失败。修复 App 成功变更后的调度刷新后，live4 在 Android 16 QA 主会话使用真实 DeepSeek 与签名合成插件通过 `OK (1 test)`；9 次上游请求均为 HTTP 200，同一 task ID 从 revision 1 更新到 revision 2、目标时间 16:00，调度器记录也更新到 16:00。仅验证 App 内记录型调度，不触发外部投递。
- **签名插件集成复验**：signed-int8 的 `ScheduledTaskHostIntegrationTest#appMainNaturalLanguageTaskDiscoveryCreateUpdateAndMissingTimePrerequisite` 返回 `STATUS_CODE 0`。本轮只运行该调度选择器；覆盖创建、修改、暂停/恢复、删除及 time-awareness 前置条件路径。`runNowPersistsOnceAndWaitsForTheBusyMainSession` 不在本轮选择器内。
- **独立控制测试结果**：同批运行的 `AppTurnControlIntegrationTest#appAskUserAnswersAndConcurrentSessionsStayIsolatedOnTheRealHost` 与 `#appLateAnswerAfterStopDoesNotResumeTheStoppedTurn` 分别以 B 会话 turn 1、迟到文本新 turn 2 为 `FAILED:PROTOCOL`，随后等待 `COMPLETED` 超时。它们是独立宿主控制证据，不影响上述定时任务结果；具体诊断见 W07。
