# W02 · Android 会话与持久化 Feedback

## 实际结果

### 2026-12-05 · JSONL 独立存储首批

- 新增 `JsonlSessionHistoryStore`，按会话哈希文件名存放 JSONL 事件；追加历史消息、回执状态、轮次状态、检查点和摘要提交，共用 Core 现有 `HistoryReader` / `HistorySummaryStore` 接口。稳定消息 ID 与 transcript 位置幂等，读路径支持方向游标、轮次范围、页大小及 token 截断。
- 对不完整末行执行尾部修复；完整但格式错误或版本不支持的记录明确失败，不静默跳过。摘要提交校验完成轮次覆盖、历史可见性及重叠边界；检查点截断后续轮次记录时同步清理被截断的摘要、轮次状态和检查点。
- App 增加直接 `kotlinx.serialization.json` 依赖。Core 以 `implementation` 引入而未向 App 暴露序列化 API；Android `org.json` 不能满足本 JVM 单元测试使用的实现一致性。
- 变更文件：`app/src/main/kotlin/com/elymbot/android/data/JsonlSessionHistoryStore.kt`、`app/src/test/kotlin/com/elymbot/android/data/JsonlSessionHistoryStoreTest.kt`、`app/build.gradle.kts`。

## 验证

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.04` JSONL 存储单元范围 | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; .\gradlew :app:testDebugUnitTest --offline --console=plain --tests com.elymbot.android.data.JsonlSessionHistoryStoreTest` | Windows PowerShell；Gradle Wrapper 9.9.1；本机 Android SDK；临时目录合成数据 | App 与测试源码编译成功，3 个 JSONL 定向 JVM 用例通过：重复追加/并发幂等、重开后尾行修复与分页；摘要替换/检查点截断；轮次范围与 Unicode token 截断。未连接账号、平台或设备。 | `app/src/test/kotlin/com/elymbot/android/data/JsonlSessionHistoryStoreTest.kt` |

Checklist 的 `T03.04` 未完成，以上只覆盖独立 JSONL 数据层的合成单元范围。

### 2026-12-05 · Hydrogen 独立复审修正与复验

- 复审发现摘要覆盖错误地假定轮次序号连续；回滚会删除后续轮次但保留会话序号缺口。现在校验实际存在的覆盖轮次首尾与候选边界一致，并要求范围内每个实际轮次均为 `COMPLETED`，不再按整数序号计数。
- 复审发现消息的物理落盘次序可能与逻辑 `(turnSequence, messageIndex)` 不同，例如较早轮次回执晚于下一轮用户输入。移除了物理追加顺序限制，保留消息 ID 与 transcript position 冲突检查；读取仍按 position 排序。
- 追加和原子重写均循环写入直到缓冲区耗尽；追加前先校验父目录及已有目标是普通文件，并使用 `NOFOLLOW_LINKS` 打开，避免先打开后检查。
- 返工后首次定向测试未进入 W02 测试阶段：`:core:compileKotlin` 被并行 W03 未完成的 `ToolRegistry.kt` 编辑阻断。W03 报告 Core 编译恢复后，重新执行下表命令，JSONL 类全部通过；该阻断不是 W02 代码错误。

| Checklist 项 | 方法或命令 | 平台或工具版本 | 实际结果 | 仓库相对证据 |
| --- | --- | --- | --- | --- |
| `T03.04` Hydrogen 复审返工定向复验 | `$sdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk'; $env:ANDROID_HOME = $sdkPath; .\gradlew :app:testDebugUnitTest --offline --console=plain --tests com.elymbot.android.data.JsonlSessionHistoryStoreTest` | Windows PowerShell；Gradle Wrapper 9.9.1；本机 Android SDK；临时目录合成数据 | 通过，5/5 测试通过（失败 0、错误 0、跳过 0）；包含回滚后轮次序号有缺口时的摘要覆盖、拒绝未完成轮次，以及物理乱序追加后逻辑有序读取并保持 ID/位置冲突拒绝。 | `app/src/test/kotlin/com/elymbot/android/data/JsonlSessionHistoryStoreTest.kt` |

`git diff --check -- app/build.gradle.kts` 与 W02 源码、测试、反馈的尾随空白检查通过。

## 限制与待验

- 尚未把 JSONL 接入 `ElymBotApplication`、`ContextCompiler`、`ReActAgentRuntime` 或 `ElymBotSessionService`；`RoomHistoryStore` 仍是当前活跃历史入口。
- 尚未新增或验证 Room v10 升级迁移、旧历史清理、配置/绑定/插件业务数据保留，也未切换会话预览、未读、附件和回复投影。未执行覆盖升级夹具。
- 当前锁为 JVM 进程内每会话 `Mutex`；多进程同时写入未验证。检查点是历史边界记录，不是可跨进程接续的 Agent continuation checkpoint；没有自动恢复任意运行阶段。
- 送达事实、投递队列、回执恢复、每会话执行队列、平台入站路由与图片引用尚未接入本存储。下一阶段需保留旧 `HistoryReader` / `HistorySummaryStore` 调用及游标语义，完成新入口装配和旧库迁移后再执行 T03.04 覆盖升级验收。
