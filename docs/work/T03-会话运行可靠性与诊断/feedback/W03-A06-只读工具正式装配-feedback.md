# W03 A06 只读工具正式装配反馈

## 本轮范围

- 在 App 正式 `ElymBotApplication` 图中创建 `AppReadOnlyTextFileRootResolver`，会话存在性来自 Room `conversationDao().get(sessionId)`，主会话归属来自 Room `conversationDao().getMain()?.id == sessionId`。
- 将 `ReadFileToolSource`、`GlobToolSource` 和 `GrepToolSource` 作为宿主拥有的 `ToolRegistration` 加到现有每轮注册提供器中。插件注册和官方插件目录工具保持原样并继续动态读取。
- 复用已有 resolver：每次工具执行按 Core 提供的可信 `ToolExecutionContext.sessionId` 和 scope 解析根目录；不读取入站路由或模型参数来确定身份，也不创建缺失的 workspace 或结果目录。

## 改动文件

- `app/src/main/kotlin/com/elymbot/android/ElymBotApplication.kt`
- `app/src/main/kotlin/com/elymbot/android/data/ReadOnlyTextFileToolRegistrations.kt`
- `app/src/test/kotlin/com/elymbot/android/data/AppReadOnlyTextFileRootResolverTest.kt`
- `docs/work/T03-会话运行可靠性与诊断/feedback/W03-A06-只读工具正式装配-feedback.md`

## 静态核对

- `ElymBotSessionService` 每轮仍调用现有 `toolRegistrations()` 并把结果并入 `AgentRequest.toolRegistrations`；App 回调仍包含当前活动插件和官方插件目录注册。
- `AppToolAccessPolicy` 对宿主注册继续使用 `BuiltInOnlyToolAccessPolicy`；新工具声明 MAIN_SESSION 与 PERSONA_SESSION 范围，并由各 Core source 实现 `ReadOnlyToolSource`。
- `ToolRegistry` 对 source ID 或名称重复继续 fail-fast。本次三个 source 使用 `core.read_file` / `ReadFile`、`core.glob` / `Glob`、`core.grep` / `Grep`；仓库静态检索未发现同名静态工具。插件加载器只核对单个插件内 source ID 唯一性，运行时插件与宿主注册间的重复仍由 ToolRegistry 拒绝。
- 修改后的定向 JVM 用例源码经真实 `ToolRegistration` 和 `ToolRegistry` 构造三种 source、核对宿主身份及 PERSONA_SESSION 广告；既有测试也覆盖 Room 谓词为当前主会话、非主 scope、非主 session 与主身份谓词失效时 workspace 的访问结果，以及会话结果根读取。
- 定向验证：`.\gradlew.bat :app:testDebugUnitTest --tests com.elymbot.android.data.AppReadOnlyTextFileRootResolverTest --offline --no-daemon --console=plain`；Gradle Wrapper 9.9.1，`BUILD SUCCESSFUL`，该测试类 3 项通过、0 失败、0 错误、0 跳过。

## 未验证项

- App Kotlin 编译与上述定向 JVM 用例已通过；未启动 Android App 或从真实模型调用进入工具执行，因此 `Application → ElymBotSessionService → AgentRequest → AgentRuntime/ToolRegistry` 的运行时行为仍未做设备或端到端验证。
- 未从已安装动态插件清单验证名称冲突情况。ToolRegistry 的当前重复名称/ID 行为是构造失败，需在正式验证中结合实际活动插件组合确认。
