# W03 A3 自然唤醒 Feedback

## 2026-12-14 · A08 生产调度自然唤醒夹具

- 新增 [ScheduledTaskNaturalWakeTest](../../../../../app/src/androidTest/kotlin/com/elymbot/android/session/ScheduledTaskNaturalWakeTest.kt)，提供 `setupFreshUserWithMarketPluginAndCredentialFreeProvider`（可选）、`prepareSystemNaturalWakeAfterProcessExit`、`checkNaturalWakeEvidenceWithoutWaitingOrTriggeringWork` 和 `cleanupNaturalWakeProbeAndRestoreModelAssignment` 四个独立选择器。
- 可选 setup 只接受全新隔离用户：验证没有既有人格、主会话、模型服务或定时任务插件，然后通过正式 `uiService` 创建合成人格、刷新已签名插件目录、挑选最高版本的兼容 `scheduled-tasks` 正式发行并经 `uiService.installPlugin` 安装。它记录实际安装版和目录最新版；不读取或覆盖其他用户数据，也不绕过市场签名验证。随后通过 `uiService.saveModelService` 和 `setModel` 配置无 API Key 的 `openai-compatible` Text provider，核对 `hasKey=false` 且凭据库无对应记录，再由正式主会话 `send` 调模型并检查唯一的 App transcript 回执。成功后打印 setup ID，prepare 传相同 ID 即可沿用状态与 provider。没有 setup 时，prepare 可在已有已启用正式定时插件的隔离环境中独立执行，并保存、恢复原 Text 模型分配。
- 任务夹具使用真实 `ElymBotApplication.uiService`、App Room、正式启用插件、`ScheduledTaskSystemScheduler` 和 WorkManager，创建合成每日任务；不打开 Activity、不主动运行系统 Job。测试入口不使用 W05 插件 probe 包。
- 检查阶段不等待任务、不调用唤醒入口。总控在 prepare 后确认目标 App 进程已退出并记录外部 epoch 毫秒，在 check instrumentation 启动前再记录截止 epoch。选择器要求检查窗口在 due 后 11–14 分钟，并验证定时触发、App 队列回执、插件回执、主会话 Turn 完成与 App transcript 送达均发生在进程退出后且早于外部截止时间。因此 check instrumentation 自己引起的 App 进程重启不能提供通过证据。另核对 WorkManager 到期工作已完成、次日工作仍已登记、插件回执为 `SUCCEEDED` 且任务保存次日计划。
- 本机模型服务使用无凭据的回环地址，默认 `http://127.0.0.1:18463/v1`；总控需用 ADB reverse 转发电脑端脚本服务。每次 App 请求的首个响应调用 `reply` 一次，参数为 `{"messages":[{"text":"T03_A08_NATURAL_WAKE_OK"}]}`，`finish_reason` 为 `tool_calls`；第二个响应返回空 assistant 内容且 `finish_reason` 为 `stop`。不得添加 Authorization 头。setup 与自然唤醒均通过正常模型适配器、宿主 Agent 和 App 投递回执验证，不使用 QQ 或外部投递目标。
- 最短设备顺序：在新建隔离 Android 用户安装 Debug App 和 AndroidTest APK；可先运行 setup 并记下输出 ID；确保无同 ID 状态后运行 prepare，记下 `id`、`dueAt`；让 App 退到后台并结束目标进程，确认进程已消失后记 `processLeftAtEpochMillis`；保持屏幕关闭到 due 后至少 11 分钟，在启动 check 前记录 `checkBeforeEpochMillis`，将 ID 与两项时间传给 check；最后运行 cleanup。仪器参数：`t03A08NaturalWakeStage`（`setup`/`prepare`/`check`/`cleanup`）、`t03A08NaturalWakeId`、`t03A08NaturalWakeProcessLeftAtEpochMillis`、`t03A08NaturalWakeCheckBeforeEpochMillis`；可选 `t03A08NaturalWakeDelaySeconds`（90–900，默认 180）和 `t03A08NaturalWakeModelBaseUrl`。模型脚本须在 setup 到自然任务结束期间持续运行。
- cleanup 通过 App UI 删除合成计划、撤载 setup 安装的正式插件、删除合成模型并清理 App 队列回执。App 不允许删除最后一个人格，合成用户消息也属于主会话记录；整轮完成后总控应移除本次新建的临时 Android 用户，并核对其中 Debug App 与 AndroidTest APK 已清除。长期 T03-QA 用户保持原样，不在其中运行 setup。
- 验证状态：本 Worker 未运行 Gradle、ADB 或仪器测试；暂无设备自然唤醒结果。总控需在最新修改后编译 AndroidTest，并追加设备实测和复验；本记录不关闭 Checklist A08。

