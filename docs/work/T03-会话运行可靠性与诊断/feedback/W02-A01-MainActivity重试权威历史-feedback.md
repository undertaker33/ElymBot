# W02-A01 MainActivity 重试与权威历史 Feedback

## 改动

- `ReplyHostIntegrationTest.mainActivityRetryReusesTheUserMessageAndCompletesThroughReply` 改用正式 JSONL 历史核对用户与助手记录；Room 投递回执断言仍读取现有 DAO helper，没有改变 `ReplyFixtureRule.messages()`。
- 该测试失败后和重试完成后的用户消息/助手回复断言改为读取 `ReplyFixtureRule.history()` 返回的正式 JSONL `HistoryRecord`。Room helper 继续供相邻测试读取回复投递元数据和 Room 行，不改变其语义。
- 失败态核对同一轮保留原始 USER 输入且没有 ASSISTANT 回复。重试核对同一轮次、不同 attempt，初始请求仍带原 prompt 与 `reply` 工具，后续模型请求收到 `Reply accepted for durable delivery`。
- 完成态核对 JSONL 中仅有一个用户记录且 `messageId` 与失败态相同，仅有一条目标助手回复；通过该稳定消息 ID 核对 Room 投递回执为 `DELIVERED`，并核对 JSONL 文本顺序为 prompt、reply。
- `ElymBotSessionService.startTurn` 现在先持久化用户消息和 turn，再解析模型。缺少文本模型、认证或连接预检失败时保留输入，写入原 `UiIssue` 对应的可重试失败状态，App 收到持久化接受后清空输入框并显示现有单个底部错误块。预检成功后把所选模型快照写回同一 turn，再启动 Agent。
- 对没有原模型快照的失败 turn，`retry()` 使用当前文本/视觉模型分配并将成功选出的快照保存回 turn；具有模型快照的普通重试仍使用原服务和模型。重试仍只用最新失败消息作为 current input，先前未答复的 JSONL 用户记录由 Core 历史上下文合并；未添加 Room 列，也未修改 AskUser、来源权限或 Core 契约。
- 新增 `ReplyHostIntegrationTest.missingTextModelPersistsThreeInputsAndOneRetryUsesEachOnce`：通过 MainActivity 连续发送三条无模型输入，使用新建 JSONL reader 核对三个不同稳定 ID 与一个底部错误块；另一专属会话单独持久化；恢复模型后重试，检查三个输入在同一模型请求中各出现一次且不混入另一会话内容。

## 验证

