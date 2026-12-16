# W03 A2-14/15 · 文件工具验收 Feedback

## 任务书依据

- A2-14 要从获准会话经正式工具读取范围内文本。A2-15 要从超出内联阈值的结果生成引用并按引用回读。
- `ElymBotApplication` 已将 `ReadFile`、`Glob`、`Grep` 宿主注册、`AppReadOnlyTextFileRootResolver`、`ToolResultFileStore` 和 `ReActAgentRuntime` 装入 `ElymBotSessionService`。此前现有 JVM 证据覆盖工具实现与 App 根解析，但未经过正式 SessionService/ReAct 一轮。

## 改动

- 新增 `FileToolSessionServiceIntegrationTest`。仪器测试构造实际 `ElymBotSessionService` 和 `ReActAgentRuntime`，用合成 `ModelGateway` 从 `main` 会话发起一轮：读取主会话 `workspace/marker.txt`，调用返回超过 8 KiB 的只读宿主测试工具，从物化结果元数据提取引用，再调用 `ToolResultRead` 并校对首个 UTF-8 字节页和总字节数，最后通过 `reply` 完成该轮。
- 测试使用独立合成文本和临时私有目录；不连接外部模型或网络。路径、结果引用和回读都经过 App resolver、实际 ToolResultFileStore、Core ReAct 与 ToolRegistry。

## 验证入口

| 对象 | Selector | 初始结果 |
| --- | --- | --- |
| 正式 SessionService + ReAct 文件读取和大结果回读 | `com.elymbot.android.session.FileToolSessionServiceIntegrationTest` | 已新增，未运行；依总控安排暂不执行 Gradle/ADB。 |

建议总控选择器：`--tests com.elymbot.android.session.FileToolSessionServiceIntegrationTest`，目标任务 `:app:connectedDebugAndroidTest`。

## 可复用的既有证据

- Core `ReadOnlyTextFileToolsTest` 记录 17/17，覆盖越界、workspace 主会话门禁、敏感目录、符号链接、分页、限制和取消；见 [W03 App 只读根适配 Feedback](W03-T03.08-App只读根适配-feedback.md)。
- App `AppReadOnlyTextFileRootResolverTest` 记录 3/3，使用真实 `ToolResultFileStore` 与 Core `ToolRegistry`；见 [W03 A06 正式装配 Feedback](W03-A06-只读工具正式装配-feedback.md)。
- App `ToolResultFileStoreTest` 的最后一次定向 JVM 结果为 9/9，由总控确认，覆盖磁盘物化、配额/回收和引用读取期间保护；见 [W03 大结果回收 Feedback](W03-A2-大结果回收-feedback.md)。

## 初始证据边界

- 新仪器用例补正式 App SessionService/ReAct 主会话正常路径，但本轮没有运行它；不能据源码新增标记仪器验收已通过。
- 本用例没有覆盖拒绝路径、分页续读、取消、挂起引用恢复、闲置回收或真实模型行为。A2-14/15 的完整 Checklist 验收仍需合并现有 JVM 证据、运行此 selector 并核对其余必需条件。
- 不覆盖 A2-22 的其他缓存持有者、诊断导出、活动日志/容器或用户附件。

## 2026-12-13 · Android 16 SessionService 实机集成复验

- 本节追加复验更新上方“已新增，未运行”的初始状态；保留此前对尚未运行阶段的记录。
- 总控在 Android 16 / API 36 真机运行 `com.elymbot.android.session.FileToolSessionServiceIntegrationTest#mainSessionReadsWorkspaceAndReadsOversizedToolResultByReference`，AndroidJUnitRunner `OK (1 test)`。
- 该单项仪器测试通过实际 `ElymBotSessionService`、`ReActAgentRuntime`、Core `ToolRegistry`、App `AppReadOnlyTextFileRootResolver` 与 `ToolResultFileStore` 完成一轮主会话执行：读取合成的 `workspace/marker.txt`，将超过 8 KiB 的工具结果物化为引用，再通过 `ToolResultRead` 回读并核对引用、首个 2,048 字节页与总字节数，最后经 `reply` 完成。测试使用脚本 `ModelGateway`、内存 Room 和临时私有目录，不访问外部模型或网络。
- A2-14 复用 Core `ReadOnlyTextFileToolsTest` 17/17（路径越界、主会话授权、敏感目录/符号链接、分页、大小限制及取消）与 App `AppReadOnlyTextFileRootResolverTest` 3/3（Room 会话身份、workspace scope、真实结果 Store/Core Registry）。本次实机单项补足正式 SessionService/ReAct 主会话正常路径。
- A2-15 复用已提交 `f52905e` 的 `ToolResultFileStoreTest` 9/9（超限拒绝、引用读取、活动会话和读租约保护、闲置清理及回收后 `NOT_FOUND`）；SessionService 在活动执行启动前取得会话保护租约并在收尾释放，暂停控制不提前释放。结合本次实机生成与回读引用，Checklist A2-14/15 条件闭合。

### 测试粒度与缺口

- Android 真机只运行了上述一个脚本模型集成选择器；它不是完整 App 冷启动/用户界面验收，也不是外部真实模型行为验证。仪器用例本身不重复覆盖拒绝路径、分页续读、取消和缓存清理，这些由前述 Core/App JVM 与 Store JVM 选择器分层覆盖。
- 未验证进程重启后持久挂起引用的恢复保护；会话保护租约是进程内状态。未覆盖 A2-22 其他缓存持有者或清理；A2-22 状态不变。