## 2026-12-14 · 首轮设备结果与 WorkManager 身份校验修正

- 总控在 `86a84b5` 加工作区候选上使用 Stable `0.2.0-debug`、`versionCode=2`，Android 16 / API 36 新临时用户安装官方市场 `scheduled-tasks 0.1.0` 和无凭据本机脚本模型。setup 与 prepare 选择器均 `OK`，合成任务计划时间为 09:09:00。09:07:06 确认目标 App 进程退出后保持真息屏，至 09:20:06 前未启动 App。
- check 未证明自然唤醒：当时的聚合 WorkManager 断言未观察到已完成的 wake WorkInfo，测试未强制运行 Job。系统 `get-job-state` 为 ready；调度转储记录 `job=true`、`user=true`、`!restricted=false`、`comp=true`、`Restricted due to unknown:-1`、`stopped=false`、`ACTIVE`、`thermal=0`。这些系统状态没有证明 Worker 已运行。
- 首轮结束后 cleanup 通过；总控移除了 ADB 转发与测试包、删除临时用户并恢复原用户。原 Checklist A08 保持未勾选。
- 为排除任意历史 WorkInfo 和零延迟追赶造成的误判，prepare 现在记录创建时唯一 `ENQUEUED` wake 的 WorkInfo ID 与 `nextScheduleTimeMillis`。check 按该 ID 查询并要求成功、最多一次尝试；同时要求一个不同 ID 的 `ENQUEUED` WorkInfo，尝试数为零，且其 `nextScheduleTimeMillis` 位于持久化的次日计划窗口内并晚于外部 check 截止时间。此前记录的外部进程退出时间、外部 check 时间与 due 窗口仍作为自然运行证据门槛。
- 可进行第二轮由总控手动首次打开正式 Activity、退后台并结束目标进程的复验；测试选择器不会自动启动 Activity 或 WorkManager Job。上述 WorkInfo 身份校验改动尚待总控编译和设备复验，不改变首轮失败结论。

## 2026-12-14 · 第二轮设备复验

- 候选为 `294d7d1` 加工作区；修改后的 WorkInfo 身份校验版已由 Hydrogen 独立只读审核通过。Android 16 / API 36 新独立用户安装 Stable `0.2.0-debug` 和官方市场 `scheduled-tasks 0.1.0`，使用无凭据本机脚本模型。setup、冷启正式 MainActivity 后退到 HOME、prepare（`delaySeconds=90`）均通过；任务计划为 14:28:00。14:25:49 确认 App 进程退出且屏幕息屏。
- 到 14:39:07 复查时仍处于 Dozing，未见 App 进程。check 在断言本次 prepare 保存的 WorkInfo 应为 `SUCCEEDED` 处失败，实际状态为 `RUNNING`。直接查询该临时用户的测试数据库，`scheduled_task_run_inbox` 没有该任务的触发记录；本机模型只收到 setup 阶段两次请求，没有到期请求。因此没有证据认定任务已到期执行或完成自然唤醒。
- 未强制运行 Job。随后 cleanup 通过；总控清除 ADB 转发、停止测试模型服务、切回原用户、卸载测试包并移除临时用户，确认环境恢复。
- T03 原始第 20 项保持未勾选。此次结果证明准备的精确 WorkInfo 仍在运行且 App 到期执行未发生；不据系统待机、Job ready 或手动启动后的状态推断自然唤醒。

## 2026-12-14 · 仪器测试选择器收敛

- 常规 Android instrumentation suite 未提供 `t03A08NaturalWakeStage` 时，四个设备阶段选择器现在通过 JUnit assumption 跳过；显式提供但不匹配当前阶段的值仍以参数错误失败。正常整套测试不再因专用设备阶段参数缺失而失败。
- 移除本测试中的 `!!`：插件版本比较结果、主会话 Turn/完成时间及任务次日计划均使用带明确失败说明的空值检查。
- 这只是选择器默认行为和空值错误可读性修正，不改变已记录的自然唤醒证据、WorkInfo 判定或 Checklist 结论。本次未运行构建或设备测试。

## 2026-12-15 · Android 15 初始化失败后的清理修正

- 总控在 Android 15 AOSP x86_64 干净临时用户运行 setup，因无兼容的正式定时任务插件而失败。使用相同 ID 执行 cleanup 时，状态尚未写入 `mainSessionId`，原实现抛出 `org.json.JSONException: No value for mainSessionId`。本轮未完成自然唤醒验收。
- cleanup 仅在存在合成任务 ID 时要求主会话 ID；无状态文件的重复清理直接返回。安装前记录目标插件版本，清理时核对实际已安装版本，已卸载时可继续清理，以覆盖安装后状态尚未写全及中断重试。
- Hydrogen 独立审查通过。误填合法格式的 runId 或对应状态文件不存在时，cleanup 也会返回已清理，仍须核实设备上的实际残留。
- 总控使用 Wrapper 离线执行 `:app:assembleDebug :app:assembleDebugAndroidTest`，构建通过。同一组 Debug 与 AndroidTest APK 在 AOSP API 35 x86_64 新临时用户中明确指定同一 ID，setup 复现无兼容签名插件；连续两次 cleanup 均返回 `OK (1 test)`。
- 总控已切回原用户并删除临时用户，确认无包残留。setup 的兼容插件要求、自然唤醒证据及 Checklist 判定保持不变，第 20 项未勾选。