| 检查 | 方法或操作 | 实际结果 | 证据文件 |
| --- | --- | --- | --- |
| Android 16 ARM64 重试回归基线 | 总控运行 `com.elymbot.android.ReplyHostIntegrationTest#mainActivityRetryReusesTheUserMessageAndCompletesThroughReply` | 失败：`NoSuchElementException` 出现在取原始用户消息的 `.single`。本轮按当前正式历史入口将该测试的历史事实断言改为 JSONL；不据此声称重试已通过。 | `ReplyHostIntegrationTest.kt` |
| 修改后 App 与 AndroidTest 组装 | `gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain`（命令作用域设置 `ANDROID_HOME` 与 `ANDROID_SDK_ROOT`） | Gradle Wrapper 9.9.1，`BUILD SUCCESSFUL`，1 分 59 秒，77 tasks executed。App `19,446,593` bytes，SHA-256 `14E14C55E5A3EA500786091937609960AA41B40FB1B95FDE164554F5E6F84481`；AndroidTest `2,475,859` bytes，SHA-256 `4DAE552AEE60A025CACB1201CD57C8B98B7509067B5801B0E8D3AEBA1679DA07`。此项仅证明编译与打包。 | `app-debug.apk`、`app-debug-androidTest.apk` |
| 修改后单 selector | Android 16 API 36：`com.elymbot.android.ReplyHostIntegrationTest#mainActivityRetryReusesTheUserMessageAndCompletesThroughReply` | `OK (1 test)`，10.599 秒。使用修改后 App SHA-256 `14E14C55E5A3EA500786091937609960AA41B40FB1B95FDE164554F5E6F84481` 与 AndroidTest SHA-256 `4DAE552AEE60A025CACB1201CD57C8B98B7509067B5801B0E8D3AEBA1679DA07`；总控确认恢复原用户，QA 确认临时用户已删除。 | `ReplyHostIntegrationTest.kt` |
| A01 三条失败输入回归源码检查 | `git diff --check`（A01 当前源码冻结前） | 通过。测试对比失败前后的三条稳定消息 ID；如果模型快照写回时 Turn 已不可启动，则按未启动状态收尾。取消会在持久化终止状态后继续向上传播；外层不重复处理已终止 Turn，也会继续传播 `Error`。UI 草稿断言现在只读取 `EditableText`，并在 Room/JSONL 确认输入持久化后检查草稿。AndroidTestAppFixture 仅在它新建 Main 会话时，于 Activity 关闭后的清理阶段删除其 JSONL 和未引用附件；原有 Main 会话的 JSONL 保留。 | `ElymBotSessionService.kt`、`ReplyHostIntegrationTest.kt`、`AndroidTestAppFixture.kt` |
| A01 首次 App 与 AndroidTest 组装 | `gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain`（命令作用域设置 `ANDROID_HOME` 与 `ANDROID_SDK_ROOT`） | 首次尝试失败，54 秒；AndroidTest 编译发现新测试误用了以索引为参数的 `awaitInitialRequest`。改为对应重试请求 helper 后重建。 | `ReplyHostIntegrationTest.kt` |
| A01 首次设备复验（该 APK 已因后续源码修正过期） | Android 16 API 36，两个 selector 同次运行 | `0/2`，39.921 秒。三输入 selector 在旧草稿 helper 处 20 秒超时；该 helper 当时先等清空、尚未检查 Room/JSONL。旧重试 selector 随后遇到 `A checkpoint ID cannot be reused for a different boundary`。代码核查确认 fixture 删除自己新建的 Main Room 行时遗漏同 session JSONL，已在该分支加上历史删除与未引用附件清理。总控确认恢复原用户并删除 QA 用户。 | `ReplyHostIntegrationTest.kt`、`AndroidTestAppFixture.kt` |
| A01 旧重试 selector 独立临时用户复验 | Android 16 API 36：`com.elymbot.android.ReplyHostIntegrationTest#mainActivityRetryReusesTheUserMessageAndCompletesThroughReply` | AndroidJUnitRunner 报告 Compose `SnapshotStateObserver` 多线程访问异常导致进程崩溃；与批次内 JSONL checkpoint 冲突是不同失败。总控确认恢复原用户并删除 QA 用户。 | `ReplyHostIntegrationTest.kt` |
| A01 首次设备候选 App 与 AndroidTest 组装 | `gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain`（命令作用域设置 `ANDROID_HOME` 与 `ANDROID_SDK_ROOT`） | `BUILD SUCCESSFUL`，1 分 10 秒，77 tasks，11 executed、66 up-to-date。App `19,935,107` bytes，SHA-256 `F84AB61E35694C8F4C1839815A206D6141B8599E34A28DF0C71FD6F31DCD2FDF`；AndroidTest `3,123,674` bytes，SHA-256 `BCF19A91B8334359C755C17CE8E041037E16EB833D0AB853F66A8AAADEB55D42`。旧 helper/fixture APK 不能证明当前修正源码。 | `app-debug.apk`、`app-debug-androidTest.apk` |
| 当前 A01 测试与 fixture 修正组装 | `gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain`（命令作用域设置 `ANDROID_HOME` 与 `ANDROID_SDK_ROOT`） | `BUILD SUCCESSFUL`，40 秒，77 tasks，5 executed、72 up-to-date。App `19,935,107` bytes，SHA-256 `F84AB61E35694C8F4C1839815A206D6141B8599E34A28DF0C71FD6F31DCD2FDF`；AndroidTest `3,125,958` bytes，SHA-256 `074E2DCB96009F6C2C166625D1F52A1567D2203A61784AB4B8E66BBC00CA89C7`。当前 helper/fixture 源码已编译；设备复验待总控安排。 | `app-debug.apk`、`app-debug-androidTest.apk` |
| A01 第二次 Android 设备复验 | Android 16 API 36，上述 fixture 修正 APK pair，同次运行两个 selector | `1/2`，36.526 秒；普通重试 selector 通过。三输入 selector 已通过三条持久化输入、唯一错误块、其他会话隔离、草稿清空和单条消息 ID 断言，之后因等待错误的 mock server retry latch 失败，设备输出显示请求数为 2。模型配置恢复前没有 HTTP 请求，恢复后的首个请求进入初次请求 latch；现已改用 `server.awaitInitialRequest()`。总控确认恢复原用户并删除 QA 用户。 | `ReplyHostIntegrationTest.kt` |
| 修正请求 latch 后 AndroidTest 组装 | `gradlew.bat :app:assembleDebugAndroidTest --offline --no-daemon --console=plain`（命令作用域设置 `ANDROID_HOME` 与 `ANDROID_SDK_ROOT`） | `BUILD SUCCESSFUL`，27 秒，60 tasks，5 executed、55 up-to-date。App 未变，`19,935,107` bytes，SHA-256 `F84AB61E35694C8F4C1839815A206D6141B8599E34A28DF0C71FD6F31DCD2FDF`；AndroidTest `3,125,956` bytes，SHA-256 `6003A39166B01139344C62FE15E748AA855DC10719C78BA07CA224F21C3C5BF2`。设备复验待总控执行。 | `app-debug.apk`、`app-debug-androidTest.apk` |
| A01 修正后的三输入 selector | Android 16 API 36：`com.elymbot.android.ReplyHostIntegrationTest#missingTextModelPersistsThreeInputsAndOneRetryUsesEachOnce` | `OK (1 test)`，12.025 秒。App SHA-256 `F84AB61E35694C8F4C1839815A206D6141B8599E34A28DF0C71FD6F31DCD2FDF`，AndroidTest SHA-256 `6003A39166B01139344C62FE15E748AA855DC10719C78BA07CA224F21C3C5BF2`。总控确认恢复原用户并删除 QA 用户。普通重试 selector 已在同 App 的前一候选运行中通过。 | `ReplyHostIntegrationTest.kt` |

