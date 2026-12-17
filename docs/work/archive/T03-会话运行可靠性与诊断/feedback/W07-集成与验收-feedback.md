# W07 · 集成与验收 Feedback

## 2026-12-05 版本决定

- 用户确认 T03 后续版本基线为 `0.3.0`。
- 若整包实现完成后用户选择发布 Alpha，版本名采用 `0.3.0-alpha.N`；Alpha 是可选阶段。
- 本决定不修改构建版本或 `versionCode`。候选构建时按[发布与签名规则](../../../../rules/发布与签名规则.md#版本编号与构建命令)核定并保持对应。

## 2026-12-10 分批验收与首个 Alpha 条件

- 用户确认：整包实现与内部验证完成后，再按批次进行用户验收；首批验收范围为 QQ 无关功能。
- 用户验收首批通过后，发布 `0.3.0-alpha.1`。发布说明需标明仍携带、但尚待用户验收的 QQ 项目范围；之后继续剩余批次，全部内容完成用户验收后才可发布 Stable。
- 该决定仅记录后续验收与发布条件；此处不表示首批已经通过验收，也不表示 Alpha 或 Stable 已发布。本轮未改动版本名或 `versionCode`。

## 2026-12-12 · 内部集成候选证据与待验边界

- **W05 A09 媒体缓存**：独立媒体候选所含改动与集成到 `3f8c1f5` 的媒体缓存改动一致；该候选在 Android 16 API 36 隔离用户通过 `JsonlAttachmentCleanupTest#malformedHistoryPreventsCleanupAndValidReferencesProtectSharedAssets`，`OK (1 test)`。APK 指纹与完整结果见 [W05 A09 媒体缓存 Feedback](W05-A09-媒体缓存统计-feedback.md#android-16-api-36-复验结果)。
- **W02 JSONL 时间身份**：Android 16 API 36 组合候选的 `RoomJsonlPositionLedgerTest#projectionUsesTheExactPlatformOrScheduledMessageIdentityForTimestamps` 通过。App APK `19,864,951` 字节，SHA-256 `6DEC433D03B0B1EDC1BAE0078BB0E72C7420B9FEC30F928B981BFB1158AB6A3E`；AndroidTest APK `3,125,042` 字节，SHA-256 `5311547E99CA2D899131CF3ED5D2EC7F36B4DBC9D5075647E2E4E4B4A2173DC9`。
- 同一候选运行的 `com.elymbot.android.ReplyHostIntegrationTest#mainActivityRetryReusesTheUserMessageAndCompletesThroughReply` 失败于 `NoSuchElementException`，inline `.single` 映射至源文件第 960 行。静态核对指向 `ReplyFixtureRule.messages()` 直接读取 Room `messageDao().forTurn`；旧 Room 夹具可能未包含预期记录，需修正夹具后在设备复验，当前不归因生产实现。总控确认测试后已恢复原用户并移除 QA 临时用户。
- **Checklist 边界**：`T03.04 A01/A11` 维持未勾选。上述时间身份用例不覆盖分页跨界顺序、稳定 ID/页内去重、会话预览、未读状态及实际发送时间的完整组合。`T03.15 A12/A13` 也维持未勾选：英文资源审计与语言选择/持久化、标准/减少动效导航已有 W06 证据（见 [英语资源核对](W06-A12-英语资源核对与补齐-feedback.md)、[语言接缝复验](W06-A12-平台语言接缝-feedback.md)、[界面与交互复验](W06-Android界面与交互-feedback.md)），但尚无深浅主题、字号适配及相应界面规则的完整复核证据，复合项未闭合。

## 2026-12-12 · A12/A13 字号与主题复核追加

- **Android 16 API 36 实机操作**：总控在独立 QA 用户将 per-user `system font_scale` 设为 `1.30`，并确认实际启动 App 的 `mCurrentConfig` 为 `1.30`。在正式设置页运行 `SettingsLanguageUiTest#languageEntrySharesFirstSettingsGroupIsSearchableAndPreservesSettingsAcrossRecreate` 与 `#selectedEnglishLanguagePersistsAcrossActivityRelaunch`，`OK (2 tests)`，18.471 秒；覆盖增大字号下语言分组、Activity 重建与英文选择持久化。
- 在真实「设置 → 外观」中依次选择 Dark、Light，确认两种模式的选中状态在 `1.30` 字号下均可见，且设置操作仍可继续。合并 W06 已有的英文资源覆盖审计（604/604 个需翻译键）、语言切换真机证据，以及标准/减少动效和系统关闭动画下的任务详情导航证据（见上列 W06 Feedback），A12/A13 冻结行的检查条件均已覆盖。
- 本次使用上方 W02 时间身份测试所列同一 App 与 AndroidTest APK。总控核对原用户字体设置保持原值、恢复原用户并移除 QA 临时用户。此证据核验真实设置页在增大字号及两种主题选择下的操作与可读性，不声称对每个页面完成像素级截图比较；冻结 Checklist 和界面规则未要求逐页像素基准，因此现勾选 `T03.15 A12/A13`。`T03.04 A01/A11` 仍未勾选。

## 2026-12-12 · 后续内部集成候选证据

- **A06**：集成基线 `b1e12a5` 的 `ScheduledTasksHandleTest` 为 `12/12`；Android 16 API 36 fixture-free selector `ScheduledTaskHostIntegrationTest#canonicalAppMainStampFlowsThroughCoreAndPersonalRouteCannotSpoofIt` 返回 `OK (1 test)`。signed-plugin 全链路因启动器拒绝本地测试 fixture 生成而未运行。只有显式新建的 canonical App MAIN turn 获得授权；retry 缺少已证明来源时仍保守拒绝。[W03 A06 定时任务免确认 Feedback](W03-A06-定时任务免确认-feedback.md)
- **A07**：候选 App SHA-256 `4173DE79C4325FC5B2669DEA268F52E7E53F80812AF468FFC9FC1096EA0EB5F5` 配合早先 AndroidTest `506E54825D151C6016E5EA395A7D4EA078532F6B76CF1AF0E8C3441982533311` 运行 `5/6`，7.633 秒；同一 App 的修正 AndroidTest `CDC61F41E4D1F6788D4D86AD719C4935DB66B7146598A8B5036ABC4F9C62EDCC` 中 `AppCompactCommandIntegrationTest#appCompactCommitsStrictReductionAndHistoryReadRetainsOriginalTurns` 返回 `OK (1 test)`，2.037 秒，累计覆盖六个 host selectors。Hydrogen 复核仍待配额；这是候选证据，不含 Compose 或 QQ 验收。
- **A01**：修正 Room fixture 后，上文同名 `ReplyHostIntegrationTest#mainActivityRetryReusesTheUserMessageAndCompletesThroughReply` selector 返回 `OK (1 test)`，10.599 秒；AndroidTest SHA-256 `4DAE552AEE60A025CACB1201CD57C8B98B7509067B5801B0E8D3AEBA1679DA07`，App SHA-256 `14E14C55E5A3EA500786091937609960AA41B40FB1B95FDE164554F5E6F84481`。当时多输入缺失模型场景仍在修正；后续缺失模型积压重试与会话重开接续均已复验通过，详见 [A01 MainActivity 重试与权威历史 Feedback](W02-A01-MainActivity重试权威历史-feedback.md)。
- **A09 目录索引**：隔离候选 selector `OfficialPluginDistributionRepositoryTest#legacyDirectoryCacheIsCleanedOnlyWhenMatchingVerifiedIndexCanReplaceIt` 在 Android 16 API 36 返回 `OK (1 test)`，1.637 秒；App SHA-256 `95BCA13E409F4B256F62356668DC498BB7A008AC8472F3BDD0AAEA3506F2083F`，AndroidTest SHA-256 `2026C03CF6783F3A18BBBBE53516AB9F11A1F6529C3DCC8F5EB831AAC41A43CE`。复验后已恢复原 Android 用户并删除 QA 用户；该候选的 Hydrogen 代码审查仍待完成，未在此处声称已集成。
- 本追加仅汇总内部候选证据，不修改 Checklist，也不表示整包、Compose 或 QQ 验收完成。

## 2026-12-12 · W02 Android 16 API 36 候选实测与 T03.01–03 行级复核

以下两组 W02 结果来自隔离候选，均待 Gemini 4 Hydrogen High 独立复核。此前 A07 compact 复核调用因 `RESOURCE_EXHAUSTED`（429）未完成，A04/A05 复核排队等待同一额度。设备操作结束后均恢复原 Android 用户并删除 QA 临时用户。候选结果仅支持列明的测试，不据此勾选未闭合的复合验收项。

- **A04/A05 同轮控制与 Answer 恢复**：Android 16 API 36 执行 `AppTurnControlIntegrationTest#appPauseResumeAndSteerStayOnOneTurnAndProjectSteerOnce` 与 `RoomJsonlPositionLedgerTest#appAnswerIsDurableBeforeCoreAndAcceptedProjectionRecoversExactlyOnce`，AndroidJUnitRunner 返回 `OK (2 tests)`，5.707 秒。App APK SHA-256：`ADA645779344219A9A829C10FF6215249682696CC2AB74E867D4EC7B4C2E312D`；AndroidTest APK SHA-256：`90BE920747A078BEBFFC17C4E2C779C75DE5F82726922FC3EF4A73DF5A7B0BD9`。前一测试覆盖同一 App turn 的暂停、恢复、转向投影；后一测试覆盖持久 Answer 接受后的 JSONL 投影和恢复幂等。未覆盖 Compose 操作、跨进程恢复或 QQ 控制接管。
- **A01 普通重试与多输入重试**：Android 16 API 36 上，`ReplyHostIntegrationTest#mainActivityRetryReusesTheUserMessageAndCompletesThroughReply` 通过；App APK SHA-256 为 `F84AB61E35694C8F4C1839815A206D6141B8599E34A28DF0C71FD6F31DCD2FDF`，该次 AndroidTest APK SHA-256 为 `074E2DCB96009F6C2C166625D1F52A1567D2203A61784AB4B8E66BBC00CA89C7`。同一 App APK 下，`ReplyHostIntegrationTest#missingTextModelPersistsThreeInputsAndOneRetryUsesEachOnce` 后续通过，`OK (1 test)`，12.025 秒；修正夹具后的 AndroidTest APK SHA-256 为 `6003A39166B01139344C62FE15E748AA855DC10719C78BA07CA224F21C3C5BF2`。该项覆盖缺文本模型时三条输入落入权威历史、单一错误块、会话隔离及恢复模型后每条输入只聚合一次。

  最新同 App 候选又通过 `ReplyHostIntegrationTest#missingModelBacklogSurvivesSessionReopenAndNewInputCompletesThroughReply`，`OK (1 test)`，13.119 秒；AndroidTest APK SHA-256 为 `B5635F7D66D87C37801A5658FFD64EDEE2B976F74A3FA7B632DAD6226C3DB093`，App APK 仍为 `F84AB61E35694C8F4C1839815A206D6141B8599E34A28DF0C71FD6F31DCD2FDF`。覆盖会话重开后 3 条缺模型积压输入及新输入在首个 mock HTTP 请求中按序且各一次出现、早先消息 ID 稳定，并最终完成一条回复。三个 AndroidTest APK 指纹对应不同修正阶段；设备操作后已恢复原用户并删除 QA 用户。

### Checklist 行级复核

- **T03.01 A03/A04/A05** 保持未勾选：W01 有 Core JVM 来源/执行契约与控制测试，W02 A03 有合成 Room scope resolver 仪器测试，W02 A05 有 App Answer 会话范围与停止投影实测；这些仍未闭合两来源身份/批次和普通群不可接管的整条正式路径，也未证明 W02/W04 对同一平台契约的实际复用。新增 A04/A05 候选未覆盖这些条件，且待独立复核。
- **T03.01 A07/A08/A10** 保持未勾选：基础 App、QQ 插件和定时任务插件的构建已通过（见下文）。`AppStatusCommandIntegrationTest` 的合成 CredentialVault 负测已通过四态/status 与无活动插件时的未安装 QQ 平台槽位投影检查；跨会话 storage 回归第三轮已通过。Core 纯 JVM 与活跃插件下的旧能力受控降级仍未完整覆盖，故不勾选。
- **T03.02 A04/A05** 已勾选：W01 Core JVM 证据现覆盖 AskUser 提交拒绝/失败/未知、durable lookup 异常与 false 门控、模型和活动工具暂停恢复、并发 Stop/Steering、取消优先、无等待时不接受 Answer、未开始工具调用闭合及无过期工具副作用；本次 9 个定向 selector 全部通过。结合上文 Android 16 API 36 的同轮 App 控制与 durable Answer 投影结果，Checklist 冻结条件已闭合。设备候选仍待 Hydrogen 复核与集成；不据此声称跨进程恢复、Compose 或 QQ 验收。
- **T03.02 A07** 已勾选：W01 既有 Core JVM 回归覆盖普通/重复失败、短周期无进展、3 次纠偏/5 次熔断、有效进展与 Steering 重置及唯一 Reply 收尾；本次新增虚拟时间回归补足累计长延迟仍持续推进的组合。
- **T03.03 A01/A03** 保持未勾选：W01 的上下文投影和配对测试，加上隔离 A01 重试候选，尚未覆盖取消与离线输入的完整聚合路径、授权历史/实时语境下的图片与原图引用投影组合。
- **T03.03 A07** 已勾选：W01 已验证大/小窗口、默认预算、ContextLimit 恢复、计数不可用、严格下降、无降幅及取消；本次新增 Core JVM 回归明确验证未知模型窗口回退到 256k/208k/96k。前述 W07 A07 Android 16 API 36 候选验证严格下降后提交、HistoryRead 回读原文及重复无降幅时保留既有边界；该设备候选仍待 Hydrogen 复核和集成。

此前已勾选 T03.02 A07 与 T03.03 A07；本次新增勾选 T03.02 A04/A05。其他 T03.01–03 项状态不变。W07 Android 候选尚待独立审核与后续集成复核。

## 2026-12-12 · A07 Core JVM 定向证据与 Checklist 勾选

- **本次 Core JVM selector**：`ReActAgentRuntimeTest.longAggregateModelDelayWithProgressDoesNotTimeoutTheTurn` 与 `ContextCompilerTest.defaultModelBudgetUsesFallbackWhenWindowIsUnknown`。命令：`gradlew.bat :core:test --tests com.elymbot.core.agent.ReActAgentRuntimeTest.longAggregateModelDelayWithProgressDoesNotTimeoutTheTurn --tests com.elymbot.core.context.ContextCompilerTest.defaultModelBudgetUsesFallbackWhenWindowIsUnknown --offline --no-daemon --console=plain`；Gradle Wrapper 9.9.1 返回 `BUILD SUCCESSFUL`，2 tests、0 skipped、0 failures、0 errors。
- **T03.02 A07 增补范围**：使用虚拟时间，每次模型请求延迟 40 ms、每步限时 50 ms；四次模型请求累计 160 ms，期间两步执行返回新状态的成功工具结果，随后接受一次 Reply 并完成。该 JVM 用例证明总历时超过单步限时仍可继续推进，不是 Android 设备时钟实测。
- **T03.03 A07 增补范围**：未知窗口模型的默认预算断言为 256,000 窗口、208,000 输入上限、96,000 压缩目标；不改变生产逻辑。
- **测试源码基线与集成状态**：结果来自隔离 Core JVM 工作树基线 `597697899aec2a9c947e73084b493b188cb5d306` 上未提交的 W01 测试增补。对应 `ReActAgentRuntime.kt`、`ContextCompiler.kt`、`ContextBudget.kt` 及 `core/build.gradle.kts` 与主工作树 `030dcd185f28eca442d6ee661783cd50a7668dbe` 内容一致；隔离工作树另有其他 Worker 的命令解析/契约改动，未纳入本次 W07 证据范围。两个 selector 与 W01 Feedback 尚待集成，故没有链接到隔离文件。
- **Android 设备证据**：上文 A07 候选在 Android 16 API 36 运行 `AppCompactCommandIntegrationTest#appCompactCommitsStrictReductionAndHistoryReadRetainsOriginalTurns` 返回 `OK (1 test)`，并记录了重复无降幅保留既有边界。它是单独的 Android 候选结果，不是上述虚拟时间 JVM 用例；Hydrogen 复核尚待配额，候选尚未集成，也不代表 Compose 或 QQ 验收。

## 2026-12-12 · A04/A05 Core 回归与 App/插件构建候选

- **Core JVM 定向回归**：未审隔离候选 `t03-session-integration` 的 9 个 selectors 全部通过：`ReActAgentRuntimeTest#askUserDeliveryLookupFailureFailsClosedAndKeepsPendingCheckpoint`、`#askUserDoesNotEnterWaitingUntilExactDeliveryCallbackAndThenContinuesSameTurn`、`#steerIsRejectedUntilAskUserDeliveryAndPauseResumeDoNotChangeTheFactGate`、`#stopWinsExactAskUserBackfillAndCallbackRace`、`#cancellationWhileWaitingForAskUserPropagatesAndRetiresOnlyThatExecution`、`#modelBoundaryPauseCanBeRebuiltWithoutResettingTheModelBudget`、`#pauseWaitsForActiveToolBoundaryAndResumeContinuesSameToolBatch`、`#stopOverridesQueuedSteerAtToolBoundaryAndClosesRemainingCalls`、`#stopQueuedDuringPauseCheckpointCommitSuppressesTheStalePauseSnapshot`。新加首项，其余复用既有测试；Gradle Wrapper 9.9.1，9/9、0 失败、0 错误、0 跳过。
- 精确命令：

```powershell
.\gradlew.bat :core:test --tests com.elymbot.core.agent.ReActAgentRuntimeTest.askUserDeliveryLookupFailureFailsClosedAndKeepsPendingCheckpoint --tests com.elymbot.core.agent.ReActAgentRuntimeTest.askUserDoesNotEnterWaitingUntilExactDeliveryCallbackAndThenContinuesSameTurn --tests com.elymbot.core.agent.ReActAgentRuntimeTest.steerIsRejectedUntilAskUserDeliveryAndPauseResumeDoNotChangeTheFactGate --tests com.elymbot.core.agent.ReActAgentRuntimeTest.stopWinsExactAskUserBackfillAndCallbackRace --tests com.elymbot.core.agent.ReActAgentRuntimeTest.cancellationWhileWaitingForAskUserPropagatesAndRetiresOnlyThatExecution --tests com.elymbot.core.agent.ReActAgentRuntimeTest.modelBoundaryPauseCanBeRebuiltWithoutResettingTheModelBudget --tests com.elymbot.core.agent.ReActAgentRuntimeTest.pauseWaitsForActiveToolBoundaryAndResumeContinuesSameToolBatch --tests com.elymbot.core.agent.ReActAgentRuntimeTest.stopOverridesQueuedSteerAtToolBoundaryAndClosesRemainingCalls --tests com.elymbot.core.agent.ReActAgentRuntimeTest.stopQueuedDuringPauseCheckpointCommitSuppressesTheStalePauseSnapshot --offline --no-daemon --console=plain
```

- **测试源码基线与集成范围**：Core 测试在 `t03-session-integration` 未审隔离候选基线 `597697899aec2a9c947e73084b493b188cb5d306` 上执行；相关生产源 `ReActAgentRuntime.kt`、`AgentContracts.kt`、`AgentRuntimeControl.kt` 与主树基线 `da51c3686573aca4377544713630273a99fa90f2` 一致。新增测试与 W01 Feedback 尚待集成；本记录不写隔离文件链接。Core JVM 结果不代表 Android 运行行为。
- **基础 App 与双插件构建**：主树基线 `da51c36`、Gradle Wrapper 9.9.1 执行 `:app:assembleDebug :plugins:qq:assembleDebug :plugins:scheduled-tasks:assembleDebug`，`BUILD SUCCESSFUL`，47 秒。该结果仅证明构建完成，不代表设备测试或纯 JVM/降级行为已验证。命令/平台凭据负测后续结果见下文第二轮；T03.01 A07/A08/A10 仍因其余条件未闭合而保持未勾选。
- 本次未运行设备操作。上文 A04/A05 Android 16 API 36 selectors 是独立候选证据，仍待 Hydrogen 复核与集成；上述 Core JVM 与构建结果不扩大其证据范围。

## 2026-12-12 · Android 16 API 36 多轮隔离候选复核

- **第一轮**：Android 16 API 36，App SHA-256 `4D392A2D988F42DAFF455B568A027D5D3C9F9A05FA62C533F59B9E8A7552B671`，AndroidTest SHA-256 `A2B26093AEA550C54B6C8AC3778CDFE85B66DF08FFD7BAD783074EC9A51B9459`，24.792 秒，14 项中 13 项通过。通过项包含 `ReplyHostIntegrationTest` 的三项重试/新输入、`AppTurnControlIntegrationTest` 同轮控制、`RoomJsonlPositionLedgerTest` durable Answer 与 JSONL 分页、`AppCompactCommandIntegrationTest` 全 5 项、`AppStatusCommandIntegrationTest`、`ScheduledTaskHostIntegrationTest` canonical 路径。唯一失败为 `ElymBotStorageTest#parallelSessionsKeepCancellationAndUnreadStateIsolated` 的旧 Room 断言：测试在第 1490 行读取 first question 为空。
- **第二轮**：复用同一 App SHA-256 `4D392A2D988F42DAFF455B568A027D5D3C9F9A05FA62C533F59B9E8A7552B671`，AndroidTest SHA-256 `07E2EFC4F9E5E55EC2120467B233DFD37985B55DF5713C41B6710074A90BA2E5`，6.492 秒，2 项中 1 项通过。`AppStatusCommandIntegrationTest` 使用真实 `CredentialVault` 与合成凭据，确认凭据没有出现在四态/status 输出；无活动插件时，未安装 QQ 平台槽位投影也不含凭据。`ElymBotStorageTest#parallelSessionsKeepCancellationAndUnreadStateIsolated` 的跨会话 JSONL 首条输入检查通过；完成后读取第二会话只见输入、未见 reply，失败断言位于第 1508 行，后由第三轮测试变更复验通过。
- **第三轮复验**：同一 App SHA-256 `4D392A2D988F42DAFF455B568A027D5D3C9F9A05FA62C533F59B9E8A7552B671`，AndroidTest SHA-256 `3D5F8AF6D8473B7B7E1719401CBFFF1FB055464AF0E844DB41010EA8026439A4`，单独运行 `ElymBotStorageTest#parallelSessionsKeepCancellationAndUnreadStateIsolated`，5.902 秒，`OK (1 test)`。仅修改测试：以真实 `DELIVERED`、`historyVisibilityGate` 和 `PROJECTED_REPLY` 为条件验证 JSONL 与 App transcript、两会话消息顺序/次数及隔离、停止与完成状态、未读投影，全部通过；未改生产实现。
- 三轮设备操作结束后均恢复原 Android 用户并删除 QA 临时用户。14 项选择器均有跨轮通过证据，但不是单次 14/14：第一轮 13/14，第二轮 1/2，第三轮单独复验前述 storage 用例通过。仍为未审隔离候选；CredentialVault 负测仅覆盖所列状态范围，T03.01 A07/A08/A10 因 Core 纯 JVM 与活跃插件下旧能力降级证据不足而保持未勾选。三轮设备结果不改变已勾选的 T03.02 A04/A05 范围，也不表示整包验收完成。

## 2026-12-12 · A01/A11 JSONL 尾部分页实测与 T03.04 闭合

- Android 16 / API 36 运行精确选择器 `com.elymbot.android.session.RoomJsonlPositionLedgerTest#jsonlHistoryPagesAndAppTranscriptPreserveIdentityOrderTimePreviewAndUnread`，`OK (1 test)`，3.633 秒。App APK SHA-256：`ADA645779344219A9A829C10FF6215249682696CC2AB74E867D4EC7B4C2E312D`；AndroidTest APK SHA-256：`698E48780A62CB96F5471BC89C79EBBDEB013C5C33577B5DC2194FF7602A828F`。
- 测试通过实际 App Service、Room 数据库/Repository 与 `JsonlSessionHistoryStore` 验证两轮消息；Agent Runtime 使用确定性合成夹具，不使用 `RoomHistoryStore`。每页 2 条的旧到新分页覆盖 4 条消息并保持稳定 ID、位置顺序；新到旧分页反转页序后与之相同；所有页的 ID 无重复；JSONL 重复追加返回 `false` 且 ID 序列不变；App transcript 的 ID、文本、时间戳与权威 JSONL 记录一致；摘要预览更新到最新回复；未查看的新消息置未读，进入会话后清除未读。
- 验收在独立 Android 临时用户内完成，结束后恢复原用户并移除 QA 临时用户。
- 该证据闭合冻结项 `T03.04 A01/A11`，现已勾选。聊天展示仍由 `ElymBotSessionService.conversation()` 收集完整 `observeMessages()` transcript，尚未接入尾部分页；本项证明存储页与当前完整 App 投影的一致性，不验证 Compose 时间分组标签、滚动行为或大量消息渲染性能。未修改生产实现。

## 2026-12-12 · Alpha.1 本地插件候选准备与 App Release 复建

- 在主树 `cacda2f` 基线调用官方 `scripts/package-plugin.ps1`，分别设置 `PluginId=qq`、`PluginId=scheduled-tasks`，`PublisherId=elymbot`、版本 `0.2.0-alpha.1`、Host API `elymbot-plugin-api-v1` 和 ABI `arm64-v8a`；入口类及产物摘要见下。脚本内部通过 Gradle Wrapper 9.9.1 运行 `packagePluginDex`。进程内临时设置 Android SDK 环境变量。发布者私钥仅作为官方脚本的路径参数，未读取或记录密钥内容。现有发布者公钥 DER SHA-256 `20741F6C2963E3EC2ECB51586E969F5996160E2736514A6DE6045CA8D642ACCC` 与历史 Alpha 目录登记的公钥匹配，两个插件包的 manifest 签名均通过本地 RSA/SHA-256 验证。
- QQ 包 `qq-0.2.0-alpha.1.elymbot-plugin`：65,831,099 字节，SHA-256 `4C6FDCD890FE30121CAA03EE3BD6138B7397140A981076BB656E81E25278A33D`；manifest 为 `elymbot/qq`、Host API `elymbot-plugin-api-v1`、ABI `arm64-v8a`、入口 `com.elymbot.android.plugins.qq.QqPluginEntrypoint`。嵌入 `runtime/ubuntu-rootfs.tar.xz` 的 SHA-256 `91ACAA786B8E2FBBA56A9FD0F8A1188CEE482B5C7BAEED707B29DDAA9A294DAA` 与源码固定摘要一致；payload SHA-256 `640C0012B098D0619FE63827BE95A31F0242C805B67E3D74C6787D54EF13EF2F`。
- 定时任务包 `scheduled-tasks-0.2.0-alpha.1.elymbot-plugin`：179,331 字节，SHA-256 `FBB33DB470D23AC49B9D94101757AB12B93B61F746F8D0A901D4F92E0A6E89BA`；manifest 为 `elymbot/scheduled-tasks`、Host API `elymbot-plugin-api-v1`、ABI `arm64-v8a`、入口 `com.elymbot.android.plugins.tasks.ScheduledTasksPluginEntrypoint`；payload SHA-256 `A3CA4AD4D4CFE76F9C882B3EC6103B30E2C5BB04DEED3916D93EBFE003CC27`。
- 两个插件包已复制到本地 Alpha 候选附件目录，并核对复制前后大小和 SHA-256 一致。预期目录兼容门槛为宿主 `versionCode` 5；本次未创建或修改插件目录、签名索引，也未上传。插件资产和 App 仍是内部候选，不表示用户验收或公开发行。
- 主树 `cacda2f` 首次运行 `:app:assembleRelease` 时，`lintVitalRelease` 因仅供 Manifest 使用的 `elym_platform_foreground_subtype` 默认技术值与英文资源重复而失败。保留默认技术值并移除英文重复资源后，Alpha Release 构建命令 `:app:assembleRelease --offline --no-daemon --console=plain -PelymbotReleaseChannel=alpha -PelymbotAlphaBaseVersionName=0.3.0 -PelymbotAlphaSequence=1 -PelymbotAlphaVersionCode=5` 通过。
- `aapt` 核验 APK 身份为 `com.elymbot.android.alpha`、版本 `0.3.0-alpha.1`、`versionCode=5`、Release 变体；APK 为 14,132,430 字节，SHA-256 `F941D970D6F7D478CF205D6774A19668A0DC237F8A74EFDCFD6748DC09A1C1BA`。签名证书 SHA-256 `FD4EF592C4DDB82BB26411F977180F689313E8138F1795BA18064B301CF1928F` 与发布规则中的正式 App 证书一致；`ValidateOnly`、sidecar 与 APK 摘要配对、以及 APK 内 `directory-root.der` SHA-256 `CE097AC1F107E93D5D2F899376171C70F29A59AB60500924278B0358B1A871A2` 均核验通过。该 APK 与上述两份插件包现组成同一 Alpha 本地候选附件集。
- 该 App 候选以主树 `cacda2f` 为代码基线，仅含上述资源修复；不包含会话集成和目录缓存隔离候选改动，因此不是前述 14 项多轮真机联测所使用的 App APK（SHA-256 `4D392A2D988F42DAFF455B568A027D5D3C9F9A05FA62C533F59B9E8A7552B671`）。构建通过不代表这些路径已完成设备复验或用户验收。

## 2026-12-12 · Alpha.1 阶段决定与集成候选复验

- 用户授权：先集成已验证项，再准备并发布 `0.3.0-alpha.1`，公开候选使用 `versionCode=6`。`cacda2f` / `versionCode=5` 的旧候选已保留为备份，不作为本次发布目标。该决定更新 2026-12-10 的首批 Alpha 条件。
- 后续批次按用户决定执行：Alpha.2 纳入已实现但尚未验证的功能；Alpha.3 覆盖除实际 QQ 登录外的全部功能。此项为 T03 本阶段的发布安排，不修改全局规则。
- Gemini 恢复前，会话集成审核与问题排查由 `6-luna Max` 承担，页面审核由 `6.3-astra Low` 承担。会话宿主候选经独立审核后合入 `7d83105`；目录缓存改动 `9a1ecfe` 与后台设置项改动 `cf06208` 已审核并合入。
- 在主树 `7d83105` 执行 `:app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon --console=plain`，Gradle Wrapper 9.9.1 返回 `BUILD SUCCESSFUL`。App Debug SHA-256：`E3BD2D23026ED768C15F305E61075D0298EC5528272E5FE1DE4050E943FB96A7`；AndroidTest SHA-256：`5628FAB36DE1A565419D880CE9ECD0CF6C642E96575655796B643A279194D683`。
- Android 16 / API 36 独立临时用户中以该 App/AndroidTest Debug APK 单轮运行 17 项，AndroidJUnitRunner `OK (17 tests)`，31.874 秒。覆盖此前 14 项会话候选选择器，以及目录缓存替换 `OfficialPluginDistributionRepositoryTest#legacyDirectoryCacheIsCleanedOnlyWhenMatchingVerifiedIndexCanReplaceIt`、后台设置 `BackgroundSettingsUiTest#rendersSnapshotFieldsLaunchesOnlyOnClickAndRefreshesOnResume` 与 `#unknownAndUnavailableReportTruthfullyAndSwitchesUpdateThroughPort`。结束后恢复原用户并确认测试用户已删除。
- 此轮证据来自集成 Debug APK，不代表 Alpha 正式签名 APK 已在设备验证，也不代表所有 App 页面交互或 QQ 行为已验收。实际 QQ 登录、收发消息及 QQ 触发的定时任务仍待后续批次。
- A01/A07 多条输入聚合重试已有候选验证；较早失败轮在后续上下文压缩中是否仍被视为未完成，列入 Alpha.2 待复验范围，若复现再修正。
- Alpha.1 `versionCode=6` Release APK 已构建，大小 14,164,894 字节，SHA-256 `8ECC1376DEAFFDB7F82381193B552F747DA725CC2E8F2B8E9F733C309D242C94`。`aapt` 核对包名 `com.elymbot.android.alpha`、版本 `0.3.0-alpha.1` 和 `versionCode=6`；Alpha channel、官方 App 签名及 `create-app-release-sidecar.ps1 -ValidateOnly` 均核验通过。APK 内公开根 `directory-root.der` SHA-256 为 `CE097AC1F107E93D5D2F899376171C70F29A59AB60500924278B0358B1A871A2`。该结果不代表设备安装或覆盖升级已验收；本次两个插件包继续使用上文列出的候选文件。
- 发布交接：GitHub Release 由用户本人发布。用户提供已发布的 GitHub Release 链接后，再核对并同步 Gitee 制品与双源签名索引。此前本地候选状态由下方发行记录更新。
- 当前 T03 Checklist 仍为 7/36；Alpha.1 更新说明见 [Alpha.1 更新说明](../../../../../updates/alpha/v0.3.0-alpha.1/CHANGELOG.md)。

## 2026-12-12 · Alpha.1 双源发行附件核验

- 用户发布 GitHub Release `v0.3.0-alpha.1`，tag 指向 `554e9f9`。总控在 Gitee 建立同名预发行版、上传三个附件，并核对两端发行说明正文一致。
- 对 GitHub 与 Gitee 的三项资产分别进行匿名全量下载；两端均返回 HTTP 200。文件大小和 SHA-256 与本地 Alpha.1 版本目录 `SHA256SUMS.txt` 一致：
  - `ElymBot-v0.3.0-alpha.1.apk`：14,164,894 字节，`8ECC1376DEAFFDB7F82381193B552F747DA725CC2E8F2B8E9F733C309D242C94`。
  - `qq-0.2.0-alpha.1.elymbot-plugin`：65,831,099 字节，`4C6FDCD890FE30121CAA03EE3BD6138B7397140A981076BB656E81E25278A33D`。
  - `scheduled-tasks-0.2.0-alpha.1.elymbot-plugin`：179,331 字节，`FBB33DB470D23AC49B9D94101757AB12B93B61F746F8D0A901D4F92E0A6E89BA`。
- 本记录确认两端发行页正文和附件字节一致；双源签名索引结果见下方追加记录。

## 2026-12-12 · Alpha.1 双源签名索引同步与核验

- GitHub `release-index` 分支提交 `5c5018b2489696d93dd31283a3fd64e522defb84`；Gitee 下载仓库 `main` 分支提交 `e3154a7f3bcbd81383b2a098f0f765b1d570dbdd`。
- 两端匿名读取固定 Raw 地址均返回 HTTP 200，文件均为 15,977 字节，SHA-256 均为 `CD4A06B269399FF80C8286DD107E8CC30F987C69404252158BAF39A3D08E9CBA`；签名均通过 App 内公开根验证。索引保留 Stable `0.2.0`，Alpha 为 `0.3.0-alpha.1` / `versionCode=6`，并含 7 条插件记录。
- 两端索引字节与签名核验通过；当前 Alpha.1 公开附件和索引已完成双源同步。

## 2026-12-12 · Alpha.2 用户确认增量基线

- 用户授权在 T03 既有 A01–A13 基础上实施 A2-01 至 A2-06：本应用电池行为控制与返回刷新；多段回复问题排查；AskUser 问题/选项分列普通气泡且不重复附加 `Suggested options`；聊天 Markdown 长按选择复制；App 主会话对话完成授权后的定时任务增改、停启、删除和立即执行免二次确认（手动 UI 既有确认不变）；修复自然语言定时任务；工具发现/契约按 Spec 增补对齐。
- A2-06 的 ToolQuery 门槛仅限可插拔工具；基础内建工具沿用自身授权。A2-07 至 A2-23 按用户确认已有实现、待验证，可并行检查并复用有效证据，不设串行阻塞。失败项按负责人修复并做受影响路径复验。
- A2-09 本批仅验证暂停、恢复和 Steering 的宿主行为，不要求 UI 或跨进程验证；该 UI/跨进程范围留在 Alpha.3。A2-17 后台行为可在未登录 QQ 的情形验证。
- A2-23 验证 Alpha.1 覆盖至 Alpha.2；两者使用同一 JSONL 方案，现有聊天记录须保留。旧 v10 升级清历史规则不适用于该覆盖路径。
- 后续批次按本次用户决定：Alpha.3 补齐除真实 QQ 登录外的剩余功能，包括平台明确退出后的手动一键启动；Stable 需完成真实 QQ 登录及 T03 整包验收。本记录只更新工作包范围，不代表上述增量已实施、验收或发布。

## 2026-12-12 · Alpha.2 内部候选基线证据

- 在基线 `13a2259` 执行 `:app:assembleDebug :app:assembleDebugAndroidTest --offline`，构建成功。Android 16 / API 36 Flyme 隔离用户上，AndroidJUnitRunner 汇总 `OK (21 tests)`，33.307 秒；其中 20 项实际执行通过，`ScheduledTaskHostIntegrationTest#runNowPersistsOnceAndWaitsForTheBusyMainSession` 因 `t02ScheduleProbe` 前置条件未开启而由 `assumeTrue` 跳过，不能计为通过，待带真实签名 fixture 定向复验。
- 本轮选择器还包括 `ScheduledTaskHostIntegrationTest#canonicalAppMainStampFlowsThroughCoreAndPersonalRouteCannotSpoofIt`、`#timeAwarenessPreferenceDefaultsOnAndSurvivesServiceRecreation`、`session.PlatformMessageNotificationProducerTest`、`runtime.background.PlatformNotificationActivityRouteTest`、`diagnostics.AndroidDiagnosticExportServiceTest`、`DiagnosticsPageTest` 和 `AskUserChatUiTest`。这些是候选仪器证据，不自动关闭 Alpha.2 Checklist 项，也不代表真实 LLM 或真实 QQ 验收。
- 在同一 Android 16 / API 36 环境通过 Intent action `android.settings.VIEW_ADVANCED_POWER_USAGE_DETAIL` 并以本应用 `package:` 为目标，实际进入该应用耗电详情；系统页可见后台使用以及“优化/无限制”状态。此操作仅支持 A2-01 的系统设置目标已核对；未验证返回 App 后的状态刷新，故不关闭 A2-01 Checklist。

## 2026-12-12 · Alpha Debug 聊天 Markdown 与后台设置页面候选实测

- 在独立页面工作树 Alpha Debug 设备运行 `ChatMarkdownUiTest` 与 `BackgroundSettingsUiTest`；AndroidJUnitRunner `-w -r` 返回 `6/6` 通过，无跳过。
- 聊天 Markdown 测试通过真实消息气泡长按后由测试 toolbar 触发复制原文；未覆盖厂商原生选择菜单。背景设置页面测试为独立候选，不代表上文 `13a2259` 整包候选，也未执行 Alpha.1 到 Alpha.2 正式签名覆盖升级。
- 该结果作为 A2-03 / A2-01 的组件级候选证据，覆盖边界按上文记录；不据此关闭 Alpha.2 Checklist，不代表整包或用户验收完成。

## 2026-12-12 · 定时插件签名仪器夹具

- 首次离线打包因当前进程未设置 `ANDROID_HOME` 而失败，未生成插件包；确认已有 SDK 目录后，仅在重试进程临时设置该变量，未写入 `local.properties`。随后以 `scripts/package-plugin.ps1 -Offline` 成功完成 `packagePluginDex`，Gradle `BUILD SUCCESSFUL`。
- 为仪器注入新生成的合成 RSA 测试密钥，使用身份 `synthetic.elymbot.tests` / `scheduled-tasks` / `0.0.1-probe` / `host-api-test-1` / `arm64-v8a`，入口 `com.elymbot.android.plugins.tasks.ScheduledTasksPluginEntrypoint`。测试私钥仅暂存于系统临时目录，打包完成后删除；只交付公钥 DER。
- 夹具 `scheduled-tasks-probe.elymbot-plugin`（179,210 字节，SHA-256 `49F715472D57503F841AF808DE799B09779539C6EFC1CFB29F9A9749D46F2927`）与 `probe-publisher-public.der`（294 字节，SHA-256 `16CB74C7F3E366FE8B0FB18633E8FC470EEDE85DB50480BD410D09A3DF9A0044`）已就绪。已核对清单身份，并使用 DER 公钥验证包内签名通过；无临时 RSA 密钥目录残留。
- 本轮只构建并静态核对夹具，未执行 ADB 或设备安装。`runNowPersistsOnceAndWaitsForTheBusyMainSession` 的设备复验仍待总控执行；该测试夹具不是官方发布插件，不进入 Alpha/Stable。

## 2026-12-12 · A2-07 至 A2-22 集成候选证据核对

- 总控在 Android 16 隔离普通 Debug App 上执行本轮 AndroidJUnitRunner。App SHA-256：`FF83861AF2D2B4ED7E4DA0FB26DD1AD996D00E75C44BAB905A9C2A464EC1557A`；AndroidTest SHA-256：`802987D339F5844E39E04051B34908F2FB68842E2FBAC606C04EF8498747890D`。以下结论只覆盖列出的选择器，不代表真实 LLM、真实 QQ 或整包用户验收。
- `controls` 组共 13 项：App 宿主暂停/恢复 1 项、Status 1 项、Compact 5 项、AskUser UI 4 项、积压重试 2 项；12 项通过、1 项失败。失败项 `AskUserChatUiTest#normalRunningStaysStopOnlyWhileAskUserShowsLeftStopRightSendAndBlankGuard` 未在预期 composer 节点发现 AskUser 问题文本；另外 3 项 AskUser UI 选择器通过。
- `signed` 组 2 项中 1 项通过、1 项失败，均使用脚本模型：自然语言创建/修改/缺时追问选择器通过；`runNowPersistsOnceAndWaitsForTheBusyMainSession` 在测试模型断言时预期时区为空、实际得到 `Asia/Shanghai`，仍待修复和复验。
- `delivery` 组首轮 19 项中 18 项通过；失败的 `RoomReplySubmitterTest#newTurnHidesCancelledAppReceiptFromInterruptedPreviousTurnAndKeepsOtherStates` 由 `16aea93` 修正断言后，在 `reply-int2.log` 对应复验返回 `STATUS_CODE 0`。
- A2-09 同轮宿主选择器与既有 Core 控制回归合并看待；Core 的 Stop 优先、工具安全边界、未开始调用闭合等证据已记录并通过原 T03.02 A04/A05 Checklist，见 [W01 Feedback](W01-Core运行与上下文-feedback.md)。

| Checklist | 结果 | 证据及缺口 |
| --- | --- | --- |
| A2-04 App 主会话定时任务操作 | 未关闭，主要生命周期路径通过 | signed-int8 覆盖 ReAct→ToolQuery→ScheduledTasks 的创建、修改、暂停、恢复、删除及调度刷新；RunNow 集成选择器仍通过 `service.requestScheduledTaskAction` 直接调用 App 服务，不是工具调用。Checklist 明确要求通过工具立即执行，尚缺该路径的宿主验证。 |
| A2-06 工具发现与调用契约 | 通过，可勾选 | Core ToolRegistry/Runtime JVM 用例与 App 签名宿主 int5/int8 组合覆盖精确名称、用途/Schema、先查询后调用、缺前提、停用/未安装、即时撤权、装卸/启停和聊天历史不落发现结果。来源拒绝由 Core ToolQuery/ToolRegistry 回归与真实 AppToolAccessPolicy 的拒绝授权断言分层验证；尚无单一 signed AppToolAccessPolicy→ToolQuery 拒绝端到端用例，不影响各层通过。 |
| A2-07 积压重试 | 通过，可勾选 | `ReplyHostIntegrationTest#missingTextModelPersistsThreeInputsAndOneRetryUsesEachOnce` 与 `#missingModelBacklogSurvivesSessionReopenAndNewInputCompletesThroughReply` 均通过；覆盖三条输入各保存一次、单次重试及重开后积压接续。 |
| A2-08 独立队列 | 通过，可勾选 | `AppTurnControlIntegrationTest#appAskUserAnswersAndConcurrentSessionsStayIsolatedOnTheRealHost` 在 controls4 Android 16 API 36 真机 `OK (1 test)`；B 在 A 等待 AskUser 时独立完成，同会话重入被拒绝，A 的 Turn 保持等待并完成。 |
| A2-09 暂停、恢复与 Steering 宿主 | 通过，可勾选 | `AppTurnControlIntegrationTest#appPauseResumeAndSteerStayOnOneTurnAndProjectSteerOnce` 通过；与已通过的 T03.02 Core 控制回归合并覆盖同一 Turn、取消优先和未开始调用闭合。此结论仅限宿主层。 |
| A2-10 AskUser 问答 | 通过（App 宿主范围），可勾选 | controls4 的 `#appAskUserAnswersAndConcurrentSessionsStayIsolatedOnTheRealHost` 验证多选项与自由文本回答到同一原 Turn、答案落入 JSONL，A/B 历史隔离；controls-receipts3 的 `#appLateAnswerAfterStopDoesNotResumeTheStoppedTurn` 返回 `STATUS_CODE 0`，停止后的迟到文本仅进入新 Turn。AskUser UI 展示与按钮由既有 `reply-int2.log` 选择器复验通过。本项实测限 App；OneBot 同会话跨发送者代答和转向未验证，仍属原 T03.01/T03.06 A04/A05 待验边界。 |
| A2-11 `/status` | 通过，可勾选 | `AppStatusCommandIntegrationTest#statusCommandUsesAppHostSnapshotAndDoesNotCallModelOrWriteHistory` 通过；覆盖空闲、运行、暂停、等待问答状态，确认不调用模型、不改写历史。 |
| A2-12 `/compact` | 通过，可勾选 | `AppCompactCommandIntegrationTest` 五项均通过，覆盖严格降幅与 HistoryRead、无安全前缀/无降幅、运行态拒绝及用户取消/Stop 取消。 |
| A2-13 工具查询熔断 | 当时未验，现由下文补充证据更新 | 该表记录此前验收快照：当时未注入 ToolQuery 连续失败或无进展的专门选择器；2026-12-12 的专门 Core Runtime 测试见下文。 |
| A2-14 只读文件 | 未验 | 本轮无正式只读工具路径授权、越界拒绝、分页或取消验证。 |
| A2-15 大结果缓存 | 未验 | 本轮无大结果引用回读、活跃引用保护及闲置回收验证。 |
| A2-16 回执 | 通过，可勾选 | 既有 `delivery` 组覆盖成功送达、失败和未知外部状态；目标列表失败项修正后 `reply-int2.log` 的 `#newTurnHidesCancelledAppReceiptFromInterruptedPreviousTurnAndKeepsOtherStates` 返回 `STATUS_CODE 0`。`controls-receipts3` 的 `#lateDeliveryCallbackAfterCheckpointRollbackAndReopenCannotReviveRetiredReply` 与 `#reopenedServiceDrainsRecoveredPendingAppTranscriptExactlyOnce` 均返回 `STATUS_CODE 0`，补齐迟到回执不可复活和重开后只释放一次。细节见 [W03 A2-16 回执 Feedback](W03-A2-回执反馈.md)。 |
| A2-17 后台运行 | 通过，可勾选 | Flyme Android 16 / API 36 隔离用户中签名 Alpha.2 候选两轮从正式入口启动市场 QQ 插件至等待扫码；锁屏恢复、两轮停止后服务和进程树退出均通过。首轮停止后手动重启成功；第二轮停止后观察超过 60 秒未自行恢复，期间未再次手动启动。具体过程见 [W05 A2-17 后台运行复验](W05-A2-后台通知验收-feedback.md)。 |
| A2-18 通知 | 通过，可勾选 | Flyme Android 16 / API 36 隔离用户中，`A2BackgroundNotificationDeviceTest#realNotificationHostPostsMergedEventsAndRespectsVisibleSession` 验证 Android 活跃通知合并、前台查看目标会话时抑制、查看 A 时 B 的两条事件合并发布；45 秒观察窗口确认后台及锁屏各显示两组通知。独立锁屏选择器设置 `isAppVisible=true, visibleSessionId=A`，锁屏时投递 A 两条并断言 `number=2`，点亮未解锁时系统显示一组消息。`PlatformNotificationActivityRouteTest` 三项均通过，冷启动和热 PendingIntent 实际进入对应合成会话聊天界面，非法 URI 不创建路由。计数修正和候选证据见 [W05 A2-18 通知与路由复验 Feedback](W05-A2-通知路由复验-feedback.md)。 |
| A2-19 本地预检 | 通过，可勾选 | Android 16 / API 36 真机从「设置 → 常见问题 → 问题诊断」进入，无模型时显示模型、通知权限和电池三项待处理及配置入口。`DiagnosticPipelineTest#localRefreshAndExportDoNotCallTheModel` 与诊断快照/会话隔离代码核对支持本地预检不请求模型、不写聊天历史；`DiagnosticsPageTest#missingModelDisablesSmartDiagnosisWhileExportActionsAndHandleLifecycleWork` 复验无模型禁用状态。 |
| A2-20 智能诊断 | 通过，可勾选 | `DiagnosticsPageTest#smartDiagnosisCallsModelOnlyOnExplicitButtonClickAndRendersInlineResult` 在记录网关下验证只有点击才请求且结果留在诊断页；`DiagnosticPipelineTest#smartDiagnosisUsesOneRedactedToolFreeTextRequestAndBoundsConclusion` 验证单次脱敏、无工具请求和有界结论。诊断服务与会话历史隔离；无模型状态由前述页面选择器覆盖。此处使用记录网关，不是外部真实模型验收。 |
| A2-21 诊断导出 | 通过，可勾选 | Android 16 / API 36 真机预览 ZIP 为 799 B，含 `diagnostics.md` 882 B 与 `runtime.log` 0 B；解包 CRC 正常，敏感信息筛查仅见时间戳。SAF 实际保存文件为 799 B，完成核对后删除。`DiagnosticsPageTest#missingModelDisablesSmartDiagnosisWhileExportActionsAndHandleLifecycleWork` 覆盖保存、复制 Markdown、Issue 预填和分享入口；`AndroidDiagnosticExportServiceTest#sharedExportSurvivesHandleReleaseAndCleanupForDelayedProviderRead` 覆盖分享 URI/句柄生命周期。页面动作使用记录适配器；Issue 和分享仅验证入口，没有外发或提交。 |
| A2-22 缓存底层 | 未验 | 本轮未并发覆盖工具、附件、日志/容器和诊断导出引用的缓存保护与回收。 |
| A2-23 正式覆盖升级 | 通过，可勾选 | Android 15 / API 35 MuMu 隔离用户使用 Alpha.1 正式签名 `versionCode=6` 覆盖安装归档 Alpha.2 `versionCode=7`；聊天、人格、唤醒锁设置、定时插件和未来单次任务均按预期保留。归档 APK SHA、sidecar 和更新说明已对齐；完整证据见 [W07 A2 覆盖升级复验 Feedback](W07-A2-覆盖升级-feedback.md)。 |

### A2-01 电池设置页补充证据

- 较早一轮总控在 Android 隔离用户中从「设置 → 后台运行与权限 → 电池优化」进入本应用详情；该用户的系统单选项点按未改变状态，返回刷新未完成，因此当时尚未关闭 A2-01。后续双向复验如下。
- 2026-12-13，Android 16 / API 36 真机从正式 App 同一入口打开本应用系统详情；停留约 8 秒后将调试包加入 Device Idle 白名单并返回，页面自动显示已忽略电池优化；再次打开、停留约 6 秒后移除白名单，返回自动显示仍受电池优化限制。两个方向均不需手动刷新，结束后恢复测试前状态。隔离用户的系统单选按钮仍无法点动，系统状态通过 ADB 改变；验证覆盖 App 入口、系统状态读取和返回刷新，不覆盖用户手动点选系统单选项。
- `BackgroundSettingsUiTest#rendersSnapshotFieldsLaunchesOnlyOnClickAndRefreshesOnResume` 与 `#batteryReturnRefreshesOnceWhenFocusReturnsAfterEarlyResume` 在 `focus2` 仪器轮次通过。后者验证早期 lifecycle resume 不提前消耗等待状态、窗口重新获焦后只补一次静默刷新、后续无关焦点变化不重复刷新。实现无正式环境探针或轮询；页面离开/取消路径由代码在 `current=false` 时清除等待状态，未单独做真机取消验证。详见 [W06 A2-01 电池入口 Feedback](W06-A2-电池入口-feedback.md)。

## 2026-12-12 · AskUser、回执与 Markdown 复验证据

- Android 16 / API 36 隔离用户、普通 Debug App 候选 SHA-256：`747E97EC00AAFE837E9DA25CEF1777794F79C36C2369FEA7BFC352AEDFEA3546`。`reply-int2.log` 使用 AndroidTest APK SHA-256 `89B275F5655F017FEF7C4434F4181A5B575055881DEDE078DC4464DAE7F1B442`，Runner `OK (3 tests)`：Room 回执此前失败选择器、AskUser UI 此前失败选择器、长按复制 Markdown 原文均通过。AskUser 的问题与选项在同一气泡；Room 回执断言复验通过。
- `reply-int4.log` 使用 AndroidTest APK SHA-256 `71B425A7582B53B3BDC8B4A3DC43D3D98DB6EAFD7ECF79D6E4FBE3B5A69B4145`，`ChatMarkdownUiTest#longPressCopiesOnlySelectedRenderedMarkdownWord` 返回 `OK (1 test)`；选中的粗体词经标准 Copy 后仅复制 `bold`。不覆盖厂商菜单行为。
- `signed-int4.log` 同为脚本模型，Runner `OK (2 tests)`：`ScheduledTaskHostIntegrationTest#appMainNaturalLanguageTaskDiscoveryCreateUpdateAndMissingTimePrerequisite` 与此前失败的 `#runNowPersistsOnceAndWaitsForTheBusyMainSession` 均通过。对应 AndroidTest APK SHA-256 为 `71B425A7582B53B3BDC8B4A3DC43D3D98DB6EAFD7ECF79D6E4FBE3B5A69B4145`；不代表真实 LLM 交互。
- 上述轮次是普通 Debug App 的 Android 16 / API 36 仪器复验，使用脚本模型和合成夹具。首轮 `controls-int1.log`、`signed-int1.log` 与 `delivery-int1.log` 失败快照保留为历史，int2/int4 仅表明相关选择器后续通过；不代表正式聊天页全验、真实模型/QQ 验收或 Alpha 正式签名覆盖升级。A2-02/A2-03/A2-04/A2-05 的 Checklist 是否关闭仍以各自完整验收条件为准。

## 2026-12-12 · A2-13 熔断、int5 与 live2 补充证据

- **A2-13 Core Runtime 熔断**：`ReActAgentRuntimeTest` 全类通过 85/85，0 失败、0 错误、0 跳过。新增 `repeatedToolQueryFailuresFuseToOneReplyOnlyCloseout` 注入连续 ToolQuery 参数拒绝并在同一批次加入阈值后的额外查询，核对其被受控闭合、失败结果配对、收尾请求只暴露 `reply` 且只提交一次；`repeatedSuccessfulToolQueriesFuseAsNoProgressBeforeOneReplyCloseout` 验证相同的可用目录响应重复六次后给出无进展指引、只提供一次 `reply` 收尾并只提交一次。FakeGateway 驱动实际 `ReActAgentRuntime`/`ToolRegistry`，属于 Core JVM 行为验证。详细证据见 [W01 A2 工具边界 Feedback](W01-A2-工具边界-feedback.md)。Checklist A2-13 已据此勾选；不代表 Android 端到端或真实模型验收。
- **签名插件 int5**：Android 16 真机 AndroidJUnitRunner `OK (2 tests)`；`ScheduledTaskHostIntegrationTest#appMainNaturalLanguageTaskDiscoveryCreateUpdateAndMissingTimePrerequisite` 与 `#runNowPersistsOnceAndWaitsForTheBusyMainSession` 通过。使用签名合成插件夹具及脚本模型；不代表真实 LLM 路径。
- **真实模型 live2**：`LiveTaskDiscoveryTest#createsAndUpdatesReminderWithLiveModel` 采用测试自定的本地上限，最多允许 8 次请求；这不是模型服务商配额。实际 8 次均收到 HTTP 200，第 9 次在测试端预算 guard 被本地拦截，未转发。模型响应中观察到的工具调用名包括 `ToolQuery`、`ScheduledTasks`、`reply`；该轮最终为 `FAILED / PROTOCOL`，没有确认任务持久化，也不能据此关闭 A2-05。详见 [W03 A2-05 真实模型 Feedback](W03-A2-真实模型-feedback.md)。

## 2026-12-13 · 调度、诊断与宿主控制复验

- **定时任务调度刷新**：静态复核 `observeScheduledTaskMutations` 只包装当前 active 的 ScheduledTasks 插件注册；对成功且执行身份仍匹配的非 `list` 操作在 `NonCancellable` 中刷新调度，创建任务卡片仍保留 canonical App 主会话授权条件。`ScheduledTaskHostIntegrationTest` 合成路径覆盖 update 精确 wake、pause/resume 分别替换 wake、delete 清空 wake；signed-int8 的 `#appMainNaturalLanguageTaskDiscoveryCreateUpdateAndMissingTimePrerequisite` 返回 `STATUS_CODE 0`。真实模型 live3 新建/修改同一任务至 revision 2、16:00 的持久化断言通过，但实际 wake 仍为 07:00Z（期望 08:00Z），故失败。调度刷新修复后的 live4 通过：9 次上游请求均为 HTTP 200，同一 task ID 更新至 revision 2、16:00，记录型调度器的 wake 也为 16:00。详细轮次见 [W03 A2-05 真实模型 Feedback](W03-A2-真实模型-feedback.md)。A2-05 仍不勾：live4 验证的是明确时间的创建/修改，未验证缺少必要时间信息时只追问、不创建或误改。
- **诊断 A2-19 至 A2-21**：diag-int6 三项 Android 16 / API 36 仪器选择器通过：无模型下禁用智能诊断并验证导出操作与句柄生命周期；显式点击后才请求记录网关并在页内显示结论；延迟 Provider 读取期间共享导出在句柄释放及清理后仍可读取。结合本地预检和智能诊断 JVM 管线的既有脱敏、无请求证据，以及真机 SAF ZIP 检查，Checklist A2-19/20/21 已勾选。模型交互用记录网关；Issue 和分享仅核对动作入口，没有实际外发或提交。
- **宿主控制失败（signed-int8 历史结果）**：当轮 `AppTurnControlIntegrationTest` 两个新增选择器因脚本模型用裸 `STOP` 返回非空文本而触发 Runtime 的 missing-reply correction，fake gateway 后续脚本错位并报 `FAILED:PROTOCOL`。修正为 `reply` 工具调用并补空 `STOP` 收尾后，后续 controls4/controls-receipts3 真机复验已通过，详见下文；历史失败仍保留。

## 2026-12-13 · A2-08/10/16 与 A2-04/06 复核

- **A2-08/10**：controls4 的双会话 AskUser 用例 `OK (1 test)`；controls-receipts3 的停止后迟到文本选择器 `STATUS_CODE 0`。结合既有 AskUser UI 复验，原先的脚本协议失败已被修正后的真机结果替代，宿主并发、选项/自由文本、原 Turn 连续性、JSONL 与停止后新 Turn 均通过。
- **A2-16**：`16aea93` 修正目标列表断言后，`reply-int2.log` 的 `newTurnHidesCancelledAppReceiptFromInterruptedPreviousTurnAndKeepsOtherStates` 返回 `STATUS_CODE 0`。controls-receipts3 的迟到平台回执退役与重开恢复各一次选择器也均 `STATUS_CODE 0`；加上既有成功、失败和未知外部状态覆盖，Checklist 条件齐全。
- **A2-04**：signed-int8 通过 Agent 的 ScheduledTasks 工具覆盖创建、修改、暂停、恢复、删除和对应 wake 更新；RunNow 测试仍从 `requestScheduledTaskAction` 直调 App 服务，没有走 ToolQuery→ScheduledTasks `run_now`。Checklist 明确写“通过工具立即执行”，此子项仍待真实宿主工具调用验收。
- **A2-06**：Core 的 `ToolRegistryTest`/`ReActAgentRuntimeTest`（108 项）及授权详情保护回归（15 项），与 App 签名 int5/int8、production `AppToolAccessPolicy` 的拒绝授权断言和 fixture-free ToolQuery source-denied 集成结果组合，覆盖定义/Schema、查询门槛、来源拒绝、缺前提、停用、未安装、即时撤权、生命周期变化及历史不落发现结果。来源拒绝还没有一条同时使用签名插件、production AppToolAccessPolicy 和 ToolQuery 的组合设备用例；分层证据已验证 Checklist 所要求的各边界，本项通过并保留此验证粒度说明。

## 2026-12-13 · A2-04/05 定时任务补验

- **A2-04 App 主会话立即运行**：Android 16 / API 36 真机运行 `ScheduledTaskHostIntegrationTest#runNowPersistsOnceAndWaitsForTheBusyMainSession`，AndroidJUnitRunner `OK (1 test)`。签名测试插件与脚本 `ModelGateway` 驱动真实 App 主会话 `ReActAgentRuntime`：先 `ToolQuery`，再由模型工具调用创建任务并调用 `ScheduledTasks.run_now`。测试核对工具结果的 `runId` 与任务快照、Room inbox 一致，只有一条手动 RunNow；主会话 Turn 忙时保持排队，期间再次 `processScheduledTaskWake` 收集同一 pending run 仍只留一条 inbox 项；释放主 Turn 后仅执行一个定时任务 Turn，终态 `SUCCEEDED`，App 回复投影和投递回执断言通过。
- **来源、幂等与失败语义**：生产 `AppToolAccessPolicy` 仅允许带宿主印章的 canonical App MAIN 来源调用 ScheduledTasks；插件 source 还要求 MAIN_SESSION 与有效安装身份。集成用例核对当前工具调用均为 `APP_MAIN`，已有主会话来源拒绝回归覆盖非主会话拒绝。插件按执行/尝试/工具序号与 call ID 派生请求键，重放同一 request ID 返回同一 RunNow 记录；本轮集成还实际覆盖同一 pending run 的重复收集与 Room `insertIfAbsent` 去重。生产包装只对成功、身份仍有效的 `run_now` 收集；提交成功后的调度刷新/队列转交失败不会把已提交操作改报工具失败，持久 pending run 留待后续收集。队列转交故障未做故障注入。手动任务 UI 确认代码未在本轮差异中改动；未重跑该 UI 交互选择器。
- **A2-05 自然语言创建、修改与缺时追问**：真实 DeepSeek `LiveTaskDiscoveryTest#createsAndUpdatesReminderWithLiveModel` 的 live4 结果为 9 次上游 HTTP 200；同一 task ID 持久化到 revision 2、目标时间 16:00，记录型调度器也更新到 16:00。缺时间选择器 `LiveTaskDiscoveryTest#asksForMissingTimeBeforeCreatingReminderWithLiveModel` 在 Android 16 / API 36 真机使用真实 DeepSeek 返回 `OK (1 test)`、2 次上游 HTTP 200。旧 liveMissing5 等待 history store 的 5 秒谓词未找到提问；现改为等待正式 `Conversation` 投影的助手追问，并同时检查该轮可见 JSONL。liveMissing6 核对投影明确询问提醒时间、无 create/update/pause/resume/delete/run_now 调用、没有持久化任务，因此没有触发提醒执行或外部投递。
- **验收结论与边界**：结合 signed-int8 已通过的 `ToolQuery → ScheduledTasks` 创建、修改、暂停、恢复、删除与时间感知前置条件选择器，Checklist A2-04/05 条件闭合，可勾选。RunNow 和缺时选择器使用脚本模型 / 真实模型分别验证；liveMissing6 没有记录最终落在 AskUser 等待还是普通完成回复分支，两种结果均满足本项追问要求。手动任务 UI 的既有确认只做了未受本次差异影响的静态核对。

## 2026-12-13 · A2-14/15 文件工具验收

- **A2-14 只读文件**：Android 16 / API 36 真机运行 `FileToolSessionServiceIntegrationTest#mainSessionReadsWorkspaceAndReadsOversizedToolResultByReference`，AndroidJUnitRunner `OK (1 test)`。该脚本模型仪器用例经过实际 `ElymBotSessionService` 与 `ReActAgentRuntime`，从主会话读取合成 workspace 文件，并完成后续工具轮次。与既有 Core `ReadOnlyTextFileToolsTest` 17/17（授权、逃逸/敏感路径、符号链接、分页、限制、取消）及 App `AppReadOnlyTextFileRootResolverTest` 3/3 合并，覆盖 Checklist 正常与拒绝边界；A2-14 通过，可勾选。
- **A2-15 大结果缓存**：同一真机 selector 生成超过 8 KiB 的合成工具结果，经真实 `ToolResultFileStore` 物化后用 `ToolResultRead` 按引用回读，校对引用、首个 2,048 字节页和总字节数。结合已提交 `f52905e` 的 `ToolResultFileStoreTest` 9/9（引用读取、活动会话/读租约保护、闲置回收和失效引用 `NOT_FOUND`）及 SessionService 活动执行持有/释放保护租约的静态接线核对，A2-15 通过，可勾选。
- **粒度与缺口**：`FileToolSessionServiceIntegrationTest` 是一条 Android 端脚本模型端到端仪器选择器，不是外部模型或完整 App 冷启动验收；拒绝、取消、分页限制和缓存回收分别由既有 Core/App/Store JVM 测试覆盖。尚未证明进程重启后持久挂起引用的保护；该缺口不改变本次 Checklist 所要求的进程内挂起/活动读取和闲置回收证据。A2-22 其他缓存类别未覆盖且仍未勾选。

## 2026-12-13 · A2-22 综合缓存底层复验

- `CompositeCacheCleanupIntegrationTest` 在基线 `af9b87c` 加该选择器改动上构建并运行。构建命令：`.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline`。Flyme Android 16 / API 36 隔离用户通过 AndroidJUnitRunner `-e class com.elymbot.android.diagnostics.CompositeCacheCleanupIntegrationTest`，返回 `STATUS_CODE 0`、`OK (1 test)`，无跳过。
- App APK SHA-256：`0079AA959022679E1CDE5CEB4DF6BFD02B384BF89C3C7F8819086B0D13E589E4`；AndroidTest APK SHA-256：`160F96B1D95B92BE892EB0B7E12101487B29190DB52F97AE0A1FF5ED12F15EAF`。详细构造、断言与失败修正历史见 [W05 A2-22 综合缓存验收 Feedback](W05-A2-综合缓存验收-feedback.md)。
- 综合夹具同时检查工具结果读/挂起引用、轮转日志、活动容器 producer、正在导出的诊断包、活动 PRoot 目录和 Room 用户附件；核对清理只回收闲置项，受保护资源及内容仍可用，并在释放引用后再次回收。该合成输入设备仪器证据满足 A2-22 底层缓存验收；不代表并行真实 App 操作、进程恢复或用户验收。Checklist A2-22 已勾选。

## 2026-12-13 · A2-02/03 聊天回放与 Markdown

- Android 16 / API 36 Flyme 隔离用户运行 `ReplyHostIntegrationTest#detailedMultiMessageReplyAndEmbeddedAskUserSurviveReopeningTheChat`，`OK (1 test)`，无跳过。由正式 `MainActivity` 输入，经 App `uiService`、`RoomReplySubmitter` 和 JSONL，脚本模型依次产生两段独立 Markdown 回复及 AskUser。Room/JSONL 内容、消息 ID 和顺序在离开并重开会话后稳定；详细 A/B/C 问题没有重复选项或 `Suggested options`，仍可回答。与 W01/W02/W06 分层证据合并后，A2-02 通过，可勾选。
- 同一正式页面回放核对 Markdown 标题、列表、链接地址、代码块及顺序；W06 Android 16 / API 36 `ChatMarkdownUiTest#longPressCopiesOnlySelectedRenderedMarkdownWord`（reply-int4）已验证生产 `MessageBubble` 的真实文字选择和标准 Copy 仅得所选 `bold`。结合完整原文复制选择器，A2-03 通过，可勾选。局部选区测试直接以生产气泡组件组成 UI，未走完整聊天页面手势；厂商原生文本菜单布局未验证。测试使用脚本模型，不是真实 LLM；本轮候选 APK 哈希未记录。
- 具体断言和证据粒度见 [W03 A2-02/03 聊天回放 Feedback](W03-A2-聊天回放-feedback.md)、[W01 多段回复与 AskUser Feedback](W01-A2-多段回复-feedback.md)、[W02 追问状态投影 Feedback](W02-A05-追问状态投影-feedback.md) 与 [W06 Markdown 选区 Feedback](W06-A2-聊天渲染-feedback.md)。

## 2026-12-13 · A2-17/A2-23 签名候选设备复验

- 候选生产代码基线 `8f6a6d6`；官方 Alpha 签名 App `0.3.0-alpha.2`（versionCode `7`），SHA-256 `E56F1F379DD9FE366CB63DBF406B958EB067BB9ABF1F8883B0D5061FB1AB96AC`。使用 Flyme Android 16 隔离用户及市场 QQ 插件 `0.2.0-alpha.1`；未登录 QQ。设备操作结束后已切回原用户，仅卸载 T03 隔离用户中的三个测试包；原用户和隔离用户均无 Debug、AndroidTest 或 Alpha 包，长期 QA 用户保留。
- **A2-17**：两轮从正式平台入口启动至等待扫码。首轮 Home、熄屏锁屏 10 秒期间静默服务 `103` 和 guest 进程树仍在，解锁后恢复等待扫码。两轮一键停止后系统服务消失，按 UID 检查只剩宿主 App 主进程，`libproot.so`、`bash`、`Xvfb`、`qq` 均退出；第一轮停止后手动重启成功。第二轮停止后观察超过 60 秒，服务没有重启，UID 进程列表仍只有宿主；观察期间未再次手动启动。A2-17 通过，可勾选；临时目录租约释放由 W05 的 JVM 测试覆盖，正式包未读取 App 私有目录。
- **A2-23**：从 Alpha.1 以同签名覆盖安装该 Alpha.2 候选；版本与聊天、设置、定时任务和已安装插件数据均通过核对。覆盖升级的具体操作、前后状态和制品证据见 [W07 A2 覆盖升级复验 Feedback](W07-A2-覆盖升级-feedback.md)。更新说明尚待最终同步并与候选核对，因此 A2-23 仍未关闭；该设备验证不代表发布或用户验收。

## 2026-12-13 · A2-23 最终签名归档升级验收

- **候选与归档一致性**：修复后源码基线 `1c03818`。正式签名参数与首轮一致，证书 DER 渠道复核通过。归档 APK 为 14,277,101 字节，SHA-256 `90339B1DC72D300F53601FC7BC8DC6C9E94579E80FD95FCCA063C5B307CF1647`；实际 APK、`SHA256SUMS.txt` 与 `elymbot-release.json` 哈希一致，包名 `com.elymbot.android.alpha`、`0.3.0-alpha.2`、`versionCode=7` 对齐。归档 `CHANGELOG.md` 的版本和候选一致。
- **Android 15 / API 35 MuMu 临时用户覆盖升级**：起点为 Alpha.1 正式签名版 `versionCode=6`，SHA-256 `8ECC1376DEAFFDB7F82381193B552F747DA725CC2E8F2B8E9F733C309D242C94`。正式入口合成人格并激活；无模型时连续发送三条输入；启用市场定时任务插件 `0.2.0-alpha.1` 并建立未来单次任务；关闭后台唤醒锁。停止 App 后在同一用户以 `adb install -r --user <isolated-user>` 覆盖安装最终 Alpha.2。
- 包信息与「关于」页分别核对 `versionCode=7` 和 `v0.3.0 / 0.3.0-alpha.2 (7)`。合成人格激活状态、三条原文顺序、尾部单个失败块及重试入口、后台唤醒锁关闭状态、定时插件版本与启用状态均保留。任务名称、提示、启用状态、`2028-12-15 10:47 Asia/Shanghai` 单次计划及下次运行时间均保留，未在验收时触发。
- 更新说明按用户后续确认记录为“助手先行说明与待回答问题分开显示；AskUser 问题和选项在同一条消息中呈现”，问题与选项构成独立消息，前置铺垫另行显示。
- **失败轮压缩收口**：聚合重试只关联实际送入成功回复上下文的失败轮；未答轮仍阻止摘要越过；摘要候选必须保留问题与对应回复的边界。实现和 Android 16 / API 36、MuMu 等分层复验分别见 [W03 A2 重试后压缩 Feedback](W03-A2-重试后压缩-feedback.md) 与 [W03 A2 失败轮压缩修复 Feedback](W03-A2-失败轮压缩修复-feedback.md)。
- **边界与结论**：测试后切回原用户并删除 MuMu 临时用户，核对仅原用户保留且无 Alpha 包。本轮未登录 QQ；覆盖升级不代表发布或用户验收。A2-23 归档身份、更新说明和数据保留条件已闭合，通过并更新 Checklist 勾选。A2-10 证据仍限 App 宿主；OneBot 同会话跨发送者代答/转向和原 T03.01/T03.06 A04/A05 条件未验证，保持待验。

## 2026-12-13 · Alpha.3 范围复核（源码 `f6cfcf8`）

- 复核基线为当前 `f6cfcf8`（本次读取时为分支与 origin 同一 HEAD，工作区干净）。下表按原 Checklist 01–36 顺序对照该提交源码、仓库现有测试和各负责人最新 Feedback；复用已记录的执行结果，不把历史候选运行结果写成 `f6cfcf8` 的新构建或复验。本次只读核对，没有运行构建、测试、ADB 或设备操作。
- 状态说明：**实现**表示现有代码与记录证据覆盖该行所述范围；**部分**表示仅通过条目子集或局部层级；**缺失**表示交付路径或要求的验证尚不存在；**待核实**表示当前源码/测试/Feedback 不足以确认。证据层级均按实际标注；“设备”不等于用户验收，“合成/假宿主/脚本模型”不等于真实 QQ 或真实模型。
- 当前 Checklist 中 A2-01 至 A2-23 均已勾选。较早的“未验”快照由本 Feedback 后续复验替代；A2-09 的通过范围仍只到 App/Core 宿主暂停、恢复与 Steering，不包含 UI 或跨进程恢复。A2-18 的既有范围验证了无正文合成事件合并、可见会话抑制、路由和锁屏通知；不覆盖正文合并及正文隐私策略，见下方 P0。

| 原 Checklist | 状态 | `f6cfcf8` 源码、现有验证及其层级 | 尚缺条件与去向 |
| --- | --- | --- | --- |
| 01 · T03.01 来源、执行身份、批次与历史/实时区分 | 部分 | `core/.../PlatformPluginContracts.kt`、`app/.../ElymBotSessionService.kt`；Core JVM 契约与 W02 合成 Room/App 测试，见 [W01](W01-Core运行与上下文-feedback.md)、[W02](W02-Android会话与持久化-feedback.md) 及本 Feedback 的 T03.01 复核。 | 多来源身份、批次、actor 权限与历史/实时区分须先在 Alpha.3 用合成来源走通正式宿主；Stable 只补真实 QQ/群消息与在线行为。 |
| 02 · T03.01 Core 隔离、旧能力降级及凭据投影 | 部分 | Core JVM；App 与 QQ/定时插件构建记录；`AppStatusCommandIntegrationTest` 凭据负测，见本 Feedback T03.01 复核。 | Core 纯 JVM 与活跃插件旧能力缺失时的组合降级尚未闭合；用本地插件组合完成 Alpha.3 定向验证。 |
| 03 · T03.02 暂停、恢复、问答门禁、竞态与取消 | 实现 | `ReActAgentRuntimeTest`、`AgentControlCoordinatorTest` Core JVM；`AppTurnControlIntegrationTest#appPauseResumeAndSteerStayOnOneTurnAndProjectSteerOnce` AndroidTest；见 [W01](W01-Core运行与上下文-feedback.md) 及本 Feedback T03.02 复核。 | 已证明 Core/App 宿主同轮语义；跨进程 Pause→Steer 仍单列 P0 Alpha.3，不能由本行宿主证据替代。 |
| 04 · T03.02 熔断和有限 Reply 收尾 | 实现 | Core JVM `ReActAgentRuntimeTest` 覆盖普通/重复失败、停滞、进展、转向重置、长延迟和单次 Reply；原 Checklist 已勾选，见 [W01](W01-Core运行与上下文-feedback.md)。 | 无独立于真实 QQ 的实现阻塞；整包复验留在 Alpha.3。 |
| 05 · T03.03 失败/取消/离线聚合、图片授权及成对工具结果 | 部分 | `core/.../ContextCompiler.kt`、`ContextCompilerTest`；有积压及工具批次 JVM/AndroidTest 证据。 | 完整离线/取消聚合与获准历史/实时图片及原图引用投影组合未覆盖；使用本地夹具补 Alpha.3。 |
| 06 · T03.03 预算收紧、严格下降、取消及 HistoryRead | 实现 | Core JVM `ContextCompilerTest`；`compactHistoryCommitsOnlyAStrictlySmallerSummaryAndKeepsRawRecords`、预算回退、失败和取消选择器；A2-12 AndroidTest；见 [W01](W01-Core运行与上下文-feedback.md)。 | 已有分层验证，无真实 QQ 依赖；纳入 Alpha.3 整包回归。 |
| 07 · T03.04 v10 迁移与 JSONL 幂等/尾部修复 | 实现 | `Room10To11MigrationTest`、`Room11To12MigrationTest`、`JsonlSessionHistoryStoreTest`；W02 迁移与重开复验，见 [W02](W02-Android会话与持久化-feedback.md)。 | 迁移与 JSONL 基础证据已记；Alpha.3 候选需复用并核对当前制品，不需真实 QQ。 |
| 08 · T03.04 分页、稳定身份、未读与时间投影 | 实现 | `RoomJsonlPositionLedgerTest` AndroidTest；A01/A11 尾部分页真机复验，原 Checklist 已勾选，见本 Feedback T03.04 记录与 [W02](W02-Android会话与持久化-feedback.md)。 | 已有合成数据设备证据；整包覆盖升级另按 Alpha.3 候选核对。 |
| 09 · T03.05 先持久化输入、积压重试及同轮转向 | 部分 | `ReplyHostIntegrationTest#missingTextModelPersistsThreeInputsAndOneRetryUsesEachOnce`、`#missingModelBacklogSurvivesSessionReopenAndNewInputCompletesThroughReply` AndroidTest；A2-07 通过，见本 Feedback A2-07。 | 缺失模型重试/重开已覆盖；与来源身份绑定的排队、转向和其他会话正式入口仍未全覆盖，合成路径可在 Alpha.3 补齐。 |
| 10 · T03.05 副作用边界、重启恢复和回执一致性 | 部分 | `PlatformCommandReceiptStorageTest`、`RoomJsonlPositionLedgerTest`、`JsonlAttachmentCleanupTest` 等 JVM/AndroidTest；A2-16 迟到回执、退役和重开只释放一次通过，见本 Feedback A2-16。 | 所列发送前/未知/送达后/物理截断的整组进程重启序列及压缩/附件一致性未形成一条正式 App 整体验收；可用本地夹具列入 Alpha.3。 |
| 11 · T03.05 通知只消费确认送达事件一次 | 部分 | `PlatformMessageNotificationProducerTest#notificationProducerAppliesLiveInboundGatesAndProjectsDeliveredRepliesOnce` AndroidTest；A2-18 通知宿主设备验证，见 [W05 A2 Feedback](W05-A2-后台通知验收-feedback.md)。 | 已有已送达事件与通知消费证据；“未知外部副作用不得作为已送达通知”的端到端反例尚未独立闭合，Alpha.3 用受控注入补验。 |
| 12 · T03.06 入站过滤、图片转述与历史/实时合并 | 部分 | `app/.../PlatformInboundMediaReader.kt`、`ExternalConversationTimeline.kt`，W02/W04 合成入站测试与 App 投影证据，见 [W02](W02-Android会话与持久化-feedback.md)、[W04](W04-QQ登录与离线恢复-feedback.md)。 | W02/W04 合成来源、50 条与附件引用链及实际宿主接线属 Alpha.3；真实 NapCat 回包/图片和账号消息语义留 Stable。 |
| 13 · T03.06 发起者隔离、跨进程挂起与本人继续接管 | 部分 | Core continuation Store/Runtime JVM 覆盖模型边界 Pause 和 AskUser checkpoint 重建；App Answer 持久化 AndroidTest；A2-09 只证明宿主同轮控制，见 [W01](W01-Core运行与上下文-feedback.md)、[W02](W02-Android会话与持久化-feedback.md)。 | App 尚未接入跨进程 continuation/inbox；`WAITING_FOR_ANSWER` 恢复、平台来源 AskUser、合成私聊 actor 校验/接管与 Pause→Steer 跨进程闭环均属 Alpha.3 P0。真实 QQ 消息送达和在线控制属 Stable。 |
| 14 · T03.06 `/status`、`/compact` 与平台恢复投影 | 部分 | `AppStatusCommandIntegrationTest`、`AppCompactCommandIntegrationTest` AndroidTest（A2-11/12 已通过）；W06 自动登录 UI 使用假宿主测试，见 [W06](W06-Android界面与交互-feedback.md)。 | 状态/压缩 App 路径已验证；恢复后插件投影、合成登录态/回调和平台冷暖启动需在 Alpha.3 补齐；真实账号登录状态留 Stable。 |
| 15 · T03.07 多来源权限、ToolQuery 与恢复后复校 | 部分 | `core/.../ToolRegistry.kt`、`app/.../AppToolAccessPolicy.kt`；A2-06 Core/App/signed 插件证据覆盖 ToolQuery、未装/停用、来源拒绝、即时撤权及插件启停刷新，见本 Feedback A2-06。 | 当前宿主接入尚不能证明专属会话、合成本人私聊/群/他聊和 scheduled 来源四类权限完整落到 `AppToolAccessPolicy`；用户收紧策略、挂起恢复后按当前插件身份复查，也缺组合验收。以上均可在 Alpha.3 用合成来源完成；Stable 只补真实账号消息。 |
| 16 · T03.07 Schema 拒绝、唯一注册、脱敏进度及回执类别 | 部分 | Core `ToolRegistryTest`、`ReActAgentRuntimeTest` 与 A2-13/A2-16；W01 记录 Runtime 进度尚未形成统一脱敏 `AgentEvent` 投影，见 [W01](W01-Core运行与上下文-feedback.md)。 | Schema/熔断/回执各有测试；脱敏进度投影和真实调用组合需 Alpha.3 完成并验收。 |
| 17 · T03.08 会话/工作区授权、路径边界与读取限制 | 部分 | `ReadOnlyTextFileToolsTest` 17 项、`AppReadOnlyTextFileRootResolverTest` 3 项及 `FileToolSessionServiceIntegrationTest#mainSessionReadsWorkspaceAndReadsOversizedToolResultByReference` AndroidTest；A2-14 通过，见本 Feedback A2-14/15。 | JVM 路径/逃逸/凭据/取消/分页边界及 App MAIN workspace 与工具结果根已测；`AppReadOnlyTextFileRootResolverTest` 明确普通 `PERSONA_SESSION` 的 `sessionTextRoot == null`。绑定/专属/外部会话所需文本根和整组域权限在当前宿主未接入，列 Alpha.3；不要写成真实 QQ 登录阻塞。 |
| 18 · T03.08 大结果配额、引用、回收及并发保护 | 部分 | `ToolResultFileStoreTest` 与 `CompositeCacheCleanupIntegrationTest#cleanupPreservesConcurrentReferencesAcrossOwnersAndReclaimsIdleItems` AndroidTest；A2-15/A2-22 覆盖配额、闲置回收、当前执行/读取租约及合成清理并发，见本 Feedback。 | 引用保护目前是进程内 session/read lease；跨进程挂起引用未持久保护。回退清理只清附件，不处理工具产物引用；不得据当前进程内测试闭合原 Checklist 的回退/挂起边界。两项均纳入 Alpha.3。 |
| 19 · T03.09 本人 QQ 与 App 主会话的任务管理权限 | 部分 | `ScheduledTasksHandleTest#authorizedAppAndBoundOwnerActionsApplyImmediatelyWithIdempotencyAndRevisions`、`#authorizedRunNowReplayReturnsTheSameQueuedRun`、`#staleRevisionCannotApplyAndPausedTaskStillSupportsImmediateRun` JVM 覆盖授权调用、重复请求幂等、修订冲突拒绝；`ScheduledTaskChatEntry` 与任务详情入口已在 App 源码中，A2-04 App MAIN 工具管理/RunNow AndroidTest 通过。 | 当前 `AppToolAccessPolicy` 尚未接入绑定 QQ 私聊及完整专属/定时来源权限；Alpha.3 需用合成本人私聊接入并验证权限收紧、拒绝时无任务副作用、回执和查看入口端到端。真实 QQ 消息与在线投递留 Stable。 |
| 20 · T03.09 调度、队列、回执、下一次计划及旧任务 | 部分 | `ScheduledTaskSchedulerTest`、`ScheduledTaskHostIntegrationTest#runNowPersistsOnceAndWaitsForTheBusyMainSession` AndroidTest；A2-04/05 通过。 | RunNow 队列和持久状态有脚本模型设备验证；自然到点唤醒主会话是 P0 Alpha.3，真实 QQ 目标投递与旧线上账号结果留 Stable。 |
| 21 · T03.10 自动登录、手动登录、过期扫码、退出/账号变更 | 部分 | `QqPlatformSettingsStoreTest`、`QqAutoLoginSettingsTest`、`QqPlatformPluginHandleRetryTest` JVM；`QqPlatformUiTest` AndroidTest + 假宿主，见 [W04](W04-QQ登录与离线恢复-feedback.md)、[W06](W06-Android界面与交互-feedback.md)。 | 设置持久化已测但跨插件恢复、过期/退出后的合成状态分支和手动启动接线仍缺；全部无需登录路径及退出后手动一键启动属 Alpha.3。真实 QQ 登录凭据续用与真实过期扫码属 Stable。 |
| 22 · T03.10 心跳、切网、锁屏、guest 退出/重试与制品身份 | 部分 | `QqPlatformRuntimeMonitorTest`、`QqPlatformPluginHandleRetryTest` JVM；A2-17 签名 Alpha.2 等待扫码设备运行/停止复验，见 [W04](W04-QQ登录与离线恢复-feedback.md)、[W07 A2 Feedback](W07-A2-覆盖升级-feedback.md)。 | 网络回调、退避熔断/手动重试、guest 停止与无需登录的启动资产签验/负载须在 Alpha.3 用合成或未登录插件完成；真息屏也是 Alpha.3 P0。仅已登录 WebSocket 的心跳、收发及在线恢复属 Stable。 |
| 23 · T03.11 NapCat 私聊/群历史样本与 50 条边界 | 部分 | `plugins/qq` 历史适配及 W04 合成测试存在；当前 Feedback 未见经批准账号/消息的真实历史样本。 | 50 条硬限、顺序、最后本人回复截断应先由合成回包+真实插件宿主在 Alpha.3 验证；经批准的实际私聊/群消息样本与真实接口差异留 Stable。 |
| 24 · T03.11 历史补拉重叠、重连去重和无副作用 | 部分 | W02/W04 入站和 timeline 合成回归；`plugins/qq` 补拉适配源码，见 [W04](W04-QQ登录与离线恢复-feedback.md)。 | Alpha.3 用合成历史/实时重叠及重连重放接正式宿主，证明不触发 Agent、命令、通知或控制；真实 NapCat 在线样本和真实图片回包留 Stable。 |
| 25 · T03.12 权限、服务释放、息屏、唤醒锁及容器目录 | 部分 | `PlatformForegroundServiceLifecycleTest`、`PlatformForegroundRuntimeTest`；A2-17 签名包设备验证等待扫码时锁屏、停止和不自启，见 [W05 A2 Feedback](W05-A2-后台通知验收-feedback.md)。 | 未登录平台的运行启停已测；真实屏幕关闭与无人格保活状态仍未知，列 Alpha.3 P0。`PlatformForegroundRuntimeController` 记录前台服务启动拒绝到诊断日志，但没有证明受限启动后的用户可见反馈/恢复操作；App 级网络恢复回调也未接到该 controller。二者以合成平台验证归 Alpha.3；真实 QQ 在线续连归 Stable。 |
| 26 · T03.12 通知合并、显隐、去抖和冷/热目标路由 | 部分 | `A2BackgroundNotificationDeviceTest`、`PlatformNotificationActivityRouteTest`；A2-18 真机与系统路由通过，见 [W05 A2 Feedback](W05-A2-后台通知验收-feedback.md)。 | 既有通知测试用无正文事件；合并正文与系统锁屏隐私策略未验，是 P0 Alpha.3。按 Android 系统通知可见性处理隐私，不新增 App 隐私开关。真实 QQ 消息驱动闭环留 Stable。 |
| 27 · T03.13 离线预检、智能诊断、导出/SAF/分享 | 实现 | `DiagnosticPipelineTest`、`DiagnosticsPageTest`、`AndroidDiagnosticExportServiceTest` AndroidTest；诊断入口、SAF ZIP 和四项动作设备检查，见本 Feedback A2-19/21。 | 页面与 pipeline 以本地状态/记录网关验证，不是外部诊断模型调用；无登录依赖，Alpha.3 可复用现有证据并补正式候选回归。 |
| 28 · T03.13 敏感信息脱敏、限额及清理并发保护 | 部分 | `DiagnosticPipelineTest` 覆盖合成脱敏输入、报告/Issue/ZIP、日志轮转与 lease 并发；`CompositeCacheCleanupIntegrationTest` AndroidTest、A2-22 覆盖合成清理，见本 Feedback。 | 未找到生产 `PROCESS_CRASH_RECORDED` 写入入口，现有代码只保留/统计此事件；`AndroidCacheSettingsHost` 由 Application 暴露，但当前 UI 无缓存设置入口调用。以上接线和崩溃记录闭环列 Alpha.3。 |
| 29 · T03.14 空闲/运行/暂停/问答/压缩 UI 状态矩阵 | 部分 | `ElymBotChat` 使用 `generating`、`canAnswerAskUser`、`canPauseTurn` 等分散布尔状态；A2-02/03 覆盖消息回放、AskUser 展示与 Markdown 选择，见 [W06](W06-Android界面与交互-feedback.md)、本 Feedback A2-02/03。 | UI 尚无五态输入胶囊/穷尽状态投影；`ElymBotChat` 仍保留 `pendingConfirmations` / `confirmationId` 的旧等待确认条路径（A2-04 agent 工具不再产生确认，手动任务既有确认保留）。消息分页只有标签组件/合成页合并证据，没有 `loadOlderMessages`/`hasOlderMessages` 宿主接口或真实上拉加载接线。A2-02/03 不能替代完整矩阵；三项均纳入 Alpha.3。 |
| 30 · T03.14 工具分组/权限/轨迹/状态卡/压缩 UI | 部分 | A2-06 ToolQuery、A2-11 `/status`、A2-12 `/compact` 的 Core/App 宿主验证通过；`Conversation` 当前只暴露 `toolProgressActive` 布尔值，`ChatMessage` 为文本/状态字段，见本 Feedback 相关 A2 记录及 [W06](W06-Android界面与交互-feedback.md)。 | 配置页无工具策略分组/范围调节，也无有效窗口/自动压缩阈值快照；工具轨迹无四态步骤模型、历史投影或大结果回读卡片；`/status` 尚无结构化状态卡与纯文字互切。上述是 UI/投影缺口，不是真 QQ 登录依赖，归 Alpha.3。 |
| 31 · T03.14 A11 日期标签与分页合并 | 部分 | `ChatTimestampGroupingTest` AndroidTest 的 7 项及 W07 Android 16 真机 A11 复验覆盖日期标签规则和合成列表插页去重，见 [W06](W06-Android界面与交互-feedback.md) 与本 Feedback T03.04/A11。 | 标签组件证据仍有效；真实历史页加载入口目前缺 `loadOlderMessages`/`hasOlderMessages` 接线，当前 Checklist 勾选只覆盖组件/合成页行为，实际分页连通需 Alpha.3 补验。 |
| 32 · T03.15 设置、诊断区块、首次权限和版本入口 | 部分 | `T03SettingsRoutesUiTest`、`BackgroundSettingsUiTest`、`DiagnosticsPageTest` AndroidTest；Alpha.2 签名候选后台/诊断/通知权限入口复核，见 [W06](W06-Android界面与交互-feedback.md)、[W07 A2 Feedback](W07-A2-覆盖升级-feedback.md)。 | 已验若干正式页面与操作；Checklist 复合项的各区块、缺模型、三个导出动作及最终 Alpha.3/Stable 版本显示仍需一次整合回归。 |
| 33 · T03.15 A12/A13 语言、主题、字号与动效 | 实现 | W07 已记录 A12/A13 英文资源、字号/深浅主题与 Android 16 导航动效复核；原 Checklist 已勾选，见本 Feedback 2026-12-12 A12/A13 记录及 [W06](W06-Android界面与交互-feedback.md)。 | 证据为所列页面与操作范围，不外推逐页像素一致；Alpha.3 复用。 |
| 34 · T03.16 基础 APK/正式插件/真实入口端到端 | 部分 | 已有基础 App/插件构建、签名插件 AndroidTest、A2 覆盖升级和若干 Android 16 真机记录；`f6cfcf8` 的源码核对不构成当前候选运行。 | 尚无覆盖 Alpha.3 全部实现的固定候选及全链路复验。无需真实登录的入口在 Alpha.3 完成；实际登录/消息闭环在 Stable。 |
| 35 · T03.16 候选身份、签名/ABI/哈希及更新说明 | 部分 | A2-23 正式 Alpha.1→Alpha.2 覆盖升级已核对版本、签名、哈希、更新说明并通过，见 [W07 A2 Feedback](W07-A2-覆盖升级-feedback.md)。 | 该证据只属于 Alpha.2；Alpha.3 候选身份与变更说明、受影响插件/兼容门槛需另建证据。 |
| 36 · T03.17 W08 独立包级审核与闭环 | 缺失 | 当前有 W08 Prompt；本包文件列表中无 W08 Feedback/基于 `f6cfcf8` 的独立审核结果。 | W07 集成和证据完成后由 W08 独立审核，修复后复验，再纳入 Stable 整包收尾。 |

### Alpha.3 与 Stable 剩余任务分界

以下由本轮用户确认优先级的 P0 均可在未真实登录 QQ 的条件下独立实施和验收，纳入 Alpha.3；不得因 Core/合成用例通过而提前标为完成。

| P0 | 关联 Checklist | Alpha.3 完成条件 |
| --- | --- | --- |
| 通知正文合并与隐私 | 11、26 | 以有正文的多事件覆盖合并内容；遵循 Android 系统锁屏通知可见性/预览策略，验证系统允许与隐藏预览两种状态；不新增 App 隐私开关。 |
| 真息屏 | 22、25 | 使用屏幕实际关闭而非仅 Home/锁屏界面，验证运行、恢复、停止与资源释放。真实登录中的 QQ 心跳另属 Stable。 |
| 无人格时的保活 | 25 | 核实无活动人格时平台/服务/容器的实际要求与投影，确认应保活或释放并记录设备观察。 |
| 明确退出后的手动一键启动 | 21、25 | 平台显式停止/退出后，从正式 App 入口再次启动一次；确认状态、服务/容器、二维码或既有登录态以及不被旧恢复任务抢启。可在未登录 QQ 的等待登录路径完成。 |
| 暂停后转向的跨进程恢复 | 13 | 把 Core checkpoint、App 持久存储、控制 inbox、actor 校验和 UI/宿主接线连起来；覆盖 `WAITING_FOR_ANSWER` / AskUser 恢复和平台来源 AskUser。进程重建后由合成原发起者 Pause→Steer 继续同一 Turn，不重放已执行工具，取消优先。 |
| 定时任务自然唤醒 | 20 | 以正式 App 主会话建立未来任务，等待真实调度触发并验证主会话入队、自然唤醒、唯一执行、状态/回复回执及后续计划；不要求 QQ 登录。 |

其它无需真实 QQ 的 Alpha.3 工作按上表未闭合项推进：完整本地恢复故障序列；两来源/附件/权限的合成正式宿主组合；Runtime 进度脱敏；原型要求的聊天及设置状态矩阵；以 Alpha.3 正式候选复验基础 APK、更新升级、通知/诊断导出及缓存清理。只处理受影响条件，复用已有效的 A2 与既有设备证据。

真实 QQ 依赖集中在 Stable 在线验收：成功扫码登录并持久化/自动登录、过期与退出回扫码、QQ 私聊/群消息与已送达回复、真实 OneBot 历史和实时重叠/去重/图片、本人绑定来源控制与定时任务投递、已登录连接下网络恢复/guest 重启/心跳及真实事件通知。登录前可验证的设置 UI、等待扫码、服务启停和合成协议不替代这些在线结果。Stable 同时包括 Alpha.3 后剩余缺陷、W08 独立复核、整包候选身份与版本/签名/更新说明核对及项目收尾。

表内缩写源码路径对应：

- `core/.../PlatformPluginContracts.kt` → `core/src/main/kotlin/com/elymbot/core/contract/PlatformPluginContracts.kt`；`app/.../ElymBotSessionService.kt` → `app/src/main/kotlin/com/elymbot/android/session/ElymBotSessionService.kt`。
- `core/.../ContextCompiler.kt` → `core/src/main/kotlin/com/elymbot/core/context/ContextCompiler.kt`；`core/.../ToolRegistry.kt` → `core/src/main/kotlin/com/elymbot/core/tool/ToolRegistry.kt`。
- `app/.../PlatformInboundMediaReader.kt` → `app/src/main/kotlin/com/elymbot/android/session/PlatformInboundMediaReader.kt`；`ExternalConversationTimeline.kt` 在同一 `app/src/main/kotlin/com/elymbot/android/session/` 目录。
- `app/.../AppToolAccessPolicy.kt` → `app/src/main/kotlin/com/elymbot/android/session/AppToolAccessPolicy.kt`。

## 2026-12-14 · 原始 Checklist 进度、A11 与集成证据纠正

- 本节按当前 Checklist 原条目校准进度，作为本 Feedback 的最新总控复核；上方历史候选记录保留。原始 T03.01–T03.17 共 36 项是唯一总进度口径。当前 6 项完成（T03.02 A04/A05、A07；T03.03 A07；T03.04 A01/A02、A01/A11；T03.15 A12/A13）。A2-01 至 A2-23 的 23 项仍为独立增量验证记录，23/23 不并入原始 36 项分母或分子；本次没有勾选其它尚未满足原条目组合条件的项目。
- **T03.04 A01/A11 保持勾选。** [W02 会话与持久化 Feedback](W02-Android会话与持久化-feedback.md) 的 `RoomJsonlPositionLedgerTest` AndroidTest 与 W07 已记录的尾部分页复验覆盖存储层分页边界、顺序、稳定身份、去重、预览/未读投影及实际时间事实，符合本项存储验收条件。该证据不代表聊天 UI 已接入上一页加载。
- **T03.14 A11 取消勾选。** [W06 Android 界面与交互 Feedback](W06-Android界面与交互-feedback.md) 的 `ChatTimestampGroupingTest` 在 Android 16 上有 7 项合成 Compose/内存 `Conversation` 复验，覆盖标签、批量插页锚点与列表合并；当前生产 UI 没有 `loadOlderMessages` / `hasOlderMessages` 宿主接口，测试也未通过真实 JSONL 历史入口触发加载上一页。因此它不能满足原项“加载上一页后标签仍按组首条显示且无重复”的接线条件。T03.04 的存储分页通过与此项 UI 历史分页缺口分开计算。
- **T03.13 A09 保持未勾选。** 既有 A2-19/20/21 证据覆盖了若干条件：`localRefreshAndExportDoNotCallTheModel` 用 JVM FakeGateway 验证预检/导出不请求模型；`smartDiagnosisUsesOneRedactedToolFreeTextRequestAndBoundsConclusion` 捕获 AndroidDiagnosticService 组装的单次请求并核对工具为空、敏感症状不泄漏且结论有界；Android 16 诊断页选择器通过记录型导出适配器覆盖保存、复制 Markdown、Issue 预填和分享入口；设备检查实际预览并以 SAF 保存过诊断 ZIP，另有 Provider 延迟读取租约 AndroidTest。复合原项仍缺当前正式 App 诊断入口下，将本地预检、无模型四项动作、模型显式调用/请求快照与症状范围、会话无写入及导出清单/总大小/SAF/分享结果一并核对的闭环证据。记录型适配器和分散的快照/导出证据不替代此复合验收；未要求或声称真实模型服务商验收。
- **T03.14 A04/A05/A07 页面实现状态补充。** 页面实现提交 `9f82854` 已包含在当前分支基线 `b0388ff` 中；[W06 Alpha.3 同轮控制 Feedback](W06-A3-同轮控制-feedback.md) 记录了五态状态解析、空闲/运行/暂停/等待问答/压缩的按钮与顶栏投影，以及暂停、恢复、转向、停止和压缩取消的 Compose 接线。`ChatTurnControlUiTest` 4 个选择器使用合成 `ElymBotUiService`；其中首轮一个选择器无 Compose hierarchy，授予测试用户通知权限后定向重跑 `OK (1 test)`，其余三项首轮通过。该合成 UI 结果与既有真实 App 宿主控制测试分层，尚未在真实 App/SessionService/Room/JSONL 入口做合并后的状态矩阵复验；图片普通消息投影也不在该 UI 测试范围。因此原始第 29 项仍未勾选。该页面实现不改变 A2-09 仅覆盖宿主层的范围结论，也不证明跨进程恢复。
- **Alpha.2 当前发行状态（2026-12-14）**：按总控已核验结果，正式 `v0.3.0-alpha.2`（`versionCode=7`）已在 [GitHub](https://github.com/undertaker33/ElymBot/releases/tag/v0.3.0-alpha.2) 与 [Gitee](https://gitee.com/untarz/elymbot-plugin-download/releases/tag/v0.3.0-alpha.2) 发布；两端签名索引已核验且内容一致。此前 2026-12-13 记录的 Alpha.1 双源状态与“Alpha.2 尚为归档候选”均为当时快照，不再代表当前发行状态。A2-23 的覆盖升级证据仍指向 [A2 覆盖升级 Feedback](W07-A2-覆盖升级-feedback.md)；发布事实不代替 Alpha.3 或 Stable 验收。

## 2026-12-14 · 原始第 11 项 A08 通知补验与 A2 对照

- **原始第 11 项（T03.05 A08）已满足原文条件。** 本次勾选后原始范围为 7/36；上方 2026-12-14 早先复核的 6 项及“没有勾选其他项目”是当时快照，现由本补验更新。本轮以 `ebd38fe` 加通知正文增量为候选输入；总控执行离线 Wrapper `:app:assembleDebug`、`:app:assembleDebugAndroidTest` 与 `:app:testDebugUnitTest --tests *PlatformMessageNotificationTest --continue` 成功，定向 JVM `PlatformMessageNotificationTest` 为 8/8。Android 16 / API 36 隔离用户中，`PlatformMessageNotificationProducerTest#notificationProducerAppliesLiveInboundGatesAndProjectsDeliveredRepliesOnce`、`#ownerAndGroupInboundNotificationsUseScopedDisplayNamesAndKeepAttachmentLabels` 与 `A2BackgroundNotificationDeviceTest#realNotificationHostPostsMergedEventsAndRespectsVisibleSession` 同组 `OK (3 tests)`；`Dozing` 且 `showing=true` 时运行 `A2BackgroundNotificationDeviceTest#screenOffNotificationKeepsPrivateMessageQueryableAfterWake` 为 `OK (1 test)`，各次 instrumentation raw `STATUS_CODE 0`。UNKNOWN 反例实际经过 `RoomReplySubmitter → markSending → resolveAttempt(UNKNOWN) → projectDeliveredHistoryMessageWithNotification(false)`；事件回调未触发，消息仍在 `OUTBOX`，没有新增通知事件。结合 [W02 A08](W02-A08-通知事件生产-feedback.md) 中首次确认送达事件仅生产一次、重复投影不再产事件和消费去重，以及 [W05 通知正文复验](W05-A3-通知正文-feedback.md) 的 Android 通知宿主证据，覆盖原项的正向一次消费与未知副作用不冒充送达两面。测试后已卸载隔离包并恢复原用户。
- **范围限制：** 此记录只关闭原始第 11 项；3 项组与独立息屏 selector 的通过不代表整个 AndroidTest 类、T03.12 通知完整矩阵或整包验收通过。此前另一昵称 selector 的等待错误已修复并在上方最新 3 项组合中通过。

### A2-01 至 A2-23 与原始 36 项序号对照

以下序号按原始 Checklist 的 36 个勾选项从 1 起算；映射只表示验证覆盖关联，不代表原项组合条件已满足。

| A2 项 | 原始序号 | A2 项 | 原始序号 |
| --- | --- | --- | --- |
| A2-01 | 25、32 | A2-13 | 4、16 |
| A2-02 | 13、29 | A2-14 | 17 |
| A2-03 | 29（聊天表面关联） | A2-15 | 18 |
| A2-04 | 19、20 | A2-16 | 10、11 |
| A2-05 | 19、20 | A2-17 | 22、25 |
| A2-06 | 15、16、30 | A2-18 | 11、26 |
| A2-07 | 9 | A2-19 | 27 |
| A2-08 | 9、13 | A2-20 | 27 |
| A2-09 | 3、9、13 | A2-21 | 27 |
| A2-10 | 3、13、29 | A2-22 | 18、28 |
| A2-11 | 14、30 | A2-23 | 7、34、35 |
| A2-12 | 14、30 |  |  |

- **仍未满足的组合条件：** 原始第 9 项的 A2-07/08/09 证据不足以证明多发送者入队及原发送者转向；原始第 26 项的 A2-18 与新增设备证据未覆盖后台、锁屏、当前/其他前台会话下消息及已送达回复的完整显隐、去抖和冷/热通知点击矩阵；原始第 27 项的 A2-19/20/21 分项记录尚未组成正式诊断入口下的本地预检、四项导出、模型请求内容和无会话写入闭环。三项原始条目继续保持未勾选。
- **Alpha.3 待验估计：** 原始第 21–24、34、36 项共 6 项预计依赖真实 QQ 与最终整包收尾；第 35 项仅在 Alpha.3 候选及交付材料核对全部完成后计入。该估计不改变 Checklist 勾选状态。
