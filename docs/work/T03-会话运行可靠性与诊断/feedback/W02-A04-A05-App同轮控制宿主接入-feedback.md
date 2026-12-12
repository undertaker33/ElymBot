# W02 A04/A05 App 同轮控制宿主接入反馈

日期：2026-12-12

## 范围

本切片为 App 正式服务增加当轮暂停、恢复和转向入口，并从实际 Core 快照投影操作能力。没有改动页面、Core 控制契约、数据库表结构、进程恢复实现或 QQ 控制路由。

改动集中在 `ElymBotUiService`、`ElymBotSessionService`、现有 `session_control_intents` DAO，以及 `AppTurnControlIntegrationTest`。

## 宿主契约

W06 后续可直接调用：

- `pauseTurn(sessionId)`
- `resumeTurn(sessionId)`
- `steerTurn(sessionId, text)`
- 只读能力：`Conversation.canPauseTurn`、`canResumeTurn`、`canSteerTurn`

只有当前活动执行与 Room turn、Core 快照及原始 App 发起身份精确匹配，且会话可写时才开放能力。身份固定为 App 本地 actor；调用端不能传入或替换 principal。暂停只接受 `RUNNING`，恢复只接受 `PAUSED`，转向只接受 `RUNNING` 或 `PAUSED`。等待回答继续使用既有 Answer 入口，停止继续使用既有 Stop 入口。

每个控制请求在 Core 邮箱调用前持久化到现有 Room intent 表。转向还在同一事务里预留当前 turn 的隐藏位置；Core 接受后将 intent 转为投影 outbox，写入一条带稳定控制 ID 的同轮 `USER` 历史，并在 JSONL 投影成功后才正常返回。重放投影使用同一 ID 幂等；拒绝或结果未知时锚点保持隐藏，调用抛出错误，不自动再次提交给 Core。调用端应只在正常返回后清除转向草稿。

暂停/恢复 intent 在观察到匹配执行的目标 phase 快照后转为 `OBSERVED`。执行先结束而 phase 未观察到时记为 `UNKNOWN`。`OBSERVED` 只表示宿主确实看到了相应快照；转向的 `PROJECTED` 只表示同轮输入已写入历史，Core 当前没有 control-ID 应用回执，因此不代表模型已消费该文本。

## W06、A07 与 A01 接缝

- W06 使用上列 service 方法和 `Conversation` flags。Rejected、Unknown、取消或 JSONL 投影失败均不表示成功；不要清空输入或自动重试未知控制。
- `ElymBotSessionService.kt` 也承载 A07 `/compact` 宿主。合入时需先以 A07 最新版本为基线重放本切片，并保留 A07 的每会话 compaction reservation：正常新 turn 与本切片控制提交都应受同一 reservation 拦截。此切片基线尚无 A07 reservation 接口，因此没有凭空接入该状态。
- A01 继续拥有普通 App `send` 的新 turn 路径。转向走 `steerTurn`，使用当前 `executionId`、`attemptId` 和 `turnSequence`，不能改写成再次 `send`；暂停/恢复也不能创建新 turn。既有 Answer 与 Stop 入口及正文语义保留。
- W01 Core 契约由当前工作树原样消费；本切片没有新增 Core API。

## 验证

新增定向 AndroidTest：`AppTurnControlIntegrationTest#appPauseResumeAndSteerStayOnOneTurnAndProjectSteerOnce`。该用例用真实 `ReActAgentRuntime`、Room 和 JSONL，门控模型请求，覆盖同一 App turn 的 Pause → Resume → Pause → Steer，验证 steering 文本进入后续模型请求、历史中恰有一条同轮 USER、执行身份不变且没有额外 turn。

源码与用例已冻结。离线构建命令 `:app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` 通过，BUILD SUCCESSFUL，77 项 Gradle action 完成。产物为：

| 制品 | 字节数 | SHA-256 |
|---|---:|---|
| `app/build/outputs/apk/debug/app-debug.apk` | 19,460,813 | `ADA645779344219A9A829C10FF6215249682696CC2AB74E867D4EC7B4C2E312D` |
| `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` | 2,523,043 | `90BE920747A078BEBFFC17C4E2C779C75DE5F82726922FC3EF4A73DF5A7B0BD9` |

实现方没有运行 JVM 或 AndroidTest selector；Android 设备验证由总控执行，结果见下文。

### Android 16 追加验收

总控使用上述冻结 APK 在 Android 16 API 36 执行两个 selector，AndroidJUnitRunner 返回 `OK (2 tests)`，耗时 5.707 秒：

- `AppTurnControlIntegrationTest#appPauseResumeAndSteerStayOnOneTurnAndProjectSteerOnce`
- `RoomJsonlPositionLedgerTest#appAnswerIsDurableBeforeCoreAndAcceptedProjectionRecoversExactlyOnce`

验收使用 App APK SHA-256 `ADA645779344219A9A829C10FF6215249682696CC2AB74E867D4EC7B4C2E312D` 与 AndroidTest APK SHA-256 `90BE920747A078BEBFFC17C4E2C779C75DE5F82726922FC3EF4A73DF5A7B0BD9`。总控确认已恢复原 Android 用户并删除 QA 用户。Hydrogen 独立审核因 `RESOURCE_EXHAUSTED` 429 尚未完成。

仍未覆盖 Compose 按钮行为、跨进程继续或 QQ 控制接管。

## 未覆盖事项

- App 暂停后的跨进程接管/恢复未实现或验证；当前 `ReActAgentRuntime` App 装配未提供 continuation store，本切片不宣称可跨进程恢复。
- 没有 QQ 路由、QQ「继续」或外部发起者控制覆盖。
- Core 接受控制与宿主持久确认之间若进程中断，结果仍可能未知；PERSISTED intent 恢复时标为 UNKNOWN，不自动重放。Core 没有转向已应用回执，宿主只报告持久化事实，不推断消费状态。