## 2026-12-15 · Android 15 Google APIs arm64 息屏对照

- 总控使用 Android 15 / API 35 Google APIs arm64 兼容模拟器的独立新临时用户。制品来自 `f3439ed` 附近工作树内部构建，Stable Debug APK SHA256 为 `1C73F8EF5E085B3832C0BD0AA54B710E972794097248237110D92C44375357A3`，测试 APK SHA256 为 `710730613A24904740144590706FE6C83608000BC609D16D1FD518C720211C00`。
- 首次 setup 因 WorkManager 未初始化而失败，cleanup 通过。随后正式冷启 MainActivity 并退到 HOME，重新 setup 和 prepare（delay=90 秒）均通过。
- 北京时间 11:27:15.125 确认进程已退出且屏幕息屏，任务于 11:29:00 到期，检查截止为 11:40:07.184。截止前未见目标进程，模型服务仅收到 setup 的两次请求。系统 Job 状态为 ACTIVE、ready=true、Restricted none，check 中精确 WorkInfo 为 RUNNING，未达到 SUCCEEDED。未强制运行 Job。
- cleanup 通过。总控撤销 reverse 转发、切回用户 0 并删除临时用户，核实清理完成。息屏自然唤醒未通过，第 20 项保持未勾选。亮屏对照尚未完成。

## 2026-12-15 · Android 15 Google APIs 亮屏对照

- 总控在 API 35 Google APIs 兼容模拟器的独立临时用户中测试。Debug APK SHA256 为 `918EF1C0A892EA6A47F1B2AE2F8C2A303DA9AC9EC9E4D672D031E0AEC0EBDD84`，AndroidTest APK SHA256 为 `3BED0D2FBB2F9D88E34D5C96480C073234A37EA50519C55621808CBBB214A87B`。setup 和 prepare 均返回 OK。
- 北京时间 16:04:49.964 确认目标进程已退出，桌面亮屏。任务于 16:07:00 到期，本机无凭据模型在 16:07:12.922 和 16:07:13.154 新增两次 HTTP 200 请求。
- 16:18:25 取证时模拟器已离线，未获取截止时刻的设备证据、WorkInfo、回执或次日计划，未执行 check。模型服务已停止。模拟器恢复后，api35b 的 cleanup 返回 OK（1/1），reverse 已清空，已切回用户 0 并删除本轮两个模拟器临时用户，核实清理完成；临时 AVD 和脚本均已移除。模型请求不足以证明完整自然唤醒验收，第 20 项保持未勾选。

## 2026-12-15 · Android 15 Google APIs 亮屏自然唤醒通过

- 总控在 API 35 Google APIs 模拟器全新临时用户中，使用 Debug APK SHA256 `CD1A2106E2E8070244FA847C56948ABBAAB6C221F1654CC148862D680020C4A2` 和 AndroidTest APK SHA256 `E6062176CE13CD1BA7173FA5B1DF564D34E4B8FDC8C018BEAEFD24734252776B`。setup、prepare、check、cleanup 均返回 `OK (1 test)`。
- 北京时间 22:19:43.184 确认目标进程已退出，桌面保持亮屏。任务于 22:22:00 到期，22:22:10.322 首次观察到目标进程；本机无凭据模型在 22:22:11.328 和 22:22:11.382 收到两次 HTTP 200 请求。22:33:00.358 记录外部截止时间。
- 未强制运行 Job 或打开 App。check 通过指定原 WorkInfo、主会话入队及唯一执行、状态与回复回执、次日计划检查。总控撤销转发、删除临时用户、关闭 AVD 和模型服务并核实清理。此轮为亮屏模拟器证据，未做真机验证；此前息屏失败记录保留。
- 第 20 项未要求息屏。结合 [W03 立即运行补验](W03-A2-任务补验-feedback.md) 的主会话排队与回执、[本人 QQ 定时管理](W03-A3-本人QQ定时管理-feedback.md) 的合成获准目标发送验证，以及 [W07 覆盖升级](W07-A2-覆盖升级-feedback.md) 的旧任务数据保留证据，本项条件闭合。真实 QQ 在线投递仍属 Stable 验收。