### 2026-12-12 · 缺失模型积压输入与新输入接续

- 新增 `ReplyHostIntegrationTest.missingModelBacklogSurvivesSessionReopenAndNewInputCompletesThroughReply`。缺少 Text 模型时经 MainActivity 发送三条输入并核对失败记录；返回会话列表后重新打开同一会话，核对正式 JSONL 中三条输入及稳定消息 ID 未变。恢复本地 fixture 模型配置后发送一条新输入，不点击重试；断言本地 mock 收到的首次 HTTP 请求按顺序包含三条积压输入和新输入、各一次且无重复。完成后核对最新 turn 为 `COMPLETED`，JSONL 中只有一条助手 Reply，且其投递状态为 `DELIVERED`。
- 本次仅导航离开再重新打开会话，没有结束或重启 App 进程；进程死亡后的恢复不在该 selector 覆盖范围内。
- 首次组装发现测试调用了错误的 request-latch 参数，改用 fixture 的会话入口后继续。随后代码复核移除了按最后失败 turn 过滤历史的限制；以下候选对应修正后的完整历史断言。

| 检查 | 方法或操作 | 实际结果 | 证据文件 |
| --- | --- | --- | --- |
| 缺失模型接续回归编译与候选组装 | 进程级设置 `ANDROID_HOME`；`gradlew.bat :app:assembleDebugAndroidTest --offline --no-daemon --console=plain` | Gradle Wrapper 9.9.1，`BUILD SUCCESSFUL`，38 秒，60 tasks（5 executed、55 up-to-date）。App APK `19,935,107` bytes，SHA-256 `F84AB61E35694C8F4C1839815A206D6141B8599E34A28DF0C71FD6F31DCD2FDF`；AndroidTest APK `3,131,797` bytes，SHA-256 `B5635F7D66D87C37801A5658FFD64EDEE2B976F74A3FA7B632DAD6226C3DB093`。AndroidTest Kotlin 编译及 APK 组装通过。 | `ReplyHostIntegrationTest.kt`、`app-debug.apk`、`app-debug-androidTest.apk` |
| 缺失模型积压输入后发送新输入 | Android 16 API 36：`com.elymbot.android.ReplyHostIntegrationTest#missingModelBacklogSurvivesSessionReopenAndNewInputCompletesThroughReply`；使用上方 APK pair | 总控报告 `OK (1 test)`，13.119 秒；实际 APK 字节数和 SHA-256 与上方候选一致。总控确认测试后恢复原用户并删除 QA 用户。 | `ReplyHostIntegrationTest.kt` |

## 边界

- `ReplyFixtureRule.messages()` 保留 Room 行查询，其他投递状态与 Room 辅助断言不受影响。
- A01 selector `ReplyHostIntegrationTest.missingTextModelPersistsThreeInputsAndOneRetryUsesEachOnce` 覆盖 MainActivity、生产 JSONL reader、真实 App SessionService 与本地 fake model endpoint；修正 mock request latch 后 Android 16 API 36 `OK (1 test)`。普通重试 selector 已在同 App 的前一候选上通过。图片输入的预检失败和进程在落盘/投影边界中断没有新增专用样例，本轮复用现有附件/outbox 与 unlaunched turn 恢复逻辑。
- 新增的新输入接续 selector 在 Android 16 API 36 `OK (1 test)`，覆盖会话列表往返、本地模型配置恢复、新输入触发及最终 Reply；未覆盖 App 进程终止与启动后的接续。
- 最终集成时保留 A06 `ElymBotSessionService.kt` 中较新的 canonical App 初始发送来源标记；当前 A01 隔离候选没有更新 A01 Checklist 或 release 状态。
- 已有 `ElymBotStorageTest.retryReusesOneUserMessageAndCompletionUpdatesUnreadOnlyForHiddenConversation` 与 `failedFinishTransactionRecoversAttemptAndAllowsOneMessageRetry` 是服务级单输入重试夹具；此前没有覆盖三条 MainActivity 积压输入的 AndroidTest。
